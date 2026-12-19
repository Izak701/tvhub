package com.example.tvlauncher

import android.app.Activity
import android.app.Dialog
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

private class PhotoVH(val img: ImageView) : RecyclerView.ViewHolder(img)

/** Свой выбор фото (или видео): сетка из памяти устройства и флешек, работает там, где системное окно выбора пустое. */
class PhotoPicker(private val act: Activity, private val video: Boolean = false) {

    private val dens = act.resources.displayMetrics.density
    private fun dp(v: Float) = (v * dens + 0.5f).toInt()

    private val cache = LruCache<String, Bitmap>(60)
    private val pool = Executors.newFixedThreadPool(2)
    private var items: List<Uri> = emptyList()
    private var adapter: RecyclerView.Adapter<PhotoVH>? = null
    private var dialog: Dialog? = null

    fun show(onPick: (Uri) -> Unit, onSystem: () -> Unit) {
        Thread {
            var list = queryMedia()
            if (list.isEmpty()) list = scanFiles()
            act.runOnUiThread { open(list, onPick, onSystem) }
        }.start()
    }

    private fun queryMedia(): List<Uri> {
        val out = ArrayList<Uri>()
        try {
            val base = if (video) {
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else if (Build.VERSION.SDK_INT >= 29)
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            act.contentResolver.query(
                base, arrayOf(MediaStore.Images.Media._ID), null, null,
                MediaStore.Images.Media.DATE_ADDED + " DESC"
            )?.use { c ->
                while (c.moveToNext() && out.size < 500) {
                    out.add(ContentUris.withAppendedId(base, c.getLong(0)))
                }
            }
        } catch (e: Throwable) {
        }
        return out
    }

    private fun scanFiles(): List<Uri> {
        val out = ArrayList<Uri>()
        val seen = HashSet<String>()
        fun walk(d: File, depth: Int) {
            if (out.size >= 500 || depth > 3) return
            val fs = d.listFiles() ?: return
            for (f in fs) {
                if (out.size >= 500) return
                if (f.isDirectory) {
                    if (!f.name.startsWith(".") && f.name != "Android") walk(f, depth + 1)
                } else {
                    val n = f.name.lowercase()
                    val ok = if (video) (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") || n.endsWith(".mov") || n.endsWith(".m4v"))
                        else (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp"))
                    if (ok &&
                        seen.add(f.path)
                    ) out.add(Uri.fromFile(f))
                }
            }
        }
        try {
            walk(Environment.getExternalStorageDirectory(), 0)
            File("/storage").listFiles()?.forEach {
                if (it.name != "emulated" && it.name != "self") walk(it, 0)
            }
        } catch (e: Throwable) {
        }
        return out
    }

    private fun decode(uri: Uri): Bitmap? = if (video) frame(uri) else try {
        val b = BitmapFactory.Options()
        b.inJustDecodeBounds = true
        act.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, b) }
        var s = 1
        while (b.outWidth / (s * 2) >= 320) s *= 2
        val o = BitmapFactory.Options()
        o.inSampleSize = s
        o.inPreferredConfig = Bitmap.Config.RGB_565
        act.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
    } catch (e: Throwable) {
        null
    }

    /** Превью видео: кадр ближе к концу (у заставок начало часто чёрное). */
    private fun frame(uri: Uri): Bitmap? = try {
        val r = android.media.MediaMetadataRetriever()
        try {
            if (uri.scheme == "file") r.setDataSource(uri.path) else r.setDataSource(act, uri)
            val dur = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val f = r.getFrameAtTime(dur * 800, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: r.frameAtTime
            f?.let { b ->
                val s = 320f / maxOf(b.width, 1)
                if (s < 1f) Bitmap.createScaledBitmap(b, 320, maxOf(1, (b.height * s).toInt()), true) else b
            }
        } finally { runCatching { r.release() } }
    } catch (e: Throwable) {
        null
    }

    private fun pill(text: String, onClick: () -> Unit): TextView {
        val tv = TextView(act)
        tv.text = text
        tv.textSize = 14f
        tv.setTextColor(Color.WHITE)
        tv.gravity = Gravity.CENTER
        tv.setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
        tv.isFocusable = true
        tv.isClickable = true
        val f = GradientDrawable()
        f.cornerRadius = dp(20f).toFloat()
        f.setColor(0x44FFFFFF)
        f.setStroke(dp(2f), Theme.accent)
        val n = GradientDrawable()
        n.cornerRadius = dp(20f).toFloat()
        n.setColor(0x26FFFFFF)
        val sl = StateListDrawable()
        sl.addState(intArrayOf(android.R.attr.state_focused), f)
        sl.addState(intArrayOf(), n)
        tv.background = sl
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginStart = dp(8f)
        tv.layoutParams = lp
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun open(list: List<Uri>, onPick: (Uri) -> Unit, onSystem: () -> Unit) {
        items = list
        val d = Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog = d

        val root = FrameLayout(act)
        root.setBackgroundColor(0xFF101114.toInt())
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(24f), dp(20f), dp(24f), dp(12f))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val top = LinearLayout(act)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        val title = TextView(act)
        title.text = if (video) L.t("Выберите видео") else L.t("Выберите фото")
        title.textSize = 20f
        title.setTextColor(Color.WHITE)
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val info = TextView(act)
        info.text = if (video) L.t("Видео не найдены. Нажмите «Искать в папках»") else L.t("Фото не найдены. Нажмите «Искать в папках»")
        info.textSize = 14f
        info.setTextColor(0xB3FFFFFF.toInt())
        info.setPadding(0, dp(12f), 0, 0)
        info.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        val b1 = pill(L.t("Искать в папках")) {
            Thread {
                val l = scanFiles()
                act.runOnUiThread {
                    items = (items + l).distinct()
                    adapter?.notifyDataSetChanged()
                    info.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                }
            }.start()
        }
        val b2 = pill(L.t("Системный выбор")) {
            d.dismiss()
            onSystem()
        }
        val b3 = pill(L.t("Закрыть")) { d.dismiss() }
        top.addView(b1)
        top.addView(b2)
        top.addView(b3)
        col.addView(top)
        col.addView(info)

        val r12 = dp(12f).toFloat()
        val ad = object : RecyclerView.Adapter<PhotoVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhotoVH {
                val iv = ImageView(act)
                val lp = RecyclerView.LayoutParams(dp(150f), dp(96f))
                lp.setMargins(dp(6f), dp(6f), dp(6f), dp(6f))
                iv.layoutParams = lp
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                iv.setBackgroundColor(0xFF2B2D31.toInt())
                iv.isFocusable = true
                iv.isClickable = true
                iv.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, r12)
                    }
                }
                iv.clipToOutline = true
                iv.foreground = Theme.tileFocus(dens)
                iv.setOnFocusChangeListener { v, f ->
                    val sc = if (f) 1.06f else 1f
                    v.animate().scaleX(sc).scaleY(sc).setDuration(Anim.dur(180)).start()
                }
                return PhotoVH(iv)
            }

