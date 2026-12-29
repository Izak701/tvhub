package com.kino.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.Toast
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import com.kino.app.R
import com.kino.app.data.Repo
import com.kino.app.data.YtStore
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount

/**
 * «Вы» — как в приложении YouTube: «Аккаунты ⌄», 🔍, ⚙; «История ›» лентой вбок (с полоской просмотра);
 * «Библиотека» с чипами (Недавние · Скачанное · Плейлисты) и списком: Понравившиеся, Смотреть позже, плейлисты.
 */
class YtYouActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, YtYouActivity::class.java)
            .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()
    private val BG = 0xFF0F0F0F.toInt()
    private val GRAY = 0xFFAAAAAA.toInt()
    private val WHITE = 0xFFF1F1F1.toInt()
    private val CHIP = 0xFF272727.toInt()

    private lateinit var content: LinearLayout
    private lateinit var histRow: LinearLayout
    private lateinit var libList: LinearLayout
    private lateinit var chipsRow: LinearLayout
    private var chip = 0
    private var swipe: androidx.swiperefreshlayout.widget.SwipeRefreshLayout? = null

    /** ytId — плейлист аккаунта YouTube, kinoId — плейлист Kino (их можно удалить из меню ⋯) */
    private class Lib(val title: String, val sub: String, val thumb: String?, val badge: Int, val playlist: Boolean,
                      val ytId: String? = null, val kinoId: String? = null, val open: () -> Unit)
    private var libs: List<Lib> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF2A0D0D.toInt(); window.navigationBarColor = BG
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        // планшет — как YouTube на планшете: разделы в колонке слева, библиотека сеткой
        val root = LinearLayout(this).apply { orientation = if (tablet) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setBackgroundColor(BG) }
        if (tablet) root.addView(railNav(), LinearLayout.LayoutParams(px(76f), -1))
        // фон с оттенком сверху — как у «Вы» в YouTube
        val frame = FrameLayout(this)
        frame.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF2A0D0D.toInt(), 0xFF1A0B0B.toInt(), BG)) },
            FrameLayout.LayoutParams(-1, px(420f)))
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16f)) }
        scroll.addView(content)
        // потянуть вниз — обновить историю и библиотеку
        swipe = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this).apply {
            setColorSchemeColors(0xFFFF0033.toInt()); setProgressBackgroundColorSchemeColor(0xFF232327.toInt())
            setOnRefreshListener { loadHistory(); loadLibrary(); ui.postDelayed({ isRefreshing = false }, 12000) }
            addView(scroll, ViewGroup.LayoutParams(-1, -1))
        }
        frame.addView(swipe, FrameLayout.LayoutParams(-1, -1))
        if (tablet) root.addView(frame, LinearLayout.LayoutParams(0, -1, 1f))
        else {
            root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(View(this).apply { setBackgroundColor(0x1AFFFFFF) }, LinearLayout.LayoutParams(-1, px(1f)))
            root.addView(bottomNav(), LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(root)
        build()
    }

    override fun onResume() { super.onResume(); loadHistory(); loadLibrary() }

    private fun round(r: Float) = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
    private fun tv(text: CharSequence, size: Float, color: Int = WHITE, bold: Boolean = false, medium: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        typeface = when { bold -> Typeface.DEFAULT_BOLD; medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL); else -> Typeface.DEFAULT }
    }
    private fun iconBtn(icon: Int, desc: String, click: () -> Unit) = ImageView(this).apply {
        setImageResource(icon); setColorFilter(WHITE); contentDescription = desc; scaleType = ImageView.ScaleType.CENTER; isClickable = true
        setOnClickListener { click() }
    }
    private fun nav(to: String) {
        YtChannelActivity.navTo = to
        startActivity(Intent(this, YouTubeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private val tablet by lazy { resources.configuration.smallestScreenWidthDp >= 600 && !isTv(this) }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::libList.isInitialized) paintLib()   // число колонок библиотеки — по новой ширине
    }

    /** Планшет: колонка разделов слева (значок + подпись), «Вы» — выбрано. */
    private fun railNav() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); setPadding(0, px(12f), 0, px(8f))
        for ((ic, d, n) in listOf(Triple(R.drawable.ic_yt_home_outline, "Главная", "home"), Triple(R.drawable.ic_shorts, "Shorts", "shorts"),
            Triple(R.drawable.ic_yt_account, "Вы", ""))) {
            addView(LinearLayout(this@YtYouActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; isClickable = true; isFocusable = true
                setPadding(0, px(14f), 0, px(12f)); contentDescription = d
                addView(ImageView(this@YtYouActivity).apply { setImageResource(ic); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(px(24f), px(24f)))
                addView(tv(d, 10.5f, if (n.isEmpty()) WHITE else GRAY, bold = n.isEmpty()).apply { gravity = Gravity.CENTER; setPadding(0, px(4f), 0, 0) })
                setOnClickListener { if (n.isNotEmpty()) nav(n) else ScrollTop.toTop(content.parent as? View) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6f) })
        }
    }

    private fun bottomNav() = LinearLayout(this).apply {
        setBackgroundColor(BG); setPadding(0, px(10f), 0, px(10f))
        for ((ic, d, n) in listOf(Triple(R.drawable.ic_yt_home_outline, "Главная", "home"), Triple(R.drawable.ic_shorts, "Shorts", "shorts"),
            Triple(R.drawable.ic_yt_account, "Вы", ""))) {
            addView(ImageView(this@YtYouActivity).apply { setImageResource(ic); setColorFilter(Color.WHITE); contentDescription = d; isClickable = true
                setOnClickListener { if (n.isNotEmpty()) nav(n) else ScrollTop.toTop(content.parent as? View) } }, LinearLayout.LayoutParams(0, px(28f), 1f))
        }
    }

    private fun build() {
        // верх: «Аккаунты ⌄» · 🔍 · ⚙
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), px(10f), px(8f), px(10f)) }
        val acc = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(14f), 0, px(10f), 0); isClickable = true
            background = GradientDrawable().apply { setColor(0x33FFFFFF); cornerRadius = px(20f).toFloat() }
            setOnClickListener { nav("act:account") } }
        acc.addView(tv("Аккаунты", 16f, medium = true))
        acc.addView(ImageView(this).apply { setImageResource(R.drawable.ic_expand_more); setColorFilter(WHITE) }, LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginStart = px(6f) })
        top.addView(acc, LinearLayout.LayoutParams(-2, px(40f)))
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(iconBtn(R.drawable.ic_search, "Поиск") { nav("search") }, LinearLayout.LayoutParams(px(48f), px(48f)))
        top.addView(iconBtn(R.drawable.ic_settings, "Настройки") { nav("settings") }, LinearLayout.LayoutParams(px(48f), px(48f)))
        content.addView(top)

        // «История ›»
        val hTitle = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(12f), px(16f), px(12f)); isClickable = true
            setOnClickListener { nav("act:tab:HISTORY") } }
        hTitle.addView(tv("История", 22f, bold = true))
        hTitle.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_chevron); setColorFilter(WHITE) }, LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginStart = px(4f) })
        content.addView(hTitle)
        histRow = LinearLayout(this).apply { setPadding(px(16f), 0, px(4f), 0) }
        content.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(histRow) })

        // «Библиотека» + чипы
        content.addView(tv("Библиотека", 22f, bold = true).apply { setPadding(px(16f), px(24f), px(16f), px(14f)) })
        chipsRow = LinearLayout(this).apply { setPadding(px(16f), 0, px(16f), px(8f)) }
        content.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipsRow) })
        paintChips()
        libList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(8f), 0, 0) }
        content.addView(libList)
    }

    private fun paintChips() {
        chipsRow.removeAllViews()
        listOf("Недавние", "Скачанное", "Плейлисты").forEachIndexed { i, t ->
            val on = i == chip
            val c = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), 0, px(if (i == 0) 8f else 12f), 0); isClickable = true
                background = GradientDrawable().apply { setColor(if (on) WHITE else CHIP); cornerRadius = px(8f).toFloat() }
                setOnClickListener {
                    if (i == 1) { startActivity(Intent(this@YtYouActivity, MainActivity::class.java).putExtra("tab", "files")); return@setOnClickListener }
                    chip = i; paintChips(); paintLib() } }
            c.addView(tv(t, 14.5f, if (on) Color.BLACK else WHITE, medium = true))
            if (i == 0) c.addView(ImageView(this).apply { setImageResource(R.drawable.ic_expand_more); setColorFilter(if (on) Color.BLACK else WHITE) },
                LinearLayout.LayoutParams(px(20f), px(20f)).apply { marginStart = px(4f) })
            chipsRow.addView(c, LinearLayout.LayoutParams(-2, px(34f)).apply { marginEnd = px(8f) })
        }
    }

    private fun dots(click: () -> Unit) = ImageView(this).apply { setImageResource(R.drawable.ic_yt_more_h); setColorFilter(WHITE); scaleType = ImageView.ScaleType.CENTER
        isClickable = true; setOnClickListener { click() } }

    private fun thumb(url: String?, w: Int, progress: Int, badge: Int, stacked: Boolean): View {
        val box = FrameLayout(this)
        if (stacked) box.addView(View(this).apply { clipToOutline = true; outlineProvider = round(px(6f).toFloat()); setBackgroundColor(0xFF4A4646.toInt()) },
            FrameLayout.LayoutParams(w - px(28f), px(12f), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val f = FrameLayout(this).apply { clipToOutline = true; outlineProvider = round(px(12f).toFloat()); setBackgroundColor(CHIP) }
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        ImageLoader.load(iv, url)
        f.addView(iv, FrameLayout.LayoutParams(-1, -1))
        if (progress in 1..100) {
            val p = FrameLayout(this).apply { setBackgroundColor(0x80FFFFFF.toInt()) }
            p.addView(View(this).apply { setBackgroundColor(0xFFFF0033.toInt()) }, FrameLayout.LayoutParams(w * progress / 100, -1))
            f.addView(p, FrameLayout.LayoutParams(-1, px(4f), Gravity.BOTTOM))
        }
        if (badge != 0) f.addView(ImageView(this).apply { setImageResource(badge); setColorFilter(Color.WHITE); scaleType = ImageView.ScaleType.CENTER
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(14f).toFloat() } },
            FrameLayout.LayoutParams(px(42f), px(28f), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
        box.addView(f, FrameLayout.LayoutParams(w, w * 9 / 16).apply { topMargin = if (stacked) px(5f) else 0 })
        return box
    }

    // ---------------- История ----------------

    private fun loadHistory() {
        Thread {
            val list: List<YouTube.Vid> = if (YtAccount.signedIn()) runCatching { YtAccount.historyPage(null).items.take(20) }.getOrDefault(emptyList())
            else Repo.recent.toList().filter { YouTube.isYoutube(it.uri) }.take(20).map { r ->
                val p = Repo.progress[r.uri]
                YouTube.Vid(r.uri, r.name, "", "", YouTube.videoId(r.uri)?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }, -1, -1, r.time, "",
                    progress = if (p != null && p.duration > 0) (p.position * 100 / p.duration).toInt() else -1)
            }
            ui.post { if (!isFinishing) paintHistory(list) }
        }.start()
    }

    private fun paintHistory(list: List<YouTube.Vid>) {
        histRow.removeAllViews()
        if (list.isEmpty()) { histRow.addView(tv(if (YtAccount.signedIn()) "История пуста" else "Войдите в аккаунт — здесь будет история YouTube", 14f, GRAY)); return }
        val w = px(138f)
        list.forEach { v ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true
                setOnClickListener { PlayerActivity.open(this@YtYouActivity, listOf(v.url), listOf(v.title), 0) } }
            card.addView(thumb(v.thumb, w, v.progress, if ("/shorts/" in v.url) R.drawable.ic_shorts else 0, false))
            val r = LinearLayout(this).apply { setPadding(0, px(8f), 0, 0) }
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            c.addView(tv(v.title, 15f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            if (v.channel.isNotBlank()) c.addView(tv(v.channel, 13f, GRAY).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END
                if (v.channelUrl.isNotBlank()) { isClickable = true; setOnClickListener { YtChannelActivity.openAny(this@YtYouActivity, v.channelUrl) } } },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
            r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(dots { vidMenu(v) }, LinearLayout.LayoutParams(px(28f), px(28f)))
            card.setOnLongClickListener { vidMenu(v); true }
            card.addView(r, LinearLayout.LayoutParams(w, -2))
            histRow.addView(card, LinearLayout.LayoutParams(w, -2).apply { marginEnd = px(12f) })
        }
    }

    // ---------------- Библиотека ----------------

    private fun loadLibrary() {
        val ctx = this
        Thread {
            val out = ArrayList<Lib>()
            val signed = YtAccount.signedIn()
            val later = YtStore.later(ctx)
            out += Lib("Смотреть позже", if (signed) "Ограниченный доступ" else "${later.size} видео", later.firstOrNull()?.let { it.thumb ?: thumbOf(it.url) },
                R.drawable.ic_history, false) { nav("act:tab:LATER") }
            if (signed) {
                val liked = runCatching { YtAccount.playlist("LL") }.getOrDefault(emptyList())
                out.add(0, Lib("Понравившиеся", "Ограниченный доступ", liked.firstOrNull()?.let { it.thumb ?: thumbOf(it.url) }, R.drawable.ic_yt_like, false) {
                    YtPlaylistActivity.open(ctx, "LL") })
                runCatching { YtAccount.playlists() }.getOrDefault(emptyList()).forEach { p ->
                    if (p.url.contains("list=LL") || p.url.contains("list=WL")) return@forEach
                    out += Lib(p.name, "Плейлист" + if (p.subs > 0) " · ${p.subs} видео" else "", p.avatar, R.drawable.ic_yt_playlist, true,
                        ytId = com.kino.app.player.YtPlaylist.idOf(p.url)) {
                        YtPlaylistActivity.open(ctx, p.url) }
                }
            }
            YtStore.lists(ctx).forEach { p ->
                out += Lib(p.name, "Kino · Плейлист · ${p.vids.size} видео", p.vids.firstOrNull()?.let { it.thumb ?: thumbOf(it.url) }, R.drawable.ic_yt_playlist, true,
                    kinoId = p.id) {
                    nav("act:plist:" + p.id) }
            }
            ui.post { if (!isFinishing) { libs = out; paintLib(); swipe?.isRefreshing = false } }
        }.start()
    }

    private fun thumbOf(u: String) = YouTube.videoId(u)?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

    private fun paintLib() {
        libList.removeAllViews()
        val l = if (chip == 2) libs.filter { it.playlist } else libs
        if (l.isEmpty()) { libList.addView(ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE) }, LinearLayout.LayoutParams(px(32f), px(32f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(24f) }); return }
        if (tablet) { paintLibGrid(l); return }
        val w = px(148f)
        l.forEach { x ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(8f), px(8f), px(8f)); isClickable = true
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF), null, null)
                setOnClickListener { x.open() } }
            row.addView(thumb(x.thumb, w, -1, x.badge, true), LinearLayout.LayoutParams(w, w * 9 / 16 + px(5f)))
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), 0, 0, 0) }
            c.addView(tv(x.title, 17f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            c.addView(tv(x.sub, 14f, GRAY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
            row.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(dots { libMenu(x) }.apply { contentDescription = "Действия: ${x.title}" }, LinearLayout.LayoutParams(px(36f), px(36f)))
            row.setOnLongClickListener { libMenu(x); true }
            libList.addView(row)
        }
        // ＋ Новый плейлист — внизу списка, как в YouTube
        val add = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(12f), px(8f), px(12f)); isClickable = true
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF), null, null)
            setOnClickListener { createPlaylist() } }
        add.addView(ImageView(this).apply { setImageResource(R.drawable.ic_add); setColorFilter(WHITE); scaleType = ImageView.ScaleType.CENTER
            background = GradientDrawable().apply { setColor(CHIP); cornerRadius = px(10f).toFloat() } }, LinearLayout.LayoutParams(px(56f), px(56f)))
        add.addView(tv("Новый плейлист", 17f, medium = true).apply { setPadding(px(16f), 0, 0, 0) })
        libList.addView(add)
    }

    /** Планшет: плейлисты карточками в несколько колонок (обложка сверху, название и подпись снизу), как в YouTube на планшете. */
    private fun paintLibGrid(l: List<Lib>) {
        val cols = (resources.configuration.screenWidthDp - 76 - 24) / 220
        val n = cols.coerceIn(2, 6)
        val gap = px(12f)
        val all = l.map { it as Lib? } + null   // null — «Новый плейлист»
        all.chunked(n).forEach { chunk ->
            val row = LinearLayout(this).apply { setPadding(px(16f) - gap / 2, 0, px(16f) - gap / 2, gap) }
            chunk.forEach { x ->
                val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(gap / 2, 0, gap / 2, 0); isClickable = true; isFocusable = true
                    background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF), null, null) }
                val w = ((resources.displayMetrics.widthPixels - px(76f + 32f)) / n) - gap
                if (x == null) {
                    card.addView(FrameLayout(this).apply { background = GradientDrawable().apply { setColor(CHIP); cornerRadius = px(12f).toFloat() }
                        addView(ImageView(this@YtYouActivity).apply { setImageResource(R.drawable.ic_add); setColorFilter(WHITE); scaleType = ImageView.ScaleType.CENTER },
                            FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(-1, w * 9 / 16))
                    card.addView(tv("Новый плейлист", 15f, medium = true).apply { setPadding(0, px(8f), 0, 0) })
                    card.setOnClickListener { createPlaylist() }
                } else {
                    card.addView(thumb(x.thumb, w, -1, x.badge, true), LinearLayout.LayoutParams(-1, w * 9 / 16 + px(5f)))
                    val t = LinearLayout(this).apply { gravity = Gravity.TOP; setPadding(0, px(8f), 0, 0) }
                    val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    c.addView(tv(x.title, 15f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                    c.addView(tv(x.sub, 13f, GRAY).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                    t.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
                    t.addView(dots { libMenu(x) }.apply { contentDescription = "Действия: ${x.title}" }, LinearLayout.LayoutParams(px(32f), px(32f)))
                    card.addView(t)
                    card.setOnClickListener { x.open() }
                    card.setOnLongClickListener { libMenu(x); true }
                }
                row.addView(card, LinearLayout.LayoutParams(0, -2, 1f))
            }
            repeat(n - chunk.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
            libList.addView(row)
        }
    }

    private fun libMenu(x: Lib) {
        val items = arrayListOf(YtSheet.Item(R.drawable.ic_play, "Открыть") { x.open() })
        x.ytId?.let { id -> items += YtSheet.Item(R.drawable.ic_share, "Поделиться") { shareText("https://www.youtube.com/playlist?list=$id") } }
        if (x.ytId != null || x.kinoId != null) items += YtSheet.Item(R.drawable.ic_delete, "Удалить плейлист") {
            androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Удалить плейлист «${x.title}»?")
                .setMessage(if (x.ytId != null) "Плейлист удалится из аккаунта YouTube (сохранённый чужой — уберётся из библиотеки)." else "Плейлист Kino удалится с устройства.")
                .setNegativeButton("Оставить", null).setPositiveButton("Удалить") { _, _ ->
                    val kid = x.kinoId
                    if (kid != null) { YtStore.deleteList(this, kid); loadLibrary(); return@setPositiveButton }
                    val id = x.ytId ?: return@setPositiveButton
                    Thread {
                        val r = runCatching { YtAccount.deletePlaylist(id) }.recoverCatching { YtAccount.savePlaylist(id, false) }
                        ui.post { Toast.makeText(this, if (r.isSuccess) "Удалено: «${x.title}»" else "YouTube не удалил: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                            if (r.isSuccess) loadLibrary() }
                    }.start()
                }.show()
        }
        YtSheet.menu(this, items, x.title)
    }

    private fun createPlaylist() {
        val input = android.widget.EditText(this).apply { hint = "Название"; setSingleLine() }
        val pad = FrameLayout(this).apply { setPadding(px(20f), px(8f), px(20f), 0); addView(input) }
        val signed = YtAccount.signedIn()
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle(if (signed) "Новый плейлист YouTube" else "Новый плейлист Kino").setView(pad)
            .setNegativeButton("Отмена", null).setPositiveButton("Создать") { _, _ ->
                val name = input.text.toString().trim().ifBlank { return@setPositiveButton }
                if (!signed) { YtStore.createList(this, name, null); loadLibrary(); return@setPositiveButton }
                val privs = listOf("PRIVATE" to "Ограниченный доступ", "UNLISTED" to "Доступ по ссылке", "PUBLIC" to "Открытый доступ")
                YtSheet.choice(this, "Кто может смотреть", privs.map { it.second }, 0) { w ->
                    Thread {
                        val r = runCatching { YtAccount.createPlaylist(name, null, privs[w].first) }
                        android.util.Log.i("KinoYT", "playlist create → ${r.exceptionOrNull()?.message ?: "ok"}")
                        ui.post { Toast.makeText(this, if (r.isSuccess) "Плейлист «$name» создан" else "YouTube не создал: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                            if (r.isSuccess) loadLibrary() }
                    }.start()
                }
            }.show()
    }

    private fun vidMenu(v: YouTube.Vid) {
        val items = arrayListOf(
            YtSheet.Item(R.drawable.ic_queue, "Добавить в очередь") { YtQueue.add(this, v) },
            YtSheet.Item(R.drawable.ic_yt_save, if (YtStore.isLater(this, v.url)) "Убрать из «Смотреть позже»" else "Сохранить в «Смотреть позже»") {
                Toast.makeText(this, if (YtStore.toggleLater(this, v)) "Добавлено в «Смотреть позже»" else "Убрано", Toast.LENGTH_SHORT).show() },
            Favs.ytItem(this, v),
            YtSheet.Item(R.drawable.ic_add, "Сохранить в плейлист") { YtSave.show(this, v) },
            YtSheet.Item(R.drawable.ic_download, "Скачать") { com.kino.app.player.DownloadService.start(this, v.url, v.title, "", ytHeight = 1080) },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { shareText(v.url) })
        if (v.channelUrl.isNotBlank()) items += YtSheet.Item(R.drawable.ic_people, "Перейти на канал") { YtChannelActivity.openAny(this, v.channelUrl) }
        YtSheet.menu(this, items)
    }

    private fun shareText(t: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Поделиться"))
    }
}
