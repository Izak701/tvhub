package com.example.tvlauncher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Панель «Приложения»: сетка иконок, карточка подкрашена цветом своей иконки; снизу — плашка с выбранным приложением. */
object AppsPanel {

    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Иконка, уже нарисованная в картинку, и её главный цвет. Своя копия: общий рисунок плиток главного экрана из фона не трогаем. */
    private class Icon(val bmp: Bitmap, val tint: Int)
    private val icons = ConcurrentHashMap<String, Icon>()

    /** Приложения установили/обновили или просят память. */
    fun clear() = icons.clear()

    /** На каком приложении открыли меню: вернулись «Назад» — выбрано оно же. */
    private var resumePkg: String? = null

    fun show(act: Activity, apps: List<AppInfo>, onOpen: (AppInfo) -> Unit, onMenu: (AppInfo) -> Unit) {
        val dens = act.resources.displayMetrics.density
        fun dp(v: Float) = (v * dens + 0.5f).toInt()
        val dm = act.resources.displayMetrics
        val p = UiDialogs.base(act, L.t("Приложения"), true)
        val card = p.card
        val touch = act.window.decorView.isInTouchMode

        // ---------- размеры: на ТВ 7 в ряд, на узком экране меньше ----------
        val width = minOf(dp(880f), (dm.widthPixels * 0.92f).toInt())
        val inner = width - dp(2 * PAD)
        val cols = (inner / dp(112f)).coerceIn(3, 7)
        val labelH = (17f * dm.scaledDensity + 0.5f).toInt()
        val rowH = dp(TILE_H + 8f + 14f) + labelH
        val chrome = dp(PAD + 44f + 8f + 12f) + if (touch) 0 else dp(52f)
        val rowsNeed = (apps.size + cols - 1) / cols
        val gridH = minOf(rowsNeed * rowH + dp(16f), (dm.heightPixels * 0.9f).toInt() - chrome).coerceAtLeast(rowH)

        card.removeAllViews()
        card.setPadding(0, dp(PAD), 0, dp(12f))
        card.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xF522252D.toInt(), 0xF5121419.toInt())).apply {
            cornerRadius = 28f * dens
            setStroke(dp(1f), 0x24FFFFFF)
        }
        card.layoutParams = card.layoutParams.also { it.width = width }
        p.dialog.window?.setLayout(width, WRAP_CONTENT)
        p.dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)

        // ---------- шапка: название, количество, поиск ----------
        val head = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(PAD + 6f), 0, dp(PAD + 6f), 0) }
        head.addView(text(act, L.t("Приложения"), 22f, Color.WHITE).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        val count = text(act, apps.size.toString(), 13f, 0xB3FFFFFF.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(3f), dp(10f), dp(3f))
            background = round(0x1FFFFFFF, 20f * dens)
        }
        head.addView(count, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(12f) })
        head.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        val search = EditText(act).apply {
            setSingleLine()
            hint = L.t("Найти приложение")
            setHintTextColor(0x8CFFFFFF.toInt())
            setTextColor(Color.WHITE)
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setPadding(dp(18f), 0, dp(18f), 0)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(0x33FFFFFF, 22f * dens).apply { setStroke(dp(2f), Theme.accent) })
                addState(intArrayOf(), round(0x17FFFFFF, 22f * dens))
            }
        }
        head.addView(search, LinearLayout.LayoutParams(minOf(dp(230f), inner / 2), dp(40f)))
        card.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, dp(44f)))

        // ---------- плашка снизу: что выбрано и какие кнопки работают ----------
        val name = text(act, "", 16f, Color.WHITE).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val ver = text(act, "", 12f, 0x8CFFFFFF.toInt()).apply { maxLines = 1 }
        val who = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(View(act).apply { background = round(Theme.accent, 2f * dens) }, LinearLayout.LayoutParams(dp(4f), dp(20f)).apply { marginEnd = dp(12f) })
            addView(name)
            addView(ver, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10f) })
        }
        val strip = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(PAD + 6f), dp(8f), dp(PAD + 6f), 0)
            visibility = if (touch) View.GONE else View.VISIBLE
            addView(who, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            for ((k, t) in listOf("OK" to L.t("открыть"), L.t("Удерживать OK") to L.t("меню"))) {
                addView(text(act, k, 11f, 0xE6FFFFFF.toInt()).apply {
                    setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
                    background = round(0x14FFFFFF, 7f * dens).apply { setStroke(dp(1f), 0x40FFFFFF) }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(18f) })
                addView(text(act, t, 12f, 0x99FFFFFF.toInt()), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(7f) })
            }
        }
        fun describe(a: AppInfo) {
            if (name.text == a.label) return
            name.text = a.label
            ver.text = try { act.packageManager.getPackageInfo(a.pkg, 0).versionName.orEmpty() } catch (e: Throwable) { "" }
            if (!Anim.enabled) return
            who.animate().cancel()
            who.alpha = 0f
            who.translationX = -10f * dens
            who.animate().alpha(1f).translationX(0f).setDuration(Anim.dur(220)).setInterpolator(Anim.moveInterp()).start()
        }

        // ---------- сетка ----------
        val grid = RecyclerView(act)
        val adapter = Grid(act, apps, rowH, labelH, ::describe,
            open = { a -> resumePkg = null; UiDialogs.dismissCurrent(); onOpen(a) },
            menu = { a -> resumePkg = a.pkg; UiDialogs.nav(act, p.dialog) { onMenu(a) } })
        grid.layoutManager = CenterGrid(act, cols)
        grid.adapter = adapter
        grid.itemAnimator = null
        grid.clipToPadding = false
        grid.setPadding(dp(PAD), dp(8f), dp(PAD), dp(8f))
        grid.isVerticalScrollBarEnabled = false
        if (!Anim.lite) { grid.isVerticalFadingEdgeEnabled = true; grid.setFadingEdgeLength(dp(20f)) }

        val none = text(act, L.t("Ничего не найдено"), 16f, 0x99FFFFFF.toInt()).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        val box = FrameLayout(act)
        box.addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        box.addView(none, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        card.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, gridH).apply { topMargin = dp(8f) })
        card.addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, dp(52f)))

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                val found = if (q.isEmpty()) apps else apps.filter { it.label.contains(q, ignoreCase = true) }
                adapter.submit(found)
                grid.scrollToPosition(0)
                count.text = found.size.toString()
                none.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
            }
        })
        search.setOnEditorActionListener { v, _, e ->
            if (e == null || e.action == KeyEvent.ACTION_DOWN) {
                (act.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                grid.getChildAt(0)?.requestFocus()
            }
            true
        }

        val start = apps.indexOfFirst { it.pkg == resumePkg }.coerceAtLeast(0)
        resumePkg = null
        if (start > 0) grid.scrollToPosition(start)
        grid.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (grid.childCount == 0 && apps.isNotEmpty()) return true
                grid.viewTreeObserver.removeOnPreDrawListener(this)
                grid.findViewHolderForAdapterPosition(start)?.itemView?.requestFocus()
                // появление волной от левого верхнего угла; плитка целиком, увеличение при выборе живёт отдельно — на карточке
                if (Anim.enabled) for (i in 0 until grid.childCount) {
                    val v = grid.getChildAt(i)
                    v.alpha = 0f
                    v.translationY = 18f * dens
                    v.animate().alpha(1f).translationY(0f).setStartDelay(Anim.dur(60 + (i / cols + i % cols) * 28))
                        .setDuration(Anim.dur(320)).setInterpolator(Anim.moveInterp()).start()
                }
                return true
            }
        })
        p.dialog.show()
    }

    fun blank(ctx: Context): Drawable = android.graphics.drawable.ShapeDrawable().apply { paint.color = 0; val s = (32 * ctx.resources.displayMetrics.density).toInt(); setBounds(0, 0, s, s) }

    /** Иконки приложений слева у пунктов списка; читаются в фоне. */
    fun iconsFor(ctx: Context, apps: List<AppInfo>, views: List<TextView>) {
        val s = (32 * ctx.resources.displayMetrics.density).toInt()
        apps.forEachIndexed { i, a ->
            val tv = views.getOrNull(i) ?: return@forEachIndexed
            pool.execute {
                val ic = icons[a.pkg] ?: load(ctx, a, s * 3 / 2)?.also { icons[a.pkg] = it } ?: return@execute
                main.post {
                    val d = android.graphics.drawable.BitmapDrawable(ctx.resources, ic.bmp).apply { setBounds(0, 0, s, s) }
                    val now = tv.compoundDrawablesRelative
                    now[2]?.let { it.setBounds(0, 0, it.intrinsicWidth, it.intrinsicHeight) }
                    tv.setCompoundDrawablesRelative(d, null, now[2], null)
                }
            }
        }
    }

    private const val PAD = 20f
    private const val TILE_H = 72f

    private fun text(c: Context, s: String, size: Float, color: Int) = TextView(c).apply { text = s; textSize = size; setTextColor(color) }

    private fun round(color: Int, r: Float) = GradientDrawable().apply { cornerRadius = r; setColor(color) }

    /** Главный цвет иконки: среднее по насыщенным точкам; у серых иконок — нейтральный. */
    private fun tintOf(src: Bitmap): Int {
        val n = 24
        val b = Bitmap.createScaledBitmap(src, n, n, true)
        val px = IntArray(n * n)
        b.getPixels(px, 0, n, 0, 0, n, n)
        val hsv = FloatArray(3)
        var r = 0f; var g = 0f; var bl = 0f; var w = 0f
        for (c in px) {
            if (Color.alpha(c) < 128) continue
            Color.colorToHSV(c, hsv)
            val k = hsv[1] * hsv[1] * hsv[2]
            r += Color.red(c) * k; g += Color.green(c) * k; bl += Color.blue(c) * k; w += k
        }
        if (w < 6f) return 0xFF8A93A6.toInt()
        Color.colorToHSV(Color.rgb((r / w).toInt(), (g / w).toInt(), (bl / w).toInt()), hsv)
        hsv[1] = hsv[1].coerceAtMost(0.8f)
        hsv[2] = hsv[2].coerceAtLeast(0.7f)
        return Color.HSVToColor(hsv)
    }

    private fun load(ctx: Context, a: AppInfo, size: Int): Icon? = try {
        val pm = ctx.packageManager
        val d = a.launch.component?.let { pm.getActivityIcon(it) } ?: pm.getApplicationIcon(a.pkg)
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(b))
        Icon(b, tintOf(b))
    } catch (e: Throwable) {
        android.util.Log.w("AppsPanel", "иконка ${a.pkg}", e)
        null
    }

    private fun cardBg(tint: Int, r: Float): Drawable {
        val rgb = tint and 0x00FFFFFF
        fun g(a: Int, b: Int) = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(rgb or (a shl 24), rgb or (b shl 24))).apply { cornerRadius = r }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), g(0xB3, 0x59))
            addState(intArrayOf(), g(0x57, 0x1F))
        }
    }

    private class VH(v: View, val frame: FrameLayout, val icon: ImageView, val label: TextView) : RecyclerView.ViewHolder(v)

    private class Grid(
        private val ctx: Context, private var items: List<AppInfo>, private val rowH: Int, private val labelH: Int,
        private val onFocus: (AppInfo) -> Unit, private val open: (AppInfo) -> Unit, private val menu: (AppInfo) -> Unit
    ) : RecyclerView.Adapter<VH>() {
        private val dens = ctx.resources.displayMetrics.density
        private fun dp(v: Float) = (v * dens + 0.5f).toInt()

        fun submit(l: List<AppInfo>) { items = l; notifyDataSetChanged() }
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val icon = ImageView(ctx).apply {
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 12f * dens)
                }
                clipToOutline = true
            }
            val frame = FrameLayout(ctx).apply {
                isDuplicateParentStateEnabled = true
                foreground = Theme.tileFocus(dens)
                addView(icon, FrameLayout.LayoutParams(dp(48f), dp(48f), Gravity.CENTER))
            }
            val label = text(ctx, "", 12f, 0xB3FFFFFF.toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.MARQUEE
                marqueeRepeatLimit = -1
                isHorizontalFadingEdgeEnabled = true
            }
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6f), dp(7f), dp(6f), 0)
                clipToPadding = false
                clipChildren = false
                isFocusable = true
                isClickable = true
                if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, rowH)
                addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, dp(TILE_H)))
                addView(label, LinearLayout.LayoutParams(MATCH_PARENT, labelH).apply { topMargin = dp(8f) })
            }
            val h = VH(root, frame, icon, label)
            root.setOnFocusChangeListener { _, f ->
                label.isSelected = f
                label.setTextColor(if (f) Color.WHITE else 0xB3FFFFFF.toInt())
                val s = if (f) Anim.focusScale() else 1f
                val drop = if (f) 3f * dens else 0f
                if (Anim.enabled) {
                    frame.animate().scaleX(s).scaleY(s).translationY(if (f) -Anim.lift() * dens else 0f).setDuration(Anim.dur(200)).setInterpolator(Anim.focusInterp()).start()
                    label.animate().translationY(drop).setStartDelay(Anim.dur(40)).setDuration(Anim.dur(200)).setInterpolator(Anim.moveInterp()).start()
                } else { frame.scaleX = s; frame.scaleY = s; label.translationY = drop }
                if (f) items.getOrNull(h.bindingAdapterPosition)?.let(onFocus)
            }
            root.setOnClickListener { items.getOrNull(h.bindingAdapterPosition)?.let(open) }
            root.setOnLongClickListener { items.getOrNull(h.bindingAdapterPosition)?.let(menu); true }
            return h
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val a = items[position]
            h.label.text = a.label
            h.icon.tag = a.pkg
            h.icon.animate().cancel()
            val t = icons[a.pkg]
            if (t != null) {
                h.icon.alpha = 1f
                h.icon.setImageBitmap(t.bmp)
                h.frame.background = cardBg(t.tint, 18f * dens)
                return
            }
            // иконки читаются с диска в фоне: панель открывается сразу даже на слабой приставке
            h.icon.setImageDrawable(null)
            h.frame.background = cardBg(0xFF8A93A6.toInt(), 18f * dens)
            pool.execute {
                val c = icons[a.pkg] ?: load(ctx, a, dp(48f))
                if (c != null) icons[a.pkg] = c
                main.post {
                    if (h.icon.tag != a.pkg) return@post
                    if (c == null) { h.icon.setImageDrawable(IconStore.get(ctx, a, false)); return@post }
                    h.icon.setImageBitmap(c.bmp)
                    h.frame.background = cardBg(c.tint, 18f * dens)
                    if (Anim.enabled) { h.icon.alpha = 0f; h.icon.animate().alpha(1f).setDuration(Anim.dur(180)).start() }
                }
            }
        }
    }

    /** Ряд с выбранной плиткой плавно встаёт в середину сетки. */
    private class CenterGrid(ctx: Context, cols: Int) : GridLayoutManager(ctx, cols) {
        override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
            val dy = (getDecoratedTop(child) + getDecoratedBottom(child)) / 2 - height / 2
            if (dy == 0) return false
            if (!Anim.enabled || immediate) parent.scrollBy(0, dy)
            else parent.smoothScrollBy(0, dy, Anim.moveInterp(), Anim.dur(280).toInt())
            return true
        }
    }
}
