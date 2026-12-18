package com.example.tvlauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Обложки для «Продолжить в Kino»: загрузка в фоне, уменьшение, небольшой кэш в памяти (бережно к слабым приставкам). */
object Thumbs {
    /** Память просят вернуть (лаунчер в фоне — смотрят Kino): обложки загрузятся заново. */
    fun trim() = mem.evictAll()

    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val mem = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun load(ctx: Context, src: String, done: (Bitmap) -> Unit) {
        mem.get(src)?.let { done(it); return }
        val app = ctx.applicationContext
        pool.execute {
            val b = runCatching {
                val bytes = if (src.startsWith("content://")) app.contentResolver.openInputStream(android.net.Uri.parse(src))?.use { it.readBytes() }
                else (URL(src).openConnection() as HttpURLConnection).run {
                    connectTimeout = 8000; readTimeout = 10000
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11) TvLauncher")
                    try { inputStream.use { it.readBytes() } } finally { disconnect() }
                }
                bytes?.let { decode(it, 480) }
            }.getOrNull() ?: return@execute
            mem.put(src, b)
            main.post { done(b) }
        }
    }

    private fun decode(d: ByteArray, maxW: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(d, 0, d.size, o)
        var s = 1
        while (o.outWidth / (s * 2) >= maxW) s *= 2
        return BitmapFactory.decodeByteArray(d, 0, d.size, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 })
    }
}
