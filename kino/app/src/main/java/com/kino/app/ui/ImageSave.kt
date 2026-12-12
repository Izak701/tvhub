package com.kino.app.ui

import android.app.Activity
import android.app.Dialog
import android.content.ContentValues
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Картинки из записей YouTube: на весь экран (листать), удержание — «Сохранить» в галерею (Pictures/Kino). */
object ImageSave {

    /** «Сохранить» — меню по удержанию, как в YouTube */
    fun menu(a: Activity, url: String) {
        YtSheet.menu(a, listOf(YtSheet.Item(R.drawable.ic_download, "Сохранить") { save(a, url) },
            YtSheet.Item(R.drawable.ic_share, "Поделиться ссылкой") {
                a.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, url), "Поделиться")) }))
    }

    fun save(a: Activity, url0: String) {
        // картинки записей приходят уменьшенными (=s…) — просим оригинал
        val url = url0.replace(Regex("=s\\d+[^/]*$"), "=s0").replace(Regex("=w\\d+-h\\d+[^/]*$"), "=s0")
        Thread {
            val r = runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 30000; c.setRequestProperty("User-Agent", "Mozilla/5.0")
                val type = c.contentType ?: "image/jpeg"
                val bytes = c.inputStream.use { it.readBytes() }; c.disconnect()
                val ext = when { "png" in type -> "png"; "webp" in type -> "webp"; "gif" in type -> "gif"; else -> "jpg" }
                val name = "YouTube_${System.currentTimeMillis()}.$ext"
                if (Build.VERSION.SDK_INT >= 29) {
                    val cv = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, type.substringBefore(';'))
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Kino")
                    }
                    val uri = a.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: error("нет доступа к галерее")
                    a.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                } else {
                    @Suppress("DEPRECATION")
                    val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Kino").apply { mkdirs() }
                    File(d, name).writeBytes(bytes)
                }
            }
            a.runOnUiThread { Toast.makeText(a, if (r.isSuccess) "Сохранено в галерею (Pictures/Kino)" else "Не сохранилось: ${r.exceptionOrNull()?.message}", Toast.LENGTH_SHORT).show() }
        }.start()
    }

    /** адрес оригинала картинки (записи приходят уменьшенными: =s…, =w…-h…) */
    fun original(url: String, size: Int = 0) = url.replace(Regex("=s\\d+[^/]*$"), "=s$size").replace(Regex("=w\\d+-h\\d+[^/]*$"), "=s$size")

    /**
     * На весь экран, листаются; два пальца — увеличить (до 8×), двойное нажатие — 2,5× / обратно,
     * увеличенную можно двигать. Сначала быстрое превью, следом — оригинал в высоком качестве.
     */
    fun viewer(a: Activity, urls: List<String>, start: Int) {
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = FrameLayout(a).apply { setBackgroundColor(Color.BLACK) }
        val count = TextView(a).apply { setTextColor(Color.WHITE); textSize = 14f; setPadding(32, 32, 32, 32) }
        val rv = RecyclerView(a).apply { layoutManager = LinearLayoutManager(a, RecyclerView.HORIZONTAL, false) }
        PagerSnapHelper().attachToRecyclerView(rv)
        val maxSide = maxOf(a.resources.displayMetrics.widthPixels, a.resources.displayMetrics.heightPixels) * 2
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = urls.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(ZoomImageView(a).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -1) }) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val iv = h.itemView as ZoomImageView
                iv.reset()
                iv.tag = urls[i]
                ImageLoader.load(iv, urls[i])
                // оригинал — для увеличения без потери качества (до двух экранов по большей стороне)
                Thread {
                    val bm = runCatching { hiRes(original(urls[i]), maxSide) }.getOrNull()
                    if (bm != null) a.runOnUiThread { if (iv.tag == urls[i]) iv.setHiRes(bm) }
                }.start()
                iv.onTap = { d.dismiss() }
                iv.onLong = { menu(a, urls[i]) }
            }
        }
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(r: RecyclerView, dx: Int, dy: Int) {
                val p = (r.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
                if (p >= 0 && urls.size > 1) count.text = "${p + 1} / ${urls.size}"
            }
        })
        root.addView(rv, FrameLayout.LayoutParams(-1, -1))
        root.addView(count, FrameLayout.LayoutParams(-2, -2))
        if (urls.size > 1) count.text = "${start + 1} / ${urls.size}"
        d.setContentView(root)
        d.show()
        rv.scrollToPosition(start.coerceIn(0, urls.lastIndex))
    }

    /** скачать и раскодировать не больше maxSide по большей стороне (не переполняя память) */
    private fun hiRes(url: String, maxSide: Int): android.graphics.Bitmap? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.setRequestProperty("User-Agent", "Mozilla/5.0")
        val bytes = c.inputStream.use { it.readBytes() }; c.disconnect()
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / sample > maxSide) sample *= 2
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

