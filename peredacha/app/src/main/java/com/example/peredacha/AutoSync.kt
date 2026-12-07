package com.example.peredacha

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Автоотправка новых фото и видео с камеры на выбранное устройство (например, телевизор) по Wi‑Fi.
 * Срабатывает, когда в галерее появляется новый снимок, и при открытии «Передачи».
 * На телевизоре «Передача» должна быть в режиме приёма по Wi‑Fi.
 */
object AutoSync {
    private const val JOB = 4711
    private fun p(c: Context) = c.getSharedPreferences("autosync", Context.MODE_PRIVATE)
    fun on(c: Context) = p(c).getBoolean("on", false)
    fun label(c: Context) = if (on(c)) L.f("включена → {}", p(c).getString("name", "")) else L.t("выключена")

    fun enable(c: Context, name: String, host: String, port: Int) {
        p(c).edit().putBoolean("on", true).putString("name", name).putString("host", host).putInt("port", port)
            .putLong("last", System.currentTimeMillis() / 1000).apply()  // старые снимки не шлём — только новые
        schedule(c)
    }

    fun disable(c: Context) {
        p(c).edit().putBoolean("on", false).apply()
        runCatching { (c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).cancel(JOB) }
    }

    fun schedule(c: Context) {
        if (!on(c) || Build.VERSION.SDK_INT < 24) return
        runCatching {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            js.schedule(JobInfo.Builder(JOB, ComponentName(c, AutoSyncJob::class.java))
                .addTriggerContentUri(JobInfo.TriggerContentUri(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
                .addTriggerContentUri(JobInfo.TriggerContentUri(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
                .setTriggerContentUpdateDelay(5_000)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .build())
        }
    }

    private class Item(val uri: Uri, val name: String, val size: Long, val added: Long)

    private fun fresh(c: Context, since: Long): List<Item> {
        val out = mutableListOf<Item>()
        for (base in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            runCatching {
                c.contentResolver.query(base,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                        MediaStore.MediaColumns.DATE_ADDED, "bucket_display_name"),
                    MediaStore.MediaColumns.DATE_ADDED + ">?", arrayOf(since.toString()), null)?.use { q ->
                    while (q.moveToNext()) {
                        val bucket = q.getString(4).orEmpty()
                        if (!bucket.equals("Camera", true) && !bucket.equals("Камера", true)) continue  // только камера
                        out += Item(ContentUris.withAppendedId(base, q.getLong(0)), q.getString(1) ?: "file", q.getLong(2), q.getLong(3))
                    }
                }
            }
        }
        return out.sortedBy { it.added }
    }

    private val quiet = object : TransferUi {
        override fun ask(from: String, name: String, size: Long, isText: Boolean) = false
        override fun progress(label: String, done: Long, total: Long) {}
        override fun received(name: String, size: Long, uri: String, where: String) {}
        override fun receivedText(text: String, from: String) {}
        override fun error(msg: String) {}
    }

    @Volatile private var busy = false

    /** Отправить всё новое. Не из главного потока. Возвращает, сколько отправлено. */
    fun syncNow(c: Context): Int {
        if (!on(c) || busy) return 0
        busy = true
        try {
            val host = p(c).getString("host", "").orEmpty()
            val port = p(c).getInt("port", MainActivity.PORT)
            val target = object : Target(p(c).getString("name", host).orEmpty()) {
                override fun open(): Conn {
                    val s = Socket()
                    Proto.tune(s)
                    s.connect(InetSocketAddress(host, port), 6000)
                    s.soTimeout = 90_000
                    return Conn(s.getInputStream(), s.getOutputStream()) { s.close() }
                }
            }
            var n = 0
            for (item in fresh(c, p(c).getLong("last", 0))) {
                Proto.sendRetry(target, item.name, item.size, {
                    c.contentResolver.openInputStream(item.uri) ?: throw java.io.IOException("нет файла")
                }, item.name, quiet)
                p(c).edit().putLong("last", item.added).apply()
                n++
            }
            return n
        } catch (e: Throwable) {
            return 0  // устройство выключено или не в режиме приёма — попробуем при следующем снимке
        } finally {
            busy = false
        }
    }
}

class AutoSyncJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            AutoSync.syncNow(applicationContext)
            jobFinished(params, false)
            AutoSync.schedule(applicationContext)  // задание с отслеживанием галереи одноразовое — ставим снова
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?) = true
}
