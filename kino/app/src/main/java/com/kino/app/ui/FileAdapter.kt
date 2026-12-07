package com.kino.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import com.kino.app.data.Formats
import com.kino.app.data.Repo

/** Универсальный список: папки, файлы, недавние. */
class FileAdapter(
    private val onClick: (Row) -> Unit,
    private val onLong: ((Row) -> Unit)? = null
) : RecyclerView.Adapter<FileAdapter.VH>() {

    data class Row(val key: String, val name: String, val info: String, val isDir: Boolean, val localPath: String? = null,
                   val icon: Int? = null, val page: String = "", val site: String? = null)

    private var rows: List<Row> = emptyList()
    fun submit(list: List<Row>) { rows = list; notifyDataSetChanged() }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val name: TextView = v.findViewById(R.id.fname)
        val info: TextView = v.findViewById(R.id.finfo)
        val progress: ProgressBar = v.findViewById(R.id.fprogress)
    }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(LayoutInflater.from(p.context).inflate(R.layout.item_file, p, false))
    override fun getItemCount() = rows.size

    override fun onBindViewHolder(h: VH, i: Int) {
        val r = rows[i]
        h.name.text = r.name
        val pr = if (r.isDir) null else Repo.progress[r.key]
        h.info.text = when {
            pr?.watched == true -> "✓ Просмотрено · ${r.info}"
            pr != null && pr.position > 0 && pr.duration > 0 -> "▶ ${PlayerActivity.fmt(pr.position)} / ${PlayerActivity.fmt(pr.duration)} · ${r.info}"
            else -> r.info
        }
        if (pr != null && !pr.watched && pr.duration > 0 && pr.position > 0) {
            h.progress.visibility = View.VISIBLE; h.progress.progress = (pr.position * 1000 / pr.duration).toInt()
        } else h.progress.visibility = View.GONE

        // цветная подложка (у каждого названия свой цвет) + значок; картинка, если есть, ляжет сверху
        val c = h.thumb.context
        h.thumb.background = com.kino.app.ui.home.Tint.gradient(r.name, 10 * c.resources.displayMetrics.density)
        h.thumb.tag = null
        val d = c.resources.displayMetrics.density
        // папки/сайты — квадратная плитка, видео — широкое превью
        val square = r.icon != null || r.isDir || Formats.isAudio(r.name) || r.site != null
        h.thumb.layoutParams = h.thumb.layoutParams.apply {
            width = ((if (square) 56 else 128) * d).toInt(); height = ((if (square) 56 else 72) * d).toInt()
        }
        h.thumb.setPadding(0, 0, 0, 0) // у ShapeableImageView отступ сжимает всю плитку — не используем
        fun icon(res: Int) {
            h.thumb.scaleType = ImageView.ScaleType.CENTER
            h.thumb.setImageResource(res)
            h.thumb.setColorFilter(android.graphics.Color.WHITE)
        }
        when {
            r.site != null -> { icon(r.icon ?: R.drawable.ic_globe); com.kino.app.ui.home.Covers.site(h.thumb, r.site) } // иконка сайта
            r.icon != null -> icon(r.icon)
            r.isDir -> icon(R.drawable.ic_folder)
            Formats.isAudio(r.name) -> icon(R.drawable.ic_audiotrack)
            r.localPath != null && Formats.isVideo(r.name) -> { h.thumb.clearColorFilter(); Thumbs.load(h.thumb, r.localPath, R.drawable.ic_movie) }
            else -> {
                // видео по ссылке / с сайта / из истории — обложка страницы или кадр
                icon(R.drawable.ic_play)
                com.kino.app.ui.home.Covers.video(h.thumb, r.key, r.page)
            }
        }
        h.itemView.setOnClickListener { onClick(r) }
        h.itemView.setOnLongClickListener { onLong?.invoke(r); onLong != null }
    }
}
