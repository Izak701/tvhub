package com.kino.app.ui.tv

import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.leanback.app.DetailsSupportFragment
import androidx.leanback.app.DetailsSupportFragmentBackgroundController
import androidx.leanback.widget.AbstractDetailsDescriptionPresenter
import androidx.leanback.widget.Action
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.ClassPresenterSelector
import androidx.leanback.widget.DetailsOverviewRow
import androidx.leanback.widget.FullWidthDetailsOverviewRowPresenter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.OnActionClickedListener
import androidx.leanback.widget.OnItemViewClickedListener
import com.kino.app.R
import com.kino.app.data.ListStatus
import com.kino.app.data.Repo
import com.kino.app.data.Title
import com.kino.app.ui.EditTitleActivity
import com.kino.app.ui.ImageLoader
import com.kino.app.ui.Play

/** Карточка тайтла для ТВ: постер, описание, кнопки и ряд серий. */
class TvDetailsActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Repo.get(intent.getStringExtra("id")) == null) { finish(); return }
        if (savedInstanceState == null)
            supportFragmentManager.beginTransaction().replace(android.R.id.content,
                TvDetailsFragment().apply { arguments = Bundle().apply { putString("id", intent.getStringExtra("id")) } }).commit()
    }
}

private class Description : AbstractDetailsDescriptionPresenter() {
    override fun onBindDescription(vh: AbstractDetailsDescriptionPresenter.ViewHolder, item: Any) {
        val t = item as Title
        vh.title.text = t.name
        vh.subtitle.text = listOf(
            t.originalName.takeIf { it.isNotBlank() && it != t.name },
            if (t.isMovie) "Фильм" else "Сериал · ${Repo.watchedCount(t)} из ${t.episodeCount}",
            t.year.ifBlank { null },
            t.rating.takeIf { it.isNotBlank() }?.let { "★ $it" },
            t.genres.ifBlank { null },
            t.status.takeIf { it != ListStatus.NONE }?.label
        ).filterNotNull().joinToString("  ·  ")
        vh.body.text = t.description
    }
}

class TvDetailsFragment : DetailsSupportFragment() {
    private lateinit var t: Title
    private var srcIdx = 0
    private lateinit var bgController: DetailsSupportFragmentBackgroundController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        t = Repo.get(requireArguments().getString("id")) ?: run { requireActivity().finish(); return }
        srcIdx = t.sources.indexOfFirst { it.id == t.lastSourceId }.coerceAtLeast(0)
        bgController = DetailsSupportFragmentBackgroundController(this).apply { enableParallax() }
        ImageLoader.loadBitmap(t.backdrop.ifBlank { t.poster }) { bmp -> if (bmp != null && isAdded) bgController.coverBitmap = bmp }

