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
import com.kino.app.player.Downloads.Item
import com.kino.app.player.Downloads.St
import com.kino.app.ui.Play
import com.kino.app.ui.MainActivity
import com.kino.app.ui.PlayerActivity
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Скачивание видео в «Загрузки/Kino».
 *  - обычные файлы (mp4, mkv, webm…) — потоком;
 *  - HLS (.m3u8) — сегменты подряд в один файл (.ts, или .mp4 для fMP4), AES-128 расшифровывается; готовый .ts → .mp4 ([TsToMp4]);
 *  - DASH и защищённые DRM-потоки не поддерживаются.
 * Работает в фоне по списку [Downloads]: по одному или несколько сразу. Обрыв, пауза, закрытие Kino — продолжается с того же места.
 */
class DownloadService : Service() {
    private val nm by lazy { getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastStart = 0
    private var ending = false
    private var workers = 0   // только главный поток
    private var sending = false   // отправка на домашний сервер: по одному файлу
    private var cpu: android.os.PowerManager.WakeLock? = null
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId; self = this; ending = false
        when (intent?.action) {
            ACTION_PAUSE -> { Downloads.pauseAll(); if (workers == 0) { ending = true; stopSelf(startId) }; return START_NOT_STICKY }
            ACTION_RESUME -> { nm.cancel(PAUSED_ID); Downloads.resumeAll() }
        }
        createChannel()
        val n = notif()
        // на Android 12+ без типа и из фона нельзя; не вышло — очередь останется в списке до открытия Kino
        if (runCatching { startForeground(NOTIF_ID, n) }.isFailure) { ending = true; stopSelf(startId); return START_NOT_STICKY }
        nm.cancel(PAUSED_ID)
        running = true
        // экран погас — процессор и Wi‑Fi не засыпают, иначе загрузка вставала
        @Suppress("DEPRECATION")
        if (cpu == null) runCatching {
            cpu = (getSystemService(POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "kino:dl").apply { acquire(12 * 3600_000L) }
            wifi = (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kino:dl").apply { acquire() }
        }
        ui.removeCallbacks(tick); ui.post(tick)
        pump()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false; self = null
        ui.removeCallbacksAndMessages(null)
        runCatching { cpu?.release() }; runCatching { wifi?.release() }
        super.onDestroy()
    }

    /** Занять свободные места следующими из очереди; очередь кончилась — служба больше не нужна. */
    private fun pump() {
        while (workers < Downloads.parallel) {
            val j = Downloads.items.filter { it.state == St.QUEUED }.minByOrNull { it.time } ?: break
            j.stop = Downloads.GO; j.state = St.RUNNING; j.pct = -1; j.note = ""; j.speed = 0.0; j.left = -1
            workers++
            Thread({ work(j); ui.post { workers--; Downloads.changed(); pump() } }, "kino-dl").start()
        }
        if (com.kino.app.ui.SeasonPrep.busy()) com.kino.app.ui.SeasonPrep.kick()   // место в очереди освободилось — ссылка для следующей серии
        if (!sending) Downloads.items.filter { it.state == St.DONE && it.cloud == Downloads.Cl.WAIT }.minByOrNull { it.time }?.let { j ->
            sending = true; j.cloud = Downloads.Cl.SEND; j.cloudPct = -1; j.cloudNote = ""
            Thread({ toCloud(j); ui.post { sending = false; Downloads.changed(); pump() } }, "kino-cloud").start()
        }
        if (workers > 0 || sending || com.kino.app.ui.SeasonPrep.busy()) return
        ending = true
        ui.removeCallbacks(tick)
        // полоску загрузки убираем совсем (с DETACH она оставалась висеть бесконечно рядом с «Скачано»)
        androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        nm.cancel(NOTIF_ID)
        val p = Downloads.items.filter { it.state == St.PAUSED && it.stop == Downloads.PAUSE }
        if (p.isNotEmpty()) nm.notify(PAUSED_ID, base(android.R.drawable.stat_sys_download_done, "Загрузка на паузе", p.joinToString { it.name }).setContentIntent(openTab())
            .addAction(0, "Продолжить", service(ACTION_RESUME, 8)).build())
        else Downloads.items.count { it.state == St.PREP }.let { left ->
            if (left > 0) nm.notify(PAUSED_ID, base(android.R.drawable.stat_sys_download_done, "Откройте Kino, чтобы докачать серии", "Осталось: $left. Сайт отдаёт видео только при открытом Kino")
                .setContentIntent(openTab()).setAutoCancel(true).build())
        }
        stopSelf(lastStart)
    }

    private fun work(j: Item) {
        val e = runCatching { if (!whole(j)) download(j); toMp4(j); publish(j) }.exceptionOrNull()
        j.conn = null; j.speed = 0.0; j.left = -1; j.note = ""; j.pct = -1
        when {
            j.stop == Downloads.REMOVE -> { Downloads.items.remove(j); Downloads.wipe(j) }
            e == null -> {
                j.state = St.DONE; j.stop = Downloads.GO; j.total = j.got; j.time = System.currentTimeMillis()
                Downloads.tmpDir().listFiles()?.filter { it.name.startsWith(j.id + ".") }?.forEach { it.delete() }
                android.util.Log.i("KinoDL", "done ${j.file} ${j.got}")
                done(j, "Скачано · ${Downloads.mb(j.got)}")
                toast("Скачано: ${j.file} · ${Downloads.mb(j.got)}")
            }
            // ссылки сайтов живут недолго: для серии берём свежую и продолжаем с того же места
            j.ep.isNotEmpty() && e is Http && e.code in 400..499 && j.got > j.staleAt -> {
                android.util.Log.i("KinoDL", "ссылка серии устарела (${e.code}) at=${j.got} — беру свежую")
                j.staleAt = j.got; j.state = St.PREP
            }
            j.stop == Downloads.PAUSE -> { j.state = St.PAUSED; android.util.Log.i("KinoDL", "paused at=${j.got}") }
            else -> {
                android.util.Log.e("KinoDL", "download failed ${j.url.take(120)}", e)
                j.error = when {
                    e is LinkResolver.NoVideo -> "у ролика нет ссылки для скачивания"
                    e.message?.startsWith("HTTP 403") == true || e.message?.startsWith("HTTP 404") == true || e.message?.startsWith("HTTP 410") == true ->
                        "ссылка устарела — откройте видео и нажмите «Скачать» ещё раз, продолжится с того же места"
                    e.message?.startsWith("HTTP") == true -> "сервер ответил ${e.message}"
                    e is java.net.UnknownHostException -> "нет связи"
                    e is java.net.SocketTimeoutException -> "сервер перестал отвечать"
                    e.message?.contains("ENOSPC") == true -> "на устройстве кончилось место"
                    else -> e.message ?: "не удалось скачать"
                }
                j.state = St.ERROR
                done(j, "Прервано: ${j.error}")
                // уведомления бывают выключены — сообщаем и всплывающим окном
                toast("Не скачалось «${j.name}»: ${j.error}")
            }
        }
    }

    /** Проверить файл, отправить на домашний сервер, дождаться сверки — и только тогда, если просили, удалить здесь. */
    private fun toCloud(j: Item) {
        try {
            val link = com.kino.app.data.CloudStore.send(this, j, { openFd(j.uri, "r") }, { j.cloud == Downloads.Cl.SEND }) { n, p -> j.cloudNote = n; j.cloudPct = p }
            if (j.cloud != Downloads.Cl.SEND) return
            // ушло в скрытую папку и здесь не нужно — следов в «Загрузках» не оставляем
            if (j.cloudDir == com.kino.app.data.CloudStore.HIDDEN && !j.cloudKeep) {
                android.util.Log.i("KinoDL", "cloud ok hidden")
                j.cloud = Downloads.Cl.NO; Downloads.remove(j, true); toast("В скрытой папке, проверено. Здесь удалено"); return
            }
            val old = j.uri
            synchronized(j) { j.cloud = Downloads.Cl.DONE; j.cloudErr = ""; if (!j.cloudKeep && link.isNotEmpty()) j.uri = link }
            Downloads.changed()
            if (j.uri != old) Downloads.forget(old)
            android.util.Log.i("KinoDL", "cloud ok ${j.file} ${j.got} keep=${j.cloudKeep}")
            done(j, if (j.uri != old) "На домашнем сервере, проверено. Здесь удалено" else "На домашнем сервере, проверено")
            toast("На домашнем сервере: ${j.file}")
        } catch (e: Exception) {
            if (j.cloud != Downloads.Cl.SEND) return   // отправку отменили
            // понятные отказы («обновите облако», «нет места») — не сбой приложения: в отчёт об ошибках не попадают
            if (e is com.kino.app.data.CloudStore.Fail) android.util.Log.w("KinoDL", "cloud: ${e.message}") else android.util.Log.e("KinoDL", "cloud failed", e)
            j.cloudErr = if (e is com.kino.app.data.CloudStore.Fail) e.message.orEmpty() else if (e is java.io.FileNotFoundException) "файла больше нет на устройстве" else "«Домашнее облако» не ответило"
            j.cloudLater = (e as? com.kino.app.data.CloudStore.Fail)?.later ?: (e !is java.io.FileNotFoundException)
            j.cloud = Downloads.Cl.ERROR
            done(j, "На сервер не отправлено: ${j.cloudErr}. Файл остался на устройстве")
            toast("Не отправлено на сервер: ${j.cloudErr}")
        }
    }

    private class Stopped : RuntimeException("остановлено")
    private fun check(j: Item) { if (j.stop != Downloads.GO) throw Stopped() }

    // ---------------- сеть ----------------

    private fun open(url: String, j: Item, from: Long = 0): HttpURLConnection {
        var u = URL(url)
        repeat(6) {
            check(j)
            val c = u.openConnection() as HttpURLConnection
            j.conn = c
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", j.ua.ifBlank { Play.UA })
            if (j.referer.isNotBlank()) c.setRequestProperty("Referer", j.referer)
            CookieManager.getInstance().getCookie(u.toString())?.takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Cookie", it) }
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat }
            if (code !in 200..299) { c.disconnect(); throw Http(code) }
            return c
        }
        error("слишком много перенаправлений")
    }

    private class Http(val code: Int) : java.io.IOException("HTTP $code")
    private class Changed : java.io.IOException("файл на сервере изменился")

    private fun online(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        @Suppress("DEPRECATION")
        return cm.activeNetworkInfo?.isConnected == true
    }

    /**
     * Повторять [block], пока связь не вернётся. Нет интернета совсем — ждём сколько нужно;
     * интернет есть, а сервер молчит — [RETRIES] попыток подряд без единого нового байта, и сдаёмся (загрузку можно продолжить).
     */
    private fun <T> stubborn(j: Item, block: () -> T): T {
        var tries = 0; var mark = j.got
        while (true) {
            check(j)
            try { return block().also { j.note = "" } } catch (e: Exception) {
                check(j)
                val again = when (e) { is Changed -> false; is Http -> e.code >= 500 || e.code == 429 || e.code == 408; else -> e is java.io.IOException && e.message?.contains("ENOSPC") != true }
                if (!again) throw e
                if (j.got > mark) { mark = j.got; tries = 0 }
                val net = online()
                if (net && ++tries > RETRIES) throw e
                android.util.Log.i("KinoDL", "resume at=${j.got} of ${j.total} try=$tries: ${e.javaClass.simpleName} ${e.message}")
                j.speed = 0.0; j.left = -1
                j.note = if (net) "связь прервалась — продолжаю" else "нет интернета — жду"
                val until = System.currentTimeMillis() + minOf(2000L shl (tries - 1).coerceIn(0, 4), 20_000L)
                while (System.currentTimeMillis() < until) { check(j); Thread.sleep(200) }
            }
        }
    }

    private fun bytes(url: String, j: Item) = open(url, j).let { c -> try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() } }
    private fun text(url: String, j: Item) = stubborn(j) { bytes(url, j).decodeToString() }

