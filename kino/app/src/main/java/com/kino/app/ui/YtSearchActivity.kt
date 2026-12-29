package com.kino.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import com.kino.app.data.YtStore
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount
import com.kino.app.player.YtSearch
import com.kino.app.player.YtSearch.Item

/**
 * Поиск YouTube на телефоне/планшете — как в приложении YouTube:
 * строка «Поиск на YouTube» + 🎤; пока пусто — история (🕘, удержание — удалить), при наборе — подсказки
 * (набранное обычным, остальное жирным, ↖ подставляет в строку); результаты — чипы
 * «Все · Shorts · Видео · Каналы · Плейлисты · Недавно загруженные · Трансляции» и «Фильтры поиска».
 */
class YtSearchActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, q: String? = null) {
            ctx.startActivity(Intent(ctx, YtSearchActivity::class.java).putExtra("q", q)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()
    private val wide by lazy { resources.displayMetrics.widthPixels / resources.displayMetrics.density >= 600 }
    /** Колонок роликов: телефон — 1, планшет вертикально — 2, планшет горизонтально — 3 (как в YouTube). */
    private fun cols(): Int { val dp = resources.configuration.screenWidthDp; return if (dp >= 900) 3 else if (dp >= 600) 2 else 1 }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::results.isInitialized) (results.layoutManager as? GridLayoutManager)?.let { it.spanCount = cols(); it.spanSizeLookup.invalidateSpanIndexCache(); results.requestLayout() }
    }
    private val BG = 0xFF0F0F0F.toInt()
    private val GRAY = 0xFFAAAAAA.toInt()
    private val WHITE = 0xFFF1F1F1.toInt()
    private val CHIP = 0xFF272727.toInt()

    private lateinit var field: EditText
    private lateinit var clearBtn: ImageView
    private lateinit var suggestList: LinearLayout
    private lateinit var suggestScroll: View
    private lateinit var results: RecyclerView
    private lateinit var chipsBar: View
    private lateinit var chipsRow: LinearLayout
    private lateinit var spinner: ProgressBar

    private var query = ""
    private var filters = YtSearch.Filters()
    private var items: List<Item> = emptyList()
    private var next: String? = null
    private var loadingMore = false
    private var token = 0
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG; window.navigationBarColor = BG
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        // верх: ← [Поиск на YouTube ✕] 🎤
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(4f), px(6f), px(8f), px(6f)) }
        bar.addView(iconBtn(R.drawable.ic_back, "Назад") { onBackPressedDispatcher.onBackPressed() }, LinearLayout.LayoutParams(px(46f), px(46f)))
        val box = FrameLayout(this).apply { background = GradientDrawable().apply { setColor(CHIP); cornerRadius = px(20f).toFloat() } }
        field = EditText(this).apply {
            hint = "Поиск на YouTube"; setHintTextColor(GRAY); setTextColor(Color.WHITE); textSize = 16f; background = null; setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH; setPadding(px(16f), 0, px(40f), 0)
            setOnEditorActionListener { _, _, _ -> submit(text.toString()); true }
            setOnFocusChangeListener { _, f -> if (f) showSuggest() }
            setOnClickListener { showSuggest() }
        }
        box.addView(field, FrameLayout.LayoutParams(-1, px(40f), Gravity.CENTER_VERTICAL))
        clearBtn = iconBtn(R.drawable.ic_close_x, "Очистить") { field.setText(""); showSuggest(); keyboard(true) }.apply { visibility = View.GONE }
        box.addView(clearBtn, FrameLayout.LayoutParams(px(40f), px(40f), Gravity.END or Gravity.CENTER_VERTICAL))
        bar.addView(box, LinearLayout.LayoutParams(0, px(40f), 1f).apply { marginStart = px(4f); marginEnd = px(8f) })
        bar.addView(iconBtn(R.drawable.ic_mic, "Голосовой поиск") { Voice.listen(this, "Что найти на YouTube?") { q -> field.setText(q); submit(q) } }.apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CHIP) } }, LinearLayout.LayoutParams(px(40f), px(40f)))
        root.addView(bar)

        // чипы результатов + «Фильтры»
        chipsRow = LinearLayout(this).apply { setPadding(px(12f), px(4f), px(12f), px(8f)); gravity = Gravity.CENTER_VERTICAL }
        chipsBar = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipsRow); visibility = View.GONE }
        root.addView(chipsBar)

        val body = FrameLayout(this)
        results = RecyclerView(this).apply {
            itemAnimator = null; clipToPadding = false; setPadding(0, 0, 0, px(24f))
            layoutManager = GridLayoutManager(this@YtSearchActivity, cols()).apply {
                val glm = this
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(p: Int) = if (items.getOrNull(p) is Item.Video || items.getOrNull(p) is Item.Playlist) 1 else glm.spanCount
                }
            }
            adapter = this@YtSearchActivity.adapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if ((rv.layoutManager as LinearLayoutManager).findLastVisibleItemPosition() >= items.size - 4) more()
                }
            })
            visibility = View.GONE
        }
        body.addView(results, FrameLayout.LayoutParams(-1, -1))
        suggestList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        suggestScroll = android.widget.ScrollView(this).apply { addView(suggestList); setBackgroundColor(BG) }
        body.addView(suggestScroll, FrameLayout.LayoutParams(-1, -1))
        spinner = ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE); visibility = View.GONE }
        body.addView(spinner, FrameLayout.LayoutParams(px(40f), px(40f), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = px(80f) })
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clearBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (field.hasFocus() && suggestScroll.visibility == View.VISIBLE) { ui.removeCallbacks(sugRun); ui.postDelayed(sugRun, 200) }
            }
        })
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // из подсказок поверх результатов — назад к результатам
                if (suggestScroll.visibility == View.VISIBLE && query.isNotEmpty()) { field.setText(query); showResults(); keyboard(false) } else finish()
            }
        })
        val q0 = intent.getStringExtra("q")
        if (!q0.isNullOrBlank()) { field.setText(q0); submit(q0) } else { showSuggest(); field.requestFocus(); ui.postDelayed({ keyboard(true) }, 150) }
    }

    // ---------------- подсказки и история ----------------

    private val sugRun = Runnable { paintSuggest() }

    private fun showSuggest() {
        suggestScroll.visibility = View.VISIBLE; results.visibility = View.GONE; chipsBar.visibility = View.GONE; spinner.visibility = View.GONE
        paintSuggest()
    }

    private fun showResults() {
        suggestScroll.visibility = View.GONE; results.visibility = View.VISIBLE; chipsBar.visibility = View.VISIBLE
        field.clearFocus()
    }

    private fun paintSuggest() {
        val q = field.text.toString().trim()
        if (q.isEmpty()) { paintRows(YtSearch.history(this).take(30).map { it to true }, ""); return }
        // сначала — подходящие из истории, следом — подсказки YouTube
        val hist = YtSearch.history(this).filter { it.startsWith(q, true) && !it.equals(q, true) }.take(3)
        paintRows(hist.map { it to true }, q)
        Thread {
            val l = runCatching { YouTube.suggest(q) }.getOrDefault(emptyList())
            ui.post {
                if (isFinishing || field.text.toString().trim() != q) return@post
                paintRows(hist.map { it to true } + l.filter { s -> hist.none { it.equals(s, true) } }.map { it to false }, q)
            }
        }.start()
    }

    private fun paintRows(rows: List<Pair<String, Boolean>>, typed: String) {
        suggestList.removeAllViews()
        rows.forEach { (s, hist) ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), 0, px(4f), 0); isClickable = true
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22FFFFFF), null, null)
                setOnClickListener { field.setText(s); submit(s) }
                if (hist) setOnLongClickListener {
                    androidx.appcompat.app.AlertDialog.Builder(this@YtSearchActivity).setTitle(s).setMessage("Удалить из истории поиска?")
                        .setNegativeButton("Отмена", null).setPositiveButton("Удалить") { _, _ -> YtSearch.forget(this@YtSearchActivity, s); paintSuggest() }.show()
                    true } }
            row.addView(ImageView(this).apply { setImageResource(if (hist) R.drawable.ic_history else R.drawable.ic_search); setColorFilter(WHITE) },
                LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginEnd = px(20f) })
            // как в YouTube: набранное — обычным, остальное — жирным
            val t = SpannableStringBuilder(s)
            if (typed.isNotEmpty() && s.startsWith(typed, true) && s.length > typed.length)
                t.setSpan(StyleSpan(Typeface.BOLD), typed.length, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            else if (typed.isEmpty()) Unit else t.setSpan(StyleSpan(Typeface.BOLD), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            row.addView(TextView(this).apply { text = t; setTextColor(WHITE); textSize = 16f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, -2, 1f))
            // ↖ — подставить в строку, не искать
            row.addView(iconBtn(R.drawable.ic_north_west, "В строку поиска") { field.setText("$s "); field.setSelection(field.text.length); keyboard(true) },
                LinearLayout.LayoutParams(px(48f), px(52f)))
            suggestList.addView(row, LinearLayout.LayoutParams(-1, px(52f)))
        }
        if (typed.isEmpty() && rows.isNotEmpty()) suggestList.addView(TextView(this).apply {
            text = "Очистить историю поиска"; setTextColor(0xFF3EA6FF.toInt()); textSize = 14f; setPadding(px(16f), px(14f), px(16f), px(14f)); isClickable = true
            setOnClickListener { YtSearch.clear(this@YtSearchActivity); paintSuggest() } })
    }

    // ---------------- поиск ----------------

    private fun submit(q0: String) {
        val q = q0.trim()
        if (q.isEmpty()) return
        // ссылка на ролик/канал/плейлист — сразу открываем
        if (YouTube.isYoutube(q)) {
            when {
                q.contains("list=") -> YtPlaylistActivity.open(this, q)
                Regex("/(@|channel/|c/|user/)").containsMatchIn(q) -> YtChannelActivity.openAny(this, q)
                else -> PlayerActivity.open(this, listOf(q), listOf("YouTube"), 0)
            }
            return
        }
        YtSearch.remember(this, q)
        query = q
        keyboard(false)
        showResults(); paintChips()
        run(fresh = true)
    }

    private fun run(fresh: Boolean) {
        val my = ++token
        items = emptyList(); next = null; adapter.notifyDataSetChanged()
        spinner.visibility = View.VISIBLE
        val q = query; val f = filters
        Thread {
            val r = runCatching { YtSearch.search(q, f) }
            ui.post {
                if (my != token || isFinishing) return@post
                spinner.visibility = View.GONE
                android.util.Log.i("KinoYT", "search n=${r.getOrNull()?.items?.size ?: -1}")
                r.onSuccess { p -> items = p.items; next = p.next; adapter.notifyDataSetChanged(); results.scrollToPosition(0)
                    if (p.items.isEmpty()) Toast.makeText(this, "Ничего не нашлось — попробуйте другие фильтры", Toast.LENGTH_SHORT).show() }
                    .onFailure { e -> Toast.makeText(this, "YouTube не ответил: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun more() {
        val t = next ?: return
        if (loadingMore) return
        loadingMore = true
        val my = token
        Thread {
            val r = runCatching { YtSearch.more(t) }
            ui.post {
                loadingMore = false
                if (my != token) return@post
                r.onSuccess { p ->
                    next = p.next
                    val have = items.mapNotNull { (it as? Item.Video)?.v?.url }.toHashSet()
                    val add = p.items.filter { it !is Item.Video || it.v.url !in have }
                    if (add.isEmpty()) { if (p.next == t) next = null; return@onSuccess }
                    val from = items.size; items = items + add; adapter.notifyItemRangeInserted(from, add.size)
                }.onFailure { next = null }
            }
        }.start()
    }

    // ---------------- чипы и фильтры ----------------

    private class ChipDef(val label: String, val f: (YtSearch.Filters) -> YtSearch.Filters, val on: (YtSearch.Filters) -> Boolean)
    private val chipDefs = listOf(
        ChipDef("Все", { YtSearch.Filters() }, { it.empty }),
        ChipDef("Shorts", { it.copy(type = if (it.type == 9) 0 else 9) }, { it.type == 9 }),
        ChipDef("Видео", { it.copy(type = if (it.type == 1) 0 else 1) }, { it.type == 1 }),
        ChipDef("Каналы", { it.copy(type = if (it.type == 2) 0 else 2) }, { it.type == 2 }),
        ChipDef("Плейлисты", { it.copy(type = if (it.type == 3) 0 else 3) }, { it.type == 3 }),
        ChipDef("Недавно загруженные", { it.copy(sort = if (it.sort == 2) 0 else 2) }, { it.sort == 2 }),
        ChipDef("Трансляции", { it.copy(live = !it.live) }, { it.live }))

    private fun paintChips() {
        chipsRow.removeAllViews()
        // «Фильтры» — значок слева, как в YouTube
        chipsRow.addView(iconBtn(R.drawable.ic_tune, "Фильтры поиска") { filterSheet() }.apply {
            background = GradientDrawable().apply { setColor(if (filters.empty) CHIP else 0xFF3EA6FF.toInt()); cornerRadius = px(8f).toFloat() } },
            LinearLayout.LayoutParams(px(40f), px(34f)).apply { marginEnd = px(8f) })
        chipDefs.forEach { d ->
            val on = d.on(filters)
            chipsRow.addView(TextView(this).apply {
                text = d.label; textSize = 14f; gravity = Gravity.CENTER; setPadding(px(12f), 0, px(12f), 0)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (on) Color.BLACK else WHITE)
                background = GradientDrawable().apply { setColor(if (on) Color.WHITE else CHIP); cornerRadius = px(8f).toFloat() }
                isClickable = true; setOnClickListener { this@YtSearchActivity.filters = d.f(this@YtSearchActivity.filters); paintChips(); run(fresh = true) }
            }, LinearLayout.LayoutParams(-2, px(34f)).apply { marginEnd = px(8f) })
        }
    }

    /** «Фильтры поиска» — как в YouTube: Приоритет, Тип, Дата загрузки, Длительность. */
    private fun filterSheet() {
        var f = filters
        val d = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(8f), px(16f), px(16f)); setBackgroundColor(0xFF212121.toInt()) }
        col.addView(View(this).apply { background = GradientDrawable().apply { setColor(0x66FFFFFF); cornerRadius = px(2f).toFloat() } },
            LinearLayout.LayoutParams(px(40f), px(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = px(12f) })
        col.addView(TextView(this).apply { text = "Фильтры поиска"; setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD })
        val groups = ArrayList<() -> Unit>()
        fun group(title: String, opts: List<Pair<String, Int>>, get: (YtSearch.Filters) -> Int, set: (YtSearch.Filters, Int) -> YtSearch.Filters) {
            col.addView(TextView(this).apply { text = title; setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(0, px(18f), 0, px(10f)) })
            val wrap = com.google.android.material.chip.ChipGroup(this).apply { chipSpacingHorizontal = px(8f) }
            val views = opts.map { (label, v) ->
                TextView(this).apply { text = label; textSize = 14f; gravity = Gravity.CENTER; setPadding(px(14f), px(8f), px(14f), px(8f))
                    isClickable = true; setOnClickListener { f = set(f, v); groups.forEach { it() } } } to v }
            views.forEach { wrap.addView(it.first) }
            col.addView(wrap)
            val paint = { views.forEach { (tv, v) -> val on = get(f) == v
                tv.setTextColor(if (on) Color.BLACK else WHITE)
                tv.background = GradientDrawable().apply { setColor(if (on) Color.WHITE else CHIP); cornerRadius = px(8f).toFloat() } } }
            groups += paint; paint()
        }
        group("Приоритет", listOf("Релевантность" to 0, "Популярность" to 3, "Дата загрузки" to 2), { it.sort }) { x, v -> x.copy(sort = v) }
        group("Тип", listOf("Все" to 0, "Видео" to 1, "Shorts" to 9, "Каналы" to 2, "Плейлисты" to 3, "Фильмы" to 4), { it.type }) { x, v -> x.copy(type = v) }
        group("Дата загрузки", listOf("За всё время" to 0, "За последний час" to 1, "Сегодня" to 2, "На этой неделе" to 3, "В этом месяце" to 4, "В этом году" to 5), { it.date }) { x, v -> x.copy(date = v) }
        group("Длительность", listOf("Любая" to 0, "Меньше 4 минут" to 1, "4–20 минут" to 3, "Больше 20 минут" to 2), { it.duration }) { x, v -> x.copy(duration = v) }
        group("Особенности", listOf("Без отбора" to 0, "Трансляции" to 1), { if (it.live) 1 else 0 }) { x, v -> x.copy(live = v == 1) }
        val btns = LinearLayout(this).apply { gravity = Gravity.END; setPadding(0, px(20f), 0, 0) }
        btns.addView(TextView(this).apply { text = "Сбросить"; setTextColor(0xFF3EA6FF.toInt()); textSize = 15f; setPadding(px(16f), px(10f), px(16f), px(10f))
            setOnClickListener { f = YtSearch.Filters(); groups.forEach { it() } } })
        btns.addView(TextView(this).apply { text = "Применить"; setTextColor(Color.BLACK); textSize = 15f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(px(20f), px(10f), px(20f), px(10f)); background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = px(20f).toFloat() }
            setOnClickListener { this@YtSearchActivity.filters = f; d.dismiss(); paintChips(); run(fresh = true) } })
        col.addView(btns)
        d.setContentView(android.widget.ScrollView(this).apply { addView(col) })
        d.show()
    }

    // ---------------- карточки результатов ----------------

    private fun iconBtn(ic: Int, desc: String, click: () -> Unit) = ImageView(this).apply {
        setImageResource(ic); setColorFilter(WHITE); contentDescription = desc; scaleType = ImageView.ScaleType.CENTER; isClickable = true
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF), null, null)
        setOnClickListener { click() } }
    private fun tv(t: CharSequence, size: Float, color: Int = WHITE, medium: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private fun round(r: Float) = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, px(r).toFloat()) } }
    private fun circle() = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) } }
    private fun dur(sec: Long): String { if (sec <= 0) return ""; val h = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s) }
    private fun keyboard(show: Boolean) {
        val im = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        if (show) { field.requestFocus(); im.showSoftInput(field, 0) } else im.hideSoftInputFromWindow(field.windowToken, 0)
    }

    private fun videoCard(v: YouTube.Vid): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true; setPadding(if (wide) px(8f) else 0, 0, if (wide) px(8f) else 0, px(18f))
            setOnClickListener { play(v) }; setOnLongClickListener { menu(v); true } }
        val f = FrameLayout(this).apply { setBackgroundColor(CHIP); if (wide) { clipToOutline = true; outlineProvider = round(12f) } }
        f.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; ImageLoader.load(this, v.thumb) }, FrameLayout.LayoutParams(-1, -1))
        val live = v.duration <= 0 && (v.dateText.contains("смотрят", true) || v.dateText.contains("в эфире", true) || v.dateText.contains("зрител", true) || v.dateText.contains("watching", true))
        val badge = if (live) "В ЭФИРЕ" else dur(v.duration)
        if (badge.isNotEmpty()) f.addView(tv(badge, 12f, Color.WHITE, medium = true).apply { setPadding(px(5f), px(1f), px(5f), px(1f))
            background = GradientDrawable().apply { setColor(if (live) 0xFFCC0000.toInt() else 0xCC000000.toInt()); cornerRadius = px(4f).toFloat() } },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
        if (v.progress in 1..100) {
            val p = FrameLayout(this).apply { setBackgroundColor(0x66FFFFFF) }
            val w = if (wide) resources.displayMetrics.widthPixels / 2 else resources.displayMetrics.widthPixels
            p.addView(View(this).apply { setBackgroundColor(0xFFFF0033.toInt()) }, FrameLayout.LayoutParams(w * v.progress / 100, -1))
            f.addView(p, FrameLayout.LayoutParams(-1, px(3f), Gravity.BOTTOM))
        }
        val cw = if (wide) resources.displayMetrics.widthPixels / 2 - px(16f) else resources.displayMetrics.widthPixels
        box.addView(f, LinearLayout.LayoutParams(-1, cw * 9 / 16))
        val row = LinearLayout(this).apply { setPadding(px(12f), px(10f), 0, 0) }
        val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = circle(); setBackgroundColor(CHIP)
            isClickable = true; setOnClickListener { if (v.channelUrl.isNotBlank()) YtChannelActivity.openAny(this@YtSearchActivity, v.channelUrl) } }
        ImageLoader.load(av, v.avatar)
        row.addView(av, LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginEnd = px(12f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(v.title, 15.5f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.05f) })
        col.addView(tv(listOf(v.channel, v.dateText.replace(" · ", " • ")).filter { it.isNotBlank() }.joinToString(" • "), 12.5f, GRAY).apply {
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, px(3f), 0, 0) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(iconBtn(R.drawable.ic_more_vert, "Ещё") { menu(v) }, LinearLayout.LayoutParams(px(40f), px(36f)))
        box.addView(row)
        return box
    }

    private fun channelCard(c: Item.Channel): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(10f), px(16f), px(22f)); isClickable = true
            setOnClickListener { YtChannelActivity.openAny(this@YtSearchActivity, c.c.url) } }
        val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; outlineProvider = circle(); setBackgroundColor(CHIP) }
        ImageLoader.load(av, c.c.avatar)
        row.addView(av, LinearLayout.LayoutParams(px(88f), px(88f)).apply { marginStart = px(12f); marginEnd = px(28f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(c.c.name, 17f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        if (c.handle.isNotBlank()) col.addView(tv(c.handle, 13f, GRAY).apply { setPadding(0, px(4f), 0, 0) })
        if (c.meta.isNotBlank()) col.addView(tv(c.meta, 13f, GRAY))
        val subbed = YtStore.subscribed(this, c.c.url)
        val sub = tv(if (subbed) "Вы подписаны" else "Подписаться", 14f, if (subbed) WHITE else Color.BLACK, medium = true).apply {
            gravity = Gravity.CENTER; setPadding(px(16f), 0, px(16f), 0)
            background = GradientDrawable().apply { setColor(if (subbed) CHIP else Color.WHITE); cornerRadius = px(18f).toFloat() } }
        sub.setOnClickListener {
            val on = !YtStore.subscribed(this, c.c.url)
            if (on) YtStore.subscribe(this, c.c) else YtStore.unsubscribe(this, c.c.url)
            sub.text = if (on) "Вы подписаны" else "Подписаться"; sub.setTextColor(if (on) WHITE else Color.BLACK)
            sub.background = GradientDrawable().apply { setColor(if (on) CHIP else Color.WHITE); cornerRadius = px(18f).toFloat() }
            if (YtAccount.signedIn()) Thread { runCatching { val id = c.c.url.substringAfterLast("/"); if (on) YtAccount.subscribe(id) else YtAccount.unsubscribe(id) } }.start()
        }
        col.addView(sub, LinearLayout.LayoutParams(-2, px(36f)).apply { topMargin = px(10f) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    private fun shortThumb(v: YouTube.Vid) = v.thumb ?: YouTube.videoId(v.url)?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

    /** фильтр «Shorts» — сеткой в 2 столбца, как в YouTube */
    private fun shortsGrid(s: Item.Shorts): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12f), 0, px(12f), 0) }
        val cols = if (wide) 4 else 2
        val w = (resources.displayMetrics.widthPixels - px(24f) - px(8f) * (cols - 1)) / cols
        s.items.chunked(cols).forEachIndexed { r, row ->
            val line = LinearLayout(this)
            row.forEachIndexed { c, v ->
                val i = r * cols + c
                val f = FrameLayout(this).apply { clipToOutline = true; outlineProvider = round(10f); setBackgroundColor(CHIP)
                    setOnClickListener { ShortsActivity.open(this@YtSearchActivity, s.items.map { it.url }, s.items.map { it.title.ifBlank { "Shorts" } }, i) } }
                f.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; ImageLoader.load(this, shortThumb(v)) }, FrameLayout.LayoutParams(-1, -1))
                f.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0)) },
                    FrameLayout.LayoutParams(-1, px(90f), Gravity.BOTTOM))
                val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10f), 0, px(10f), px(10f)) }
                t.addView(tv(v.title, 14f, Color.WHITE, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                if (v.dateText.isNotBlank()) t.addView(tv(v.dateText.substringBefore(" · "), 12.5f, 0xFFDDDDDD.toInt()).apply { maxLines = 1 })
                f.addView(t, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                line.addView(f, LinearLayout.LayoutParams(w, w * 16 / 9).apply { if (c < cols - 1) marginEnd = px(8f) })
            }
            box.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8f) })
        }
        return box
    }

    private fun shortsShelf(s: Item.Shorts): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4f), 0, px(22f)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), 0, px(16f), px(12f)) }
        head.addView(ImageView(this).apply { setImageResource(R.drawable.ic_shorts); setColorFilter(0xFFFF0033.toInt()) }, LinearLayout.LayoutParams(px(26f), px(26f)).apply { marginEnd = px(8f) })
        head.addView(tv(if (s.title.equals("Shorts", true)) "Shorts" else s.title, 19f, medium = true))
        box.addView(head)
        val w = if (wide) px(170f) else ((resources.displayMetrics.widthPixels - px(40f)) / 2)
        val rv = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@YtSearchActivity, RecyclerView.HORIZONTAL, false); clipToPadding = false
            setPadding(px(12f), 0, px(12f), 0); isNestedScrollingEnabled = false }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = s.items.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(FrameLayout(p.context)) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val v = s.items[i]
                val f = h.itemView as FrameLayout; f.removeAllViews()
                f.layoutParams = RecyclerView.LayoutParams(w, w * 16 / 9).apply { setMargins(px(4f), 0, px(4f), 0) }
                f.clipToOutline = true; f.outlineProvider = round(10f); f.setBackgroundColor(CHIP)
                f.addView(ImageView(this@YtSearchActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; ImageLoader.load(this, shortThumb(v)) }, FrameLayout.LayoutParams(-1, -1))
                f.addView(View(this@YtSearchActivity).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0)) },
                    FrameLayout.LayoutParams(-1, px(90f), Gravity.BOTTOM))
                val c = LinearLayout(this@YtSearchActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10f), 0, px(10f), px(10f)) }
                c.addView(tv(v.title, 14f, Color.WHITE, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                if (v.dateText.isNotBlank()) c.addView(tv(v.dateText.substringBefore(" · "), 12.5f, 0xFFDDDDDD.toInt()).apply { maxLines = 1 })
                f.addView(c, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                f.setOnClickListener { ShortsActivity.open(this@YtSearchActivity, s.items.map { it.url }, s.items.map { it.title.ifBlank { "Shorts" } }, i) }
            }
        }
        box.addView(rv, LinearLayout.LayoutParams(-1, w * 16 / 9))
        return box
    }

    private fun playlistCard(p: Item.Playlist): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true; setPadding(if (wide) px(8f) else px(12f), 0, if (wide) px(8f) else px(12f), px(18f))
            setOnClickListener { YtPlaylistActivity.open(this@YtSearchActivity, p.id) } }
        val stack = FrameLayout(this)
        stack.addView(View(this).apply { clipToOutline = true; outlineProvider = round(8f); setBackgroundColor(0xFF6E6A80.toInt()) },
            FrameLayout.LayoutParams(-1, px(12f)).apply { setMargins(px(18f), 0, px(18f), 0) })
        val f = FrameLayout(this).apply { clipToOutline = true; outlineProvider = round(12f); setBackgroundColor(CHIP) }
        f.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; ImageLoader.load(this, p.thumb) }, FrameLayout.LayoutParams(-1, -1))
        if (p.count.isNotBlank()) {
            val b = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(6f), px(2f), px(8f), px(2f))
                background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(4f).toFloat() } }
            b.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_playlist); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams(px(16f), px(16f)).apply { marginEnd = px(4f) })
            b.addView(tv(p.count, 12f, Color.WHITE, medium = true))
            f.addView(b, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
        }
        val cw = (if (wide) resources.displayMetrics.widthPixels / 2 - px(16f) else resources.displayMetrics.widthPixels - px(24f))
        stack.addView(f, FrameLayout.LayoutParams(-1, cw * 9 / 16).apply { topMargin = px(6f) })
        box.addView(stack)
        box.addView(tv(p.title, 15.5f, medium = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, px(10f), 0, 0) })
        box.addView(tv(listOf(p.owner, "Плейлист").filter { it.isNotBlank() }.joinToString(" • "), 12.5f, GRAY).apply { setPadding(0, px(3f), 0, 0) })
        box.addView(tv("Посмотреть весь плейлист", 12.5f, GRAY, medium = true).apply { setPadding(0, px(3f), 0, 0) })
        return box
    }

    private fun shelfHeader(title: String) = tv(title, 19f, medium = true).apply { setPadding(px(16f), px(8f), px(16f), px(12f)) }

    private fun related(r: Item.Related): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(4f), px(16f), px(22f)) }
        box.addView(tv("Люди также ищут", 19f, medium = true).apply { setPadding(0, 0, 0, px(12f)) })
        r.queries.chunked(2).forEach { pair ->
            val row = LinearLayout(this)
            pair.forEach { q -> row.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), 0, px(12f), 0); isClickable = true
                background = GradientDrawable().apply { setColor(CHIP); cornerRadius = px(10f).toFloat() }
                addView(ImageView(this@YtSearchActivity).apply { setImageResource(R.drawable.ic_search); setColorFilter(WHITE) }, LinearLayout.LayoutParams(px(18f), px(18f)).apply { marginEnd = px(8f) })
                addView(tv(q, 14f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                setOnClickListener { field.setText(q); submit(q) }
            }, LinearLayout.LayoutParams(0, px(44f), 1f).apply { setMargins(0, 0, px(8f), px(8f)) }) }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            box.addView(row)
        }
        return box
    }

    private fun play(v: YouTube.Vid) {
        val vids = items.filterIsInstance<Item.Video>().map { it.v }
        val i = vids.indexOf(v).coerceAtLeast(0)
        val q = vids.drop(i).take(50)
        PlayerActivity.open(this, q.map { it.url }, q.map { it.title }, 0)
    }

    private fun menu(v: YouTube.Vid) {
        val items = arrayListOf(
            YtSheet.Item(R.drawable.ic_queue, "Добавить в очередь") { YtQueue.add(this, v) },
            YtSheet.Item(R.drawable.ic_yt_save, if (YtStore.isLater(this, v.url)) "Убрать из «Смотреть позже»" else "Сохранить в «Смотреть позже»") {
                Toast.makeText(this, if (YtStore.toggleLater(this, v)) "Добавлено в «Смотреть позже»" else "Убрано", Toast.LENGTH_SHORT).show() },
            Favs.ytItem(this, v),
            YtSheet.Item(R.drawable.ic_add, "Сохранить в плейлист") { YtSave.show(this, v) },
            YtSheet.Item(R.drawable.ic_download, "Скачать") { com.kino.app.player.DownloadService.start(this, v.url, v.title, "", ytHeight = 1080) },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, v.url), "Поделиться")) })
        if (v.channelUrl.isNotBlank()) items += YtSheet.Item(R.drawable.ic_people, "Перейти на канал") { YtChannelActivity.openAny(this, v.channelUrl) }
        YtSheet.menu(this, items)
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = items.size
        override fun getItemViewType(p: Int) = p
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(-1, -2) }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            val f = h.itemView as FrameLayout
            f.removeAllViews()
            val v: View = when (val it = items[p]) {
                is Item.Video -> videoCard(it.v)
                is Item.Channel -> channelCard(it)
                is Item.Shorts -> if (filters.type == 9) shortsGrid(it) else shortsShelf(it)
                is Item.Playlist -> playlistCard(it)
                is Item.Shelf -> LinearLayout(this@YtSearchActivity).apply { orientation = LinearLayout.VERTICAL
                    if (it.title.isNotBlank()) addView(shelfHeader(it.title))
                    it.items.take(4).forEach { x -> addView(videoCard(x)) } }
                is Item.Related -> related(it)
            }
            f.addView(v, FrameLayout.LayoutParams(-1, -2))
        }
    }
}
