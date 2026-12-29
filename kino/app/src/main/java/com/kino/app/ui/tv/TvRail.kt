package com.kino.app.ui.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.kino.app.R

/**
 * Единое меню слева для всего ТВ-интерфейса Kino: на главной и в разделах (Файлы, История, Закладки, Настройки)
 * одни и те же пункты в одном и том же виде. Свёрнуто — значки; пульт на меню — раскрывается с подписями.
 */
class TvRail(private val a: Activity, private var current: String, private val onPick: (String) -> Unit) {
    data class Nav(val id: String, val label: String, val icon: Int)

    companion object {
        val NAV = listOf(
            Nav("home", "Главная", R.drawable.ic_home),
            Nav("search", "Поиск", R.drawable.ic_search),
            Nav("url", "Открыть ссылку", R.drawable.ic_link),
            Nav("files", "Файлы", R.drawable.ic_folder),
            Nav("downloads", "Загрузки", R.drawable.ic_download),
            Nav("recent", "История", R.drawable.ic_history),
            Nav("favs", "Избранное", R.drawable.ic_star),
            Nav("catalog", "Каталог", R.drawable.ic_movie),
            Nav("bookmarks", "Закладки", R.drawable.ic_bookmark),
            Nav("more", "Настройки", R.drawable.ic_menu)
        )
    }

    private val handler = Handler(Looper.getMainLooper())
    private val labels = mutableListOf<TextView>()
    private val items = LinkedHashMap<String, Triple<LinearLayout, ImageView, TextView>>()
    private fun dp(v: Float) = (v * a.resources.displayMetrics.density).toInt()
    var onProfileChanged: () -> Unit = {}

    val view: LinearLayout = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(24f), dp(10f), dp(24f))
    }

    init {
        val r = view
        r.addView(TextView(a).apply {
            // значок профиля: нажмите, чтобы сменить, кто смотрит
            text = com.kino.app.data.Profiles.current().emoji; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; textSize = 22f; gravity = Gravity.CENTER
            isFocusable = true; isClickable = true
            setOnClickListener { com.kino.app.ui.ProfileUi.switchDialog(a) { text = com.kino.app.data.Profiles.current().emoji; onProfileChanged() } }
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFFFF3D6E.toInt(), 0xFFB721FF.toInt())).apply { cornerRadius = dp(12f).toFloat() }
        }, LinearLayout.LayoutParams(dp(44f), dp(44f)).apply { bottomMargin = dp(18f); leftMargin = dp(4f) })
        NAV.forEach { n ->
            val item = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(8f), dp(16f), dp(8f))
                isFocusable = true; isClickable = true; isFocusableInTouchMode = true // «Назад» с главной ставит фокус сюда и в режиме касания
            }
            val ic = ImageView(a).apply { setImageResource(n.icon) }
            val lb = TextView(a).apply {
                text = n.label; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14f), 0, 0, 0); visibility = View.GONE; maxLines = 1
            }
            labels += lb
            items[n.id] = Triple(item, ic, lb)
            item.addView(ic, LinearLayout.LayoutParams(dp(24f), dp(24f)))
            item.addView(lb)
            item.setOnFocusChangeListener { _, _ -> paint(); handler.post { setOpen(view.findFocus() != null) } }
            item.setOnClickListener { onPick(n.id) }
            r.addView(item, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(3f) })
        }
        // зажали «вниз»/«вверх» — фокус останавливается на последнем/первом пункте меню, а не улетает в содержимое
        val all = (0 until r.childCount).map { r.getChildAt(it) }.filter { it.isFocusable }
        all.firstOrNull()?.setOnKeyListener { _, k, e -> k == android.view.KeyEvent.KEYCODE_DPAD_UP && e.action == android.view.KeyEvent.ACTION_DOWN }
        all.lastOrNull()?.setOnKeyListener { _, k, e -> k == android.view.KeyEvent.KEYCODE_DPAD_DOWN && e.action == android.view.KeyEvent.ACTION_DOWN }
        setOpen(false)
    }

    /** Отметить текущий раздел (акцентным цветом). */
    fun select(id: String) { current = id; paint() }

    /** Пункт текущего раздела — чтобы поставить на него фокус. */
    fun currentItem(): View? = items[current]?.first ?: items.values.firstOrNull()?.first

    private fun paint() {
        val accent = androidx.core.content.ContextCompat.getColor(a, R.color.accent)
        items.forEach { (id, t) ->
            val (item, ic, lb) = t
            val f = item.isFocused; val on = id == current
            item.background = GradientDrawable().apply {
                cornerRadius = dp(26f).toFloat()
                setColor(if (f) Color.WHITE else if (on) (accent and 0x00FFFFFF) or 0x33000000 else Color.TRANSPARENT)
            }
            ic.setColorFilter(if (f) Color.BLACK else if (on) accent else 0xFFB8B8C0.toInt())
            lb.setTextColor(if (f) Color.BLACK else 0xFFE8E8EC.toInt())
        }
    }

    private fun setOpen(open: Boolean) {
        labels.forEach { it.visibility = if (open) View.VISIBLE else View.GONE }
        if (open) view.setBackgroundColor(0xF2141418.toInt())
        else view.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xF00E0E10.toInt(), 0x000E0E10))
        paint()
    }
}
