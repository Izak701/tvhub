package com.kino.app.ui

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.Repo
import com.kino.app.ui.home.Covers
import com.kino.app.ui.home.HomeActions
import com.kino.app.ui.home.Tint

/** История и избранное: сетка карточек с обложками, как на главной. Телефон — переключатель сверху, ТВ — два пункта меню слева. */
class RecentFragment : Fragment(R.layout.fragment_recent), Refreshable {
    private var empty: TextView? = null
    private val adapter = Cards()
    private var fav = false
    private var head: View? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        empty = view.findViewById(R.id.empty)
        head = view
        fav = savedInstanceState?.getBoolean("fav") ?: (arguments?.getBoolean("fav") == true)
        view.findViewById<View>(R.id.tabHist).setOnClickListener { fav = false; refresh() }
        view.findViewById<View>(R.id.tabFav).setOnClickListener { fav = true; refresh() }
        if (isTv(requireContext())) view.findViewById<View>(R.id.tabs).visibility = View.GONE
        view.findViewById<RecyclerView>(R.id.list).apply {
            val cols = (resources.configuration.screenWidthDp / 190).coerceIn(2, 6)
            layoutManager = GridLayoutManager(context, cols)
            adapter = this@RecentFragment.adapter
            itemAnimator = null
        }
        view.findViewById<ImageButton>(R.id.clearBtn).setOnClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle("Очистить историю?")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Очистить") { _, _ -> Repo.clearRecent(); refresh() }.show()
        }
        refresh()
    }

    override fun refresh() {
        val v = head ?: return
        adapter.items = if (fav) Repo.favList() else Repo.recent.filter { !com.kino.app.player.YouTube.isYoutube(it.uri) }   // YouTube — в своей истории
        v.findViewById<TextView>(R.id.header).text = if (fav) "Избранное" else "История"
        v.findViewById<View>(R.id.clearBtn).visibility = if (fav) View.GONE else View.VISIBLE
        empty?.text = if (fav) "Здесь будет всё, что вы отметите ★:\nв браузере Kino — звезда вверху страницы,\nв плеере и на YouTube — меню ⋮" else "Пока ничего не смотрели"
        for ((id, on) in listOf(R.id.tabHist to !fav, R.id.tabFav to fav))
            v.findViewById<TextView>(id).setBackgroundResource(if (on) R.drawable.bg_accent_pill else R.drawable.bg_chip_btn)
        empty?.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putBoolean("fav", fav) }

    private inner class VH(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        lateinit var image: ImageView
        lateinit var letter: TextView
        lateinit var badge: TextView
        lateinit var site: TextView
        lateinit var title: TextView
        lateinit var meta: TextView
        lateinit var bar: ProgressBar
        lateinit var frame: FrameLayout
    }

    private inner class Cards : RecyclerView.Adapter<VH>() {
        var items: List<Repo.Recent> = emptyList()
            set(v) { field = v; notifyDataSetChanged() }

        override fun getItemCount() = items.size

        private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val c = parent.context
            val root = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(-1, -2)
                setPadding(dp(6f), dp(6f), dp(6f), dp(10f))
                isClickable = true; isFocusable = true
                val ta = c.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                if (android.os.Build.VERSION.SDK_INT >= 23) foreground = ta.getDrawable(0)
                ta.recycle()
            }
            val h = VH(root)
            val r = dp(14f).toFloat()
            // обложка 16:9
            h.frame = object : FrameLayout(c) {
                override fun onMeasure(w: Int, hs: Int) {
                    val width = MeasureSpec.getSize(w)
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY))
                }
            }.apply {
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, r)
                }
                clipToOutline = true
            }
            root.addView(h.frame, LinearLayout.LayoutParams(-1, -2))
            h.letter = TextView(c).apply {
                setTextColor(0x40FFFFFF); typeface = Typeface.DEFAULT_BOLD; textSize = 64f
                gravity = Gravity.END or Gravity.BOTTOM; includeFontPadding = false; setPadding(0, 0, dp(8f), dp(-4f))
            }
            h.frame.addView(h.letter, FrameLayout.LayoutParams(-1, -1))
            h.frame.addView(ImageView(c).apply {
                setImageResource(R.drawable.ic_play); setColorFilter(0x99FFFFFF.toInt())
            }, FrameLayout.LayoutParams(dp(34f), dp(34f), Gravity.CENTER))
            h.image = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            h.frame.addView(h.image, FrameLayout.LayoutParams(-1, -1))
            h.frame.addView(View(c).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x33000000, 0x00000000, 0x99000000.toInt()))
            }, FrameLayout.LayoutParams(-1, -1))
            fun chip() = TextView(c).apply {
                setTextColor(Color.WHITE); textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(7f), dp(3f), dp(7f), dp(3f)); maxLines = 1
                background = GradientDrawable().apply { cornerRadius = dp(8f).toFloat(); setColor(0xB3000000.toInt()) }
            }
            h.site = chip()
            h.frame.addView(h.site, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(7f), dp(7f), dp(7f), 0) })
            h.badge = chip()
            h.frame.addView(h.badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(7f), dp(10f)) })
            h.bar = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progressTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(c, R.color.accent))
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x55FFFFFF)
            }
            h.frame.addView(h.bar, FrameLayout.LayoutParams(-1, dp(4f), Gravity.BOTTOM))

            h.title = TextView(c).apply {
                setTextColor(ContextCompat.getColor(c, R.color.text)); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2f), dp(8f), dp(2f), 0)
            }
            h.meta = TextView(c).apply {
                setTextColor(ContextCompat.getColor(c, R.color.text2)); textSize = 12f; maxLines = 1
                ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2f), dp(2f), dp(2f), 0)
            }
            root.addView(h.title); root.addView(h.meta)
            // пульт: выбранная карточка увеличивается и обводится рамкой (цвет — как рамка на сайтах)
            val ring = GradientDrawable().apply {
                cornerRadius = r
                val col = runCatching { Color.parseColor(c.getSharedPreferences("settings", 0).getString("focus_color", "#FF1744")) }.getOrDefault(Color.WHITE)
                setStroke(dp(3f), col)
            }
            root.setOnFocusChangeListener { v, f ->
                v.animate().scaleX(if (f) 1.05f else 1f).scaleY(if (f) 1.05f else 1f).setDuration(140).start()
                if (android.os.Build.VERSION.SDK_INT >= 23) h.frame.foreground = if (f) ring else null
            }
            return h
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val r = items[pos]
            val name = Covers.cleanTitle(r.name)
            h.title.text = name
            h.letter.text = name.take(1).uppercase()
            h.frame.background = Tint.gradient(name, 0f)
            h.image.setImageDrawable(null)
            h.image.tag = null
            Covers.video(h.image, r.uri, r.page, r.name)

            val host = if (r.page.startsWith("http")) android.net.Uri.parse(r.page).host?.removePrefix("www.") else null
            h.site.text = host ?: if (com.kino.app.player.YouTube.isYoutube(r.uri)) "YouTube" else if (r.uri.startsWith("/") || r.uri.startsWith("content:")) "Файл" else "Ссылка"
            val p = Repo.progress[r.uri]
            when {
                p?.watched == true -> { h.badge.text = "✓ Просмотрено"; h.badge.visibility = View.VISIBLE; h.bar.visibility = View.GONE }
                p != null && p.duration > 0 && p.position > 0 -> {
                    h.badge.text = "${PlayerActivity.fmt(p.position)} / ${PlayerActivity.fmt(p.duration)}"
                    h.badge.visibility = View.VISIBLE
                    h.bar.visibility = View.VISIBLE; h.bar.progress = (p.position * 1000 / p.duration).toInt()
                }
                else -> { h.badge.visibility = View.GONE; h.bar.visibility = View.GONE }
            }
            h.meta.text = com.kino.app.ui.Ago.ru(r.time)

            h.root.setOnClickListener {
                HomeActions.openRecent(requireActivity(), r)
            }
            h.root.setOnLongClickListener { HomeActions.recentMenu(requireActivity(), r) { refresh() }; true }
        }
    }
}
