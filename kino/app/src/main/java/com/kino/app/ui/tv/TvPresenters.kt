package com.kino.app.ui.tv

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.leanback.widget.ImageCardView
import androidx.leanback.widget.Presenter
import com.kino.app.R
import com.kino.app.data.Episode
import com.kino.app.data.Repo
import com.kino.app.data.Title
import com.kino.app.ui.ImageLoader
import com.kino.app.ui.PlayerActivity

internal fun Context.dp(v: Int) =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

/** Пункт меню на главном экране ТВ. */
data class TvAction(val id: String, val label: String, val icon: Int)

/** Серия в ряду «Серии». */
data class TvEpisode(val title: Title, val sourceIndex: Int, val index: Int, val ep: Episode)

/** Карточка тайтла: постер + название + год/рейтинг/прогресс. */
class TitleCardPresenter(private val continueMode: Boolean = false) : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): Presenter.ViewHolder {
        val c = parent.context
        val card = ImageCardView(c).apply {
            isFocusable = true; isFocusableInTouchMode = true
            setMainImageDimensions(c.dp(150), c.dp(220))
            setMainImageScaleType(ImageView.ScaleType.CENTER_CROP)
            setInfoAreaBackgroundColor(ContextCompat.getColor(c, R.color.surface))
        }
        return Presenter.ViewHolder(card)
    }

    override fun onBindViewHolder(vh: Presenter.ViewHolder, item: Any?) {
        val t = item as? Title ?: return
        val card = vh.view as ImageCardView
        card.titleText = t.name
        card.contentText = if (continueMode) continueText(t) else listOf(
            if (t.isMovie) "Фильм" else "Сериал", t.year, if (t.rating.isNotBlank()) "★ ${t.rating}" else ""
        ).filter { it.isNotBlank() }.joinToString(" · ")
        setPoster(card, t.poster)
    }

    private fun continueText(t: Title): String {
        val src = t.sources.firstOrNull { s -> s.episodes.any { it.url == t.lastEpisodeUrl } }
        val ep = src?.episodes?.firstOrNull { it.url == t.lastEpisodeUrl }
        val p = Repo.progress[t.lastEpisodeUrl]
        val pos = if (p != null && p.duration > 0 && !p.watched)
            "${PlayerActivity.fmt(p.position)} / ${PlayerActivity.fmt(p.duration)}" else ""
        return listOfNotNull(if (t.isMovie) null else ep?.name, pos.ifBlank { null }).joinToString(" · ")
            .ifBlank { "Продолжить" }
    }

    override fun onUnbindViewHolder(vh: Presenter.ViewHolder) {
        (vh.view as ImageCardView).let { it.tag = null; it.mainImage = null }
    }
}

/** Постер в ImageCardView с учётом переиспользования карточек. */
internal fun setPoster(card: ImageCardView, url: String) {
    card.tag = url
    card.mainImage = ContextCompat.getDrawable(card.context, R.drawable.poster_placeholder)
    if (url.isBlank()) return
    ImageLoader.loadBitmap(url) { bmp ->
        if (bmp != null && card.tag == url) card.mainImage = android.graphics.drawable.BitmapDrawable(card.resources, bmp)
    }
}

/** Карточка-кнопка меню (Файлы, Поиск, Настройки…). */
class ActionCardPresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): Presenter.ViewHolder {
        val c = parent.context
        val card = ImageCardView(c).apply {
            isFocusable = true; isFocusableInTouchMode = true
            setMainImageDimensions(c.dp(150), c.dp(100))
            setMainImageScaleType(ImageView.ScaleType.CENTER_INSIDE)
            setInfoAreaBackgroundColor(ContextCompat.getColor(c, R.color.surface))
        }
        return Presenter.ViewHolder(card)
    }

    override fun onBindViewHolder(vh: Presenter.ViewHolder, item: Any?) {
        val a = item as? TvAction ?: return
        val card = vh.view as ImageCardView
        val c = card.context
        card.titleText = a.label
        card.contentText = null
        card.mainImageView.setBackgroundColor(ContextCompat.getColor(c, R.color.surface2))
        card.mainImageView.setPadding(c.dp(34), c.dp(22), c.dp(34), c.dp(22))
        card.mainImage = ContextCompat.getDrawable(c, a.icon)?.mutate()?.apply { setTint(Color.WHITE) }
    }

    override fun onUnbindViewHolder(vh: Presenter.ViewHolder) {}
}

/** Плитка серии: номер/название + отметка просмотра и прогресс. */
class EpisodePresenter : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): Presenter.ViewHolder {
        val c = parent.context
        val normal = GradientDrawable().apply { cornerRadius = c.dp(8).toFloat(); setColor(ContextCompat.getColor(c, R.color.surface)) }
        val focused = GradientDrawable().apply {
            cornerRadius = c.dp(8).toFloat(); setColor(ContextCompat.getColor(c, R.color.surface2))
            setStroke(c.dp(3), ContextCompat.getColor(c, R.color.accent))
        }
        val box = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = ViewGroup.LayoutParams(c.dp(200), c.dp(96))
            setPadding(c.dp(14), c.dp(10), c.dp(14), c.dp(10))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), focused)
                addState(intArrayOf(), normal)
            }
            isFocusable = true; isFocusableInTouchMode = true
        }
        val name = TextView(c).apply {
            setTextColor(ContextCompat.getColor(c, R.color.text)); textSize = 16f; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val sub = TextView(c).apply {
            setTextColor(ContextCompat.getColor(c, R.color.text2)); textSize = 13f; setPadding(0, c.dp(4), 0, 0)
        }
        box.addView(name); box.addView(sub)
        return Presenter.ViewHolder(box)
    }

    override fun onBindViewHolder(vh: Presenter.ViewHolder, item: Any?) {
        val e = item as? TvEpisode ?: return
        val box = vh.view as LinearLayout
        val name = box.getChildAt(0) as TextView
        val sub = box.getChildAt(1) as TextView
        name.text = e.ep.name
        val p = Repo.progress[e.ep.url]
        val isLast = e.ep.url == e.title.lastEpisodeUrl
        sub.text = when {
            p?.watched == true -> "✓ Просмотрено"
            p != null && p.position > 0 && p.duration > 0 -> "▶ ${PlayerActivity.fmt(p.position)} / ${PlayerActivity.fmt(p.duration)}"
            isLast -> "▶ Последняя открытая"
            else -> ""
        }
        sub.setTextColor(ContextCompat.getColor(box.context, if (p?.watched == true) R.color.green else R.color.text2))
    }

    override fun onUnbindViewHolder(vh: Presenter.ViewHolder) {}
}
