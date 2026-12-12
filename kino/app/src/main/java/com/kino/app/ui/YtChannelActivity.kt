package com.kino.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import com.kino.app.data.YtStore
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount
import com.kino.app.player.YtChannel
import com.kino.app.player.YtChannel.Item
import com.kino.app.player.YtChannel.Kind

/**
 * Канал — как в приложении YouTube (телефон, планшет): баннер, аватар, имя, @handle · подписчики · видео,
 * описание «…ещё», ссылки, «Подписаться / Вы подписаны»; вкладки Главная · Видео · Shorts · Трансляции · Плейлисты · Записи
 * (прилипают под шапкой при прокрутке); чипы Новые · Популярные · Старые; списки, сетка Shorts, плейлисты, записи.
 */
class YtChannelActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, url: String) {
            ctx.startActivity(Intent(ctx, YtChannelActivity::class.java).putExtra("url", url)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
        /** Канал автора: телефон/планшет — этот экран, ТВ — прежний экран канала в YouTube. */
        fun openAny(ctx: Context, url: String) {
            if (url.isBlank()) return
            if (isTv(ctx)) YtTvActivity.open(ctx, url) else open(ctx, url)
        }
        /** нижнее меню канала → раздел YouTube (выполнит YouTubeActivity, когда вернёмся) */
        @JvmStatic var navTo: String? = null
    }

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()
    private val wide by lazy { resources.displayMetrics.widthPixels / resources.displayMetrics.density >= 600 }

    private val BG = 0xFF0F0F0F.toInt()
    private val GRAY = 0xFFAAAAAA.toInt()
    private val WHITE = 0xFFF1F1F1.toInt()
    private val CHIP = 0xFF272727.toInt()

    private lateinit var list: RecyclerView
    private lateinit var bar: LinearLayout
    private lateinit var barTitle: TextView
    private lateinit var sticky: FrameLayout
    private lateinit var spinner: ProgressBar
    private val adapter = Adapter()

    private var url = ""
    private var header: YtChannel.Header? = null
    private var tabs: List<YtChannel.Tab> = emptyList()
    private var tab = 0
    private var chips: List<YtChannel.Chip> = emptyList()
    private var next: String? = null
    private var loadingMore = false
    private var token = 0
    /** уже загруженное по вкладкам: вернулись на вкладку — без новой загрузки, как в YouTube */
    private val cache = HashMap<Int, Triple<List<Item>, List<YtChannel.Chip>, String?>>()