    private fun toast(t: String) = ui.post { android.widget.Toast.makeText(applicationContext, t, android.widget.Toast.LENGTH_LONG).show() }

    private fun download(j: Item) {
        if (j.ytHeight > 0 || (YouTube.isYoutube(j.url) && !j.url.contains("googlevideo.com"))) { youtube(j); return }
        val lower = j.url.lowercase()
        require(!lower.contains(".mpd")) { "DASH (.mpd) пока не скачивается" }
        if (lower.contains(".m3u8") || isHlsByContent(j)) hls(j) else plain(j)
    }

    /** Обычный файл виден по имени — лишний раз сервер не спрашиваем: некоторые держат одно соединение на зрителя. */
    private val plainFile = Regex("\\.(mp4|m4v|mkv|webm|mov|avi)/?$")

    private fun isHlsByContent(j: Item): Boolean {
        if (j.segs > 0) return true
        if (plainFile.containsMatchIn(j.url.lowercase().substringBefore('?')) || j.got > 0) return false
        val type = stubborn(j) { open(j.url, j).let { c -> c.contentType.orEmpty().lowercase().also { c.disconnect() } } }
        require(!type.startsWith("text/html")) { "сайт прислал страницу вместо видео" }
        return type.contains("mpegurl")
    }

    // ---------- обычный файл ----------