            override fun onBindViewHolder(h: PhotoVH, position: Int) {
                val uri = items[position]
                val key = uri.toString()
                h.img.tag = key
                val c = cache.get(key)
                if (c != null) {
                    h.img.setImageBitmap(c)
                } else {
                    h.img.setImageDrawable(null)
                    try {
                        pool.execute {
                            val b = decode(uri)
                            if (b != null) {
                                cache.put(key, b)
                                act.runOnUiThread { if (h.img.tag == key) h.img.setImageBitmap(b) }
                            }
                        }
                    } catch (e: Throwable) {
                    }
                }
                h.img.setOnClickListener {
                    d.dismiss()
                    onPick(uri)
                }
            }

            override fun getItemCount() = items.size
        }
        adapter = ad

        val dm = act.resources.displayMetrics
        val span = maxOf(2, ((dm.widthPixels / dens - 48f) / 162f).toInt())
        val rv = RecyclerView(act)
        rv.layoutManager = GridLayoutManager(act, span)
        rv.adapter = ad
        rv.clipToPadding = false
        rv.setPadding(0, dp(12f), 0, 0)
        col.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        d.setContentView(root)
        d.setOnDismissListener { pool.shutdownNow() }
        d.show()
        rv.postDelayed({
            val first = rv.findViewHolderForAdapterPosition(0)?.itemView
            (first ?: b1).requestFocus()
        }, 250)
    }
}
