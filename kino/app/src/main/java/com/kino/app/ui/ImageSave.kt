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

    /** На весь экран, листаются; удержание — «Сохранить». */
    fun viewer(a: Activity, urls: List<String>, start: Int) {
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = FrameLayout(a).apply { setBackgroundColor(Color.BLACK) }
        val count = TextView(a).apply { setTextColor(Color.WHITE); textSize = 14f; setPadding(32, 32, 32, 32) }
        val rv = RecyclerView(a).apply { layoutManager = LinearLayoutManager(a, RecyclerView.HORIZONTAL, false) }
        PagerSnapHelper().attachToRecyclerView(rv)
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = urls.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(ImageView(a).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -1); scaleType = ImageView.ScaleType.FIT_CENTER }) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val iv = h.itemView as ImageView
                ImageLoader.load(iv, urls[i])
                iv.setOnClickListener { d.dismiss() }
                iv.setOnLongClickListener { menu(a, urls[i]); true }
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
}