    private fun plain(j: Item) {
        val ext = j.url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "mp4").lowercase()
            .takeIf { it.length in 2..4 } ?: "mp4"
        try { plainOnce(j, ext) } catch (e: Changed) {
            // на сервере уже другой файл — старое начало к нему не подходит
            android.util.Log.i("KinoDL", "changed — с начала"); j.got = 0; j.total = -1; plainOnce(j, ext)
        }
    }

    private fun plainOnce(j: Item, ext: String) = output(j, ext) { o ->
        val buf = ByteArray(64 * 1024); val sp = Speed(j)
        stubborn(j) {
            val c = open(j.url, j, j.got)
            try {
                val got0 = j.got
                val len = c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                // 206 — продолжение с нужного места; 200 — сервер так не умеет и шлёт файл с начала: уже записанное пропускаем
                val from = if (c.responseCode == 206) c.getHeaderField("Content-Range").orEmpty().substringAfter("bytes ").substringBefore('-').trim().toLongOrNull() ?: got0 else 0L
                val size = if (len >= 0) from + len else -1L
                if (from > got0 || (got0 > 0 && j.total >= 0 && size >= 0 && size != j.total)) throw Changed()
                if (j.total < 0) j.total = size
                j.note = ""
                var skip = got0 - from
                c.inputStream.use { inp ->
                    while (true) {
                        check(j)
                        val n = inp.read(buf)
                        if (n < 0) break
                        val drop = minOf(skip, n.toLong()).toInt(); skip -= drop
                        if (n > drop) { o.write(buf, drop, n - drop); j.got += n - drop; sp.at(j.got, j.total) }
                    }
                }
                if (skip > 0 || (j.total >= 0 && j.got < j.total)) throw java.io.IOException("связь оборвалась")
            } finally { c.disconnect() }
        }
    }

    // ---------- HLS ----------

    private fun hls(j: Item) {
        var url = j.url
        var pl = text(url, j)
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
            pl = text(url, j)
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
        j.durMs = Regex("#EXTINF:([0-9.]+)").findAll(pl).sumOf { ((it.groupValues[1].toDoubleOrNull() ?: 0.0) * 1000).toLong() }
        if (j.segs != segs.size) { j.segs = segs.size; j.seg = 0; j.got = 0 }   // другой плейлист — начинаем заново
        val ext = if (init != null) "mp4" else "ts"
        val keys = HashMap<String, ByteArray>()
        output(j, ext) { o ->
            val sp = Speed(j)
            if (j.got == 0L) {   // файл пустой: сначала заголовок fMP4
                init?.let { u -> val b = stubborn(j) { bytes(u, j) }; o.write(b); synchronized(j) { j.got = b.size.toLong() } }
            }
            while (j.seg < segs.size) {
                check(j)
                val s = segs[j.seg]
                var d = stubborn(j) { bytes(s.url, j) }
                if (s.key != null) {
                    val k = keys.getOrPut(s.key) { stubborn(j) { bytes(s.key, j) } }
                    val ivb = s.iv ?: ByteArray(16).also { b -> for (x in 0 until 8) b[15 - x] = (s.seq shr (8 * x)).toByte() }
                    val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), IvParameterSpec(ivb))
                    d = c.doFinal(d)
                }
                // кусок «замаскирован» под картинку (PNG/JPEG перед видео) — отрезаем картинку
                val off = if (ext == "ts" && d.isNotEmpty() && d[0] != 0x47.toByte()) StreamProxy.disguise(d, minOf(d.size, 65536)) else 0
                o.write(d, off, d.size - off)
                // место и номер части меняются вместе: по ним потом продолжаем
                synchronized(j) { j.got += d.size - off; j.seg++ }
                sp.at(j.got, j.got / j.seg * segs.size)
            }
        }
    }

    // ---------------- YouTube: кусками по 10 МБ (целиком YouTube отдаёт медленно) + склейка ----------------

    private fun youtube(j: Item) {
        j.note = "получаю ссылки YouTube"
        val (v, a, hgt) = stubborn(j) { YouTube.downloadPair(j.url, j.ytHeight.takeIf { it > 0 } ?: 1080) }
        val dir = Downloads.tmpDir()
        val tmpV = chunked(v, "v", j, 0, if (a != null) 85 else 98)
        val src = if (a != null) {
            val tmpA = chunked(a, "a", j, 85, 13)
            j.pct = 98; j.note = "склеиваю видео и звук…"; j.speed = 0.0; j.left = -1
            File(dir, "${j.id}.out").also { mux(j, tmpV, tmpA, it) }
        } else tmpV
        j.got = 0; j.uri = ""
        val size = src.length()
        output(j, "mp4", " [${hgt}p]") { o -> src.inputStream().use { it.copyTo(o, 256 * 1024) } }
        j.got = size
    }

    /** Скачать файл кусками по 10 МБ. Имя временного файла хранит размер: тот же ролик продолжаем с места. pctFrom/pctSpan — доля общей полоски. */
    private fun chunked(url: String, tag: String, j: Item, pctFrom: Int, pctSpan: Int): File {
        val total = Uri.parse(url).getQueryParameter("clen")?.toLongOrNull() ?: stubborn(j) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("Range", "bytes=0-0"); c.connectTimeout = 15000; c.readTimeout = 20000
            val cr = c.getHeaderField("Content-Range"); c.disconnect()
            cr?.substringAfter('/')?.trim()?.toLongOrNull() ?: throw java.io.IOException("не узнать размер файла")
        }
        val to = File(Downloads.tmpDir(), "${j.id}.$tag.$total")
        Downloads.tmpDir().listFiles()?.filter { it.name.startsWith("${j.id}.$tag.") && it != to }?.forEach { it.delete() }
        val buf = ByteArray(64 * 1024)
        j.got = to.length().coerceAtMost(total); j.total = total
        val sp = Speed(j)
        FileOutputStream(to, true).use { o ->
            while (j.got < total) stubborn(j) {
                val end = minOf(total - 1, j.got + CHUNK - 1)
                val c = URL(url).openConnection() as HttpURLConnection
                j.conn = c
                try {
                    c.connectTimeout = 15000; c.readTimeout = 30000
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
                    c.setRequestProperty("Range", "bytes=${j.got}-$end")
                    if (c.responseCode >= 400) throw Http(c.responseCode)
                    if (c.responseCode != 206 && j.got > 0) throw Changed()
                    j.note = ""
                    c.inputStream.use { inp ->
                        while (j.got <= end) {
                            check(j)
                            val n = inp.read(buf, 0, minOf(buf.size.toLong(), end - j.got + 1).toInt())
                            if (n < 0) break
                            o.write(buf, 0, n); j.got += n
                            sp.at(j.got, total); j.pct = pctFrom + (j.got * pctSpan / total).toInt()
                        }
                    }
                    if (j.got <= end) throw java.io.IOException("связь оборвалась")
                } finally { c.disconnect() }
            }
        }
        return to
    }

    /** Видео (mp4) + звук (m4a) → один mp4, без перекодирования. */
    private fun mux(j: Item, v: File, a: File, out: File) {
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
                check(j)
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
                    j.note = "склеиваю видео и звук… " + (best * 100 / totalUs).coerceIn(0, 100) + " %"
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

    /** Скорость и сколько осталось; раз в 3 с место загрузки — на диск. */
    private class Speed(val j: Item) {
        private var t = System.currentTimeMillis(); private var b = j.got; private var saved = t
        fun at(got: Long, total: Long) {
            val now = System.currentTimeMillis(); val dt = now - t
            if (dt < 700) return
            val v = (got - b) * 1000.0 / dt
            j.speed = if (j.speed < 1) v else j.speed * 0.7 + v * 0.3   // сглаживаем, чтобы цифра не прыгала
            j.left = if (total > 0 && j.speed >= 1) ((total - got) / j.speed).toLong() else -1
            t = now; b = got
            if (now - saved > 3000) { saved = now; Downloads.save() }
        }
    }

    // ---------------- файл ----------------

    private fun safeName(n: String) = n.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").replace(Regex("\\s+"), " ").trim().take(100).ifBlank { "video" }

    private fun mime(ext: String) = when (ext) {
        "mp4", "m4v" -> "video/mp4"; "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; "ts" -> "video/mp2t"
        "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; else -> "video/*"
    }

    /** Записать в файл загрузки с места [Item.got]; файла нет или он короче — с начала. */
    private fun output(j: Item, ext: String, suffix: String = "", block: (OutputStream) -> Unit) {
        val old = if (j.uri.isEmpty() || (j.got == 0L && j.seg == 0)) null else runCatching { reopen(Uri.parse(j.uri), j.got) }.getOrNull()
        val out = old ?: run {
            if (j.uri.isNotEmpty()) { Downloads.wipeFile(j) }
            j.got = 0; j.seg = 0
            create(j, j.name + suffix, ext)
        }
        try { out.use { block(it); it.flush() } } finally { Downloads.save() }
    }

    /**
     * Готовый файл показать всем. Пока он качался, он был помечен «незаконченным»: в галерее нет обрывков,
     * а снятие пометки заставляет Android забыть старый размер (иначе после паузы другие плееры видели только начало фильма).
     */
    private fun publish(j: Item) {
        val u = Uri.parse(j.uri)
        val size = sizeOf(u)
        android.util.Log.i("KinoDL", "size=$size of ${j.got}")
        if (size != j.got) { j.got = 0; j.seg = 0; throw java.io.IOException("файл записался не полностью — скачайте ещё раз") }
        Downloads.pending(j, false)
    }

    private fun sizeOf(u: Uri) = if (u.scheme == "file") File(u.path!!).length() else contentResolver.openFileDescriptor(u, "r")?.use { it.statSize } ?: -1L

    /** Все части HLS уже на диске (прервали на перепаковке) — в сеть не ходим: ссылка могла устареть. */
    private fun whole(j: Item) = j.segs > 0 && j.seg >= j.segs && j.got > 0 && j.uri.isNotEmpty() && runCatching { sizeOf(Uri.parse(j.uri)) == j.got }.getOrDefault(false)

    /** Скачанный .ts → .mp4 без потери качества. Не вышло — остаётся .ts, загрузка всё равно удалась. */
    private fun toMp4(j: Item) {
        if (!j.file.endsWith(".ts") || j.segs == 0 || j.durMs <= 0) return
        // Kino закрыли посреди прошлой перепаковки — убираем недописанный файл
        val mark = File(Downloads.tmpDir(), "${j.id}.mp4")
        if (mark.exists()) { Downloads.wipeUri(mark.readText()); mark.delete() }
        @Suppress("DEPRECATION")
        val free = runCatching { android.os.StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(0L)
        if (!TsToMp4.fits(j.got) || free < j.got + 50L * 1024 * 1024) { android.util.Log.i("KinoDL", "остаётся .ts: ${j.got} байт, свободно $free"); return }
        var made = ""
        try {
            j.speed = 0.0; j.left = -1; j.note = "собираю MP4…"
            val (u, name) = place(j.name, "mp4"); made = u.toString(); mark.writeText(made)
            val head = openFd(j.uri, "r").use { TsToMp4.head(it.fileDescriptor) }
            openFd(j.uri, "r").use { src -> openFd(made, "rw").use { dst ->
                val fmt = android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                val mx = if (Build.VERSION.SDK_INT >= 26) android.media.MediaMuxer(dst.fileDescriptor, fmt) else android.media.MediaMuxer(u.path!!, fmt)
                try { TsToMp4.convert(src.fileDescriptor, head, mx, j.durMs) { p -> check(j); j.note = "собираю MP4… $p %" } } finally { runCatching { mx.release() } }
            } }
            val size = sizeOf(u)
            require(size > j.got / 2) { "MP4 подозрительно мал: $size из ${j.got}" }
            android.util.Log.i("KinoDL", "mp4 $name $size из .ts ${j.got}")
            Downloads.swap(j, made, name, size)
            made = ""
        } catch (e: Exception) {
            check(j)   // пауза или удаление — не сбой: после «Продолжить» соберём заново
            android.util.Log.i("KinoDL", "остаётся .ts: ${e.javaClass.simpleName} ${e.message}")
        } finally {
            if (made.isNotEmpty()) Downloads.wipeUri(made)
            mark.delete(); j.note = ""
        }
    }

    private fun openFd(uri: String, mode: String): android.os.ParcelFileDescriptor {
        val u = Uri.parse(uri)
        return if (u.scheme == "file") android.os.ParcelFileDescriptor.open(File(u.path!!), android.os.ParcelFileDescriptor.parseMode(mode))
        else contentResolver.openFileDescriptor(u, mode) ?: error("нет доступа к файлу")
    }

    private fun reopen(u: Uri, at: Long): OutputStream? {
        if (u.scheme == "file") {
            val f = File(u.path!!)
            if (f.length() < at) return null
            return FileOutputStream(f, true).apply { channel.truncate(at) }
        }
        val fd = contentResolver.openFileDescriptor(u, "rw") ?: return null
        if (fd.statSize < at) { fd.close(); return null }
        return android.os.ParcelFileDescriptor.AutoCloseOutputStream(fd).apply { channel.truncate(at); channel.position(at) }
    }

    /** Файл в «Загрузки/Kino». Android 10+ — через MediaStore (без разрешений). */
    private fun create(j: Item, name: String, ext: String): OutputStream {
        val (u, file) = place(name, ext)
        j.uri = u.toString(); j.file = file
        return if (u.scheme == "file") FileOutputStream(File(u.path!!)) else contentResolver.openOutputStream(u) ?: error("нет доступа к файлу")
    }

    /** Новый пустой файл: адрес и имя. */
    private fun place(name: String, ext: String): Pair<Uri, String> {
        val file = "${safeName(name)}.$ext"
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file)
                put(MediaStore.MediaColumns.MIME_TYPE, mime(ext))
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Kino")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("нет доступа к «Загрузкам»")
            return uri to file
        }
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Kino").apply { mkdirs() }
        var f = File(dir, file); var i = 2
        while (f.exists()) f = File(dir, "${safeName(name)} ($i).$ext").also { i++ }
        f.createNewFile()
        return Uri.fromFile(f) to f.name
    }

    // ---------------- уведомления ----------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Загрузки", NotificationManager.IMPORTANCE_LOW))
    }

    private val tick = object : Runnable { override fun run() { nm.notify(NOTIF_ID, notif()); ui.postDelayed(this, 1000) } }

    private fun base(icon: Int, title: String, text: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(icon).setContentTitle(title).setContentText(text)
        .setColor(ContextCompat.getColor(this, R.color.accent))

    private fun service(action: String, code: Int): PendingIntent = PendingIntent.getService(this, code, Intent(this, DownloadService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Нажали на загрузку в шторке — вкладка «Загрузки» в Kino. */
    private fun openTab(): PendingIntent = PendingIntent.getActivity(this, 9, Intent(this, MainActivity::class.java).putExtra("tab", "downloads")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notif(): Notification {
        val run = Downloads.items.filter { it.state == St.RUNNING }
        val wait = Downloads.items.count { it.state == St.QUEUED }
        val up = Downloads.items.firstOrNull { it.cloud == Downloads.Cl.SEND }
        val later = wait + Downloads.items.count { it.state == St.PREP && it.note.isEmpty() }
        val one = run.singleOrNull()
        val speed = run.sumOf { it.speed }.toLong()
        val b = when {
            one != null -> base(android.R.drawable.stat_sys_download, one.head(), one.tail())
                .setStyle(NotificationCompat.BigTextStyle().bigText(one.tail()))
                .setProgress(100, one.percent().coerceAtLeast(0), one.percent() < 0)
            run.isEmpty() && wait == 0 && up != null -> base(android.R.drawable.stat_sys_upload, "${up.cloudNote.ifEmpty { "На домашний сервер" }}${if (up.cloudPct >= 0) " ${up.cloudPct} %" else ""}", up.name)
                .setProgress(100, up.cloudPct.coerceAtLeast(0), up.cloudPct < 0)
            run.isEmpty() && wait == 0 -> base(android.R.drawable.stat_sys_download, Downloads.items.firstOrNull { it.state == St.PREP && it.note.isNotEmpty() }?.name ?: "Загрузка серий", "Получаю ссылку с сайта…").setProgress(100, 0, true)
            run.isEmpty() -> base(android.R.drawable.stat_sys_download, "Загрузка", "В очереди").setProgress(100, 0, true)
            else -> base(android.R.drawable.stat_sys_download, "Качается ${run.size} видео · ${Downloads.mb(speed)}/с", run.joinToString(" | ") { it.head() })
                .setStyle(NotificationCompat.BigTextStyle().bigText(run.joinToString("\n") { it.head() + " · " + it.tail() }))
                .setProgress(100, run.map { it.percent().coerceAtLeast(0) }.average().toInt(), false)
        }
        if (later > 0) b.setSubText("в очереди ещё $later")
        return b.setOngoing(true).setOnlyAlertOnce(true).setContentIntent(openTab())
            .addAction(0, "Пауза", service(ACTION_PAUSE, 7)).addAction(0, "Загрузки", openTab()).build()
    }

    private fun done(j: Item, text: String) {
        val b = base(android.R.drawable.stat_sys_download_done, j.name, text).setAutoCancel(true).setContentIntent(openTab())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        if (j.state == St.DONE) {
            val open = Intent(this, PlayerActivity::class.java).setData(Uri.parse(j.uri))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            b.addAction(0, "Смотреть", PendingIntent.getActivity(this, j.id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else b.addAction(0, "Продолжить", service(ACTION_RESUME, 8))
        nm.notify(j.id.hashCode(), b.build())
    }

    companion object {
        @Volatile var running = false; private set
        private var self: DownloadService? = null

        /** Служба уже работает — пусть посмотрит на очередь (из фона заново запустить её Android не даёт). false — не работает. */
        fun poke(): Boolean {
            val s = self?.takeIf { !it.ending } ?: return false
            s.ui.post { if (self === s && !s.ending) s.pump() }
            return true
        }

        /** Разрешения для скачивания есть (уведомления — по желанию). false — просим, нажать придётся ещё раз. */
        fun allowed(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 33 && ctx is android.app.Activity &&
                ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                ctx.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 78)
            if (Build.VERSION.SDK_INT in 23..28 && ctx is android.app.Activity &&
                ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                ctx.requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 77)
                android.widget.Toast.makeText(ctx, "Разрешите доступ к памяти и нажмите «Скачать» ещё раз", android.widget.Toast.LENGTH_LONG).show(); return false
            }
            return true
        }
        const val CHANNEL = "downloads"
        const val NOTIF_ID = 4242
        private const val PAUSED_ID = 4243
        private const val RETRIES = 20
        private const val CHUNK = 10L * 1024 * 1024
        const val ACTION_PAUSE = "com.kino.app.download.PAUSE"
        const val ACTION_RESUME = "com.kino.app.download.RESUME"

        /** Поставить в очередь. Если ссылка — страница с несколькими качествами «[1080p]…», берётся первая. */
        fun start(ctx: Context, url: String, name: String, referer: String, ytHeight: Int = 0) =
            com.kino.app.data.CloudStore.ask(ctx) { start(ctx, url, name, referer, ytHeight, it) }

        /** [to] — папка на домашнем сервере; null — на это устройство. */
        fun start(ctx: Context, url: String, name: String, referer: String, ytHeight: Int, to: com.kino.app.data.CloudStore.To?) {
            val u = if (url.trimStart().startsWith("[")) url.substringAfter(']').substringBefore(',').substringBefore(" or ").trim() else url
            if (u.startsWith("content:") || u.startsWith("/") || u.startsWith("file:")) {
                android.widget.Toast.makeText(ctx, "Это уже файл на устройстве", android.widget.Toast.LENGTH_SHORT).show(); return
            }
            if (!allowed(ctx)) return   // без разрешения на уведомления прогресса не видно — тоже попросит
            if (!u.startsWith("http") && !YouTube.isYoutube(u)) {
                android.widget.Toast.makeText(ctx, "Этот поток скачать нельзя", android.widget.Toast.LENGTH_SHORT).show(); return
            }
            val fresh = Downloads.add(u, name, referer, Play.currentUa, ytHeight, to)
            val n = Downloads.active()
            android.widget.Toast.makeText(ctx, if (!fresh) "Уже в загрузках" else if (n > 1) "Добавлено в очередь загрузок ($n)" else if (to != null) "Скачаю и отправлю на сервер в «${com.kino.app.data.CloudStore.title(to.dir)}»" else "Скачивание началось — смотрите «Загрузки»", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
