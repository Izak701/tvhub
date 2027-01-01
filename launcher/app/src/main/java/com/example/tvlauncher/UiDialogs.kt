package com.example.tvlauncher

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

class MaxHeightScrollView(ctx: Context, private val maxH: Int) : ScrollView(ctx) {

    // фокус остался на ряду, который только что пересоздали (уже не внутри прокрутки), — Android падал
    // «parameter must be a descendant of this view»; пропускаем только подкрутку к фокусу
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        try { super.onSizeChanged(w, h, oldw, oldh) } catch (_: IllegalArgumentException) {}
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(
            widthMeasureSpec,
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST)
        )
    }
}

/** Пункт красивого меню: заголовок, необязательная вторая строка, разделитель-заголовок или «опасный» пункт. */
class MenuEntry(
    val text: String,
    val sub: String? = null,
    val header: Boolean = false,
    val danger: Boolean = false,
    /** Значок слева (эмодзи в цветном кружке), например «🎮». */
    val icon: String? = null,
    val iconColor: Int = 0x33FFFFFF
)

/** Значок пункта меню: эмодзи в скруглённом квадрате — без картинок-файлов. */
class EmojiIcon(private val emoji: String, private val bg: Int, private val sizePx: Int) : android.graphics.drawable.Drawable() {
    private val back = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = bg }
    private val txt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = sizePx * 0.52f; textAlign = android.graphics.Paint.Align.CENTER; color = Color.WHITE }
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        val r = b.width() * 0.28f
        c.drawRoundRect(android.graphics.RectF(b), r, r, back)
        val y = b.exactCenterY() - (txt.descent() + txt.ascent()) / 2
        c.drawText(emoji, b.exactCenterX(), y, txt)
    }
    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun setAlpha(a: Int) { back.alpha = a; txt.alpha = a }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { txt.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** Меню и диалоги в том же стиле, что и главный экран: стекло, скругления, подсветка выбранного. */
object UiDialogs {

    private val ACCENT: Int get() = Theme.accent
    private var current: Dialog? = null

    // ---------- навигация «Назад» по шагам ----------
    // Каждый экран настроек регистрирует, как его открыть заново (screen { … }).
    // Выбрали пункт — если он открыл следующее окно, «Назад» вернёт сюда; если просто что-то изменил —
    // остаёмся на этом же экране (с новыми значениями). «Назад» всегда уходит ровно на один шаг.
    private val stack = ArrayList<() -> Unit>()
    private val builders = java.util.WeakHashMap<Dialog, () -> Unit>()
    private var pending: (() -> Unit)? = null
    private var inPick = 0
    private var reopening = false
    private var shown = 0
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /** Вызывать первой строкой функции, которая показывает экран настроек. */
    fun screen(builder: () -> Unit) { pending = builder }

    private fun reopen(b: () -> Unit) {
        reopening = true
        try { b() } finally { reopening = false }
    }

    /** Нажали пункт/кнопку в окне d. */
    internal fun nav(act: Activity, d: Dialog, action: () -> Unit) {
        val b = builders[d]
        val before = shown
        try { d.dismiss() } catch (e: Throwable) {}
        inPick++
        try { action() } finally { inPick-- }
        if (shown != before) {
            // открылось следующее окно — «Назад» вернёт сюда (если это не тот же экран, обновлённый заново)
            val nb = current?.let { builders[it] }
            if (b != null && (nb == null || nb.javaClass != b.javaClass)) stack.add(b)
        } else {
            pending = null
            ui.postDelayed({
            // ничего не открылось: остаёмся на этом экране (или возвращаемся на предыдущий)
            if (act.isFinishing || current != null || !act.hasWindowFocus()) return@postDelayed
            val back = b ?: stack.removeLastOrNull()
            back?.let { reopen(it) }
            }, 220)
        }
    }

    /** «Назад» (или касание вне окна): на один шаг. */
    private fun back(act: Activity) {
        val prev = stack.removeLastOrNull() ?: return
        ui.post { if (!act.isFinishing && current == null) reopen(prev) }
    }

    /** Закрыть всё (например, ушли с экрана). */
    fun resetNav() { stack.clear(); pending = null }

    fun isShowing(): Boolean = current?.isShowing == true

    fun dismissCurrent() {
        try {
            current?.dismiss()
        } catch (e: Throwable) {
        }
        current = null
    }

    private fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    internal class Parts(val dialog: Dialog, val card: LinearLayout, val list: LinearLayout)

    internal fun base(act: Activity, title: String, wide: Boolean = false): Parts {
        if (inPick == 0 && !reopening) stack.clear()  // открыли настройки заново с главного экрана
        dismissCurrent()
        val dm = act.resources.displayMetrics
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(act)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(act, 20f), dp(act, 18f), dp(act, 20f), dp(act, 14f))
        val bg = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xF522252D.toInt(), 0xF5121419.toInt()))
        bg.cornerRadius = dp(act, 28f).toFloat()
        bg.setStroke(dp(act, 1f), 0x24FFFFFF)
        card.background = bg

        val t = TextView(act)
        t.text = title
        t.setTextColor(Color.WHITE)
        t.textSize = 20f
        t.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        t.setPadding(dp(act, 8f), 0, dp(act, 8f), dp(act, 12f))
        card.addView(t)

        val list = LinearLayout(act)
        list.orientation = LinearLayout.VERTICAL
        val maxH = ((dm.heightPixels * 0.80f).toInt() - dp(act, 140f)).coerceAtLeast(dp(act, 120f))
        val sv = MaxHeightScrollView(act, maxH)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val width = minOf(dp(act, if (wide) 720f else 440f), (dm.widthPixels * (if (wide) 0.94f else 0.9f)).toInt())
        d.setContentView(card, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        d.window?.let {
            it.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            it.setDimAmount(0.6f)
            it.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            it.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        d.setOnShowListener {
            if (Anim.enabled) {
                card.alpha = 0f
                card.scaleX = 0.92f
                card.scaleY = 0.92f
                card.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(Anim.dur(220)).setInterpolator(Anim.moveInterp()).start()
            }
        }
        d.setCanceledOnTouchOutside(true)
        d.setOnDismissListener { if (current === d) current = null }
        d.setOnCancelListener { back(act) }
        pending?.let { builders[d] = it }
        pending = null
        shown++
        current = d
        return Parts(d, card, list)
    }

    private fun focusBg(act: Activity, radiusDp: Float, normal: Int): StateListDrawable {
        val r = dp(act, radiusDp).toFloat()
        val rgb = ACCENT and 0x00FFFFFF
        val f = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(rgb or 0x66000000, rgb or 0x2E000000))
        f.cornerRadius = r
        f.setStroke(dp(act, 2f), ACCENT)
        val n = GradientDrawable()
        n.shape = GradientDrawable.RECTANGLE
        n.cornerRadius = r
        n.setColor(normal)
        val sl = StateListDrawable()
        sl.addState(intArrayOf(android.R.attr.state_focused), f)
        sl.addState(intArrayOf(), n)
        return sl
    }

    private fun item(act: Activity, text: CharSequence): TextView {
        val tv = TextView(act)
        tv.text = text
        tv.setTextColor(Color.WHITE)
        tv.textSize = 16f
        tv.gravity = Gravity.CENTER_VERTICAL
        tv.setPadding(dp(act, 16f), dp(act, 10f), dp(act, 16f), dp(act, 10f))
        tv.minimumHeight = dp(act, 50f)
        tv.isFocusable = true
        tv.isClickable = true
        tv.background = focusBg(act, 16f, 0x0FFFFFFF)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = dp(act, 4f)
        tv.layoutParams = lp
        return tv
    }

    /** Кружок выбора или галочка в цвете акцента. */
    private fun mark(act: Activity, on: Boolean, check: Boolean): Drawable {
        val id = if (check) (if (on) R.drawable.family_check_on else R.drawable.family_check_off) else (if (on) R.drawable.family_radio_on else R.drawable.family_radio_off)
        val d = act.resources.getDrawable(id, null).mutate()
        // у галочки красим только фон: белая птичка на белом акценте не видна — там оставляем фирменный красный
        if (on && !check) d.setTint(ACCENT)
        return d
    }

    /** Цветной значок слева, если для большинства пунктов он нашёлся (иначе список остаётся чистым). */
    private fun addIcons(act: Activity, labels: List<String>, views: List<TextView>) {
        val tiles = labels.map { Look.tile(act, it, 32f) }
        if (tiles.count { it != null } * 2 <= labels.size) return
        views.forEachIndexed { i, tv ->
            tv.setCompoundDrawablesRelativeWithIntrinsicBounds(tiles[i] ?: Look.tileOr(act, labels[i], 32f), null, null, null)
            tv.compoundDrawablePadding = dp(act, 14f)
            tv.setPadding(dp(act, 12f), dp(act, 9f), dp(act, 16f), dp(act, 9f))
        }
    }

    private fun dot(act: Activity, filled: Boolean, size: Float): GradientDrawable {
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setSize(dp(act, size), dp(act, size))
        if (filled) {
            g.setColor(ACCENT)
        } else {
            g.setColor(Color.TRANSPARENT)
            g.setStroke(dp(act, 2f), 0x99FFFFFF.toInt())
        }
        return g
    }

    private fun chip(act: Activity, colors: IntArray): GradientDrawable {
        val cols = if (colors.size == 1) intArrayOf(colors[0], colors[0]) else colors
        val g = GradientDrawable(GradientDrawable.Orientation.TL_BR, cols)
        g.shape = GradientDrawable.OVAL
        g.setSize(dp(act, 26f), dp(act, 26f))
        g.setStroke(dp(act, 1f), 0x66FFFFFF)
        return g
    }

    private fun addButtons(act: Activity, p: Parts, vararg buttons: Pair<String, () -> Unit>) {
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.END
        val rlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        rlp.topMargin = dp(act, 10f)
        row.layoutParams = rlp
        buttons.forEachIndexed { index, b ->
            val tv = TextView(act)
            tv.text = b.first
            tv.textSize = 15f
            tv.setTextColor(if (index == buttons.size - 1) ACCENT else Color.WHITE)
            tv.gravity = Gravity.CENTER
            tv.setPadding(dp(act, 20f), dp(act, 10f), dp(act, 20f), dp(act, 10f))
            tv.isFocusable = true
            tv.isClickable = true
            tv.background = focusBg(act, 22f, 0x26FFFFFF)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginStart = dp(act, 8f)
            tv.layoutParams = lp
            tv.setOnClickListener { b.second() }
            row.addView(tv)
        }
        p.card.addView(row)
    }

    /** Строка поиска под заголовком: фильтрует уже созданные пункты. */
    private fun attachSearch(act: Activity, p: Parts, names: List<String>, views: List<TextView>) {
        val et = EditText(act)
        et.setSingleLine()
        et.hint = L.t("Поиск…")
        et.setHintTextColor(0x88FFFFFF.toInt())
        et.setTextColor(Color.WHITE)
        et.textSize = 15f
        et.imeOptions = EditorInfo.IME_ACTION_DONE
        et.setPadding(dp(act, 16f), dp(act, 10f), dp(act, 16f), dp(act, 10f))
        val ebg = GradientDrawable()
        ebg.shape = GradientDrawable.RECTANGLE
        ebg.cornerRadius = dp(act, 14f).toFloat()
        ebg.setColor(0x26FFFFFF)
        et.background = ebg
        val elp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        elp.bottomMargin = dp(act, 8f)
        p.card.addView(et, 1, elp)

        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim() ?: ""
                views.forEachIndexed { i, tv ->
                    tv.visibility = if (q.isEmpty() || names[i].contains(q, ignoreCase = true)) View.VISIBLE else View.GONE
                }
            }
        })
        et.setOnEditorActionListener { _, _, _ ->
            views.firstOrNull { it.visibility == View.VISIBLE }?.requestFocus()
            true
        }
    }

    /** Простой список пунктов. swatches — цветные кружки слева, marked — текущий выбор. */
    fun menu(
        act: Activity,
        title: String,
        labels: List<String>,
        swatches: List<IntArray?>? = null,
        marked: Int = -1,
        onPick: (Int) -> Unit
    ) {
        val p = base(act, title)
        labels.forEachIndexed { i, label ->
            val tv = item(act, label)
            val sw = swatches?.getOrNull(i)
            val startD = if (sw != null) chip(act, sw) else null
            val endD = if (i == marked) dot(act, true, 12f) else null
            tv.setCompoundDrawablesRelativeWithIntrinsicBounds(startD, null, endD, null)
            tv.compoundDrawablePadding = dp(act, 12f)
            tv.setOnClickListener {
                nav(act, p.dialog) { onPick(i) }
            }
            p.list.addView(tv)
        }
        if (swatches == null && marked < 0) addIcons(act, labels, (0 until p.list.childCount).map { p.list.getChildAt(it) as TextView })
        p.dialog.show()
        p.list.post { p.list.getChildAt(if (marked >= 0) marked else 0)?.requestFocus() }
    }

    /** Настройки в две панели: слева разделы, справа пункты выбранного раздела. */
    fun twoPane(
        act: Activity,
        title: String,
        groups: List<String>,
        entries: List<List<MenuEntry>>,
        onPick: (Int, Int) -> Unit
    ) {
        val p = base(act, title, true)
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        val left = LinearLayout(act)
        left.orientation = LinearLayout.VERTICAL
        val right = LinearLayout(act)
        right.orientation = LinearLayout.VERTICAL
        row.addView(left, LinearLayout.LayoutParams(dp(act, if (act.resources.configuration.screenWidthDp >= 600) 180f else 130f), ViewGroup.LayoutParams.WRAP_CONTENT))
        val rlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        rlp.marginStart = dp(act, 12f)
        row.addView(right, rlp)
        p.list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val lefts = ArrayList<TextView>()
        var sel = -1
        fun select(g: Int) {
            if (g == sel) return
            sel = g
            lefts.forEachIndexed { i, tv -> tv.setTextColor(if (i == g) ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Color.WHITE, ACCENT)) else ColorStateList.valueOf(Color.WHITE)) }
            right.removeAllViews()
            entries[g].forEachIndexed { ei, e ->
                val tv = item(act, "")
                val sb = SpannableStringBuilder(e.text)
                sb.setSpan(
                    ForegroundColorSpan(if (e.danger) 0xFFFF6B6B.toInt() else Color.WHITE),
                    0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                if (e.sub != null) {
                    val st = sb.length
                    sb.append("\n").append(e.sub)
                    sb.setSpan(RelativeSizeSpan(0.8f), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(0x99FFFFFF.toInt()), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                tv.text = sb
                tv.setCompoundDrawablesRelativeWithIntrinsicBounds(Look.tileOr(act, e.text), null, null, null)
                tv.compoundDrawablePadding = dp(act, 14f)
                tv.setPadding(dp(act, 12f), dp(act, 9f), dp(act, 16f), dp(act, 9f))
                tv.setOnClickListener {
                    nav(act, p.dialog) { onPick(g, ei) }
                }
                right.addView(tv)
            }
        }
        groups.forEachIndexed { i, name ->
            val tv = item(act, name)
            tv.textSize = 15f
            tv.setOnFocusChangeListener { _, f -> if (f) select(i) }
            tv.setOnClickListener {
                select(i)
                right.getChildAt(0)?.requestFocus()
            }
            left.addView(tv)
            lefts.add(tv)
        }
        p.dialog.show()
        select(0)
        p.list.post { lefts.firstOrNull()?.requestFocus() }
    }

    /** Красивое меню: разделы-заголовки, вторая строка с текущим значением, красные «опасные» пункты. */
    fun menuEx(act: Activity, title: String, entries: List<MenuEntry>, onPick: (Int) -> Unit) {
        val p = base(act, title)
        val plain = entries.filter { !it.header }
        val icons = plain.count { Look.tile(act, it.text) != null } * 2 > plain.size
        var first: View? = null
        entries.forEachIndexed { i, e ->
            if (e.header) {
                val h = TextView(act)
                h.text = e.text.uppercase()
                h.textSize = 11f
                h.letterSpacing = 0.1f
                h.setTextColor(0x99FFFFFF.toInt())
                h.setPadding(dp(act, 16f), dp(act, 12f), dp(act, 16f), dp(act, 4f))
                p.list.addView(h)
            } else {
                val tv = item(act, "")
                val sb = SpannableStringBuilder(e.text)
                sb.setSpan(
                    ForegroundColorSpan(if (e.danger) 0xFFFF6B6B.toInt() else Color.WHITE),
                    0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                if (e.sub != null) {
                    val st = sb.length
                    sb.append("\n").append(e.sub)
                    sb.setSpan(RelativeSizeSpan(0.8f), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(0x99FFFFFF.toInt()), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                tv.text = sb
                if (e.icon == null && icons) {
                    tv.setCompoundDrawablesRelativeWithIntrinsicBounds(Look.tileOr(act, e.text), null, null, null)
                    tv.compoundDrawablePadding = dp(act, 14f)
                    tv.setPadding(dp(act, 12f), dp(act, 10f), dp(act, 16f), dp(act, 10f))
                }
                if (e.icon != null) {
                    tv.setCompoundDrawablesRelativeWithIntrinsicBounds(EmojiIcon(e.icon, e.iconColor, dp(act, 36f)), null, null, null)
                    tv.compoundDrawablePadding = dp(act, 14f)
                    tv.setPadding(dp(act, 12f), dp(act, 10f), dp(act, 16f), dp(act, 10f))
                }
                tv.setOnClickListener {
                    nav(act, p.dialog) { onPick(i) }
                }
                p.list.addView(tv)
                if (first == null) first = tv
            }
        }
        p.dialog.show()
        p.list.post { first?.requestFocus() }
    }

    /** Сетка с превью (например, обои): 3 в ряд, выбранный выделен акцентным цветом. */
    fun grid(act: Activity, title: String, items: List<GridItem>, marked: Int, onPick: (Int) -> Unit) {
        val p = base(act, title)
        val cols = 3
        val cells = ArrayList<View>()
        var row: LinearLayout? = null
        val r10 = dp(act, 10f).toFloat()
        items.forEachIndexed { i, gi ->
            if (i % cols == 0) {
                val rl = LinearLayout(act)
                rl.orientation = LinearLayout.HORIZONTAL
                p.list.addView(rl, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                row = rl
            }
            val cell = LinearLayout(act)
            cell.orientation = LinearLayout.VERTICAL
            cell.gravity = Gravity.CENTER_HORIZONTAL
            cell.setPadding(dp(act, 4f), dp(act, 4f), dp(act, 4f), dp(act, 4f))
            cell.isFocusable = true
            cell.isClickable = true
            cell.background = focusBg(act, 14f, 0x00000000)

            val thumb = FrameLayout(act)
            thumb.background = gi.thumb
            thumb.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, r10)
                }
            }
            thumb.clipToOutline = true
            if (gi.plus) {
                val t = TextView(act)
                t.text = "+"
                t.textSize = 26f
                t.setTextColor(Color.WHITE)
                t.gravity = Gravity.CENTER
                thumb.addView(t, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            cell.addView(thumb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 62f)))

            val lb = TextView(act)
            lb.text = gi.label
            lb.textSize = 11f
            lb.setTextColor(if (i == marked) ACCENT else Color.WHITE)
            lb.gravity = Gravity.CENTER
            lb.maxLines = 1
            lb.ellipsize = TextUtils.TruncateAt.END
            lb.setPadding(0, dp(act, 4f), 0, 0)
            cell.addView(lb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            cell.setOnClickListener {
                nav(act, p.dialog) { onPick(i) }
            }
            row!!.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            cells.add(cell)
        }
        val rem = items.size % cols
        if (rem != 0) {
            for (k in rem until cols) row!!.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        }
        p.dialog.show()
        p.list.post { (cells.getOrNull(marked) ?: cells.firstOrNull())?.requestFocus() }
    }

    /** Выбор одного пункта; строка поиска только у длинных списков (больше 20). */
    fun pick(act: Activity, title: String, names: List<String>, marked: Int, onPick: (Int) -> Unit) {
        val p = base(act, title)
        val views = ArrayList<TextView>()
        names.forEachIndexed { i, n ->
            val tv = item(act, n)
            tv.compoundDrawablePadding = dp(act, 12f)
            if (marked >= 0) tv.setCompoundDrawablesRelativeWithIntrinsicBounds(mark(act, i == marked, false), null, null, null)
            tv.setOnClickListener {
                nav(act, p.dialog) { onPick(i) }
            }
            p.list.addView(tv)
            views.add(tv)
        }
        if (marked < 0) addIcons(act, names, views)
        if (names.size > 20) attachSearch(act, p, names, views)
        p.dialog.show()
        p.list.post { (if (marked >= 0) views.getOrNull(marked) else views.firstOrNull())?.requestFocus() }
    }

    /** Список с галочками; строка поиска только у длинных списков. */
    fun multi(
        act: Activity,
        title: String,
        names: List<String>,
        checked: BooleanArray,
        onToggle: (() -> Unit)? = null,
        apps: List<AppInfo>? = null,
        onDone: () -> Unit
    ) {
        val p = base(act, title)
        val views = ArrayList<TextView>()
        names.forEachIndexed { i, n ->
            val tv = item(act, n)
            tv.compoundDrawablePadding = dp(act, 12f)
            fun refresh() {
                val m = mark(act, checked[i], true)
                if (apps == null) tv.setCompoundDrawablesRelativeWithIntrinsicBounds(m, null, null, null)
                else {
                    m.setBounds(0, 0, m.intrinsicWidth, m.intrinsicHeight)
                    tv.setCompoundDrawablesRelative(tv.compoundDrawablesRelative[0] ?: AppsPanel.blank(act), null, m, null)
                }
            }
            refresh()
            tv.setOnClickListener {
                checked[i] = !checked[i]
                refresh()
                onToggle?.invoke()
            }
            p.list.addView(tv)
            views.add(tv)
        }
        apps?.let { AppsPanel.iconsFor(act, it, views) }
        if (names.size > 20) attachSearch(act, p, names, views)
        addButtons(act, p,
            L.t("Отмена") to { p.dialog.cancel() },
            L.t("Готово") to { nav(act, p.dialog) { onDone() } })
        p.dialog.show()
        p.list.post { views.firstOrNull { it.visibility == View.VISIBLE }?.requestFocus() }
    }

    /** Ввод текста. */
    fun input(act: Activity, title: String, initial: String, secret: Boolean = false, allowEmpty: Boolean = false, onOk: (String) -> Unit) {
        val p = base(act, title)
        val et = EditText(act)
        et.setSingleLine()
        if (secret) et.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        et.setText(initial)
        et.setTextColor(Color.WHITE)
        et.textSize = 16f
        et.setPadding(dp(act, 16f), dp(act, 12f), dp(act, 16f), dp(act, 12f))
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.RECTANGLE
        bg.cornerRadius = dp(act, 14f).toFloat()
        bg.setColor(0x26FFFFFF)
        et.background = bg
        p.list.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addButtons(act, p,
            L.t("Отмена") to { p.dialog.cancel() },
            "OK" to {
                val t = et.text.toString().trim()
                nav(act, p.dialog) { if (t.isNotEmpty() || allowEmpty) onOk(t) }
            })
        p.dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        p.dialog.show()
        et.requestFocus()
        et.setSelection(et.text.length)
    }

    /** Ползунок. onLive вызывается при движении, при отмене значение возвращается. */
    fun slider(
        act: Activity,
        title: String,
        value: Int,
        min: Int,
        max: Int,
        step: Int,
        fmt: (Int) -> String,
        onLive: (Int) -> Unit,
        onDone: (Int) -> Unit
    ) {
        val p = base(act, title)
        val orig = value

        val tv = TextView(act)
        tv.setTextColor(Color.WHITE)
        tv.textSize = 28f
        tv.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        tv.gravity = Gravity.CENTER
        tv.setPadding(0, dp(act, 4f), 0, dp(act, 8f))

        val sb = SeekBar(act)
        sb.max = (max - min) / step
        sb.progress = (value - min) / step
        sb.keyProgressIncrement = 1
        sb.progressTintList = ColorStateList.valueOf(ACCENT)
        sb.thumbTintList = ColorStateList.valueOf(ACCENT)
        sb.setPadding(dp(act, 16f), dp(act, 8f), dp(act, 16f), dp(act, 8f))

        fun cur(): Int = min + sb.progress * step
        tv.text = fmt(cur())
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                tv.text = fmt(cur())
                onLive(cur())
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        p.list.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        p.list.addView(sb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addButtons(act, p,
            L.t("Отмена") to { p.dialog.cancel() },
            L.t("Готово") to {
                val v = cur()
                nav(act, p.dialog) { onDone(v) }
            })
        p.dialog.setOnCancelListener { onLive(orig); back(act) }
        p.dialog.show()
        sb.requestFocus()
    }
}

class GridItem(val label: String, val thumb: Drawable, val plus: Boolean = false)
