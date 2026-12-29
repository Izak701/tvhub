package com.kino.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import com.kino.app.data.Repo
import com.kino.app.data.YtStore
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount
import com.kino.app.player.YtChannel
import com.kino.app.player.YtPlaylist

/**
 * YouTube для ТВ — как приложение YouTube на телевизорах: меню слева (сворачивается в значки),
 * ряды карточек вбок (4 и край пятой), выбранная карточка крупнее с белой рамкой, название под ней.
 * Разделы: Поиск (своя клавиатура + голос), Главная, Подписки, Библиотека, Трансляции, Игры, Музыка, Аниме и мультфильмы.
 * Канал: шапка + Главная · Видео · Трансляции · Плейлисты. Плейлист: шапка + ролики. Без Shorts и записей.
 */
class YtTvActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, channel: String? = null, search: Boolean = false) {
            ctx.startActivity(Intent(ctx, YtTvActivity::class.java).putExtra("channel", channel).putExtra("search", search)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
        // разделы YouTube (страницы-«каналы» самого YouTube)
        private const val LIVE = "UC4R8DWoMoI7CAwX8_LjQHig"
        private const val GAMING = "UCOpNcN46UbXVtpKMrmU4Abg"
        private const val MUSIC = "UC-9-kyTW8ZkZNDHQJ6FgpwQ"
    }

    // ---------------- модель ----------------
    private sealed class Card {
        class V(val v: YouTube.Vid) : Card()
        class C(val url: String, val name: String, val avatar: String?, val sub: String = "") : Card()
        class P(val id: String, val title: String, val thumb: String?, val count: String, val sub: String, val own: Boolean = false) : Card()
        /** плитка-действие («＋ Создать плейлист») */
        class A(val icon: Int, val label: String, val click: () -> Unit) : Card()
    }
    private class Chip(val text: String, val selected: Boolean, val click: () -> Unit)
    private sealed class Row {
        /** more — подгрузка для «Все ›» (весь раздел на полный экран) */
        class Cards(val title: String?, val cards: List<Card>, val grid: Boolean = false, val more: (() -> List<Card>)? = null,
                    val allCards: List<Card> = cards, val all: Boolean = !grid) : Row()
        class Chips(val chips: List<Chip>) : Row()
        class Custom(val make: () -> View) : Row()
        object Loading : Row()
        class Empty(val text: String) : Row()
    }
    private sealed class Page {
        object Search : Page(); object Home : Page(); object Subs : Page(); object Library : Page()
        class Dest(val id: String, val title: String) : Page(); object Anime : Page()
        class Channel(val url: String) : Page(); class Playlist(val id: String) : Page()
        class All(val title: String, val cards: List<Card>, val more: (() -> List<Card>)?) : Page(); object Settings : Page()
    }

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()
    private val BG = 0xFF0F0F0F.toInt()
    private val GRAY = 0xFFAAAAAA.toInt()
    private val WHITE = 0xFFF1F1F1.toInt()
    private val CHIP = 0xFF272727.toInt()

    private val stack = ArrayList<Page>()
    private var rows: List<Row> = emptyList()
    private var token = 0
    private var more: (() -> List<Row>)? = null
    private var loadingMore = false
    private var firstLoad = true

    private lateinit var rail: LinearLayout
    private lateinit var railBox: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var list: RecyclerView
    private val adapter = Adapter()
    private val railItems = ArrayList<Pair<Page, LinearLayout>>()
    private var railOpen = false

    private val collapsedW by lazy { px(80f) }
    private val expandedW by lazy { px(290f) }
    private val contentW get() = resources.displayMetrics.widthPixels - collapsedW
    /** ширина карточки: 4 и край пятой, как в YouTube на ТВ */
    private val cardW get() = ((contentW - px(48f) - px(16f) * 4) / 4.35f).toInt()

