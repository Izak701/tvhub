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

    data class Job(val url: String, val name: String, val referer: String, val ua: String, val cookies: String)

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
            intent.getStringExtra("ua") ?: Play.UA, intent.getStringExtra("cookies").orEmpty()))
        if (worker == null) worker = Thread { loop() }.also { it.start() }
        return START_NOT_STICKY
    }

    private fun loop() {
        while (true) {
            val job = queue.poll() ?: break
            cancelled = false
            val res = runCatching { download(job) }
            val n = res.getOrNull()
            when {
                cancelled -> done(job.name, "Загрузка отменена", null)
                n != null -> done(job.name, "Скачано: ${n.second}", n.first)
                else -> done(job.name, "Ошибка: ${res.exceptionOrNull()?.message ?: "не удалось скачать"}", null)
            }
        }
        worker = null
        androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_DETACH)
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

    /** @return (uri файла, имя) */
    private fun download(job: Job): Pair<Uri, String> {
        val lower = job.url.lowercase()
        require(!lower.contains(".mpd")) { "DASH (.mpd) пока не скачивается" }
        return if (lower.contains(".m3u8") || isHlsByContent(job)) hls(job) else plain(job)
    }

    private fun isHlsByContent(job: Job): Boolean = runCatching {
        val c = open(job.url, job)
        val type = c.contentType.orEmpty().lowercase()
        c.disconnect()
        type.contains("mpegurl")
    }.getOrDefault(false)

    private fun plain(job: Job): Pair<Uri, String> {
        val c = open(job.url, job)
        val total = if (android.os.Build.VERSION.SDK_INT >= 24) c.contentLengthLong else c.contentLength.toLong()
        val ext = job.url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "mp4").lowercase()
            .takeIf { it.length in 2..4 } ?: "mp4"
        val (uri, out) = createOutput(job.name, ext)
        var got = 0L
        var lastN = 0L
        try {
            c.inputStream.use { inp -> out.use { o -> copy(inp, o) { n ->
                got += n
                if (System.currentTimeMillis() - lastN > 700) {
                    lastN = System.currentTimeMillis()
                    val pct = if (total > 0) (got * 100 / total).toInt() else -1
                    notify(progressNotif(job.name, pct, mb(got) + if (total > 0) " из ${mb(total)}" else ""))
                }
            } } }
        } catch (e: Exception) { delete(uri); throw e } finally { c.disconnect() }
        if (cancelled) { delete(uri); error("отменено") }
        return uri to "${job.name}.$ext"
    }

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
                    o.write(d)
                    got += d.size
                    notify(progressNotif(job.name, (i + 1) * 100 / segs.size, "${i + 1} из ${segs.size} · ${mb(got)}"))
                }
            }
        } catch (e: Exception) { delete(uri); throw e }
        return uri to "${job.name}.$ext"
    }

    private inline fun copy(inp: InputStream, out: OutputStream, onChunk: (Int) -> Unit) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            if (cancelled) error("отменено")
            val n = inp.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            onChunk(n)
        }
    }

    private fun hex(s: String): ByteArray {
        val h = s.padStart(32, '0').takeLast(32)
        return ByteArray(16) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    private fun mb(b: Long) = "%.1f МБ".format(b / 1048576.0)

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
        const val CHANNEL = "downloads"
        const val NOTIF_ID = 4242
        const val ACTION_CANCEL = "com.kino.app.download.CANCEL"

        /** Поставить в очередь. Если ссылка — страница с несколькими качествами «[1080p]…», берётся первая. */
        fun start(ctx: Context, url: String, name: String, referer: String) {
            val u = if (url.trimStart().startsWith("[")) url.substringAfter(']').substringBefore(',').substringBefore(" or ").trim() else url
            if (u.startsWith("content:") || u.startsWith("/") || u.startsWith("file:")) {
                android.widget.Toast.makeText(ctx, "Это уже файл на устройстве", android.widget.Toast.LENGTH_SHORT).show(); return
            }
            if (Build.VERSION.SDK_INT in 23..28 && ctx is android.app.Activity &&
                ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                ctx.requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 77)
                android.widget.Toast.makeText(ctx, "Разрешите доступ к памяти и нажмите «Скачать» ещё раз", android.widget.Toast.LENGTH_LONG).show(); return
            }
            if (!u.startsWith("http")) {
                android.widget.Toast.makeText(ctx, "Этот поток скачать нельзя", android.widget.Toast.LENGTH_SHORT).show(); return
            }
            val i = Intent(ctx, DownloadService::class.java)
                .putExtra("url", u).putExtra("name", name).putExtra("referer", referer)
                .putExtra("ua", Play.currentUa)
                .putExtra("cookies", CookieManager.getInstance().getCookie(u).orEmpty())
            ContextCompat.startForegroundService(ctx, i)
            android.widget.Toast.makeText(ctx, "Скачивание началось — прогресс в шторке", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
