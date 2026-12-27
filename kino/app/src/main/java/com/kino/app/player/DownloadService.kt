package com.kino.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kino.app.R
import com.kino.app.ui.Play
import com.kino.app.ui.PlayerActivity
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Скачивание видео в «Загрузки/Kino».
 *  - обычные файлы (mp4, mkv, webm…) — потоком;
 *  - HLS (.m3u8) — сегменты подряд в один файл (.ts, или .mp4 для fMP4), AES-128 расшифровывается;
 *  - DASH и защищённые DRM-потоки не поддерживаются.
 * Работает в фоне, прогресс и отмена — в шторке. Очередь: файлы качаются по одному.
 */
class DownloadService : Service() {

    /** ytHeight > 0 — ролик YouTube: url — страница ролика, качаем видео+звук и склеиваем */
    data class Job(val url: String, val name: String, val referer: String, val ua: String, val cookies: String, val ytHeight: Int = 0)

    private val queue = LinkedBlockingQueue<Job>()
    @Volatile private var cancelled = false
    @Volatile private var worker: Thread? = null
    private val nm by lazy { getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled = true; queue.clear()
            return START_NOT_STICKY
        }
        val url = intent?.getStringExtra("url") ?: return START_NOT_STICKY
        createChannel()
        startForeground(NOTIF_ID, progressNotif(intent.getStringExtra("name") ?: "Видео", -1, "В очереди"))
        queue.add(Job(url, intent.getStringExtra("name") ?: "video", intent.getStringExtra("referer").orEmpty(),
            intent.getStringExtra("ua") ?: Play.UA, intent.getStringExtra("cookies").orEmpty(), intent.getIntExtra("ytHeight", 0)))
        running = true
        if (worker == null) worker = Thread { loop() }.also { it.start() }
        return START_NOT_STICKY
    }

    private fun loop() {
        while (true) {
            val job = queue.poll() ?: break
            cancelled = false; lastSize = 0
            val res = runCatching { download(job) }
            val n = res.getOrNull()
            when {
                cancelled -> done(job.name, "Загрузка отменена", null)
                n != null -> { val sz = if (lastSize > 0) " · ${mb(lastSize)}" else ""
                    done(job.name, "Скачано$sz", n.first); toast("Скачано: ${n.second}$sz — «Загрузки/Kino»") }
                else -> {
                    val e = res.exceptionOrNull()
                    android.util.Log.e("KinoDL", "download failed ${job.url.take(120)}", e)
                    val why = when {
                        e is LinkResolver.NoVideo -> "у ролика нет ссылки для скачивания"
                        e?.message?.startsWith("HTTP 403") == true -> "сервер запретил скачивание (ссылка устарела — откройте видео заново)"
                        e?.message?.startsWith("HTTP") == true -> "сервер ответил ${e.message}"
                        e is java.net.UnknownHostException -> "нет связи"
                        e is java.net.SocketTimeoutException -> "сервер перестал отвечать — попробуйте позже или закройте это видео в плеере"
                        else -> e?.message ?: "не удалось скачать"
                    }
                    done(job.name, "Ошибка: $why", null)
                    // уведомления бывают выключены — сообщаем и всплывающим окном
                    toast("Не скачалось «${job.name}»: $why")
                }
            }
        }
        worker = null; running = false
        // полоску загрузки убираем совсем (с DETACH она оставалась висеть бесконечно рядом с «Скачано»)
        androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        nm.cancel(NOTIF_ID)
        stopSelf()
    }

    // ---------------- сеть ----------------

    private fun open(url: String, job: Job, from: Long = 0): HttpURLConnection {
        var u = URL(url)
        repeat(6) {
            val c = u.openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", job.ua)
            if (job.referer.isNotBlank()) c.setRequestProperty("Referer", job.referer)
            val ck = CookieManager.getInstance().getCookie(u.toString()) ?: job.cookies
            if (ck.isNotBlank()) c.setRequestProperty("Cookie", ck)
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
            if (code !in 200..299) { c.disconnect(); error("HTTP $code") }
            return c
        }
        error("слишком много перенаправлений")
    }

    private fun text(url: String, job: Job) = open(url, job).let { c -> c.inputStream.use { it.readBytes().decodeToString() }.also { c.disconnect() } }
    private fun bytes(url: String, job: Job) = open(url, job).let { c -> c.inputStream.use { it.readBytes() }.also { c.disconnect() } }

    private fun toast(t: String) = android.os.Handler(android.os.Looper.getMainLooper()).post {
        android.widget.Toast.makeText(applicationContext, t, android.widget.Toast.LENGTH_LONG).show()
    }

    /** @return (uri файла, имя) */
    private fun download(job: Job): Pair<Uri, String> {
        if (job.ytHeight > 0 || (YouTube.isYoutube(job.url) && !job.url.contains("googlevideo.com"))) return youtube(job)
        val lower = job.url.lowercase()
        require(!lower.contains(".mpd")) { "DASH (.mpd) пока не скачивается" }
        return if (lower.contains(".m3u8") || isHlsByContent(job)) hls(job) else plain(job)
    }

    /** Обычный файл виден по имени — лишний раз сервер не спрашиваем: некоторые держат одно соединение на зрителя. */
    private val plainFile = Regex("\\.(mp4|m4v|mkv|webm|mov|avi)/?$")

    private fun isHlsByContent(job: Job): Boolean = !plainFile.containsMatchIn(job.url.lowercase().substringBefore('?')) && runCatching {
        val c = open(job.url, job)
        val type = c.contentType.orEmpty().lowercase()
        c.disconnect()
        type.contains("mpegurl")
    }.getOrDefault(false)

    private fun plain(job: Job): Pair<Uri, String> {
        val ext = job.url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "mp4").lowercase()
            .takeIf { it.length in 2..4 } ?: "mp4"
        val (uri, out) = createOutput(job.name, ext)
        startSpeed()
        try { lastSize = out.use { o -> resumable(job, o) } } catch (e: Exception) { delete(uri); throw e }
        if (cancelled) { delete(uri); error("отменено") }
        return uri to "${job.name}.$ext"
    }

    /**
     * Файл целиком. Сервер замолчал или оборвал связь — открываем снова и продолжаем с того же байта.
     * Сдаёмся, только если [RETRIES] попыток подряд не дали ничего нового. @return сколько байт
     */
    private fun resumable(job: Job, o: OutputStream): Long {
        val buf = ByteArray(64 * 1024)
        var got = 0L; var total = -1L; var tries = 0
        while (true) {
            val before = got
            var c: HttpURLConnection? = null
            try {
                c = open(job.url, job, got)
                val len = c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                // 206 — продолжение с нужного места; 200 — сервер так не умеет и шлёт файл с начала: уже записанное пропускаем
                val from = if (c.responseCode == 206) c.getHeaderField("Content-Range").orEmpty().substringAfter("bytes ").substringBefore('-').trim().toLongOrNull() ?: got else 0L
                val size = if (len >= 0) from + len else -1L
                if (from > got || (got > 0 && total >= 0 && size >= 0 && size != total)) throw Changed()
                if (total < 0) total = size
                var skip = got - from
                c.inputStream.use { inp ->
                    while (true) {
                        if (cancelled) error("отменено")
                        val n = inp.read(buf)
                        if (n < 0) break
                        val drop = minOf(skip, n.toLong()).toInt(); skip -= drop
                        if (n > drop) { o.write(buf, drop, n - drop); got += n - drop; tick(job, got, total) }
                    }
                }
                if (skip > 0 || (total >= 0 && got < total)) throw java.io.IOException("связь оборвалась")
                return got
            } catch (e: Exception) {
                val http = e.message?.takeIf { it.startsWith("HTTP ") }?.drop(5)?.toIntOrNull()
                val again = if (http != null) http >= 500 || http == 429 || http == 408 else e is java.io.IOException && e !is Changed
                if (cancelled || !again) throw e
                tries = if (got > before) 1 else tries + 1
                if (tries > RETRIES) throw e
                android.util.Log.i("KinoDL", "resume at=$got of $total try=$tries: ${e.javaClass.simpleName} ${e.message}")
                notify(progressNotif(job.name, if (total > 0) (got * 100 / total).toInt() else -1, "Связь прервалась на ${mb(got)} — продолжаю…"))
                val until = System.currentTimeMillis() + minOf(2000L shl (tries - 1), 20_000L)
                while (!cancelled && System.currentTimeMillis() < until) Thread.sleep(200)
                if (cancelled) error("отменено")
                spT = System.currentTimeMillis(); spB = got; speed = 0.0
            } finally { c?.disconnect() }
        }
    }

    private class Changed : java.io.IOException("файл на сервере изменился — скачайте заново")

    private fun hls(job: Job): Pair<Uri, String> {
        var url = job.url
        var pl = text(url, job)
        // master-плейлист — берём лучший вариант (или уже выбранный, если пришла ссылка на вариант)
        if (pl.contains("#EXT-X-STREAM-INF")) {
            val lines = pl.lines()
            var best: String? = null; var bestBw = -1L
            lines.forEachIndexed { i, l ->
                if (l.startsWith("#EXT-X-STREAM-INF")) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                    val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                    if (next != null && bw > bestBw) { bestBw = bw; best = next.trim() }
                }
            }
            url = URL(URL(url), best ?: error("пустой плейлист")).toString()
            pl = text(url, job)
        }
        require(!pl.contains("METHOD=SAMPLE-AES") && !pl.contains("KEYFORMAT=\"com.")) { "Видео защищено DRM — скачать нельзя" }

        data class Seg(val url: String, val key: String?, val iv: ByteArray?, val seq: Long)
        val segs = ArrayList<Seg>()
        var key: String? = null; var iv: ByteArray? = null
        var seq = Regex("#EXT-X-MEDIA-SEQUENCE:(\\d+)").find(pl)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        var init: String? = null
        for (raw in pl.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXT-X-KEY") -> {
                    val method = Regex("METHOD=([A-Z0-9-]+)").find(l)?.groupValues?.get(1)
                    if (method == "NONE") { key = null; iv = null } else {
                        key = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1)?.let { URL(URL(url), it).toString() }
                        iv = Regex("IV=0[xX]([0-9a-fA-F]+)").find(l)?.groupValues?.get(1)?.let { hex(it) }
                    }
                }
                l.startsWith("#EXT-X-MAP") -> init = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1)?.let { URL(URL(url), it).toString() }
                l.isNotEmpty() && !l.startsWith("#") -> { segs += Seg(URL(URL(url), l).toString(), key, iv, seq); seq++ }
            }
        }
        require(segs.isNotEmpty()) { "в плейлисте нет сегментов" }
        val ext = if (init != null) "mp4" else "ts"
        val (uri, out) = createOutput(job.name, ext)
        val keys = HashMap<String, ByteArray>()
        var got = 0L
        try {
            out.use { o ->
                init?.let { o.write(bytes(it, job)) }
                segs.forEachIndexed { i, s ->
                    if (cancelled) error("отменено")
                    var data: ByteArray? = null
                    var err: Exception? = null
                    for (attempt in 0 until 4) {
                        try { data = bytes(s.url, job); break } catch (e: Exception) { err = e; Thread.sleep(800L * (attempt + 1)) }
                    }
                    var d = data ?: throw (err ?: IllegalStateException("сегмент ${i + 1}"))
                    if (s.key != null) {
                        val k = keys.getOrPut(s.key) { bytes(s.key, job) }
                        val ivb = s.iv ?: ByteArray(16).also { b -> for (j in 0 until 8) b[15 - j] = (s.seq shr (8 * j)).toByte() }
                        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
                        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), IvParameterSpec(ivb))
                        d = c.doFinal(d)
                    }
                    // кусок «замаскирован» под картинку (PNG/JPEG перед видео) — отрезаем картинку
                    val off = if (ext == "ts" && d.isNotEmpty() && d[0] != 0x47.toByte()) StreamProxy.disguise(d, minOf(d.size, 65536)) else 0
                    o.write(d, off, d.size - off)
                    got += d.size
                    lastSize = got
                    speedAt(got)
                    notify(progressNotif(job.name, (i + 1) * 100 / segs.size,
                        "${(i + 1) * 100 / segs.size} % · часть ${i + 1} из ${segs.size} · ${mb(got)}" + speedText()))
                }
            }
        } catch (e: Exception) { delete(uri); throw e }
        return uri to "${job.name}.$ext"
    }

    // ---------------- YouTube: кусками по 10 МБ (целиком YouTube отдаёт медленно) + склейка ----------------

    @Volatile private var currentName = ""

    private fun youtube(job: Job): Pair<Uri, String> {
        currentName = job.name
        notify(progressNotif(job.name, -1, "Получаю ссылки YouTube…"))
        val (v, a, hgt) = YouTube.downloadPair(job.url, job.ytHeight.takeIf { it > 0 } ?: 1080)
        val tmpV = File(cacheDir, "dl_v.mp4"); val tmpA = File(cacheDir, "dl_a.m4a"); val tmpOut = File(cacheDir, "dl_out.mp4")
        try {
            val sizeV = chunked(v, tmpV, job, 0, if (a != null) 85 else 100)
            if (a != null) chunked(a, tmpA, job, 85, 13)
            val name = "${job.name} [${hgt}p]"
            val src = if (a != null) {
                notify(progressNotif(job.name, 98, "Склеиваю видео и звук…"))
                mux(tmpV, tmpA, tmpOut); tmpOut
            } else tmpV
            val (uri, out) = createOutput(name, "mp4")
            try { out.use { o -> src.inputStream().use { it.copyTo(o, 256 * 1024) } } } catch (e: Exception) { delete(uri); throw e }
            lastSize = src.length()
            android.util.Log.i("KinoDL", "youtube ok ${hgt}p video=${sizeV}")
            return uri to "$name.mp4"
        } finally { tmpV.delete(); tmpA.delete(); tmpOut.delete() }
    }

    /** Скачать файл кусками по 10 МБ (с повтором куска). pctFrom/pctSpan — доля общей полоски. */
    private fun chunked(url: String, to: File, job: Job, pctFrom: Int, pctSpan: Int): Long {
        val total = Uri.parse(url).getQueryParameter("clen")?.toLongOrNull() ?: run {
            val c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("Range", "bytes=0-0"); c.connectTimeout = 15000; c.readTimeout = 20000
            val cr = c.getHeaderField("Content-Range"); c.disconnect()
            cr?.substringAfter('/')?.trim()?.toLongOrNull() ?: error("не узнать размер файла")
        }
        val chunk = 10L * 1024 * 1024
        var pos = 0L
        val buf = ByteArray(64 * 1024)
        startSpeed()
        FileOutputStream(to).use { o ->
            while (pos < total) {
                if (cancelled) error("отменено")
                val end = minOf(total - 1, pos + chunk - 1)
                var tries = 0
                while (true) {
                    val start = pos
                    try {
                        val c = URL(url).openConnection() as HttpURLConnection
                        c.connectTimeout = 15000; c.readTimeout = 30000
                        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
                        c.setRequestProperty("Range", "bytes=$pos-$end")
                        if (c.responseCode >= 400) { c.disconnect(); error("HTTP ${c.responseCode}") }
                        c.inputStream.use { inp ->
                            while (pos <= end) {
                                if (cancelled) error("отменено")
                                val n = inp.read(buf, 0, minOf(buf.size.toLong(), end - pos + 1).toInt())
                                if (n < 0) break
                                o.write(buf, 0, n); pos += n
                                tick(job, pos, total, pctFrom, pctSpan)
                            }
                        }
                        c.disconnect()
                        if (pos <= end) error("обрыв")
                        break
                    } catch (e: Exception) {
                        if (cancelled || e.message?.startsWith("HTTP 4") == true || ++tries >= 4) throw e
                        // кусок дочитаем с того места, где оборвалось
                        if (pos == start) Thread.sleep(1000L * tries)
                    }
                }
            }
        }
        return total
    }

    /** Видео (mp4) + звук (m4a) → один mp4, без перекодирования. */
    private fun mux(v: File, a: File, out: File) {
        val mx = android.media.MediaMuxer(out.path, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val exs = listOf(v, a).map { f -> android.media.MediaExtractor().apply { setDataSource(f.path) } }
        try {
            val tracks = exs.map { ex ->
                val t = (0 until ex.trackCount).first { i ->
                    val m = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                    m.startsWith("video/") || m.startsWith("audio/")
                }
                ex.selectTrack(t)
                mx.addTrack(ex.getTrackFormat(t))
            }
            mx.start()
            // кадры видео и звука — вперемешку по времени: если записать сначала всё видео, а потом звук,
            // MediaMuxer на части устройств ждёт звук и «зависает» на 98 %
            val buf = java.nio.ByteBuffer.allocate(4 * 1024 * 1024)
            val info = android.media.MediaCodec.BufferInfo()
            val done = BooleanArray(exs.size)
            val totalUs = exs.maxOf { ex -> runCatching { ex.getTrackFormat(0).getLong(android.media.MediaFormat.KEY_DURATION) }.getOrDefault(0L) }.coerceAtLeast(1)
            var lastN = 0L
            while (!done.all { it }) {
                if (cancelled) error("отменено")
                var k = -1; var best = Long.MAX_VALUE
                exs.forEachIndexed { i, ex -> if (!done[i]) { val t = ex.sampleTime; if (t < 0) done[i] = true else if (t < best) { best = t; k = i } } }
                if (k < 0) break
                val ex = exs[k]
                info.offset = 0
                info.size = ex.readSampleData(buf, 0)
                if (info.size < 0) { done[k] = true; continue }
                info.presentationTimeUs = ex.sampleTime
                @Suppress("WrongConstant")
                info.flags = if (ex.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC != 0) android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                mx.writeSampleData(tracks[k], buf, info)
                if (!ex.advance()) done[k] = true
                if (System.currentTimeMillis() - lastN > 1000) {
                    lastN = System.currentTimeMillis()
                    notify(progressNotif(currentName, 98, "Склеиваю видео и звук… " + (best * 100 / totalUs).coerceIn(0, 100) + " %"))
                }
            }
            mx.stop()
        } finally {
            runCatching { mx.release() }
            exs.forEach { runCatching { it.release() } }
        }
    }

    private fun hex(s: String): ByteArray {
        val h = s.padStart(32, '0').takeLast(32)
        return ByteArray(16) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    private fun mb(b: Long) = if (b >= 1L shl 30) "%.2f ГБ".format(b / 1073741824.0) else "%.1f МБ".format(b / 1048576.0)

    // ---------- проценты, скорость, размер ----------
    @Volatile private var lastSize = 0L
    private var spT = 0L; private var spB = 0L; private var speed = 0.0; private var lastN = 0L

    private fun startSpeed() { spT = System.currentTimeMillis(); spB = 0; speed = 0.0; lastN = 0 }

    private fun speedAt(bytes: Long) {
        val now = System.currentTimeMillis(); val dt = now - spT
        if (dt < 500) return
        val v = (bytes - spB) * 1000.0 / dt
        speed = if (speed == 0.0) v else speed * 0.7 + v * 0.3   // сглаживаем, чтобы цифра не прыгала
        spT = now; spB = bytes
    }

    private fun speedText() = if (speed > 0) " · " + mb(speed.toLong()) + "/с" else ""

    /** Обновить полоску: «45 % · 120,3 из 260,0 МБ · 3,4 МБ/с · ещё 0:40». pctFrom/pctSpan — доля общей полоски. */
    private fun tick(job: Job, got: Long, total: Long, pctFrom: Int = 0, pctSpan: Int = 100) {
        speedAt(got)
        if (System.currentTimeMillis() - lastN < 700) return
        lastN = System.currentTimeMillis()
        val pct = if (total > 0) pctFrom + (got * pctSpan / total).toInt() else -1
        val left = if (total > 0 && speed > 0) ((total - got) / speed).toLong() else -1
        notify(progressNotif(job.name, pct,
            (if (pct >= 0) "$pct % · " else "") + mb(got) + (if (total > 0) " из ${mb(total)}" else "") + speedText() +
                (if (left in 0..359999) " · ещё " + PlayerActivity.fmt(left * 1000) else "")))
    }

    // ---------------- файл ----------------

    private fun safeName(n: String) = n.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").replace(Regex("\\s+"), " ").trim().take(100).ifBlank { "video" }

    private fun mime(ext: String) = when (ext) {
        "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; "ts" -> "video/mp2t"
        "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; else -> "video/*"
    }

    /** Файл в «Загрузки/Kino». Android 10+ — через MediaStore (без разрешений). */
    private fun createOutput(name: String, ext: String): Pair<Uri, OutputStream> {
        val file = "${safeName(name)}.$ext"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file)
                put(MediaStore.MediaColumns.MIME_TYPE, mime(ext))
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Kino")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("нет доступа к «Загрузкам»")
            return uri to (contentResolver.openOutputStream(uri) ?: error("нет доступа к файлу"))
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Kino").apply { mkdirs() }
        var f = File(dir, file); var i = 2
        while (f.exists()) f = File(dir, "${safeName(name)} ($i).$ext").also { i++ }
        return Uri.fromFile(f) to FileOutputStream(f)
    }

    private fun delete(uri: Uri) = runCatching {
        if (uri.scheme == "file") File(uri.path!!).delete() else contentResolver.delete(uri, null, null)
    }

    // ---------------- уведомления ----------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Загрузки", NotificationManager.IMPORTANCE_LOW))
    }

    private fun progressNotif(name: String, pct: Int, text: String): Notification {
        val cancel = PendingIntent.getService(this, 7, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(name).setContentText(text + if (queue.isNotEmpty()) " · в очереди ещё ${queue.size}" else "")
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setColor(ContextCompat.getColor(this, R.color.accent))
            .addAction(0, "Отмена", cancel)
            .build()
    }

    private fun notify(n: Notification) = nm.notify(NOTIF_ID, n)

    private fun done(name: String, text: String, uri: Uri?) {
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(name).setContentText(text).setAutoCancel(true)
            .setColor(ContextCompat.getColor(this, R.color.accent))
        if (uri != null) {
            val open = Intent(this, PlayerActivity::class.java).setData(uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            b.setContentIntent(PendingIntent.getActivity(this, uri.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        nm.notify(uri?.hashCode() ?: name.hashCode(), b.build())
    }

    companion object {
        @Volatile var running = false; private set
        const val CHANNEL = "downloads"
        const val NOTIF_ID = 4242
        private const val RETRIES = 6
        const val ACTION_CANCEL = "com.kino.app.download.CANCEL"

        /** Поставить в очередь. Если ссылка — страница с несколькими качествами «[1080p]…», берётся первая. */
        fun start(ctx: Context, url: String, name: String, referer: String, ytHeight: Int = 0) {
            // без разрешения на уведомления прогресса не видно — попросим (Android 13+)
            if (Build.VERSION.SDK_INT >= 33 && ctx is android.app.Activity &&
                ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                ctx.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 78)
            val u = if (url.trimStart().startsWith("[")) url.substringAfter(']').substringBefore(',').substringBefore(" or ").trim() else url
            if (u.startsWith("content:") || u.startsWith("/") || u.startsWith("file:")) {
                android.widget.Toast.makeText(ctx, "Это уже файл на устройстве", android.widget.Toast.LENGTH_SHORT).show(); return
            }
            if (Build.VERSION.SDK_INT in 23..28 && ctx is android.app.Activity &&
                ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                ctx.requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 77)
                android.widget.Toast.makeText(ctx, "Разрешите доступ к памяти и нажмите «Скачать» ещё раз", android.widget.Toast.LENGTH_LONG).show(); return
            }
            if (!u.startsWith("http") && !YouTube.isYoutube(u)) {
                android.widget.Toast.makeText(ctx, "Этот поток скачать нельзя", android.widget.Toast.LENGTH_SHORT).show(); return
            }
            val i = Intent(ctx, DownloadService::class.java)
                .putExtra("url", u).putExtra("name", name).putExtra("referer", referer).putExtra("ytHeight", ytHeight)
                .putExtra("ua", Play.currentUa)
                .putExtra("cookies", CookieManager.getInstance().getCookie(u).orEmpty())
            ContextCompat.startForegroundService(ctx, i)
            android.widget.Toast.makeText(ctx, "Скачивание началось — прогресс в шторке", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