    // строки списка
    private sealed class Row {
        object Header : Row()
        object Tabs : Row()
        object Chips : Row()
        object Loading : Row()
        class Empty(val text: String) : Row()
        class It(val item: Item) : Row()
    }
    private var rows: List<Row> = listOf(Row.Header, Row.Tabs, Row.Loading)

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        url = intent.getStringExtra("url").orEmpty()
        window.statusBarColor = BG; window.navigationBarColor = BG
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        WindowCompat.setDecorFitsSystemWindows(window, true)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        // верх: ← · (имя при прокрутке) · 🔍 · ⋮
        bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(4f), 0, px(4f), 0); setBackgroundColor(BG) }
        bar.addView(iconBtn(R.drawable.ic_back, "Назад") { finish() })
        barTitle = TextView(this).apply { setTextColor(WHITE); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1
            ellipsize = TextUtils.TruncateAt.END; alpha = 0f; setPadding(px(12f), 0, px(8f), 0) }
        bar.addView(barTitle, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(iconBtn(R.drawable.ic_search, "Поиск по каналу") { searchDialog() })
        bar.addView(iconBtn(R.drawable.ic_more_vert, "Ещё") { channelMenu() })
        root.addView(bar, LinearLayout.LayoutParams(-1, px(56f)))

        val body = FrameLayout(this)
        list = RecyclerView(this).apply {
            itemAnimator = null; isVerticalScrollBarEnabled = false; clipToPadding = false
            setPadding(0, 0, 0, px(16f))
        }
        val span = if (wide) 6 else 3
        list.layoutManager = GridLayoutManager(this, span).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(p: Int): Int = when (val r = rows.getOrNull(p)) {
                    is Row.It -> when (r.item) {
                        is Item.Short -> 1
                        is Item.Video, is Item.Playlist -> if (wide) 3 else span
                        else -> span
                    }
                    else -> span
                }
            }
        }
        list.adapter = adapter
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { onScroll() }
        })
        // потянуть вниз — обновить канал (текущую вкладку)
        swipe = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this).apply {
            setColorSchemeColors(0xFFFF0033.toInt()); setProgressBackgroundColorSchemeColor(0xFF232327.toInt())
            setOnRefreshListener { reload() }
            addView(list, ViewGroup.LayoutParams(-1, -1))
        }
        body.addView(swipe, FrameLayout.LayoutParams(-1, -1))
        // вкладки, прилипшие под верхней строкой (как в YouTube при прокрутке)
        sticky = FrameLayout(this).apply { setBackgroundColor(BG); visibility = View.GONE; isClickable = true }
        body.addView(sticky, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        spinner = ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE); visibility = View.GONE }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        // нижнее меню — как в YouTube: Главная · Shorts · Вы
        root.addView(View(this).apply { setBackgroundColor(0x1AFFFFFF) }, LinearLayout.LayoutParams(-1, px(1f)))
        root.addView(bottomNav(), LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        load()
    }

    private fun iconBtn(icon: Int, desc: String, click: () -> Unit) = ImageView(this).apply {
        setImageResource(icon); setColorFilter(WHITE); contentDescription = desc
        scaleType = ImageView.ScaleType.CENTER; isClickable = true; isFocusable = true
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), null, null).apply { if (android.os.Build.VERSION.SDK_INT >= 23) radius = px(22f) }
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(px(48f), px(48f))
    }

    private fun bottomNav() = LinearLayout(this).apply {
        setBackgroundColor(BG); setPadding(0, px(10f), 0, px(10f))
        fun item(icon: Int, desc: String, nav: String) = ImageView(this@YtChannelActivity).apply {
            setImageResource(icon); setColorFilter(Color.WHITE); contentDescription = desc; isClickable = true; isFocusable = true
            setOnClickListener { navTo = nav; startActivity(Intent(this@YtChannelActivity, YouTubeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish() }
        }
        for ((ic, d, n) in listOf(Triple(R.drawable.ic_yt_home_outline, "Главная", "home"), Triple(R.drawable.ic_shorts, "Shorts", "shorts"),
            Triple(R.drawable.ic_yt_account, "Вы", "you")))
            addView(item(ic, d, n), LinearLayout.LayoutParams(0, px(28f), 1f))
    }

    // ---------------- загрузка ----------------

    private var swipe: androidx.swiperefreshlayout.widget.SwipeRefreshLayout? = null
    private fun reload() {
        cache.clear()
        ui.postDelayed({ swipe?.isRefreshing = false }, 12000)
        if (tab <= 0 || header == null) load() else { val t = tab; tab = -1; selectTab(t) }
    }

    private fun load() {
        val my = ++token
        Thread {
            val r = runCatching { YtChannel.open(url) }
            ui.post {
                if (my != token || isFinishing) return@post
                r.onSuccess { o ->
                    header = o.header; tabs = o.tabs; tab = 0
                    barTitle.text = o.header.name
                    cache[0] = Triple(o.home.items, o.home.chips, o.home.next)
                    show(o.home.items, o.home.chips, o.home.next)
                    // «Главная» пустая (у канала нет полок) — сразу «Видео», как делает YouTube
                    if (o.home.items.isEmpty()) tabs.indexOfFirst { it.kind == Kind.VIDEOS }.takeIf { it > 0 }?.let { selectTab(it) }
                }.onFailure { e ->
                    android.util.Log.w("KinoYT", "channel open failed", e)
                    swipe?.isRefreshing = false
                    rows = listOf(Row.Empty("Не удалось открыть канал: ${e.message}")); adapter.notifyDataSetChanged()
                }
            }
        }.start()
    }

    private fun show(items: List<Item>, ch: List<YtChannel.Chip>, nx: String?) {
        swipe?.isRefreshing = false
        chips = ch; next = nx
        val kind = tabs.getOrNull(tab)?.kind
        val body = if (items.isEmpty()) listOf<Row>(Row.Empty(when (kind) {
            Kind.SHORTS -> "На канале нет Shorts"; Kind.LIVE -> "Трансляций нет"; Kind.PLAYLISTS -> "Плейлистов нет"
            Kind.POSTS -> "Записей нет"; else -> "Здесь пока ничего нет" }))
            else items.map { Row.It(it) }
        rows = listOf(Row.Header, Row.Tabs) + (if (ch.isNotEmpty()) listOf(Row.Chips) else emptyList()) + body
        adapter.notifyDataSetChanged()
        renderSticky()
        ui.post { checkMore() }
    }

    private fun selectTab(i: Int) {
        if (i == tab && rows.none { it is Row.Loading }) { list.smoothScrollToPosition(0); return }
        tab = i
        val t = tabs.getOrNull(i) ?: return
        renderSticky()
        cache[i]?.let { (it0, ch, nx) -> show(it0, ch, nx); keepTabsVisible(); return }
        rows = listOf(Row.Header, Row.Tabs, Row.Loading); chips = emptyList(); next = null
        adapter.notifyDataSetChanged(); keepTabsVisible()
        val id = header?.id ?: return
        val my = ++token
        Thread {
            val r = runCatching { YtChannel.tab(id, t) }
            ui.post {
                if (my != token || isFinishing) return@post
                r.onSuccess { p -> cache[i] = Triple(p.items, p.chips, p.next); show(p.items, p.chips, p.next) }
                    .onFailure { e -> rows = listOf(Row.Header, Row.Tabs, Row.Empty("Не загрузилось: ${e.message}")); adapter.notifyDataSetChanged() }
            }
        }.start()
    }

    private fun selectChip(c: YtChannel.Chip) {
        if (c.selected) return
        chips = chips.map { it.copy(selected = it === c) }
        val kind = tabs.getOrNull(tab)?.kind ?: Kind.VIDEOS
        rows = listOf(Row.Header, Row.Tabs, Row.Chips, Row.Loading); adapter.notifyDataSetChanged(); keepTabsVisible()
        val my = ++token; val keep = chips
        Thread {
            val r = runCatching { YtChannel.more(c.token, kind) }
            ui.post {
                if (my != token || isFinishing) return@post
                r.onSuccess { p ->
                    val ch = if (p.chips.isNotEmpty()) p.chips.map { it.copy(selected = it.text == c.text) } else keep
                    cache[tab] = Triple(p.items, ch, p.next); show(p.items, ch, p.next)
                }.onFailure { e -> rows = listOf(Row.Header, Row.Tabs, Row.Chips, Row.Empty("Не загрузилось: ${e.message}")); adapter.notifyDataSetChanged() }
            }
        }.start()
    }

    private fun checkMore() {
        val nx = next ?: return
        if (loadingMore) return
        val lm = list.layoutManager as GridLayoutManager
        if (lm.findLastVisibleItemPosition() < rows.size - 6) return
        loadingMore = true
        val kind = tabs.getOrNull(tab)?.kind ?: Kind.VIDEOS
        val my = token; val t = tab
        Thread {
            val r = runCatching { YtChannel.more(nx, kind) }
            ui.post {
                loadingMore = false
                if (my != token || isFinishing || t != tab) return@post
                r.onSuccess { p ->
                    next = p.next
                    val have = rows.mapNotNull { (it as? Row.It)?.item }.toHashSet()
                    val add = p.items.filter { it !in have }
                    if (add.isEmpty()) { next = null; return@onSuccess }
                    val from = rows.size
                    rows = rows + add.map { Row.It(it) }
                    cache[tab] = Triple(rows.mapNotNull { (it as? Row.It)?.item }, chips, next)
                    adapter.notifyItemRangeInserted(from, add.size)
                }.onFailure { next = null }
            }
        }.start()
    }

    // ---------------- прокрутка: имя в верхней строке, прилипающие вкладки ----------------

    private fun onScroll() {
        val lm = list.layoutManager as GridLayoutManager
        val first = lm.findFirstVisibleItemPosition()
        val headerView = lm.findViewByPosition(0)
        barTitle.alpha = if (first > 0) 1f else headerView?.let { (-it.top / (it.height * 0.5f)).coerceIn(0f, 1f) } ?: 1f
        val tabsView = lm.findViewByPosition(1)
        sticky.visibility = if (first >= 1 && (tabsView == null || tabsView.top < 0)) View.VISIBLE else View.GONE
        checkMore()
    }

    /** после смены вкладки — вкладки остаются на виду (если уже листали вниз) */
    private fun keepTabsVisible() {
        val lm = list.layoutManager as GridLayoutManager
        if (lm.findFirstVisibleItemPosition() >= 1) lm.scrollToPositionWithOffset(1, 0)
    }

    // вкладки — одни и те же два ряда (в списке и прилипший сверху), обновляются на месте: без «двоения» при пересборке списка
    private var inlineTabs: TabsBar? = null
    private var stickyTabs: TabsBar? = null
    private fun renderSticky() {
        if (stickyTabs == null) { stickyTabs = TabsBar(); sticky.addView(stickyTabs!!.view, FrameLayout.LayoutParams(-1, -2)) }
        stickyTabs?.update(); inlineTabs?.update()
    }

    private inner class TabsBar {
        val scroll = HorizontalScrollView(this@YtChannelActivity).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(BG) }
        private val row = LinearLayout(this@YtChannelActivity).apply { setPadding(px(4f), 0, px(4f), 0) }
        val view: View get() = scroll
        private var built = -1
        init { scroll.addView(row) }
        fun update() {
            if (built != tabs.size) {
                built = tabs.size; row.removeAllViews()
                tabs.forEachIndexed { i, t ->
                    val cell = FrameLayout(this@YtChannelActivity).apply { isClickable = true; isFocusable = true; setOnClickListener { selectTab(i) }; setPadding(px(12f), 0, px(12f), 0) }
                    cell.addView(tv(t.title, 15f).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
                    cell.addView(View(this@YtChannelActivity).apply { setBackgroundColor(WHITE) }, FrameLayout.LayoutParams(-1, px(2f), Gravity.BOTTOM))
                    row.addView(cell, LinearLayout.LayoutParams(-2, px(48f)))
                }
            }
            for (i in 0 until row.childCount) {
                val c = row.getChildAt(i) as FrameLayout
                val on = i == tab
                (c.getChildAt(0) as TextView).apply { setTextColor(if (on) WHITE else GRAY); typeface = if (on) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT }
                c.getChildAt(1).visibility = if (on) View.VISIBLE else View.INVISIBLE
            }
            // выбранная вкладка — на виду
            scroll.post { row.getChildAt(tab)?.let { c -> if (c.right - scroll.scrollX > scroll.width || c.left < scroll.scrollX) scroll.smoothScrollTo((c.left - px(16f)).coerceAtLeast(0), 0) } }
        }
    }

    // ---------------- шапка ----------------

    private fun round(r: Float) = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) }
    }
    private fun circle() = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) }
    }

    private fun tv(text: CharSequence, size: Float, color: Int = WHITE, bold: Boolean = false, medium: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        typeface = when { bold -> Typeface.DEFAULT_BOLD; medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL); else -> Typeface.DEFAULT }
        includeFontPadding = true
    }

    /** «11,4 млн подписчиков» → «11,4 млн», «4,3 тыс. видео» → «4,3 тыс.» — как в шапке YouTube */
    private fun short(s: String) = s.replace(Regex("\\s*(подписчик\\w*|subscribers?|видео|videos?)\\s*$", RegexOption.IGNORE_CASE), "").trim()

    private fun headerView(): View {
        val h = header
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(4f), px(16f), 0) }
        if (h == null) { box.addView(View(this), LinearLayout.LayoutParams(-1, px(200f))); return box }
        if (!h.banner.isNullOrBlank()) {
            val b = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = round(px(12f).toFloat())
                setBackgroundColor(0xFF272727.toInt()) }
            ImageLoader.load(b, h.banner)
            val w = resources.displayMetrics.widthPixels - px(32f)
            box.addView(b, LinearLayout.LayoutParams(-1, (w / 6.2f).toInt().coerceAtMost(px(140f))).apply { bottomMargin = px(20f) })
        } else box.addView(View(this), LinearLayout.LayoutParams(-1, px(8f)))
        // аватар + имя, @handle · подписчики · видео
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = circle(); setBackgroundColor(0xFF272727.toInt()) }
        ImageLoader.load(av, h.avatar)
        row.addView(av, LinearLayout.LayoutParams(px(70f), px(70f)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), 0, 0, 0) }
        col.addView(tv(h.name, 24f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 0.95f) })
        val meta = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(4f), 0, 0) }
        if (h.handle.isNotBlank()) meta.addView(tv(h.handle, 14f, medium = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        fun stat(icon: Int, t: String) {
            if (t.isBlank()) return
            meta.addView(ImageView(this).apply { setImageResource(icon); setColorFilter(WHITE) }, LinearLayout.LayoutParams(px(16f), px(16f)).apply { marginEnd = px(3f) })
            meta.addView(tv(short(t), 14f).apply { maxLines = 1 }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        }
        stat(R.drawable.ic_yt_people, h.subs); stat(R.drawable.ic_yt_videos, h.videos)
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(meta) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row)
        // описание в одну строку + «…ещё»
        if (h.description.isNotBlank()) {
            val d = tv("", 14f, GRAY).apply { maxLines = 1; isClickable = true; setOnClickListener { aboutSheet() } }
            box.addView(d, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14f) })
            d.post {
                val more = " …ещё"
                val avail = d.width - d.paint.measureText(more) - px(4f)
                val first = h.description.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
                val cut = TextUtils.ellipsize(first, d.paint, avail, TextUtils.TruncateAt.END)
                d.text = SpannableStringBuilder(cut).append(more).apply {
                    setSpan(ForegroundColorSpan(WHITE), length - more.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(StyleSpan(Typeface.BOLD), length - more.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        // ссылки: «🔗 mirohodec.ru и ещё 8 ссылок»
        if (h.links.isNotBlank()) {
            val l = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; isClickable = true; setOnClickListener { aboutSheet() } }
            l.addView(ImageView(this).apply { setImageResource(R.drawable.ic_link); setColorFilter(WHITE) }, LinearLayout.LayoutParams(px(16f), px(16f)).apply { marginEnd = px(6f) })
            l.addView(tv(h.links, 14f, medium = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            box.addView(l, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
        }
        // «Подписаться» / «🔔 Вы подписаны ⌄»
        box.addView(subscribeButton(), LinearLayout.LayoutParams(-1, px(38f)).apply { topMargin = px(16f) })
        return box
    }

    private fun chanUrl() = "https://www.youtube.com/channel/" + (header?.id ?: "")

    private fun subscribeButton(): View {
        val subbed = YtStore.subscribed(this, chanUrl()) || YtStore.subscribed(this, url)
        val b = LinearLayout(this).apply {
            gravity = Gravity.CENTER; isClickable = true; isFocusable = true
            background = GradientDrawable().apply { setColor(if (subbed) CHIP else WHITE); cornerRadius = px(19f).toFloat() }
            if (android.os.Build.VERSION.SDK_INT >= 23) foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33888888), null,
                GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = px(18f).toFloat() })
        }
        if (subbed) {
            b.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_bell); setColorFilter(WHITE) }, LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginEnd = px(8f) })
            b.addView(tv("Вы подписаны", 14f, WHITE, medium = true))
            b.addView(ImageView(this).apply { setImageResource(R.drawable.ic_expand_more); setColorFilter(WHITE) }, LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginStart = px(8f) })
            b.setOnClickListener { subMenu() }
        } else {
            b.addView(tv("Подписаться", 14f, Color.BLACK, medium = true))
            b.setOnClickListener { toggleSub() }
        }
        return b
    }

    private fun subMenu() {
        YtSheet.menu(this, listOf(YtSheet.Item(R.drawable.ic_close_x, "Отменить подписку") { toggleSub() }))
    }

    private fun toggleSub() {
        val h = header ?: return
        val ch = YouTube.Chan(chanUrl(), h.name, h.avatar)
        val was = YtStore.subscribed(this, ch.url) || YtStore.subscribed(this, url)
        if (was) { YtStore.unsubscribe(this, ch.url); YtStore.unsubscribe(this, url) } else YtStore.subscribe(this, ch)
        adapter.notifyItemChanged(0)
        if (!YtAccount.signedIn()) {
            Toast.makeText(this, if (was) "Отписались (в Kino)" else "Подписались в Kino. Войдите в YouTube — и подписка будет и там", Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            val r = runCatching { if (was) YtAccount.unsubscribe(h.id) else YtAccount.subscribe(h.id) }
            ui.post {
                Toast.makeText(this, when {
                    r.isSuccess && was -> "Подписка отменена"
                    r.isSuccess -> "Вы подписались"
                    else -> "YouTube не принял: ${r.exceptionOrNull()?.message}"
                }, Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    /** «…ещё» — описание целиком и ссылки, как «О канале» в YouTube */
    private fun aboutSheet() {
        val h = header ?: return
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20f), px(4f), px(20f), px(16f)) }
        body.addView(tv("Описание", 18f, bold = true))
        body.addView(tv(h.description, 14f).apply { setTextIsSelectable(true); android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS)
            setLinkTextColor(0xFF3EA6FF.toInt()) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
        body.addView(tv(listOf(h.handle, h.subs, h.videos).filter { it.isNotBlank() }.joinToString("\n"), 14f, GRAY),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16f) })
        YtSheet.show(this, h.name, android.widget.ScrollView(this).apply { addView(body) })
    }

    private fun channelMenu() {
        val items = arrayListOf(
            YtSheet.Item(R.drawable.ic_share, "Поделиться") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,
                    header?.handle?.takeIf { it.startsWith("@") }?.let { "https://www.youtube.com/$it" } ?: chanUrl()), "Поделиться"))
            },
            YtSheet.Item(R.drawable.ic_info, "О канале") { aboutSheet() })
        YtSheet.menu(this, items)
    }

    private fun searchDialog() {
        val id = header?.id ?: return
        val e = EditText(this).apply { hint = "Поиск на канале"; setSingleLine(); setTextColor(WHITE); setHintTextColor(GRAY) }
        androidx.appcompat.app.AlertDialog.Builder(this).setView(FrameLayout(this).apply { setPadding(px(20f), px(12f), px(20f), 0); addView(e) })
            .setPositiveButton("Найти") { _, _ ->
                val q = e.text.toString().trim(); if (q.isEmpty()) return@setPositiveButton
                rows = listOf(Row.Header, Row.Tabs, Row.Loading); chips = emptyList(); adapter.notifyDataSetChanged(); keepTabsVisible()
                val my = ++token
                Thread {
                    val r = runCatching { YtChannel.search(id, q) }
                    ui.post { if (my == token) r.onSuccess { show(it.items, emptyList(), it.next) }.onFailure { x -> Toast.makeText(this, "${x.message}", Toast.LENGTH_SHORT).show() } }
                }.start()
            }.setNegativeButton("Отмена", null).show()
    }

    // ---------------- вкладки и чипы ----------------

    private fun chipsView(): View {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val l = LinearLayout(this).apply { setPadding(px(16f), px(12f), px(16f), px(8f)) }
        chips.forEach { c ->
            l.addView(tv(c.text, 14f, if (c.selected) Color.BLACK else WHITE, medium = true).apply {
                gravity = Gravity.CENTER; setPadding(px(12f), 0, px(12f), 0); isClickable = true; isFocusable = true
                background = GradientDrawable().apply { setColor(if (c.selected) WHITE else CHIP); cornerRadius = px(8f).toFloat() }
                setOnClickListener { selectChip(c) }
            }, LinearLayout.LayoutParams(-2, px(32f)).apply { marginEnd = px(8f) })
        }
        scroll.addView(l)
        return scroll
    }

    // ---------------- элементы ----------------

    private fun durText(sec: Long): String {
        if (sec <= 0) return ""
        val h = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private fun badge(text: String) = tv(text, 12f, Color.WHITE, medium = true).apply {
        setPadding(px(4f), px(1f), px(4f), px(1f))
        background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(4f).toFloat() }
    }

    private fun dots(vertical: Boolean = false, click: () -> Unit) = ImageView(this).apply {
        setImageResource(if (vertical) R.drawable.ic_more_vert else R.drawable.ic_yt_more_h); setColorFilter(WHITE)
        scaleType = ImageView.ScaleType.CENTER; isClickable = true
        setOnClickListener { click() }
    }

    /** «3 653 860 просмотров» → «3,6 млн» — как пишет YouTube */
    private fun compactViews(s: String): String {
        val n = s.filter { it.isDigit() }.toLongOrNull() ?: return compact(s)
        if (s.isBlank() || !s.trim().first().isDigit() || s.contains("тыс") || s.contains("млн")) return compact(s)
        fun f(v: Double) = (if (v >= 100 || v % 1.0 < 0.05) "%.0f" else "%.1f").format(v).replace('.', ',')
        return when { n >= 1_000_000_000 -> f(n / 1e9) + " млрд"; n >= 1_000_000 -> f(n / 1e6) + " млн"; n >= 1_000 -> f(n / 1e3) + " тыс."; else -> n.toString() }
    }
    /** «1 год назад» → «1 г. назад», «3 месяца назад» → «3 мес. назад» */
    private fun shortAgo(s: String) = " $s ".replace(Regex("\\s(год|года|лет)\\s"), " г. ").replace(Regex("\\sмесяц\\S*\\s"), " мес. ")
        .replace(Regex("\\sнедел\\S*\\s"), " нед. ").replace(Regex("\\s(дня|дней|день)\\s"), " дн. ").trim()

    /** «1 млн просмотров · 2 дня назад» → «1 млн · 2 дня назад» — как в списке видео канала */
    private fun compact(s: String) = s.replace(Regex("\\s*просмотр\\w*"), "").replace(Regex("\\s*views?\\b"), "")

    private fun thumbBox(url: String?, dur: String, progress: Int, radius: Float): FrameLayout {
        val f = FrameLayout(this).apply { clipToOutline = radius > 0; if (radius > 0) outlineProvider = round(px(radius).toFloat()); setBackgroundColor(0xFF272727.toInt()) }
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        ImageLoader.load(iv, url)
        f.addView(iv, FrameLayout.LayoutParams(-1, -1))
        if (dur.isNotBlank()) f.addView(badge(dur), FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(6f), px(6f)) })
        if (progress in 1..100) {
            val p = FrameLayout(this).apply { setBackgroundColor(0x66FFFFFF) }
            p.addView(View(this).apply { setBackgroundColor(0xFFFF0033.toInt()) }, FrameLayout.LayoutParams(0, -1).also { lp ->
                p.post { lp.width = p.width * progress / 100; p.requestLayout() } })
            f.addView(p, FrameLayout.LayoutParams(-1, px(3f), Gravity.BOTTOM))
        }
        return f
    }

    private fun videoRow(v: YouTube.Vid, all: List<YouTube.Vid>): View {
        val row = LinearLayout(this).apply { setPadding(px(16f), px(6f), px(4f), px(6f)); isClickable = true
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF), null, null)
            setOnClickListener { play(v, all) } }
        val w = if (wide) px(168f) else px(156f)
        row.addView(thumbBox(v.thumb, durText(v.duration), v.progress, 8f), LinearLayout.LayoutParams(w, w * 9 / 16))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14f), 0, 0, 0) }
        col.addView(tv(v.title, 15f).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.05f) })
        val meta = compact(v.dateText).ifBlank { v.channel }
        if (meta.isNotBlank()) col.addView(tv(meta, 12.5f, GRAY).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4f) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(dots { videoMenu(v) }, LinearLayout.LayoutParams(px(36f), px(28f)))
        return row
    }

    private fun featured(f: Item.Featured, all: List<YouTube.Vid>): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true; setOnClickListener { play(f.v, all) } }
        val w = resources.displayMetrics.widthPixels
        val th = thumbBox(f.v.thumb, durText(f.v.duration), -1, 0f)
        // maxres бывает не у всех — тогда hq
        (th.getChildAt(0) as ImageView).let { iv -> ImageLoader.load(iv, f.v.thumb); iv.postDelayed({ if (iv.drawable == null) ImageLoader.load(iv, f.v.thumb?.replace("maxresdefault", "hqdefault")) }, 2500) }
        box.addView(th, LinearLayout.LayoutParams(-1, (if (wide) w / 2 else w) * 9 / 16).apply { if (wide) { leftMargin = px(16f); width = w / 2 } })
        val row = LinearLayout(this).apply { setPadding(px(12f), px(12f), px(4f), px(8f)) }
        val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = circle(); setBackgroundColor(0xFF272727.toInt()) }
        ImageLoader.load(av, header?.avatar)
        row.addView(av, LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginEnd = px(12f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(f.v.title, 16f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        col.addView(tv(listOf(header?.name.orEmpty(), compactViews(f.views).let { if (it.isNotBlank()) "▷$it" else "" }, shortAgo(f.when_))
            .filter { it.isNotBlank() }.joinToString("   "), 12.5f, GRAY).apply { maxLines = 2 },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4f) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(dots { videoMenu(f.v) }, LinearLayout.LayoutParams(px(36f), px(28f)))
        box.addView(row)
        return box
    }

    private fun shortTile(s: Item.Short, all: List<Item.Short>): View {
        val f = FrameLayout(this).apply { setBackgroundColor(0xFF272727.toInt()); isClickable = true
            setOnClickListener { ShortsActivity.open(this@YtChannelActivity, all.map { "https://www.youtube.com/shorts/${it.id}" }, all.map { it.title.ifBlank { "Shorts" } }, all.indexOf(s).coerceAtLeast(0)) } }
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        ImageLoader.load(iv, s.thumb)
        f.addView(iv, FrameLayout.LayoutParams(-1, -1))
        f.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x99000000.toInt(), 0)) },
            FrameLayout.LayoutParams(-1, px(70f), Gravity.BOTTOM))
        if (s.views.isNotBlank()) f.addView(tv(s.views, 14f, Color.WHITE, medium = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(4f, 0f, 1f, 0xAA000000.toInt()) }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(px(8f), 0, px(8f), px(10f)) })
        f.addView(dots { videoMenu(YouTube.Vid("https://www.youtube.com/shorts/${s.id}", s.title, header?.name.orEmpty(), chanUrl(), s.thumb, -1, -1, 0, "")) },
            FrameLayout.LayoutParams(px(32f), px(32f), Gravity.TOP or Gravity.END))
        return f
    }

    private fun playlistRow(p: Item.Playlist): View {
        val row = LinearLayout(this).apply { setPadding(px(16f), px(8f), px(4f), px(8f)); isClickable = true
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF), null, null)
            setOnClickListener { openPlaylist(p) } }
        val w = if (wide) px(168f) else px(156f)
        val stack = FrameLayout(this)
        // «стопка» над обложкой, как у плейлистов в YouTube
        stack.addView(View(this).apply { clipToOutline = true; outlineProvider = round(px(6f).toFloat()); setBackgroundColor(0xFF6E6A80.toInt()) },
            FrameLayout.LayoutParams(w - px(24f), px(10f), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val th = thumbBox(p.thumb, "", -1, 8f)
        if (p.count.isNotBlank()) {
            val b = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(6f), px(2f), px(8f), px(2f))
                background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(12f).toFloat() } }
            b.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_playlist); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(px(16f), px(16f)).apply { marginEnd = px(4f) })
            b.addView(tv(p.count, 12.5f, Color.WHITE, medium = true))
            th.addView(b, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
        }
        stack.addView(th, FrameLayout.LayoutParams(w, w * 9 / 16).apply { topMargin = px(4f) })
        row.addView(stack, LinearLayout.LayoutParams(w, w * 9 / 16 + px(4f)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14f), px(4f), 0, 0) }
        col.addView(tv(p.title, 15f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        val first = p.line1.takeIf { it.isNotBlank() && !it.equals("Плейлист", true) && !it.equals("Playlist", true) } ?: header?.name.orEmpty()
        for (l in listOf(first, p.line2)) if (l.isNotBlank())
            col.addView(tv(l, 12.5f, GRAY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(2f) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(dots { playlistMenu(p) }, LinearLayout.LayoutParams(px(36f), px(28f)))
        row.setOnLongClickListener { playlistMenu(p); true }
        return row
    }

    private fun postView(p: YtAccount.Post): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(14f), px(4f), px(14f)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = circle(); setBackgroundColor(0xFF272727.toInt()) }
        ImageLoader.load(av, p.avatar ?: header?.avatar)
        head.addView(av, LinearLayout.LayoutParams(px(40f), px(40f)).apply { marginEnd = px(12f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(p.channel.ifBlank { header?.name.orEmpty() }, 13f, medium = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        col.addView(tv(p.time, 12f, GRAY))
        head.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(dots(true) { shareText(p.text) }, LinearLayout.LayoutParams(px(40f), px(40f)))
        box.addView(head)
        if (p.text.isNotBlank()) {
            val t = tv(p.text, 15f).apply { setLineSpacing(0f, 1.1f) }
            t.setOnClickListener { t.maxLines = Int.MAX_VALUE; t.text = p.text }
            box.addView(t, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(10f), px(12f), 0) })
            // как в YouTube: две строки и «…Читать дальше» серым в конце
            t.post {
                val l = t.layout ?: return@post
                if (l.lineCount <= 2) return@post
                val more = "…Читать дальше"
                val start = l.getLineStart(1); val end = l.getLineEnd(1)
                val avail = t.width - t.totalPaddingLeft - t.totalPaddingRight - t.paint.measureText(more) - px(6f)
                val second = TextUtils.ellipsize(p.text.substring(start, end).trimEnd('\n'), t.paint, avail, TextUtils.TruncateAt.END).toString().removeSuffix("…")
                t.text = SpannableStringBuilder(p.text.substring(0, start)).append(second).append(more).apply {
                    setSpan(ForegroundColorSpan(GRAY), length - more.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(StyleSpan(Typeface.BOLD), length - more.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        // картинки записи: одна — во всю ширину, несколько — лентой вбок; нажатие — на весь экран, удержание — «Сохранить»
        if (p.images.isNotEmpty()) {
            val full = resources.displayMetrics.widthPixels - px(32f)
            val many = p.images.size > 1
            val w = if (many) (full * 0.85f).toInt() else full
            val strip = LinearLayout(this)
            p.images.forEachIndexed { i, img ->
                val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = round(px(12f).toFloat())
                    setBackgroundColor(0xFF272727.toInt()); isClickable = true; isLongClickable = true
                    setOnClickListener { ImageSave.viewer(this@YtChannelActivity, p.images, i) }
                    setOnLongClickListener { ImageSave.menu(this@YtChannelActivity, img); true } }
                ImageLoader.load(iv, img)
                strip.addView(iv, LinearLayout.LayoutParams(w, w).apply { marginEnd = if (many) px(8f) else 0 })
            }
            box.addView(if (many) android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) } else strip,
                LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(12f), px(12f), 0) })
        }
        if (p.videoUrl != null) box.addView(tv("▶ " + (p.videoTitle ?: "Видео"), 14f, 0xFF3EA6FF.toInt()).apply { setPadding(0, px(10f), 0, 0)
            setOnClickListener { PlayerActivity.open(this@YtChannelActivity, listOf(p.videoUrl), listOf(p.videoTitle ?: ""), 0) } })
        if (p.poll.isNotEmpty()) p.poll.forEach { c -> box.addView(tv(c, 14f).apply { setPadding(px(12f), px(10f), px(12f), px(10f))
            background = GradientDrawable().apply { setStroke(px(1f), 0x55FFFFFF); cornerRadius = px(8f).toFloat() } },
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, px(8f), px(12f), 0) }) }
        val foot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(10f), 0, 0) }
        foot.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_like); setColorFilter(WHITE) }, LinearLayout.LayoutParams(px(20f), px(20f)).apply { marginEnd = px(6f) })
        foot.addView(tv(p.likes, 12f, GRAY))
        box.addView(foot)
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(box)
        wrap.addView(View(this).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
        return wrap
    }

    private fun shelf(s: Item.Shelf): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(18f), 0, px(8f)) }
        if (s.title.isNotBlank()) box.addView(tv(s.title, 20f, bold = true).apply { setPadding(px(16f), 0, px(16f), px(12f)) })
        val rv = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@YtChannelActivity, RecyclerView.HORIZONTAL, false)
            isHorizontalScrollBarEnabled = false; clipToPadding = false; setPadding(px(16f), 0, px(4f), 0) }
        val shorts = s.items.all { it is Item.Short }
        val vids = s.items.mapNotNull { (it as? Item.Video)?.v }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = s.items.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(FrameLayout(p.context)) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val f = h.itemView as FrameLayout; f.removeAllViews()
                val item = s.items[i]
                val v: View = when (item) {
                    is Item.Video -> {
                        val w = px(if (wide) 300f else 276f)
                        LinearLayout(this@YtChannelActivity).apply { orientation = LinearLayout.VERTICAL; isClickable = true; setOnClickListener { play(item.v, vids) }
                            addView(thumbBox(item.v.thumb, durText(item.v.duration), item.v.progress, 12f), LinearLayout.LayoutParams(w, w * 9 / 16))
                            val r = LinearLayout(this@YtChannelActivity)
                            val c = LinearLayout(this@YtChannelActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(10f), 0, 0) }
                            c.addView(tv(item.v.title, 14.5f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                            c.addView(tv(listOf(item.v.channel, compact(item.v.dateText)).filter { s -> s.isNotBlank() }.joinToString(" · "), 12f, GRAY).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                            r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
                            r.addView(dots { videoMenu(item.v) }, LinearLayout.LayoutParams(px(32f), px(36f)))
                            addView(r, LinearLayout.LayoutParams(w, -2))
                        }
                    }
                    is Item.Short -> shortTile(item, s.items.filterIsInstance<Item.Short>()).apply { clipToOutline = true; outlineProvider = round(px(8f).toFloat()) }
                    is Item.Playlist -> LinearLayout(this@YtChannelActivity).apply { orientation = LinearLayout.VERTICAL; isClickable = true; setOnClickListener { openPlaylist(item) }
                        val w = px(220f)
                        addView(thumbBox(item.thumb, item.count, -1, 12f), LinearLayout.LayoutParams(w, w * 9 / 16))
                        addView(tv(item.title, 14f, medium = true).apply { maxLines = 2; setPadding(0, px(8f), 0, 0) }, LinearLayout.LayoutParams(w, -2)) }
                    else -> View(this@YtChannelActivity)
                }
                val lp = if (shorts) FrameLayout.LayoutParams(px(if (wide) 180f else 160f), px(if (wide) 320f else 284f)) else FrameLayout.LayoutParams(-2, -2)
                lp.marginEnd = px(if (shorts) 6f else 12f)
                f.addView(v, lp)
            }
        }
        box.addView(rv, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    // ---------------- действия ----------------

    private fun play(v: YouTube.Vid, all: List<YouTube.Vid>) {
        if ("/shorts/" in v.url) { ShortsActivity.open(this, listOf(v.url), listOf(v.title), 0); return }
        val i = all.indexOf(v).coerceAtLeast(0)
        val q = if (all.isEmpty()) listOf(v) else all.drop(i).take(50)
        PlayerActivity.open(this, q.map { it.url }, q.map { it.title }, 0)
    }

    private fun playlistMenu(p: Item.Playlist) {
        YtSheet.menu(this, listOf(
            YtSheet.Item(R.drawable.ic_play, "Открыть плейлист") { openPlaylist(p) },
            YtSheet.Item(R.drawable.ic_bookmark, "Сохранить в библиотеку") {
                if (!YtAccount.signedIn()) Toast.makeText(this, "Войдите в аккаунт YouTube", Toast.LENGTH_SHORT).show()
                else Thread { val r = runCatching { YtAccount.savePlaylist(p.id, true) }
                    ui.post { Toast.makeText(this, if (r.isSuccess) "Сохранено в библиотеке" else "YouTube не принял", Toast.LENGTH_SHORT).show() } }.start() },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { shareText("https://www.youtube.com/playlist?list=${p.id}") }), p.title)
    }

    private fun openPlaylist(p: Item.Playlist) {
        YtPlaylistActivity.open(this, p.id)
    }

    private fun shareText(t: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Поделиться"))
    }

    private fun videoMenu(v: YouTube.Vid) {
        val later = YtStore.isLater(this, v.url)
        YtSheet.menu(this, listOf(
            YtSheet.Item(R.drawable.ic_yt_save, if (later) "Убрать из «Смотреть позже»" else "Сохранить в «Смотреть позже»") {
                val on = YtStore.toggleLater(this, v)
                Toast.makeText(this, if (on) "Добавлено в «Смотреть позже»" else "Убрано из «Смотреть позже»", Toast.LENGTH_SHORT).show() },
            YtSheet.Item(R.drawable.ic_add, "Сохранить в плейлист") { YtSave.show(this, v) },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { shareText(v.url) }))
    }

    // ---------------- список ----------------

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(p: Int) = p   // строки собираются заново — без переиспользования
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(-1, -2) }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val f = h.itemView as FrameLayout
            f.removeAllViews()
            val all = rows.mapNotNull { ((it as? Row.It)?.item as? Item.Video)?.v }
            val v: View = when (val r = rows[p]) {
                Row.Header -> headerView()
                Row.Tabs -> (inlineTabs ?: TabsBar().also { inlineTabs = it }).let { b -> b.update(); (b.view.parent as? ViewGroup)?.removeView(b.view); b.view }
                Row.Chips -> chipsView()
                Row.Loading -> FrameLayout(this@YtChannelActivity).apply {
                    addView(ProgressBar(this@YtChannelActivity).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) },
                        FrameLayout.LayoutParams(px(36f), px(36f), Gravity.CENTER)); minimumHeight = px(160f) }
                is Row.Empty -> tv(r.text, 15f, GRAY).apply { gravity = Gravity.CENTER; setPadding(px(24f), px(48f), px(24f), px(48f)) }
                is Row.It -> when (val it = r.item) {
                    is Item.Video -> videoRow(it.v, all)
                    is Item.Featured -> featured(it, all)
                    is Item.Short -> shortTile(it, rows.mapNotNull { x -> (x as? Row.It)?.item as? Item.Short }).also { tile ->
                        tile.layoutParams = FrameLayout.LayoutParams(-1, -2) }
                    is Item.Playlist -> playlistRow(it)
                    is Item.Post -> postView(it.p)
                    is Item.Shelf -> shelf(it)
                }
            }
            if (rows[p].let { it is Row.It && it.item is Item.Short }) {
                // сетка Shorts: 9:16, тонкие промежутки
                val w = (list.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / (if (wide) 6 else 3)
                f.setPadding(px(0.5f), px(0.5f), px(0.5f), px(0.5f))
                f.addView(v, FrameLayout.LayoutParams(-1, w * 16 / 9))
            } else { f.setPadding(0, 0, 0, 0); f.addView(v, FrameLayout.LayoutParams(-1, -2)) }
        }
    }
}
