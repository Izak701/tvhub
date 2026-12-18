package com.kino.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.kino.app.R
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Простой загрузчик постеров: память + диск, без сторонних библиотек. */
object ImageLoader {
    private lateinit var diskDir: File
    private val main = Handler(Looper.getMainLooper())
    /** слабое устройство: картинки поменьше и в 16-битном цвете (вдвое меньше памяти), меньше потоков */
    @Volatile private var lite = false
    private val pool by lazy { Executors.newFixedThreadPool(if (lite) 2 else 4) }
    private val mem by lazy { object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / (if (lite) 16 else 8)).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    } }

    fun init(ctx: Context) {
        diskDir = File(ctx.cacheDir, "img").apply { mkdirs() }
        lite = !com.kino.app.data.DeviceTier.strong(ctx)
        // кэш картинок на диске не растёт бесконечно: на проекторе всего 8 ГБ (свободно ~2,5)
        Thread { runCatching { trimDisk(if (lite) 60L shl 20 else 200L shl 20) } }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** Старые картинки — прочь, пока кэш больше [max] (остаётся ~70 %). */
    private fun trimDisk(max: Long) {
        val files = diskDir.listFiles()?.toList() ?: return
        var total = files.sumOf { it.length() }
        if (total <= max) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= max * 7 / 10) break
            total -= f.length(); f.delete()
        }
    }

    /** Память просят вернуть: в фоне — всё, на экране при нехватке — половину. */
    fun trim(level: Int) {
        if (!::diskDir.isInitialized) return
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> mem.evictAll()
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> mem.trimToSize(mem.maxSize() / 2)
        }
    }

    fun load(iv: ImageView, url: String?) {
        iv.tag = url
        if (url.isNullOrBlank()) { iv.setImageResource(R.drawable.poster_placeholder); return }
        mem.get(url)?.let { iv.setImageBitmap(it); return }
        iv.setImageResource(R.drawable.poster_placeholder)
        pool.execute {
            val bmp = runCatching { fetch(url) }.getOrNull()
            if (bmp != null) mem.put(url, bmp)
            main.post { if (iv.tag == url && bmp != null) iv.setImageBitmap(bmp) }
        }
    }

    /** Загрузить картинку и отдать Bitmap в главном потоке (null — не удалось). */
    fun loadBitmap(url: String?, cb: (Bitmap?) -> Unit) {
        if (url.isNullOrBlank()) { cb(null); return }
        mem.get(url)?.let { cb(it); return }
        pool.execute {
            val bmp = runCatching { fetch(url) }.getOrNull()
            if (bmp != null) mem.put(url, bmp)
            main.post { cb(bmp) }
        }
    }

    private fun fetch(url: String): Bitmap? {
        val f = File(diskDir, md5(url))
        val bytes = if (f.exists()) f.readBytes() else download(url).also { f.writeBytes(it) }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        val maxW = if (lite) 280 else 400
        while (opts.outWidth / (sample * 2) >= maxW) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            if (lite) inPreferredConfig = Bitmap.Config.RGB_565
        })
    }

    private fun download(url: String): ByteArray {
        var u = URL(url)
        repeat(5) {
            val c = u.openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 15000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", Play.UA)
            val code = c.responseCode
            if (code in 300..399) {
                u = URL(u, c.getHeaderField("Location")); c.disconnect(); return@repeat
            }
            return c.inputStream.use { it.readBytes() }.also { c.disconnect() }
        }
        error("too many redirects")
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