    @SuppressLint("ClickableViewAccessibility")
    /** 🏠 из браузера: на «Главную» YouTube. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("goHome", false)) { saved.clear(); stack.clear(); stack += Page.Home; show(Page.Home, focus = true) }
    }

    override fun onResume() {
        super.onResume()
        if (YtAccountSheet.consume()) accountChanged()
    }

    /** Сменили аккаунт / вышли — страницы прежнего аккаунта больше не нужны. */
    private fun accountChanged() {
        saved.clear(); stack.clear(); stack += Page.Settings; show(Page.Settings, focus = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadAccent()
        window.statusBarColor = BG; window.navigationBarColor = BG
        val root = FrameLayout(this).apply { setBackgroundColor(BG) }
        content = FrameLayout(this)
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@YtTvActivity); adapter = this@YtTvActivity.adapter
            itemAnimator = null; clipToPadding = false; clipChildren = false; isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            setPadding(0, px(24f), 0, px(48f))
        }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val lm = rv.layoutManager as LinearLayoutManager
                if (lm.findLastVisibleItemPosition() >= rows.size - 2) loadMore()
            }
        })
        content.addView(list, FrameLayout.LayoutParams(-1, -1))
        root.addView(content, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = collapsedW })
        // меню слева — поверх ленты; раскрывается, когда на нём фокус
        railBox = FrameLayout(this).apply { setBackgroundColor(BG) }
        rail = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12f), px(22f), px(12f), px(14f)) }
        // меню прокручивается, если не помещается по высоте (телефон в режиме ТВ, крупный шрифт)
        val railScroll = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true; isFocusable = false }
        railScroll.addView(rail, FrameLayout.LayoutParams(-1, -2))
        railBox.addView(railScroll, FrameLayout.LayoutParams(-1, -1))
        root.addView(railBox, FrameLayout.LayoutParams(collapsedW, -1))
        setContentView(root)
        buildRail()
        // вход: фокус сразу на ролик, меню слева свёрнуто (раньше фокус, пока грузится лента, падал в меню и оно раскрывалось).
        // ← — меню, как в YouTube на ТВ. Не загрузилось за 5 с — меню снова доступно.
        rail.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        ui.postDelayed({ unlockRail() }, 5000)
        val ch = intent.getStringExtra("channel")
        when {
            ch != null && ch.contains("list=") -> go(Page.Playlist(YtPlaylist.idOf(ch)))
            ch != null -> go(Page.Channel(ch))
            intent.getBooleanExtra("search", false) -> go(Page.Search)
            intent.getStringExtra("page") == "settings" -> go(Page.Settings)
            else -> go(Page.Home)
        }
    }

    // ---------------- меню слева ----------------

    private fun buildRail() {
        rail.removeAllViews(); railItems.clear()
        // логотип
        val logo = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(14f), 0, 0, px(10f)) }
        logo.addView(ImageView(this).apply { setImageResource(R.drawable.ic_youtube) }, LinearLayout.LayoutParams(px(28f), px(28f)))
        logo.addView(TextView(this).apply { text = "YouTube"; setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD; tag = "label"
            setPadding(px(10f), 0, 0, 0); visibility = View.GONE })
        rail.addView(logo)
        fun item(p: Page, icon: Int, label: String) {
            val v = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; nohl()
                setPadding(px(16f), px(6f), px(16f), px(6f))
                addView(ImageView(this@YtTvActivity).apply { setImageResource(icon); tag = "icon" }, LinearLayout.LayoutParams(px(26f), px(26f)))
                addView(TextView(this@YtTvActivity).apply { text = label; textSize = 16f; tag = "label"; maxLines = 1; setPadding(px(18f), 0, 0, 0); visibility = View.GONE })
                setOnClickListener { saved.clear(); stack.clear(); stack += p; show(p, focus = true) }
                setOnFocusChangeListener { _, _ -> ui.post { syncRail() } }
            }
            rail.addView(v, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(2f) })
            railItems += p to v
        }
        item(Page.Search, R.drawable.ic_search, "Поиск")
        item(Page.Home, R.drawable.ic_yt_home_outline, "Главная")
        item(Page.Subs, R.drawable.ic_yt_subs_outline, "Подписки")
        item(Page.Library, R.drawable.ic_yt_library, "Библиотека")
        rail.addView(View(this).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { setMargins(px(14f), px(6f), px(14f), px(6f)) })
        item(Page.Dest(LIVE, "Трансляции"), R.drawable.ic_yt_live, "Трансляции")
        item(Page.Dest(GAMING, "Видеоигры"), R.drawable.ic_yt_games, "Игры")
        item(Page.Dest(MUSIC, "Музыка"), R.drawable.ic_yt_music, "Музыка")
        item(Page.Anime, R.drawable.ic_yt_anime, "Аниме и мультфильмы")
        rail.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        // настройки и аккаунт — прежний экран настроек YouTube в Kino
        val set = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; nohl(); setPadding(px(16f), px(6f), px(16f), px(6f))
            addView(ImageView(this@YtTvActivity).apply { setImageResource(R.drawable.ic_settings); tag = "icon" }, LinearLayout.LayoutParams(px(26f), px(26f)))
            addView(TextView(this@YtTvActivity).apply { text = "Настройки"; textSize = 16f; tag = "label"; setPadding(px(18f), 0, 0, 0); visibility = View.GONE })
            setOnClickListener { saved.clear(); stack.clear(); stack += Page.Settings; show(Page.Settings, focus = true) }
            setOnFocusChangeListener { _, _ -> ui.post { syncRail() } }
        }
        rail.addView(set, LinearLayout.LayoutParams(-1, -2))
        val chain = railItems.map { it.second } + set
        chain.forEach { if (it.id == View.NO_ID) it.id = View.generateViewId() }
        chain.forEachIndexed { i, v ->
            v.nextFocusUpId = chain.getOrNull(i - 1)?.id ?: v.id      // с верхнего пункта вверх — никуда
            v.nextFocusDownId = chain.getOrNull(i + 1)?.id ?: v.id    // с «Настроек» вниз — никуда
            // ▼/▲ с пульта — по цепочке; меню в прокрутке, пункт под фокусом сам прокручивается в вид
            v.setOnKeyListener { _, k, e ->
                if (e.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val to = when (k) { KeyEvent.KEYCODE_DPAD_DOWN -> chain.getOrNull(i + 1); KeyEvent.KEYCODE_DPAD_UP -> chain.getOrNull(i - 1); else -> return@setOnKeyListener false }
                to?.requestFocus(); true
            }
        }
        syncRail()
    }

    private fun unlockRail() { if (::rail.isInitialized) rail.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS }

    private fun railFocused() = currentFocus?.let { f -> var p: View? = f; while (p != null) { if (p === rail) return@let true; p = p.parent as? View }; false } == true

    /** раскрыть/свернуть меню, подсветить текущий раздел и пункт под фокусом (белая «таблетка», как в YouTube TV) */
    private fun syncRail() {
        val open = railFocused()
        if (open != railOpen) {
            railOpen = open
            val lp = railBox.layoutParams
            lp.width = if (open) expandedW else collapsedW
            railBox.layoutParams = lp
            railBox.setBackgroundColor(BG)
            railBox.elevation = if (open) px(12f).toFloat() else 0f
            content.animate().alpha(if (open) 0.45f else 1f).setDuration(150).start()   // лента притухает, как в YouTube на ТВ
        }
        val cur = stack.lastOrNull()
        fun paint(v: LinearLayout, selected: Boolean) {
            val f = v.hasFocus() || v.isFocused
            v.background = if (f) focusBg(24f) else null
            halo(v, f, 10f)
            val col = if (f || selected) Color.WHITE else 0xFFAAAAAA.toInt()
            (v.findViewWithTag<ImageView>("icon"))?.setColorFilter(col)
            (v.findViewWithTag<TextView>("label"))?.apply { setTextColor(col); visibility = if (railOpen) View.VISIBLE else View.GONE
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT }
        }
        for ((p, v) in railItems) paint(v, cur != null && sameSection(p, cur))
        (rail.getChildAt(rail.childCount - 1) as? LinearLayout)?.let { paint(it, cur == Page.Settings) }
        rail.getChildAt(0)?.findViewWithTag<View>("label")?.visibility = if (railOpen) View.VISIBLE else View.GONE
    }

    private fun sameSection(a: Page, b: Page): Boolean = when {
        a is Page.Dest && b is Page.Dest -> a.id == b.id
        else -> a::class == b::class
    }

    private fun focusRail() {
        unlockRail()
        val cur = stack.firstOrNull() ?: Page.Home
        (railItems.firstOrNull { sameSection(it.first, cur) }?.second ?: railItems.first().second).requestFocus()
    }

    private fun focusContent(tries: Int = 30) {
        list.postDelayed({
            if (isFinishing) return@postDelayed
            // как YouTube на ТВ: сначала первый ролик, а не строка чипов
            val kids = (0 until list.childCount).map { list.getChildAt(it) }
            val f = kids.filter { (it as? ViewGroup)?.getChildAt(0)?.tag != "chips" }.firstNotNullOfOrNull { firstFocusable(it) }
                ?: if (tries == 0) kids.firstNotNullOfOrNull { firstFocusable(it) } else null   // ролики ещё не разложены — ждём их
            if (f != null) { f.requestFocus(); keepFocus(8); unlockRail() } else if (tries > 0) focusContent(tries - 1) else unlockRail()
        }, 80)
    }

    /** Ряды ниже ещё догружаются и перерисовываются — если фокус при этом потерялся, вернуть на первый ролик. */
    private fun keepFocus(n: Int) {
        if (n <= 0) return
        list.postDelayed({
            if (isFinishing) return@postDelayed
            if (currentFocus == null || currentFocus === list) focusContent(10) else keepFocus(n - 1)
        }, 500)
    }

    /** после смены вкладки/чипа фокус остаётся на нём */
    // ---------- ореол выбранного элемента — как в лаунчере (цвет меняется в Настройках) ----------
    private val GLOWS = listOf(0xFFFF1744.toInt() to "Красный", 0xFFFF4081.toInt() to "Розовый", 0xFFFF9100.toInt() to "Оранжевый",
        0xFFFFD600.toInt() to "Жёлтый", 0xFF00E676.toInt() to "Зелёный", 0xFF00E5FF.toInt() to "Бирюзовый", 0xFF2979FF.toInt() to "Синий",
        0xFFD500F9.toInt() to "Фиолетовый", 0xFFFFFFFF.toInt() to "Белый")
    private var accent = 0xFFFF1744.toInt()
    private fun loadAccent() { accent = getSharedPreferences("settings", MODE_PRIVATE).getInt("tv_glow", 0xFFFF1744.toInt()) }
    private fun alpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 255) * (1 - t) + ((b shr s) and 255) * t).toInt()
        return Color.rgb(ch(16), ch(8), ch(0))
    }
    /** фон кнопки в фокусе: подкрашен цветом ореола + яркая рамка */
    private fun focusBg(radius: Float, oval: Boolean = false) = GradientDrawable().apply {
        if (oval) shape = GradientDrawable.OVAL else cornerRadius = px(radius).toFloat()
        setColor(blend(CHIP, accent, 0.38f)); setStroke(px(2.5f), accent) }
    /** рамка + мягкое свечение внутри (для обложек) */
    private fun ring(radius: Float, oval: Boolean = false): android.graphics.drawable.Drawable {
        fun g(w: Float, c: Int) = GradientDrawable().apply { if (oval) shape = GradientDrawable.OVAL else cornerRadius = px(radius).toFloat(); setColor(0); setStroke(px(w), c) }
        return android.graphics.drawable.LayerDrawable(arrayOf(g(12f, alpha(accent, 0x30)), g(7f, alpha(accent, 0x55)), g(3f, accent)))
    }
    /** свечение снаружи — цветная тень (Android 9+) */
    private fun halo(v: View, on: Boolean, elev: Float = 16f) {
        if (android.os.Build.VERSION.SDK_INT >= 28) { v.outlineSpotShadowColor = accent; v.outlineAmbientShadowColor = accent }
        v.elevation = if (on) px(elev).toFloat() else 0f
    }

    private fun View.nohl(): View { if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false; return this }

    /** «2 months ago» (NewPipe) → «2 месяца назад», как в русском YouTube */
    private fun ru(t: String): String = Regex("(\\d+) (second|minute|hour|day|week|month|year)s? ago").replace(t) { m ->
        val n = m.groupValues[1].toInt()
        val f = when (m.groupValues[2]) { "second" -> arrayOf("секунду", "секунды", "секунд"); "minute" -> arrayOf("минуту", "минуты", "минут")
            "hour" -> arrayOf("час", "часа", "часов"); "day" -> arrayOf("день", "дня", "дней"); "week" -> arrayOf("неделю", "недели", "недель")
            "month" -> arrayOf("месяц", "месяца", "месяцев"); else -> arrayOf("год", "года", "лет") }
        val w = if (n % 10 == 1 && n % 100 != 11) f[0] else if (n % 10 in 2..4 && n % 100 !in 12..14) f[1] else f[2]
        "$n $w назад"
    }.replace(Regex("([\\d.,]+[KMB]?) views")) { "${it.groupValues[1]} просмотров" }
        .replace(Regex("(\\d{4})-(\\d{2})-(\\d{2})T[\\d:.]+(Z|[+-]\\d{2}:?\\d{2})?")) { m -> isoAgo(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }

    /** «2026-05-26T10:51:35-07:00» → «6 месяцев назад» */
    private fun isoAgo(y: Int, mo: Int, d: Int): String {
        val c = java.util.Calendar.getInstance().apply { set(y, mo - 1, d, 12, 0, 0) }
        val days = ((System.currentTimeMillis() - c.timeInMillis) / 86_400_000L).toInt()
        fun pl(n: Int, a: String, b: String, cc: String) = "$n " + (if (n % 10 == 1 && n % 100 != 11) a else if (n % 10 in 2..4 && n % 100 !in 12..14) b else cc) + " назад"
        return when {
            days < 1 -> "сегодня"
            days < 7 -> pl(days, "день", "дня", "дней")
            days < 30 -> pl(days / 7, "неделю", "недели", "недель")
            days < 365 -> pl(days / 30, "месяц", "месяца", "месяцев")
            else -> pl(days / 365, "год", "года", "лет")
        }
    }

    private fun focusChip(pos: Int, idx: Int, tries: Int = 12) {
        list.postDelayed({
            val v = list.findViewHolderForAdapterPosition(pos)?.itemView as? ViewGroup
            val row = v?.let { firstFocusable(it)?.parent as? ViewGroup }
            val c = row?.getChildAt(idx)
            if (c != null) c.requestFocus() else if (tries > 0) focusChip(pos, idx, tries - 1)
        }, 80)
    }

    private fun firstFocusable(v: View): View? {
        if (v.isFocusable && v.visibility == View.VISIBLE && v !is RecyclerView && v.tag != "rowTitle") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) firstFocusable(v.getChildAt(i))?.let { return it }
        return null
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN && e.keyCode == KeyEvent.KEYCODE_BACK) {
            when {
                railFocused() -> finish()
                stack.size > 1 -> { saved.remove(stack.removeAt(stack.lastIndex)); if (!restore(stack.last())) show(stack.last(), focus = true) }
                else -> focusRail()
            }
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_BACK) return true
        // ← у края ленты: в меню, на текущий раздел (как в YouTube на ТВ)
        if (e.action == KeyEvent.ACTION_DOWN && e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && !railFocused()) {
            val nf = currentFocus?.focusSearch(View.FOCUS_LEFT)
            var p: View? = nf; var inRail = false
            while (p != null) { if (p === rail) { inRail = true; break }; p = p.parent as? View }
            if (nf == null || inRail) { focusRail(); return true }
        }
        return super.dispatchKeyEvent(e)
    }

    // ---------------- страницы ----------------

    /** сохранённое состояние страницы — после «Все ›» назад возвращаемся туда же, без перезагрузки */
    private class Saved(val rows: List<Row>, val more: (() -> List<Row>)?, val pos: Int, val off: Int, val focusRow: Int, val focusCol: Int, val time: Long)
    private val saved = java.util.IdentityHashMap<Page, Saved>()

    private fun saveCurrent() {
        val cur = stack.lastOrNull() ?: return
        if (rows.any { it is Row.Loading }) return
        val lm = list.layoutManager as LinearLayoutManager
        val pos = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
        val off = lm.findViewByPosition(pos)?.top ?: 0
        val f = currentFocus
        val fr = f?.let { list.findContainingViewHolder(it)?.bindingAdapterPosition } ?: -1
        // номер карточки внутри горизонтального ряда
        var col = -1; var v: View? = f
        while (v != null && v !== list) { val pp = v.parent as? View; if (pp is RecyclerView && pp !== list) { col = pp.getChildAdapterPosition(v); break }; v = pp }
        saved[cur] = Saved(rows, more, pos, off, fr, col, System.currentTimeMillis())
    }

    private fun restore(p: Page): Boolean {
        val s = saved[p] ?: return false
        if (System.currentTimeMillis() - s.time > 15 * 60_000L) { saved.remove(p); return false }
        token++
        rows = s.rows; more = s.more; loadingMore = false
        adapter.notifyDataSetChanged()
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(s.pos, s.off)
        syncRail()
        val fr = s.focusRow
        if (fr >= 0) list.postDelayed({
            val item = list.findViewHolderForAdapterPosition(fr)?.itemView as? ViewGroup
            val inner = item?.let { findInnerRv(it) }
            if (inner != null && s.focusCol >= 0) {
                inner.scrollToPosition(s.focusCol)
                inner.postDelayed({ (inner.findViewHolderForAdapterPosition(s.focusCol)?.itemView?.let { firstFocusable(it) } ?: firstFocusable(item))?.requestFocus() }, 60)
            } else (item?.let { firstFocusable(it) })?.requestFocus() ?: focusContent()
        }, 80) else focusContent()
        return true
    }

    private fun findInnerRv(v: View): RecyclerView? {
        if (v is RecyclerView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findInnerRv(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun go(p: Page) { saveCurrent(); stack += p; show(p, focus = false) }

    private fun show(p: Page, focus: Boolean) {
        val my = ++token
        more = null
        set(listOf(Row.Loading))
        syncRail()
        fun load(f: () -> List<Row>) = Thread {
            val r = runCatching { f() }
            ui.post {
                if (my != token || isFinishing) return@post
                r.onSuccess { l -> set(l.ifEmpty { listOf(Row.Empty("Здесь пока ничего нет")) })
                    if (focus || firstLoad || stack.size > 1 || !railFocused()) { if (p is Page.Channel) focusChip(1, 0) else focusContent() }; firstLoad = false }
                    .onFailure { e -> set(listOf(Row.Empty("Не загрузилось: ${e.message}"))); unlockRail() }
            }
        }.start()
        when (p) {
            Page.Home -> load { homeRows(null) }
            Page.Search -> { set(listOf(Row.Custom { searchPanel() })); if (focus) focusContent() }
            Page.Subs -> load { subsRows() }
            Page.Library -> load { libraryRows() }
            is Page.Dest -> load { destRows(p) }
            Page.Anime -> load { animeRows() }
            is Page.Channel -> load { channelRows(p.url, 0) }
            is Page.Playlist -> load { playlistRows(p.id) }
            is Page.All -> load { allRows(p) }
            Page.Settings -> load { settingsRows() }
        }
    }

    private fun set(l: List<Row>) { rows = l; adapter.notifyDataSetChanged(); list.scrollToPosition(0) }

    private fun loadMore() {
        val m = more ?: return
        if (loadingMore) return
        loadingMore = true
        val my = token
        Thread {
            val r = runCatching { m() }.getOrDefault(emptyList())
            ui.post {
                loadingMore = false
                if (my != token) return@post
                if (r.isEmpty()) { more = null; return@post }
                val from = rows.size
                rows = rows + r
                adapter.notifyItemRangeInserted(from, r.size)
            }
        }.start()
    }

    private fun noShorts(l: List<YouTube.Vid>) = l.filter { "/shorts/" !in it.url }
    private fun vids(l: List<YouTube.Vid>) = noShorts(l).map { Card.V(it) as Card }

    /** ролики рядами по n (сетка без заголовков, как вкладки канала на ТВ) */
    private fun grid(l: List<Card>, title: String? = null) = l.chunked(4).mapIndexed { i, c -> Row.Cards(if (i == 0) title else null, c, grid = true) as Row }

    /** «Все ›»: раздел целиком сеткой, с подгрузкой */
    private fun allRows(p: Page.All): List<Row> {
        val m = p.more
        more = if (m == null) null else ({ m().takeIf { it.isNotEmpty() }?.let { grid(it) } ?: emptyList() })
        return grid(p.cards, p.title)
    }

    // Главная: чипы · Продолжить просмотр · Рекомендации · Новое из подписок
    private var homeChips: List<YtChannel.Chip> = emptyList()
    private fun homeRows(chip: YtChannel.Chip?): List<Row> {
        val out = ArrayList<Row>()
        val page = if (chip == null) YtChannel.home() else YtChannel.homeMore(chip.token)
        if (chip == null) homeChips = page.chips
        // первый чип — «Все» (лента «Главной»); у аккаунта YouTube его в списке может не быть
        val chips = if (homeChips.isEmpty() || homeChips.first().text in setOf("Все", "All")) homeChips
            else listOf(YtChannel.Chip("Все", "", false)) + homeChips
        if (chips.isNotEmpty()) out += Row.Chips(chips.map { c ->
            Chip(c.text, if (chip == null) c === chips.first() else c.text == chip.text) {
                val my = ++token; set(listOf(Row.Loading))
                Thread { val r = runCatching { homeRows(if (c === chips.first()) null else c) }
                    ui.post { if (my == token) r.onSuccess { set(it); focusChip(0, chips.indexOf(c)) } } }.start()
            }
        })
        if (chip == null) {
            continueRow()?.let { out += it }
        }
        val rec = vids(page.items.mapNotNull { (it as? YtChannel.Item.Video)?.v })
        var recNx = page.next
        val recMore: () -> List<Card> = { recNx?.let { t -> val p2 = YtChannel.homeMore(t); recNx = p2.next; vids(p2.items.mapNotNull { (it as? YtChannel.Item.Video)?.v }) } ?: emptyList() }
        rec.chunked(10).forEachIndexed { i, c -> out += if (i == 0) Row.Cards(if (chip == null) "Рекомендации" else chip.text, c, more = recMore, allCards = rec)
            else Row.Cards(null, c) }
        if (chip == null) subsFeed().takeIf { it.isNotEmpty() }?.let { out += Row.Cards("Новое из подписок", vids(it).take(20), allCards = vids(it)) }
        if (chip == null && rec.isEmpty()) out += guestRows()
        // дальше лента подгружается рядами
        var nx = page.next
        more = { nx?.let { t -> val p = YtChannel.homeMore(t); nx = p.next
            vids(p.items.mapNotNull { (it as? YtChannel.Item.Video)?.v }).chunked(10).map { Row.Cards(null, it) } } ?: emptyList() }
        return out
    }

    /** без входа YouTube не отдаёт рекомендации — как YouTube на ТВ у гостя: популярное и полки разделов */
    private fun guestRows(): List<Row> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            val tr = pool.submit<List<YouTube.Vid>> { runCatching { YouTube.trending() }.getOrDefault(emptyList()) }
            val ds = listOf(MUSIC, GAMING, LIVE).map { id -> pool.submit<List<Row>> { runCatching {
                YtChannel.destination(id).items.filterIsInstance<YtChannel.Item.Shelf>().take(2)
                    .mapNotNull { sh -> shelfCards(sh.items).takeIf { it.size >= 3 }?.let { Row.Cards(sh.title.ifBlank { null }, it) } } }.getOrDefault(emptyList()) } }
            val out = ArrayList<Row>()
            runCatching { tr.get(25, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull()?.let { l -> vids(l).takeIf { it.isNotEmpty() }?.let { out += Row.Cards("Популярное", it.take(20), allCards = it) } }
            ds.forEach { f -> out += runCatching { f.get(25, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(emptyList()) }
            // без повторов: один ролик — в одном ряду
            val seen = HashSet<String>()
            return out.mapNotNull { r -> (r as? Row.Cards)?.let { c ->
                val k = c.cards.filter { x -> when (x) { is Card.V -> seen.add(Repo.bare(x.v.url)); is Card.P -> seen.add(x.id); is Card.C -> seen.add(x.url); is Card.A -> true } }
                if (k.size >= 3) Row.Cards(c.title, k) else null } }
        } finally { pool.shutdownNow() }
    }

    private fun continueRow(): Row? {
        val l: List<YouTube.Vid> = if (YtAccount.signedIn()) runCatching { YtAccount.historyPage(null).items.filter { it.progress in 3..95 } }.getOrDefault(emptyList())
        else Repo.recent.toList().filter { YouTube.isYoutube(it.uri) }.mapNotNull { r ->
            val p = Repo.progress[r.uri] ?: return@mapNotNull null
            if (p.watched || p.position < 5000 || p.duration <= 0) return@mapNotNull null
            YouTube.Vid(r.uri, r.name, "", "", thumbOf(r.uri), p.duration / 1000, -1, r.time, "", progress = (p.position * 100 / p.duration).toInt())
        }
        return vids(l).takeIf { it.isNotEmpty() }?.let { Row.Cards("Продолжить просмотр", it.take(15), allCards = it) }
    }

    private fun subsFeed(): List<YouTube.Vid> =
        (if (YtAccount.signedIn()) runCatching { YtAccount.subsFeed() }.getOrDefault(emptyList()) else emptyList())
            .ifEmpty { YtStore.cachedFeed(this).ifEmpty { runCatching { YouTube.feed(YtStore.subs(this).take(15).map { it.url }) }.getOrDefault(emptyList()) } }

    private fun subsRows(): List<Row> {
        val out = ArrayList<Row>()
        val chans = (if (YtAccount.signedIn()) runCatching { YtAccount.channels() }.getOrDefault(emptyList()) else emptyList()).ifEmpty { YtStore.subs(this) }
        if (chans.isNotEmpty()) out += Row.Cards("Каналы", chans.map { Card.C(it.url, it.name, it.avatar) })   // «Все ›» — все каналы сеткой
        val feed = vids(subsFeed())
        if (feed.isEmpty() && chans.isEmpty()) return listOf(Row.Empty("Подписок пока нет. Подпишитесь на каналы — их новые ролики будут здесь."))
        feed.chunked(10).forEachIndexed { i, c -> out += if (i == 0) Row.Cards("Новое", c, allCards = feed) else Row.Cards(null, c) }
        return out
    }

    private fun libraryRows(): List<Row> {
        val out = ArrayList<Row>()
        val signed = YtAccount.signedIn()
        val hist = if (signed) runCatching { YtAccount.historyPage(null).items }.getOrDefault(emptyList())
            else Repo.recent.toList().filter { YouTube.isYoutube(it.uri) }.take(30).map { r -> YouTube.Vid(r.uri, r.name, "", "", thumbOf(r.uri), -1, -1, r.time, "") }
        if (hist.isNotEmpty()) {
            var hn: String? = if (signed) runCatching { YtAccount.historyPage(null).next }.getOrNull() else null
            out += Row.Cards("История", vids(hist).take(30), allCards = vids(hist),
                more = { hn?.let { t -> val pg = YtAccount.historyPage(t); hn = pg.next; vids(pg.items) } ?: emptyList() })
        }
        val later = YtStore.later(this)
        if (later.isNotEmpty()) out += Row.Cards("Смотреть позже", vids(later).take(30), allCards = vids(later))
        if (signed) runCatching { YtAccount.playlist("LL") }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { out += Row.Cards("Понравившиеся", vids(it).take(30), allCards = vids(it)) }
        val pls = ArrayList<Card>()
        if (signed) runCatching { YtAccount.playlists() }.getOrDefault(emptyList()).forEach { p ->
            if (!p.url.contains("list=LL") && !p.url.contains("list=WL")) pls += Card.P(YtPlaylist.idOf(p.url), p.name, p.avatar, if (p.subs > 0) "${p.subs}" else "", "Плейлист", own = true) }
        // ＋ Создать плейлист — первой плиткой, как в YouTube
        if (signed) out += Row.Cards("Плейлисты", listOf(Card.A(R.drawable.ic_add, "Создать плейлист") { createPlaylist() }) + pls)
        if (out.isEmpty()) out += Row.Empty(if (signed) "Библиотека пуста" else "Войдите в аккаунт YouTube (⚙ Настройки → Аккаунт) — здесь будут история, «Смотреть позже», понравившиеся и плейлисты.")
        return out
    }

    private fun shelfCards(items: List<YtChannel.Item>): List<Card> = items.mapNotNull {
        when (it) {
            is YtChannel.Item.Video -> if ("/shorts/" in it.v.url) null else Card.V(it.v)
            is YtChannel.Item.Featured -> Card.V(it.v)
            is YtChannel.Item.Playlist -> Card.P(it.id, it.title, it.thumb, it.count, it.line1)
            else -> null
        }
    }

    private fun destRows(p: Page.Dest): List<Row> {
        val page = YtChannel.destination(p.id)
        val out = ArrayList<Row>()
        val loose = ArrayList<Card>()
        page.items.forEach { it ->
            if (it is YtChannel.Item.Shelf) shelfCards(it.items).takeIf { c -> c.isNotEmpty() }?.let { c -> out += Row.Cards(it.title.ifBlank { null }, c) }
            else shelfCards(listOf(it)).firstOrNull()?.let { c -> loose += c }
        }
        if (loose.isNotEmpty()) loose.chunked(10).forEach { out += Row.Cards(null, it) }
        if (out.isEmpty()) {
            // раздел не ответил — поиск по теме
            val (feed, _) = YouTube.search(p.title)
            return listOf(Row.Cards(p.title, vids(feed.filterIsInstance<YouTube.Vid>())))
        }
        return out
    }

    private fun animeRows(): List<Row> {
        val qs = listOf("Аниме" to "аниме", "Аниме на русском" to "аниме на русском серия", "Мультфильмы" to "мультфильм полностью",
            "Мультсериалы" to "мультсериал все серии", "Аниме-фильмы" to "аниме фильм на русском")
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        val res = try { qs.map { (t, q) -> t to pool.submit<List<Any>> { runCatching { YouTube.search(q).first }.getOrDefault(emptyList()) } }
            .map { (t, f) -> t to runCatching { f.get(25, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(emptyList()) } } finally { pool.shutdown() }
        val seen = HashSet<String>()
        return res.mapNotNull { (t, l) ->
            val cards = l.mapNotNull { x -> when (x) {
                is YouTube.Vid -> if ("/shorts/" in x.url || !seen.add(x.url)) null else Card.V(x)
                is YouTube.Chan -> if (x.url.contains("list=")) Card.P(YtPlaylist.idOf(x.url), x.name, x.avatar, if (x.subs > 0) "${x.subs}" else "", "Плейлист") else null
                else -> null } }
            cards.takeIf { it.isNotEmpty() }?.let { Row.Cards(t, it) }
        }
    }

    // ---------------- канал ----------------

    private var chanOpened: YtChannel.Opened? = null
    private var chanTab = 0
    private fun chanTabs() = chanOpened?.tabs.orEmpty().filter { it.kind in setOf(YtChannel.Kind.HOME, YtChannel.Kind.VIDEOS, YtChannel.Kind.LIVE, YtChannel.Kind.PLAYLISTS) }

    private fun channelRows(url: String, tabIdx: Int): List<Row> {
        val o = chanOpened?.takeIf { stack.lastOrNull().let { it is Page.Channel && it.url == url } && tabIdx > 0 } ?: YtChannel.open(url).also { chanOpened = it }
        chanTab = tabIdx
        val tabs = chanTabs()
        val out = ArrayList<Row>()
        out += Row.Custom { channelHeader(o.header) }
        out += Row.Chips(tabs.mapIndexed { i, t -> Chip(t.title, i == tabIdx) {
            val my = ++token
            rows = rows.take(2) + Row.Loading; adapter.notifyDataSetChanged(); focusChip(1, i)
            Thread { val r = runCatching { channelRows(url, i) }; ui.post { if (my == token) r.onSuccess { l -> rows = l; adapter.notifyDataSetChanged(); focusChip(1, i) } } }.start()
        } })
        val t = tabs.getOrNull(tabIdx)
        val page = if (t == null || t.kind == YtChannel.Kind.HOME) o.home else YtChannel.tab(o.header.id, t)
        if (t == null || t.kind == YtChannel.Kind.HOME) {
            page.items.forEach { it ->
                when (it) {
                    is YtChannel.Item.Featured -> out += Row.Cards(null, listOf(Card.V(it.v)))
                    is YtChannel.Item.Shelf -> shelfCards(it.items).takeIf { c -> c.isNotEmpty() }?.let { c -> out += Row.Cards(it.title.ifBlank { null }, c) }
                    else -> {}
                }
            }
        } else out += grid(shelfCards(page.items))
        var nx = page.next
        val kind = t?.kind ?: YtChannel.Kind.HOME
        more = if (kind == YtChannel.Kind.HOME) null else ({ nx?.let { tk -> val p = YtChannel.more(tk, kind); nx = p.next; grid(shelfCards(p.items)) } ?: emptyList() })
        return out
    }

    private fun channelHeader(h: YtChannel.Header): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(24f), 0, px(24f), px(8f)) }
        if (!h.banner.isNullOrBlank()) {
            val b = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = round(12f); setBackgroundColor(CHIP) }
            ImageLoader.load(b, h.banner)
            box.addView(b, LinearLayout.LayoutParams(-1, (contentW - px(48f)) / 6))
        }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(20f), 0, px(8f)) }
        val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = circle(); setBackgroundColor(CHIP) }
        ImageLoader.load(av, h.avatar)
        row.addView(av, LinearLayout.LayoutParams(px(96f), px(96f)).apply { marginEnd = px(24f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(h.name, 30f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        col.addView(tv(listOf(h.handle, h.subs, h.videos).filter { it.isNotBlank() }.joinToString("  •  "), 16f, GRAY), LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(6f) })
        if (h.description.isNotBlank()) col.addView(tv(h.description.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty(), 15f, GRAY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val url = "https://www.youtube.com/channel/${h.id}"
        val subbed = YtStore.subscribed(this, url)
        val sub = pill(if (subbed) "Вы подписаны" else "Подписаться", !subbed) {
            if (YtStore.subscribed(this, url)) YtStore.unsubscribe(this, url) else YtStore.subscribe(this, YouTube.Chan(url, h.name, h.avatar))
            val now = YtStore.subscribed(this, url)
            (it as TextView).text = if (now) "Вы подписаны" else "Подписаться"; stylePill(it, !now, it.hasFocus())
            if (YtAccount.signedIn()) Thread { runCatching { if (now) YtAccount.subscribe(h.id) else YtAccount.unsubscribe(h.id) } }.start()
        }
        row.addView(sub, LinearLayout.LayoutParams(-2, px(44f)))
        box.addView(row)
        return box
    }

    // ---------------- плейлист ----------------

    private fun playlistRows(id: String): List<Row> {
        val o = YtPlaylist.open(id)
        plId = id; plEditable = o.editable
        val all = noShorts(o.items)
        val out = ArrayList<Row>()
        out += Row.Custom { playlistHeader(o.header, all) }
        out += grid(all.map { Card.V(it) })
        var nx = o.next
        more = { nx?.let { t -> val (l, n) = YtPlaylist.more(t); nx = n; grid(vids(l)) } ?: emptyList() }
        return out
    }

    private fun playlistHeader(h: YtPlaylist.Header, all: List<YouTube.Vid>): View {
        val row = LinearLayout(this).apply { setPadding(px(24f), px(8f), px(24f), px(20f)); gravity = Gravity.CENTER_VERTICAL }
        val w = px(360f)
        val cover = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = round(12f); setBackgroundColor(CHIP) }
        ImageLoader.load(cover, h.cover)
        row.addView(cover, LinearLayout.LayoutParams(w, w * 9 / 16).apply { marginEnd = px(28f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(h.title, 30f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        if (h.owner.isNotBlank()) col.addView(tv(h.owner, 17f, medium = true), LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(8f) })
        if (h.stats.isNotBlank()) col.addView(tv(h.stats, 15f, GRAY), LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(6f) })
        val btns = LinearLayout(this).apply { setPadding(0, px(18f), 0, 0) }
        btns.addView(pill("▶  Воспроизвести все", true) { if (all.isNotEmpty()) PlayerActivity.open(this, all.take(300).map { it.url }, all.take(300).map { it.title }, 0, listTitle = h.title) },
            LinearLayout.LayoutParams(-2, px(44f)).apply { marginEnd = px(12f) })
        if (h.ownerUrl.isNotBlank()) btns.addView(pill("Канал автора", false) { go(Page.Channel(h.ownerUrl)) }, LinearLayout.LayoutParams(-2, px(44f)).apply { marginEnd = px(12f) })
        if (plEditable && h.id != "LL" && h.id != "WL") btns.addView(pill("Удалить плейлист", false) { deletePlaylist(h.id, h.title) }, LinearLayout.LayoutParams(-2, px(44f)))
        col.addView(btns)
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    // ---------------- поиск: своя клавиатура + голос + подсказки ----------------

    private var query = StringBuilder()
    private var kbLang = 0   // 0 — русская, 1 — латиница, 2 — цифры
    private val KEY = 46f
    private var queryView: TextView? = null
    private var sugBox: LinearLayout? = null
    private var resBox: LinearLayout? = null
    private val sugRun = Runnable { fetchSuggest() }

    private fun searchPanel(): View {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        val root = LinearLayout(this).apply { setPadding(px(24f), 0, px(24f), 0) }
        outer.addView(root)
        val kb = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        queryView = tv(if (query.isEmpty()) "Поиск" else query.toString(), 22f, if (query.isEmpty()) GRAY else Color.WHITE).apply {
            setPadding(px(16f), px(10f), px(16f), px(10f)); maxLines = 1; ellipsize = TextUtils.TruncateAt.START
            background = GradientDrawable().apply { setColor(CHIP); cornerRadius = px(8f).toFloat() } }
        kb.addView(queryView, LinearLayout.LayoutParams(12 * (px(KEY) + px(4f)) - px(4f), -2).apply { bottomMargin = px(14f) })
        val keys = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kb.addView(keys)
        fun paintKeys() {
            keys.removeAllViews()
            // классическая раскладка: ЙЦУКЕН / QWERTY, ряды по центру, как на обычной клавиатуре
            val lines = when (kbLang) {
                0 -> listOf("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбюё")
                1 -> listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
                else -> listOf("1234567890", "-/:;()&@\"", ".,?!'#%*+=")
            }
            val kw = px(KEY); val gap = px(4f)
            lines.forEach { line ->
                val r = LinearLayout(this).apply { setPadding((12 - line.length) * (kw + gap) / 2, 0, 0, 0) }
                line.forEach { ch -> r.addView(key(ch.toString(), 0f) { type(ch.toString()) }, LinearLayout.LayoutParams(kw, px(50f)).apply { marginEnd = gap; bottomMargin = gap }) }
                keys.addView(r)
            }
            val r = LinearLayout(this)
            r.addView(key("␣ Пробел", 0f) { type(" ") }, LinearLayout.LayoutParams(px(150f), px(52f)).apply { marginEnd = px(4f) })
            r.addView(key("⌫", 0f) { if (query.isNotEmpty()) { query.setLength(query.length - 1); onQuery() } }, LinearLayout.LayoutParams(px(72f), px(52f)).apply { marginEnd = px(4f) })
            r.addView(key("Очистить", 0f) { query.setLength(0); onQuery() }, LinearLayout.LayoutParams(px(116f), px(52f)).apply { marginEnd = px(4f) })
            keys.addView(r, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4f) })
            val r2 = LinearLayout(this)
            r2.addView(key(if (kbLang == 0) "EN" else "РУС", 0f) { kbLang = if (kbLang == 0) 1 else 0; paintKeys() }, LinearLayout.LayoutParams(px(96f), px(52f)).apply { marginEnd = px(4f) })
            r2.addView(key("123", 0f) { kbLang = if (kbLang == 2) 0 else 2; paintKeys() }, LinearLayout.LayoutParams(px(96f), px(52f)).apply { marginEnd = px(4f) })
            r2.addView(key("🎤", 0f) { Voice.listen(this, "Что найти на YouTube?") { q -> query.setLength(0); query.append(q); onQuery(); search(q) } },
                LinearLayout.LayoutParams(px(96f), px(52f)).apply { marginEnd = px(4f) })
            r2.addView(key("Найти", 0f) { if (query.isNotBlank()) search(query.toString()) }, LinearLayout.LayoutParams(px(106f), px(52f)))
            keys.addView(r2, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4f) })
        }
        paintKeys()
        root.addView(kb)
        // справа: подсказки, ниже — результаты рядами
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(32f), 0, 0, 0) }
        sugBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        resBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(sugBox)
        root.addView(right, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(resBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(20f) })
        if (query.isNotEmpty()) ui.post { fetchSuggest() }
        return outer
    }

    private fun key(label: String, size: Float, click: () -> Unit) = tv(label, if (label.length <= 2) 20f else 15f, Color.WHITE, medium = true).apply {
        gravity = Gravity.CENTER; isFocusable = true; isClickable = true; nohl()
        background = GradientDrawable().apply { setColor(0x14FFFFFF); cornerRadius = px(8f).toFloat() }
        setOnFocusChangeListener { v, f -> v.background = if (f) focusBg(8f) else GradientDrawable().apply { setColor(0x14FFFFFF); cornerRadius = px(8f).toFloat() }
            halo(v, f, 10f); v.animate().scaleX(if (f) 1.08f else 1f).scaleY(if (f) 1.08f else 1f).setDuration(90).start() }
        setOnClickListener { click() }
    }

    private fun type(s: String) { query.append(s); onQuery() }

    private fun onQuery() {
        queryView?.apply { text = if (query.isEmpty()) "Поиск" else query.toString(); setTextColor(if (query.isEmpty()) GRAY else Color.WHITE) }
        ui.removeCallbacks(sugRun); ui.postDelayed(sugRun, 300)
    }

    private fun fetchSuggest() {
        val q = query.toString().trim()
        val box = sugBox ?: return
        if (q.length < 1) { box.removeAllViews(); return }
        Thread {
            val l = runCatching { YouTube.suggest(q) }.getOrDefault(emptyList()).take(7)
            ui.post {
                if (query.toString().trim() != q) return@post
                box.removeAllViews()
                l.forEach { s ->
                    box.addView(LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; nohl(); setPadding(px(14f), px(8f), px(14f), px(8f))
                        addView(ImageView(this@YtTvActivity).apply { setImageResource(R.drawable.ic_search); setColorFilter(GRAY); tag = "icon" }, LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginEnd = px(14f) })
                        addView(tv(s, 18f).apply { tag = "label"; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                        setOnFocusChangeListener { v, f -> v.background = if (f) focusBg(8f) else null; halo(v, f, 10f)
                            v.findViewWithTag<TextView>("label").setTextColor(WHITE); v.findViewWithTag<ImageView>("icon").setColorFilter(if (f) Color.WHITE else GRAY) }
                        setOnClickListener { query.setLength(0); query.append(s); queryView?.text = s; search(s) }
                    }, LinearLayout.LayoutParams(-1, -2))
                }
            }
        }.start()
    }

    private fun search(q: String) {
        val box = resBox ?: return
        sugBox?.removeAllViews()
        box.removeAllViews()
        box.addView(ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) }, LinearLayout.LayoutParams(px(40f), px(40f)).apply { topMargin = px(24f) })
        Thread {
            val r = runCatching { YouTube.search(q) }
            ui.post {
                box.removeAllViews()
                r.onSuccess { (feed, chans) ->
                    val vv = vids(feed.filterIsInstance<YouTube.Vid>())
                    val pls = feed.filterIsInstance<YouTube.Chan>().filter { it.url.contains("list=") }
                        .map { Card.P(YtPlaylist.idOf(it.url), it.name, it.avatar, if (it.subs > 0) "${it.subs}" else "", "Плейлист") }
                    val cc = chans.filter { !it.url.contains("list=") }.map { Card.C(it.url, it.name, it.avatar, if (it.subs > 0) Num.short(it.subs) + " подписчиков" else "") }
                    for ((t, l) in listOf("Видео" to vv, "Каналы" to cc, "Плейлисты" to pls)) if (l.isNotEmpty())
                        box.addView(cardsRow(t, l.take(20), onAll = if (l.size >= 4) ({ go(Page.All("$t: $q", l, null)) }) else null))
                    if (vv.isEmpty() && cc.isEmpty() && pls.isEmpty()) box.addView(tv("Ничего не нашлось", 18f, GRAY))
                    box.post { firstFocusable(box)?.requestFocus() }
                }.onFailure { e -> box.addView(tv("Не удалось: ${e.message}", 16f, GRAY)) }
            }
        }.start()
    }

    // ---------------- карточки ----------------

    private fun round(r: Float) = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, px(r).toFloat()) } }
    private fun circle() = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
    private fun tv(text: CharSequence, size: Float, color: Int = WHITE, bold: Boolean = false, medium: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        typeface = when { bold -> Typeface.DEFAULT_BOLD; medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL); else -> Typeface.DEFAULT }
    }
    private fun stylePill(v: TextView, primary: Boolean, focused: Boolean) {
        v.setTextColor(if (focused || !primary) Color.WHITE else Color.BLACK)
        v.background = if (focused) focusBg(22f) else GradientDrawable().apply { setColor(if (primary) 0xFFE6E6E6.toInt() else CHIP); cornerRadius = px(22f).toFloat() }
        halo(v, focused, 12f)
        v.scaleX = if (focused) 1.06f else 1f; v.scaleY = v.scaleX
    }
    private fun pill(label: String, primary: Boolean, click: (View) -> Unit) = tv(label, 16f, medium = true).apply {
        gravity = Gravity.CENTER; isFocusable = true; isClickable = true; nohl(); setPadding(px(24f), 0, px(24f), 0)
        stylePill(this, primary, false)
        setOnFocusChangeListener { v, f -> stylePill(v as TextView, primary, f) }
        setOnClickListener { click(it) }
    }
    private fun thumbOf(u: String) = YouTube.videoId(u)?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" }
    private fun durText(sec: Long): String {
        if (sec <= 0) return ""
        val h = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** фокус на карточке: чуть крупнее, белая рамка — как в YouTube на ТВ */
    private fun focusFx(target: View, frame: View, round: Float) {
        target.setOnFocusChangeListener { _, f ->
            frame.animate().scaleX(if (f) 1.07f else 1f).scaleY(if (f) 1.07f else 1f).setDuration(120).start()
            if (android.os.Build.VERSION.SDK_INT >= 23) frame.foreground = if (f) ring(round) else null
            halo(frame, f, 18f)
        }
    }

    private fun cardView(c: Card, row: List<Card>, w: Int): View = when (c) {
        is Card.V -> {
            val v = c.v
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true; nohl(); clipChildren = false; clipToPadding = false }
            val f = FrameLayout(this).apply { clipToOutline = true; outlineProvider = round(12f); setBackgroundColor(CHIP) }
            val id = YouTube.videoId(v.url)
            f.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP
                ImageLoader.load(this, id?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" } ?: v.thumb) }, FrameLayout.LayoutParams(-1, -1))
            durText(v.duration).takeIf { it.isNotEmpty() }?.let { d -> f.addView(tv(d, 13f, Color.WHITE, medium = true).apply { setPadding(px(5f), px(1f), px(5f), px(1f))
                background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(4f).toFloat() } },
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) }) }
            if (v.dateText.contains("в эфире", true) || v.dateText.contains("смотрят", true)) f.addView(tv("В ЭФИРЕ", 12f, Color.WHITE, bold = true).apply {
                setPadding(px(5f), px(1f), px(5f), px(1f)); background = GradientDrawable().apply { setColor(0xFFCC0000.toInt()); cornerRadius = px(3f).toFloat() } },
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
            val pr = v.progress.takeIf { it > 0 } ?: Repo.savedPosition(v.url, v.title, "")?.let { p -> if (!p.watched && p.duration > 0) (p.position * 100 / p.duration).toInt() else -1 } ?: -1
            if (pr in 1..100) {
                val p = FrameLayout(this).apply { setBackgroundColor(0x66FFFFFF) }
                p.addView(View(this).apply { setBackgroundColor(0xFFFF0033.toInt()) }, FrameLayout.LayoutParams(w * pr / 100, -1))
                f.addView(p, FrameLayout.LayoutParams(-1, px(4f), Gravity.BOTTOM))
            }
            box.addView(f, LinearLayout.LayoutParams(w, w * 9 / 16))
            box.addView(tv(v.title, 15.5f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, px(12f), 0, 0) }, LinearLayout.LayoutParams(w, -2))
            val meta = listOf(v.channel, ru(v.dateText).replace(" · ", " • ")).filter { it.isNotBlank() }.joinToString(" • ")
            if (meta.isNotBlank()) box.addView(tv(meta, 13.5f, GRAY).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, px(4f), 0, 0) }, LinearLayout.LayoutParams(w, -2))
            focusFx(box, f, 12f)
            val vl = row.filterIsInstance<Card.V>().map { it.v }
            box.setOnClickListener {
                val i = vl.indexOf(v).coerceAtLeast(0)
                val q = vl.drop(i).take(50)
                PlayerActivity.open(this, q.map { it.url }, q.map { it.title }, 0)
            }
            box.setOnLongClickListener { videoMenu(v); true }
            box.setOnKeyListener { _, k, e -> if (k == KeyEvent.KEYCODE_MENU && e.action == KeyEvent.ACTION_UP) { videoMenu(v); true } else false }
            box
        }
        is Card.C -> {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isFocusable = true; isClickable = true; nohl() }
            val s = (w * 0.62f).toInt()
            val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = circle(); setBackgroundColor(CHIP) }
            ImageLoader.load(av, c.avatar)
            val wrap = FrameLayout(this).apply { clipToOutline = true; outlineProvider = circle() }
            wrap.addView(av, FrameLayout.LayoutParams(-1, -1))
            box.addView(wrap, LinearLayout.LayoutParams(s, s).apply { topMargin = px(6f) })
            box.addView(tv(c.name, 15.5f, medium = true).apply { maxLines = 2; gravity = Gravity.CENTER; ellipsize = TextUtils.TruncateAt.END; setPadding(0, px(12f), 0, 0) }, LinearLayout.LayoutParams(w, -2))
            if (c.sub.isNotBlank()) box.addView(tv(c.sub, 13f, GRAY).apply { gravity = Gravity.CENTER; maxLines = 1 }, LinearLayout.LayoutParams(w, -2))
            box.setOnFocusChangeListener { _, f ->
                wrap.animate().scaleX(if (f) 1.1f else 1f).scaleY(if (f) 1.1f else 1f).setDuration(120).start()
                if (android.os.Build.VERSION.SDK_INT >= 23) wrap.foreground = if (f) ring(0f, oval = true) else null
                halo(wrap, f, 18f)
            }
            box.setOnClickListener { go(Page.Channel(c.url)) }
            box
        }
        is Card.P -> {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true; nohl(); clipChildren = false }
            val f = FrameLayout(this).apply { clipToOutline = true; outlineProvider = round(12f); setBackgroundColor(CHIP) }
            f.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; ImageLoader.load(this, c.thumb) }, FrameLayout.LayoutParams(-1, -1))
            if (c.count.isNotBlank()) {
                val b = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(6f), px(2f), px(8f), px(2f))
                    background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(12f).toFloat() } }
                b.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_playlist); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(px(18f), px(18f)).apply { marginEnd = px(4f) })
                b.addView(tv(c.count, 13f, Color.WHITE, medium = true))
                f.addView(b, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
            }
            box.addView(f, LinearLayout.LayoutParams(w, w * 9 / 16))
            box.addView(tv(c.title, 15.5f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, px(12f), 0, 0) }, LinearLayout.LayoutParams(w, -2))
            if (c.sub.isNotBlank()) box.addView(tv(c.sub, 13.5f, GRAY).apply { maxLines = 1 }, LinearLayout.LayoutParams(w, -2))
            focusFx(box, f, 12f)
            box.setOnClickListener { go(Page.Playlist(c.id)) }
            box.setOnLongClickListener { playlistMenu(c); true }
            box.setOnKeyListener { _, k, e -> if (k == KeyEvent.KEYCODE_MENU && e.action == KeyEvent.ACTION_UP) { playlistMenu(c); true } else false }
            box
        }
        is Card.A -> {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true; nohl(); clipChildren = false }
            val f = FrameLayout(this).apply { clipToOutline = true; outlineProvider = round(12f); setBackgroundColor(CHIP) }
            f.addView(ImageView(this).apply { setImageResource(c.icon); setColorFilter(Color.WHITE) }, FrameLayout.LayoutParams(px(48f), px(48f), Gravity.CENTER))
            box.addView(f, LinearLayout.LayoutParams(w, w * 9 / 16))
            box.addView(tv(c.label, 15.5f, medium = true).apply { setPadding(0, px(12f), 0, 0) }, LinearLayout.LayoutParams(w, -2))
            focusFx(box, f, 12f)
            box.setOnClickListener { c.click() }
            box
        }
    }

    // ---------------- настройки — как в YouTube на ТВ: разделы с плитками ----------------

    /** isOn — у переключателей: рисуется тумблер с анимацией и свечением */
    private class Tile(val icon: Int, val title: String, val value: () -> String, val isOn: (() -> Boolean)? = null, val click: (refresh: () -> Unit) -> Unit)

    private fun settingsRows(): List<Row> {
        val sp = getSharedPreferences("settings", MODE_PRIVATE)
        fun on(k: String, d: Boolean = true) = sp.getBoolean(k, d)
        fun toggle(icon: Int, title: String, k: String, d: Boolean = true, yes: String = "Вкл.", no: String = "Выкл.") =
            Tile(icon, title, { if (on(k, d)) yes else no }, { on(k, d) }) { rf -> sp.edit().putBoolean(k, !on(k, d)).apply(); rf() }
        val S = com.kino.app.player.Segments
        val qs = listOf(0 to "Авто", 2160 to "2160p (4K)", 1440 to "1440p", 1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p")
        val signed = YtAccount.signedIn()
        val login = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F"
        val ver = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        val sections = listOf(
            "Аккаунт" to listOf(
                Tile(R.drawable.ic_yt_account, "Аккаунт YouTube", { if (signed) "Вход выполнен" else "Не выполнен" }) { _ ->
                    startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", if (signed) "https://www.youtube.com/" else login)) },
                Tile(R.drawable.ic_key, if (signed) "Сменить аккаунт" else "Войти", { if (signed) "аккаунты и каналы" else "youtube.com" }) { _ ->
                    YtAccountSheet.show(this) { accountChanged() } }),
            "Воспроизведение" to listOf(
                toggle(R.drawable.ic_skip_next, "Автовоспроизведение", "yt_autoplay"),
                Tile(R.drawable.ic_layers, "Качество по умолчанию", { qs.firstOrNull { it.first == sp.getInt("yt_max_h", 0) }?.second ?: "Авто" }) { rf ->
                    val cur = qs.indexOfFirst { it.first == sp.getInt("yt_max_h", 0) }.coerceAtLeast(0)
                    YtSheet.choice(this, "Качество по умолчанию", qs.map { it.second }, cur) { w -> sp.edit().putInt("yt_max_h", qs[w].first).apply(); rf() } },
                toggle(R.drawable.ic_link, "Ссылки YouTube из «Поделиться»", "yt_player", yes = "В Kino", no = "Как сайт")),
            "Пропуск вставок (SponsorBlock)" to (listOf(toggle(R.drawable.ic_block, "Пропуск рекламных вставок", "sponsorblock")) +
                S.CATS.keys.map { c -> Tile(R.drawable.ic_skip_next, S.name(c), { S.modeName(S.mode(this, c)).substringBefore(" (") }) { rf ->
                    YtSheet.choice(this, S.name(c), S.MODES.map { it.second }, S.MODES.indexOfFirst { it.first == S.mode(this, c) }) { m -> S.setMode(this, c, S.MODES[m].first); rf() } } }),
            "История" to listOf(
                toggle(R.drawable.ic_history, "Сохранять в историю YouTube", "yt_history"),
                Tile(R.drawable.ic_delete, "Очистить историю в Kino", { "фильмы не тронет" }) { _ ->
                    androidx.appcompat.app.AlertDialog.Builder(this).setMessage("Удалить историю просмотров YouTube в Kino? История в аккаунте YouTube и фильмы не изменятся.")
                        .setNegativeButton("Отмена", null).setPositiveButton("Очистить") { _, _ ->
                            with(Repo) { recent.removeWhere { YouTube.isYoutube(it.uri) } }; Repo.saveRecent()
                            Toast.makeText(this, "История YouTube в Kino очищена", Toast.LENGTH_SHORT).show() }.show() }),
            "Оформление" to listOf(
                Tile(R.drawable.ic_layers, "Цвет подсветки", { GLOWS.firstOrNull { it.first == accent }?.second ?: "Свой" }) { _ ->
                    YtSheet.choice(this, "Цвет подсветки", GLOWS.map { it.second }, GLOWS.indexOfFirst { it.first == accent }.coerceAtLeast(0)) { w ->
                        sp.edit().putInt("tv_glow", GLOWS[w].first).apply(); loadAccent(); syncRail()
                        show(Page.Settings, focus = true) } }),
            "О приложении" to listOf(
                Tile(R.drawable.ic_info, "Kino", { "версия $ver" }) { _ -> },
                Tile(R.drawable.ic_layers, "Прежний экран YouTube", { "классический вид" }) { _ ->
                    startActivity(Intent(this, YouTubeActivity::class.java).putExtra("classic", true)) }))
        val out = ArrayList<Row>()
        out += Row.Custom { tv("Настройки", 30f, bold = true).apply { setPadding(px(24f), 0, 0, px(8f)) } }
        sections.forEach { (title, tiles) -> out += Row.Custom { settingsSection(title, tiles) } }
        return out
    }

    private fun settingsSection(title: String, tiles: List<Tile>): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(12f), 0, px(14f)); clipChildren = false }
        box.addView(tv(title, 19f, bold = true).apply { setPadding(px(24f), 0, 0, px(12f)) })
        val sc = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; isFocusable = false }
        val row = LinearLayout(this).apply { setPadding(px(24f), px(6f), px(24f), px(6f)); clipChildren = false }
        tiles.forEach { t ->
            val tile = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isFocusable = true; isClickable = true; nohl()
                setPadding(px(18f), px(16f), px(18f), px(14f)) }
            val ic = ImageView(this).apply { setImageResource(t.icon) }
            val tt = tv(t.title, 16f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            val vv = tv(t.value(), 14f, GRAY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            top.addView(ic, LinearLayout.LayoutParams(px(26f), px(26f)))
            top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            val sw = t.isOn?.let { switchView(it()) }
            sw?.let { top.addView(it.first, LinearLayout.LayoutParams(px(38f), px(22f))) }
            tile.addView(top, LinearLayout.LayoutParams(-1, -2))
            tile.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
            tt.textSize = 14.5f; vv.textSize = 13f
            tile.addView(tt); tile.addView(vv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(3f) })
            fun paint(f: Boolean) {
                tile.background = if (f) focusBg(12f) else GradientDrawable().apply { setColor(CHIP); cornerRadius = px(12f).toFloat() }
                halo(tile, f, 14f)
                ic.setColorFilter(Color.WHITE); tt.setTextColor(WHITE); vv.setTextColor(if (f) 0xFFDDDDDD.toInt() else GRAY)
            }
            paint(false)
            tile.setOnFocusChangeListener { _, f -> paint(f) }
            tile.setOnClickListener { t.click { vv.text = t.value(); t.isOn?.let { on -> sw?.second?.invoke(on()) } } }
            // плашки в 1,5 раза уже прежних
            row.addView(tile, LinearLayout.LayoutParams(px(158f), px(124f)).apply { marginEnd = px(12f) })
        }
        sc.addView(row); box.addView(sc)
        return box
    }

    /** тумблер: включение — бегунок едет вправо, дорожка разгорается цветом ореола; выключение — гаснет */
    private fun switchView(initial: Boolean): Pair<View, (Boolean) -> Unit> {
        val box = FrameLayout(this).apply { clipChildren = false }
        val track = View(this)
        val knob = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) } }
        box.addView(track, FrameLayout.LayoutParams(-1, -1))
        box.addView(knob, FrameLayout.LayoutParams(px(16f), px(16f), Gravity.CENTER_VERTICAL).apply { leftMargin = px(3f) })
        var cur = if (initial) 1f else 0f
        fun apply(t: Float) {
            track.background = GradientDrawable().apply { cornerRadius = px(11f).toFloat(); setColor(blend(0xFF555555.toInt(), accent, t)) }
            knob.translationX = t * px(16f)
            if (android.os.Build.VERSION.SDK_INT >= 28) { track.outlineSpotShadowColor = accent; track.outlineAmbientShadowColor = accent }
            track.elevation = t * px(10f)
            knob.elevation = track.elevation + px(1f)   // бегунок всегда поверх светящейся дорожки
            knob.alpha = 0.75f + 0.25f * t
        }
        apply(cur)
        return box to { on ->
            val to = if (on) 1f else 0f
            android.animation.ValueAnimator.ofFloat(cur, to).apply {
                duration = 320; interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { cur = it.animatedValue as Float; apply(cur) }
            }.start()
            // вспышка при включении
            if (on) box.animate().scaleX(1.25f).scaleY(1.25f).setDuration(140).withEndAction { box.animate().scaleX(1f).scaleY(1f).setDuration(180).start() }.start()
        }
    }

    // ---------------- плейлисты: создать, удалить ----------------

    private fun createPlaylist() {
        if (!YtAccount.signedIn()) { Toast.makeText(this, "Войдите в аккаунт YouTube (Настройки → Аккаунт)", Toast.LENGTH_LONG).show(); return }
        val input = android.widget.EditText(this).apply { hint = "Название"; setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(GRAY) }
        val pad = FrameLayout(this).apply { setPadding(px(20f), px(8f), px(20f), 0); addView(input) }
        val privs = listOf("PRIVATE" to "Доступ: ограниченный", "UNLISTED" to "Доступ: по ссылке", "PUBLIC" to "Доступ: открытый")
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Новый плейлист").setView(pad)
            .setPositiveButton("Создать") { _, _ ->
                val name = input.text.toString().trim().ifBlank { return@setPositiveButton }
                YtSheet.choice(this, "Кто может смотреть", privs.map { it.second }, 0) { w ->
                    Thread {
                        val r = runCatching { YtAccount.createPlaylist(name, null, privs[w].first) }
                        ui.post {
                            Toast.makeText(this, if (r.isSuccess) "Плейлист «$name» создан" else "YouTube не создал: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                            if (r.isSuccess && stack.lastOrNull() == Page.Library) show(Page.Library, focus = true)
                        }
                    }.start()
                }
            }.setNegativeButton("Отмена", null).show()
        input.requestFocus()
    }

    private fun playlistMenu(c: Card.P) {
        val items = arrayListOf(YtSheet.Item(R.drawable.ic_play, "Открыть") { go(Page.Playlist(c.id)) })
        if (YtAccount.signedIn()) items += YtSheet.Item(R.drawable.ic_delete, if (c.own) "Удалить плейлист" else "Убрать из библиотеки") { deletePlaylist(c.id, c.title) }
        YtSheet.menu(this, items, c.title)
    }

    /** свой плейлист — удаляется на YouTube; чужой сохранённый — убирается из библиотеки */
    private fun deletePlaylist(id: String, title: String) {
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Удалить плейлист «$title»?")
            .setMessage("Плейлист удалится из аккаунта YouTube. Ролики останутся на YouTube.")
            .setPositiveButton("Удалить") { _, _ ->
                Thread {
                    val r = runCatching { YtAccount.deletePlaylist(id) }.recoverCatching { YtAccount.savePlaylist(id, false) }
                    ui.post {
                        Toast.makeText(this, if (r.isSuccess) "Удалено: «$title»" else "YouTube не удалил: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                        if (r.isSuccess) {
                            if (stack.lastOrNull() is Page.Playlist && stack.size > 1) stack.removeAt(stack.lastIndex)
                            show(stack.lastOrNull() ?: Page.Library, focus = true)
                        }
                    }
                }.start()
            }.setNegativeButton("Оставить", null).show()
    }

    private var plId = ""
    private var plEditable = false

    private fun videoMenu(v: YouTube.Vid) {
        val items = arrayListOf<YtSheet.Item>()
        if (plEditable && stack.lastOrNull().let { it is Page.Playlist && it.id == plId }) items += YtSheet.Item(R.drawable.ic_delete, "Удалить из плейлиста") {
            val vid = YouTube.videoId(v.url).orEmpty()
            if (vid.isNotEmpty()) Thread {
                val r = runCatching { YtAccount.removeFromPlaylist(plId, vid) }
                ui.post {
                    Toast.makeText(this, if (r.isSuccess) "Удалено из плейлиста" else "YouTube не удалил: ${r.exceptionOrNull()?.message}", Toast.LENGTH_SHORT).show()
                    if (r.isSuccess) show(stack.last(), focus = true)
                }
            }.start()
        }
        items += listOf(
            YtSheet.Item(R.drawable.ic_yt_save, if (YtStore.isLater(this, v.url)) "Убрать из «Смотреть позже»" else "Смотреть позже") {
                Toast.makeText(this, if (YtStore.toggleLater(this, v)) "Добавлено в «Смотреть позже»" else "Убрано", Toast.LENGTH_SHORT).show() },
            Favs.ytItem(this, v),
            YtSheet.Item(R.drawable.ic_add, "Сохранить в плейлист") { YtSave.show(this, v) })
        if (v.channelUrl.isNotBlank()) items += YtSheet.Item(R.drawable.ic_people, "Перейти на канал") { go(Page.Channel(v.channelUrl)) }
        YtSheet.menu(this, items)
    }

    /** ряд: заголовок + карточки вбок (сетка — без прокрутки вбок) */
    private fun cardsRow(title: String?, cards: List<Card>, avail: Int = contentW, grid: Boolean = false, onAll: (() -> Unit)? = null): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false
            setPadding(0, if (title != null) px(10f) else 0, 0, px(if (grid) 22f else 30f)) }
        val w = if (avail == contentW) cardW else ((avail - px(16f) * 3) / 3.3f).toInt()
        if (title != null) {
            val padL = if (avail == contentW) px(24f) else 0
            if (onAll == null) box.addView(tv(title, 21f, bold = true).apply { setPadding(padL, 0, 0, px(14f)) })
            else {
                // заголовок ряда — кнопка «Все ›»: раздел целиком на полный экран
                val t = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; nohl(); tag = "rowTitle"
                    setPadding(px(12f), px(4f), px(10f), px(4f)) }
                val tt = tv(title, 21f, bold = true)
                val arrow = tv("  Все ›", 15f, GRAY, medium = true)
                t.addView(tt); t.addView(arrow)
                fun paint(f: Boolean) {
                    t.background = if (f) focusBg(20f) else null; halo(t, f, 10f)
                    tt.setTextColor(WHITE); arrow.setTextColor(if (f) Color.WHITE else GRAY)
                }
                paint(false)
                t.setOnFocusChangeListener { _, f -> paint(f) }
                t.setOnClickListener { onAll() }
                box.addView(t, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = padL - px(12f); bottomMargin = px(10f) })
            }
        }
        if (grid) {
            val r = LinearLayout(this).apply { clipChildren = false; setPadding(px(24f), 0, 0, 0) }
            cards.forEach { c -> r.addView(cardView(c, cards, w), LinearLayout.LayoutParams(w, -2).apply { marginEnd = px(16f) }) }
            box.addView(r)
            return box
        }
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@YtTvActivity, RecyclerView.HORIZONTAL, false)
            clipToPadding = false; clipChildren = false; itemAnimator = null; isFocusable = false
            setPadding(if (avail == contentW) px(24f) else 0, px(6f), px(24f), px(6f))
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = cards.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(FrameLayout(p.context).apply { clipChildren = false; clipToPadding = false }) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val f = h.itemView as FrameLayout; f.removeAllViews()
                f.addView(cardView(cards[i], cards, w), FrameLayout.LayoutParams(w, -2))
                h.itemView.layoutParams = RecyclerView.LayoutParams(w + px(16f), -2)
            }
        }
        box.addView(rv, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    private fun chipsRow(chips: List<Chip>): View {
        val sc = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; isFocusable = false; tag = "chips" }
        val l = LinearLayout(this).apply { setPadding(px(24f), px(4f), px(24f), px(22f)); clipChildren = false }
        chips.forEach { c ->
            l.addView(tv(c.text, 16f, medium = true).apply {
                gravity = Gravity.CENTER; isFocusable = true; isClickable = true; nohl(); setPadding(px(20f), 0, px(20f), 0)
                fun paint(f: Boolean) { setTextColor(if (!f && c.selected) Color.BLACK else Color.WHITE)
                    background = if (f) focusBg(8f) else GradientDrawable().apply { setColor(if (c.selected) 0xFFE6E6E6.toInt() else CHIP); cornerRadius = px(8f).toFloat() }
                    halo(this, f, 10f); scaleX = if (f) 1.06f else 1f; scaleY = scaleX }
                paint(false)
                setOnFocusChangeListener { _, f -> paint(f) }
                setOnClickListener { c.click() }
            }, LinearLayout.LayoutParams(-2, px(42f)).apply { marginEnd = px(12f) })
        }
        sc.addView(l)
        return sc
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(p: Int) = p
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(-1, -2); clipChildren = false; clipToPadding = false }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val f = h.itemView as FrameLayout
            f.removeAllViews()
            val v = when (val r = rows[p]) {
                is Row.Cards -> cardsRow(r.title, r.cards, grid = r.grid,
                    onAll = if (r.title != null && r.all && (r.allCards.size >= 4 || r.more != null)) ({ go(Page.All(r.title, r.allCards.filter { it !is Card.A }, r.more)) }) else null)
                is Row.Chips -> chipsRow(r.chips)
                is Row.Custom -> r.make()
                Row.Loading -> FrameLayout(this@YtTvActivity).apply { minimumHeight = px(300f)
                    addView(ProgressBar(this@YtTvActivity).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) }, FrameLayout.LayoutParams(px(48f), px(48f), Gravity.CENTER)) }
                is Row.Empty -> tv(r.text, 18f, GRAY).apply { setPadding(px(24f), px(40f), px(24f), px(40f)) }
            }
            f.addView(v, FrameLayout.LayoutParams(-1, -2))
        }
    }
}