/** Картинка с увеличением двумя пальцами, сдвигом и двойным нажатием — как в YouTube. */
class ZoomImageView(c: android.content.Context) : ImageView(c) {
    var onTap: (() -> Unit)? = null
    var onLong: (() -> Unit)? = null
    private val m = android.graphics.Matrix()
    private var base = 1f     // масштаб «вписать в экран»
    private var zoom = 1f     // увеличение сверх него
    private var tx = 0f; private var ty = 0f

    init { scaleType = ScaleType.MATRIX }

    private var hi: android.graphics.Bitmap? = null
    fun reset() { zoom = 1f; tx = 0f; ty = 0f; hi = null; setImageDrawable(null) }

    /** оригинал пришёл — подменяем превью, увеличение и место сохраняются */
    fun setHiRes(bm: android.graphics.Bitmap) {
        val oldW = drawable?.intrinsicWidth ?: 0
        hi = bm
        super.setImageDrawable(android.graphics.drawable.BitmapDrawable(resources, bm))
        // та же видимая область: сдвиг в экранных точках не меняется, масштаб «вписать» пересчитается
        if (oldW <= 0) { tx = 0f; ty = 0f }
        fit()
    }

    override fun setImageDrawable(d: android.graphics.drawable.Drawable?) {
        if (hi != null && d != null) return   // превью опоздало — оригинал уже стоит
        super.setImageDrawable(d); fit()
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); fit() }

    private fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0) return
        base = minOf(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
        apply()
    }

    private fun apply() {
        val d = drawable ?: return
        val s = base * zoom
        val w = d.intrinsicWidth * s; val h = d.intrinsicHeight * s
        // не уезжать за края: меньше экрана — по центру
        tx = if (w <= width) (width - w) / 2 else tx.coerceIn(width - w, 0f)
        ty = if (h <= height) (height - h) / 2 else ty.coerceIn(height - h, 0f)
        m.setScale(s, s); m.postTranslate(tx, ty)
        imageMatrix = m
    }

    private fun zoomAt(f: Float, fx: Float, fy: Float) {
        val nz = (zoom * f).coerceIn(1f, 8f)
        val k = nz / zoom
        tx = fx - (fx - tx) * k; ty = fy - (fy - ty) * k
        zoom = nz; apply()
    }

    private val sg = android.view.ScaleGestureDetector(c, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: android.view.ScaleGestureDetector): Boolean { zoomAt(g.scaleFactor, g.focusX, g.focusY); return true }
    })
    private val gd = android.view.GestureDetector(c, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean { onTap?.invoke(); return true }
        override fun onLongPress(e: android.view.MotionEvent) { onLong?.invoke() }
        override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
            val target = if (zoom > 1.05f) 1f else 2.5f
            val start = zoom
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220
                addUpdateListener { v -> val z = start + (target - start) * (v.animatedValue as Float); zoomAt(z / zoom, e.x, e.y) }
            }.start()
            return true
        }
        override fun onScroll(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom <= 1.01f) return false
            tx -= dx; ty -= dy; apply(); return true
        }
    })

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        sg.onTouchEvent(e); gd.onTouchEvent(e)
        // увеличена (или два пальца) — листание ленты картинок не перехватывает жест, пока не упрёмся в край
        val d = drawable
        val atEdge = d == null || zoom <= 1.01f || run {
            val w = d.intrinsicWidth * base * zoom
            tx >= -1f || tx <= width - w + 1f
        }
        parent?.requestDisallowInterceptTouchEvent(e.pointerCount > 1 || sg.isInProgress || !atEdge)
        return true
    }
}