        onItemViewClickedListener = OnItemViewClickedListener { _, item, _, _ ->
            if (item is TvEpisode) Play.start(requireContext(), item.title, item.title.sources[item.sourceIndex], item.index)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::t.isInitialized) build()
    }

    private fun build() {
        val c = requireContext()
        t = Repo.get(t.id) ?: run { requireActivity().finish(); return }
        srcIdx = srcIdx.coerceIn(0, (t.sources.size - 1).coerceAtLeast(0))

        val detailsPresenter = FullWidthDetailsOverviewRowPresenter(Description()).apply {
            backgroundColor = ContextCompat.getColor(c, R.color.surface)
            actionsBackgroundColor = ContextCompat.getColor(c, R.color.surface2)
            onActionClickedListener = OnActionClickedListener { onAction(it) }
        }
        val selector = ClassPresenterSelector()
            .addClassPresenter(DetailsOverviewRow::class.java, detailsPresenter)
            .addClassPresenter(ListRow::class.java, ListRowPresenter())
        val rows = ArrayObjectAdapter(selector)

        val overview = DetailsOverviewRow(t)
        overview.imageDrawable = ContextCompat.getDrawable(c, R.drawable.poster_placeholder)
        ImageLoader.loadBitmap(t.poster) { bmp -> if (bmp != null && isAdded) overview.imageDrawable = BitmapDrawable(resources, bmp) }

        val actions = ArrayObjectAdapter()
        val src = t.sources.getOrNull(srcIdx)
        if (src != null && src.episodes.isNotEmpty()) {
            val i = Play.resumeIndex(t, src)
            val started = t.lastWatchedAt > 0
            val label = if (started) "Продолжить" else "Смотреть"
            actions.add(Action(A_PLAY, label, if (t.isMovie && src.episodes.size == 1) null else src.episodes[i].name))
        } else actions.add(Action(A_EDIT_EMPTY, "Нет ссылок", "Изменить"))
        actions.add(Action(A_FAV, if (t.favorite) "★ В избранном" else "☆ В избранное"))
        actions.add(Action(A_STATUS, if (t.status == ListStatus.NONE) "В список" else t.status.label))
        if (t.sources.size > 1) actions.add(Action(A_SOURCE, "Озвучка", src?.name?.ifBlank { "Источник ${srcIdx + 1}" }))
        if (!t.isMovie && src != null && src.episodes.isNotEmpty()) actions.add(Action(A_WATCHED, "Отметить серии"))
        actions.add(Action(A_EDIT, "Изменить"))
        overview.actionsAdapter = actions
        rows.add(overview)

        // серии: ряды по 50, чтобы пульт не листал сотни плиток подряд
        if (src != null && src.episodes.size > 1) {
            src.episodes.chunked(50).forEachIndexed { chunk, eps ->
                val a = ArrayObjectAdapter(EpisodePresenter())
                eps.forEachIndexed { j, ep -> a.add(TvEpisode(t, srcIdx, chunk * 50 + j, ep)) }
                val name = if (src.episodes.size > 50) "Серии ${chunk * 50 + 1}–${chunk * 50 + eps.size}" else "Серии"
                rows.add(ListRow(HeaderItem(chunk.toLong(), name), a))
            }
        }

        // похожие по жанру
        val similar = Repo.titles.filter { o -> o.id != t.id && o.genreList.any { it in t.genreList } }
            .sortedByDescending { o -> o.genreList.count { it in t.genreList } }.take(20)
        if (similar.isNotEmpty()) {
            val a = ArrayObjectAdapter(TitleCardPresenter())
            similar.forEach { a.add(it) }
            rows.add(ListRow(HeaderItem(999, "Похожие"), a))
        }
        adapter = rows

        onItemViewClickedListener = OnItemViewClickedListener { _, item, _, _ ->
            when (item) {
                is TvEpisode -> Play.start(c, item.title, item.title.sources[item.sourceIndex], item.index)
                is Title -> startActivity(Intent(c, TvDetailsActivity::class.java).putExtra("id", item.id))
            }
        }
    }

    private fun dialog() = AlertDialog.Builder(requireContext(), android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun onAction(a: Action) {
        val c = requireContext()
        when (a.id) {
            A_PLAY -> t.sources.getOrNull(srcIdx)?.let { Play.start(c, t, it, Play.resumeIndex(t, it)) }
            A_FAV -> { t.favorite = !t.favorite; Repo.save(); build() }
            A_STATUS -> {
                val all = ListStatus.values()
                dialog().setTitle("Статус")
                    .setSingleChoiceItems(all.map { it.label }.toTypedArray(), t.status.ordinal) { d, i ->
                        t.status = all[i]; Repo.save(); d.dismiss(); build()
                    }.show()
            }
            A_SOURCE -> {
                val names = t.sources.mapIndexed { i, s -> "${s.name.ifBlank { "Источник ${i + 1}" }} (${s.episodes.size})" }
                dialog().setTitle("Озвучка / источник")
                    .setSingleChoiceItems(names.toTypedArray(), srcIdx) { d, i ->
                        srcIdx = i; t.lastSourceId = t.sources[i].id; Repo.save(); d.dismiss(); build()
                    }.show()
            }
            A_WATCHED -> {
                val s = t.sources.getOrNull(srcIdx) ?: return
                val i = Play.resumeIndex(t, s)
                dialog().setTitle("Отметить")
                    .setItems(arrayOf("Все серии до «${s.episodes[i].name}» просмотрены", "Все серии просмотрены", "Сбросить просмотр")) { _, w ->
                        when (w) {
                            0 -> (0 until i).forEach { Repo.setWatched(t, s, it, true) }
                            1 -> s.episodes.indices.forEach { Repo.setWatched(t, s, it, true) }
                            2 -> { s.episodes.forEach { Repo.progress.remove(it.url) }; Repo.saveProgress() }
                        }
                        Toast.makeText(c, "Готово", Toast.LENGTH_SHORT).show()
                        build()
                    }.show()
            }
            A_EDIT, A_EDIT_EMPTY -> startActivity(Intent(c, EditTitleActivity::class.java).putExtra("id", t.id))
        }
    }

    companion object {
        const val A_PLAY = 1L
        const val A_FAV = 2L
        const val A_STATUS = 3L
        const val A_SOURCE = 4L
        const val A_WATCHED = 5L
        const val A_EDIT = 6L
        const val A_EDIT_EMPTY = 7L
    }
}
