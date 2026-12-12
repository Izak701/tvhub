package com.kino.app.ui.home

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.kino.app.R
import com.kino.app.ui.ImageLoader
import com.kino.app.ui.Refreshable

/** Главная на телефоне: крупная карточка «Продолжить», затем ряды с картинками. */
class HomeFragment : Fragment(), Refreshable {
    private var home: HomeView? = null
    private var heroBox: FrameLayout? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        val c = requireContext()
        val hv = HomeView(c, tv = false, act = requireActivity())
        val head = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }

        // верхняя строка
        val bar = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(c.px(20f), c.px(14f), c.px(8f), c.px(4f))
        }
        bar.addView(TextView(c).apply {
            text = "Kino"; setTextColor(Color.WHITE); textSize = 28f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        fun btn(icon: Int, desc: String, click: () -> Unit) = ImageView(c).apply {
            setImageResource(icon); setColorFilter(Color.WHITE); contentDescription = desc
            setPadding(c.px(10f), c.px(10f), c.px(10f), c.px(10f))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x1FFFFFFF) }
            setOnClickListener { click() }
        }.also { bar.addView(it, LinearLayout.LayoutParams(c.px(42f), c.px(42f)).apply { leftMargin = c.px(8f) }) }
        bar.addView(TextView(c).apply {
            text = com.kino.app.data.Profiles.current().emoji; textSize = 22f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x1FFFFFFF) }
            setOnClickListener { com.kino.app.ui.ProfileUi.switchDialog(requireActivity()) { text = com.kino.app.data.Profiles.current().emoji; refresh() } }
        }, LinearLayout.LayoutParams(c.px(42f), c.px(42f)))
        btn(R.drawable.ic_link, "Открыть ссылку") { com.kino.app.ui.openUrlDialog(requireContext()) }
        btn(R.drawable.ic_add, "Добавить сайт") { HomeActions.siteDialog(requireActivity(), null) { refresh() } }
        head.addView(bar)

        // строка поиска: ищет на сайтах, где вы смотрели, или в Яндексе
        val search = android.widget.EditText(c).apply {
            hint = "Найти фильм или сериал"; setSingleLine(); textSize = 16f
            setTextColor(Color.WHITE); setHintTextColor(0x99FFFFFF.toInt())
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = c.px(10f)
            if (android.os.Build.VERSION.SDK_INT >= 23) compoundDrawableTintList = android.content.res.ColorStateList.valueOf(0xCCFFFFFF.toInt())
            setPadding(c.px(16f), c.px(12f), c.px(16f), c.px(12f))
            background = GradientDrawable().apply { cornerRadius = c.px(26f).toFloat(); setColor(0x1FFFFFFF); setStroke(c.px(1f), 0x22FFFFFF) }
            setOnEditorActionListener { v, _, _ ->
                val q = text.toString().trim()
                if (q.isNotBlank()) {
                    (c.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .hideSoftInputFromWindow(v.windowToken, 0)
                    HomeActions.searchOnSites(requireActivity(), q)
                }
                true
            }
        }
        // 🎤 справа в строке поиска — голосовой поиск
        search.setPadding(c.px(16f), c.px(12f), c.px(52f), c.px(12f))
        val searchBox = FrameLayout(c)
        searchBox.addView(search, FrameLayout.LayoutParams(-1, -2))
        searchBox.addView(ImageView(c).apply {
            setImageResource(R.drawable.ic_mic); setColorFilter(Color.WHITE); contentDescription = "Голосовой поиск"
            setPadding(c.px(10f), c.px(10f), c.px(10f), c.px(10f))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x1FFFFFFF) }
            setOnClickListener { HomeActions.voice(requireActivity()) { q -> search.setText(q); HomeActions.searchOnSites(requireActivity(), q) } }
        }, FrameLayout.LayoutParams(c.px(40f), c.px(40f), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = c.px(6f) })
        head.addView(searchBox, LinearLayout.LayoutParams(-1, -2).apply { setMargins(c.px(16f), c.px(6f), c.px(16f), c.px(4f)) })

        heroBox = FrameLayout(c)
        head.addView(heroBox, LinearLayout.LayoutParams(-1, -2))
        hv.header = head
        home = hv
        com.kino.app.data.News.load(c) { if (isAdded) refresh() }
        com.kino.app.data.Accounts.load(c) { if (isAdded) refresh() }
        com.kino.app.data.YtContinue.load(c) { if (isAdded) refresh() }
        refresh()
        // потянуть вниз — обновить главную (новинки, аккаунты, «Продолжить» с YouTube)
        return androidx.swiperefreshlayout.widget.SwipeRefreshLayout(c).apply {
            setColorSchemeColors(androidx.core.content.ContextCompat.getColor(c, R.color.accent)); setProgressBackgroundColorSchemeColor(0xFF232327.toInt())
            setOnRefreshListener {
                val done = { post { if (isAdded) { refresh(); isRefreshing = false } } }
                com.kino.app.data.News.load(c, force = true) { post { if (isAdded) refresh() } }
                com.kino.app.data.Accounts.load(c, force = true) { post { if (isAdded) refresh() } }
                com.kino.app.data.YtContinue.load(c, force = true) { done() }
                postDelayed({ isRefreshing = false }, 12000)
            }
            addView(hv, ViewGroup.LayoutParams(-1, -1))
        }
    }

    override fun onResume() {
        super.onResume(); refresh()
        com.kino.app.data.Accounts.load(requireContext()) { if (isAdded) refresh() }
        com.kino.app.data.YtContinue.load(requireContext()) { if (isAdded) refresh() }
    }

    override fun refresh() {
        val hv = home ?: return
        val rows = HomeData.rows(requireContext(), tv = false)
        // первый элемент «Продолжить» — крупно сверху, остальные в ряду
        val contRow = rows.firstOrNull { it.title == "Продолжить просмотр" }
        val first = contRow?.items?.firstOrNull()
        buildHero(first)
        val rest = rows.map { r ->
            if (r === contRow) r.copy(items = r.items.drop(1)) else r
        }.filter { it.items.isNotEmpty() }
        hv.setRows(rest)
    }

    private fun buildHero(item: HomeItem?) {
        val box = heroBox ?: return
        val c = box.context
        box.removeAllViews()
        if (item == null) return
        val r = c.px(22f).toFloat()
        val card = FrameLayout(c).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, r)
            }
            clipToOutline = true
            isClickable = true; isFocusable = true
            elevation = c.px(6f).toFloat()
        }
        box.addView(card, FrameLayout.LayoutParams(-1, c.px(210f)).apply {
            leftMargin = c.px(16f); rightMargin = c.px(16f); topMargin = c.px(10f); bottomMargin = c.px(6f)
        })
        val textBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(c.px(20f), c.px(16f), c.px(20f), c.px(18f)) }


        val info = HomeData.info(item)
        card.background = Tint.gradient(info.title, r)
        card.addView(TextView(c).apply {
            this.text = info.title.trim().take(1).uppercase(); setTextColor(0x33FFFFFF); textSize = 150f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.END or Gravity.BOTTOM; includeFontPadding = false
        }, FrameLayout.LayoutParams(-1, -1))
        val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        card.addView(img, FrameLayout.LayoutParams(-1, -1))
        when (item) {
            is HomeItem.TitleCard -> item.t.backdrop.ifBlank { item.t.poster }.takeIf { it.isNotBlank() }?.let { u ->
                ImageLoader.loadBitmap(u) { b -> if (b != null) img.setImageBitmap(b) }
            }
            is HomeItem.Video -> Covers.video(img, item.r.uri, item.r.page, item.r.name)
            else -> {}
        }
        card.addView(View(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x22000000, 0x55000000, 0xE6000000.toInt()))
        }, FrameLayout.LayoutParams(-1, -1))

        textBox.addView(TextView(c).apply {
            this.text = "ПРОДОЛЖИТЬ"; setTextColor(ContextCompat.getColor(c, R.color.accent)); textSize = 12f
            typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.12f
        })
        textBox.addView(TextView(c).apply {
            this.text = info.title; setTextColor(Color.WHITE); textSize = 22f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, c.px(2f), 0, 0)
        })
        textBox.addView(TextView(c).apply {
            this.text = info.meta; setTextColor(0xCCFFFFFF.toInt()); textSize = 13f; maxLines = 1
            ellipsize = TextUtils.TruncateAt.END; setPadding(0, c.px(4f), 0, c.px(10f))
        })
        val p = HomeData.progressOf(item)
        val line = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        line.addView(pill(c, "▶  Смотреть", true) { HomeActions.click(requireActivity(), item) { refresh() } })
        if (p != null) line.addView(ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progress = (p * 1000).toInt()
            progressTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(c, R.color.accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x55FFFFFF)
        }, LinearLayout.LayoutParams(0, c.px(4f), 1f).apply { leftMargin = c.px(16f) })
        textBox.addView(line)
        card.addView(textBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        card.setOnClickListener { HomeActions.click(requireActivity(), item) { refresh() } }
        card.setOnLongClickListener { HomeActions.long(requireActivity(), item) { refresh() }; true }
    }

    private fun pill(c: android.content.Context, label: String, primary: Boolean, click: () -> Unit) = TextView(c).apply {
        text = label; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        setPadding(c.px(18f), c.px(9f), c.px(18f), c.px(9f))
        background = GradientDrawable().apply { cornerRadius = c.px(22f).toFloat(); setColor(if (primary) Color.WHITE else 0x33FFFFFF) }
        setOnClickListener { click() }
    }
}
