package com.kino.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import com.kino.app.data.ListStatus
import com.kino.app.data.Repo
import com.kino.app.data.Title

class TitleAdapter(private val onClick: (Title) -> Unit) : RecyclerView.Adapter<TitleAdapter.VH>() {
    private var items: List<Title> = emptyList()

    fun submit(list: List<Title>) { items = list; notifyDataSetChanged() }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val poster: ImageView = v.findViewById(R.id.poster)
        val badge: TextView = v.findViewById(R.id.badge)
        val name: TextView = v.findViewById(R.id.name)
        val meta: TextView = v.findViewById(R.id.meta)
        val desc: TextView = v.findViewById(R.id.desc)
        val status: TextView = v.findViewById(R.id.status)
        val progress: ProgressBar = v.findViewById(R.id.progress)
    }

    override fun onCreateViewHolder(p: ViewGroup, type: Int) =
        VH(LayoutInflater.from(p.context).inflate(R.layout.item_title, p, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val t = items[pos]
        val ctx = h.itemView.context
        ImageLoader.load(h.poster, t.poster)
        h.name.text = t.name
        val total = t.episodeCount
        val watched = Repo.watchedCount(t)
        h.badge.text = if (t.isMovie) "Фильм" else "$total эп."
        h.meta.text = listOf(
            if (t.isMovie) "Фильм" else "Сериал",
            t.year,
            if (t.rating.isNotBlank()) "★ ${t.rating}" else "",
            if (!t.isMovie && total > 0) "$watched из $total" else ""
        ).filter { it.isNotBlank() }.joinToString(" • ")
        h.desc.text = t.description.ifBlank { t.genres }
        h.desc.visibility = if (h.desc.text.isNullOrBlank()) View.GONE else View.VISIBLE

        if (t.status != ListStatus.NONE || t.favorite) {
            h.status.visibility = View.VISIBLE
            h.status.text = listOfNotNull(
                t.status.takeIf { it != ListStatus.NONE }?.label,
                if (t.favorite) "★ Избранное" else null
            ).joinToString("  ·  ")
            h.status.setTextColor(ContextCompat.getColor(ctx, statusColor(t.status)))
        } else h.status.visibility = View.GONE

        if (total > 0 && watched > 0) {
            h.progress.visibility = View.VISIBLE
            h.progress.max = total; h.progress.progress = watched
        } else h.progress.visibility = View.GONE

        h.itemView.setOnClickListener { onClick(t) }
    }

    companion object {
        fun statusColor(s: ListStatus) = when (s) {
            ListStatus.WATCHING -> R.color.status_watching
            ListStatus.PLANNED -> R.color.status_planned
            ListStatus.COMPLETED -> R.color.status_completed
            ListStatus.ON_HOLD -> R.color.status_onhold
            ListStatus.DROPPED -> R.color.status_dropped
            ListStatus.NONE -> R.color.gold
        }
    }
}
