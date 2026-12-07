package com.kino.app.ui

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.Executors

/** Превью видео (для форматов, которые понимает система). */
object Thumbs {
    private val cache = LruCache<String, Bitmap>(120)
    private val failed = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun load(iv: ImageView, path: String, fallback: Int) {
        iv.tag = path
        cache.get(path)?.let { iv.scaleType = ImageView.ScaleType.CENTER_CROP; iv.setImageBitmap(it); return }
        iv.scaleType = ImageView.ScaleType.CENTER
        iv.setImageResource(fallback)
        if (path in failed) return
        pool.execute {
            @Suppress("DEPRECATION")
            val b = runCatching { ThumbnailUtils.createVideoThumbnail(path, MediaStore.Images.Thumbnails.MINI_KIND) }.getOrNull()
            main.post {
                if (b == null) { failed += path; return@post }
                cache.put(path, b)
                if (iv.tag == path) { iv.scaleType = ImageView.ScaleType.CENTER_CROP; iv.setImageBitmap(b) }
            }
        }
    }

    fun icon(iv: ImageView, res: Int) {
        iv.tag = null; iv.scaleType = ImageView.ScaleType.CENTER; iv.setImageResource(res)
    }
}
