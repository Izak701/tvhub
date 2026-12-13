package com.kino.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.kino.app.R

/**
 * Панели как в YouTube: телефон — снизу (тёмная, скруглённый верх, «ручка», заголовок и ✕);
 * ТВ — справа на половину экрана, как комментарии/описание в YouTube для ТВ.
 */
object YtSheet {
    fun dp(a: Activity, v: Float) = (v * a.resources.displayMetrics.density).toInt()

    /** Диалог, который уезжает вниз (вправо на ТВ) при закрытии — как панели YouTube. */
    class Sheet(a: Activity) : Dialog(a, android.R.style.Theme_Translucent_NoTitleBar) {
        var box: View? = null; var shade: View? = null; var side = false
        private var closing = false
        override fun dismiss() {
            val b = box
            if (closing || b == null || !isShowing) { if (!closing) runCatching { super.dismiss() }; return }
            closing = true
            shade?.animate()?.alpha(0f)?.setDuration(180)?.start()
            val anim = b.animate().setDuration(200).setInterpolator(android.view.animation.AccelerateInterpolator())
            (if (side) anim.translationX(b.width.toFloat()) else anim.translationY(b.height.toFloat()))
                .withEndAction { runCatching { super.dismiss() } }.start()
        }
    }

    /**
     * [wrap] — высота по содержимому (меню ⋮), иначе — большая панель (комментарии, описание).
     * [title] = null — без заголовка, только «ручка» (как меню в YouTube).
     */
    fun show(a: Activity, title: String?, body: View, wrap: Boolean = false, scroll: Boolean = true): Dialog {
        val tv = isTv(a)
        val d = Sheet(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF212121.toInt())
                val r = dp(a, 14f).toFloat()
                cornerRadii = if (tv) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            elevation = dp(a, 8f).toFloat()
        }
        val handle = FrameLayout(a)
        if (!tv) {
            handle.addView(View(a).apply { background = GradientDrawable().apply { setColor(0x55FFFFFF); cornerRadius = dp(a, 3f).toFloat() } },
                FrameLayout.LayoutParams(dp(a, 40f), dp(a, 4f), Gravity.CENTER))
            box.addView(handle, LinearLayout.LayoutParams(-1, dp(a, 20f)))
        }
        if (title != null) {
            val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(a, 16f), dp(a, 4f), dp(a, 4f), dp(a, 4f)) }
            head.addView(TextView(a).apply { text = title; setTextColor(Color.WHITE); textSize = if (tv) 20f else 17f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(ImageButton(a).apply {
                setImageResource(R.drawable.ic_close_x); setBackgroundResource(rippleRes(a)); setColorFilter(Color.WHITE)
                contentDescription = "Закрыть"; setOnClickListener { d.dismiss() }
            }, LinearLayout.LayoutParams(dp(a, 48f), dp(a, 48f)))
            box.addView(head)
            dragToClose(a, head, box, d)
            box.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
        }
        if (!tv) dragToClose(a, handle, box, d)
        // scroll = false: тело прокручивается само (длинный список — RecyclerView)
        if (!scroll) box.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        else box.addView(ScrollView(a).apply { addView(body); isFillViewport = !wrap; isVerticalScrollBarEnabled = false },
            if (wrap) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(-1, 0, 1f))
        if (wrap && !tv) box.addView(View(a), LinearLayout.LayoutParams(-1, dp(a, 12f)))
        val root = FrameLayout(a)
        val shade = View(a).apply { setBackgroundColor(0x88000000.toInt()); alpha = 0f; setOnClickListener { d.dismiss() } }
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))
        box.isClickable = true
        val m = a.resources.displayMetrics
        val lp = when {
            tv -> FrameLayout.LayoutParams((m.widthPixels * if (wrap) 0.32f else 0.42f).toInt(), -1, Gravity.END)
            wrap -> FrameLayout.LayoutParams(if (m.widthPixels > m.heightPixels) dp(a, 480f) else -1, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            else -> FrameLayout.LayoutParams(-1, (m.heightPixels * if (m.widthPixels > m.heightPixels) 0.85f else 0.68f).toInt(), Gravity.BOTTOM)
        }
        root.addView(box, lp)
        d.box = box; d.shade = shade; d.side = tv
        d.setContentView(root)
        // во весь экран, как и сам плеер: панели не вытаскивают системные полосы
        @Suppress("DEPRECATION")
        d.window?.decorView?.systemUiVisibility = a.window.decorView.systemUiVisibility
        d.window?.setLayout(-1, -1)
        // появление: панель выезжает, фон темнеет
        box.visibility = View.INVISIBLE
        box.post {
            if (tv) box.translationX = box.width.toFloat() else box.translationY = box.height.toFloat()
            box.visibility = View.VISIBLE
            shade.animate().alpha(1f).setDuration(220).start()
            box.animate().translationX(0f).translationY(0f).setDuration(260)
                .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        }
        d.show()
        return d
    }

    /** Потянуть панель за «ручку» вниз — закрыть. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun dragToClose(a: Activity, grip: View, box: View, d: Dialog) {
        var y0 = 0f
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { y0 = e.rawY; true }
                android.view.MotionEvent.ACTION_MOVE -> { box.translationY = (e.rawY - y0).coerceAtLeast(0f); true }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (box.translationY > box.height * 0.25f || box.translationY > dp(a, 120f)) d.dismiss()
                    else box.animate().translationY(0f).setDuration(160).start()
                    true
                }
                else -> false
            }
        }
    }

    fun rippleRes(a: Activity): Int {
        val tv = android.util.TypedValue()
        a.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return tv.resourceId
    }

    /** Нажатая кнопка: подпрыгивает, вспыхивает и окрашивается (красный — включено, белый — выключено). */
    fun pop(v: View, on: Boolean) {
        val red = 0xFFFF0033.toInt()
        (v as? ImageView)?.setColorFilter(if (on) red else Color.WHITE)
        (v as? TextView)?.compoundDrawables?.forEach { it?.setTint(if (on) red else Color.WHITE) }
        if (!on) return
        v.animate().cancel()
        val sx = if (v.scaleX < 0) -1f else 1f   // «не нравится» нарисован зеркально — зеркало сохраняем
        v.scaleX = sx; v.scaleY = 1f
        v.animate().scaleX(1.35f * sx).scaleY(1.35f).translationY(-v.height * 0.12f).setDuration(120)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .withEndAction { v.animate().scaleX(sx).scaleY(1f).translationY(0f).setDuration(260)
                .setInterpolator(android.view.animation.OvershootInterpolator(3f)).start() }.start()
        // вспышка: красное свечение за кнопкой
        val glow = GradientDrawable().apply { shape = GradientDrawable.OVAL; colors = intArrayOf(0x66FF0033, 0x00FF0033)
            gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = v.width * 0.7f }
        val old = v.background
        v.background = glow
        android.animation.ValueAnimator.ofInt(255, 0).apply { duration = 450
            addUpdateListener { glow.alpha = it.animatedValue as Int }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { v.background = old } })
            start() }
    }

    /** Обычная кнопка (не отметка): короткое «нажатие» — сжалась и отпружинила. */
    fun press(v: View) {
        val sx = if (v.scaleX < 0) -1f else 1f
        v.animate().cancel()
        v.animate().scaleX(0.82f * sx).scaleY(0.82f).setDuration(80)
            .withEndAction { v.animate().scaleX(sx).scaleY(1f).setDuration(220)
                .setInterpolator(android.view.animation.OvershootInterpolator(2.5f)).start() }.start()
    }

    /** Пункт меню ⋮: значок и подпись. */

    private fun row(a: Activity, icon: Int?, label: String, checked: Boolean?, hint: String? = null, click: () -> Unit): View {
        val tv = isTv(a)
        val row = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true
            setPadding(dp(a, 20f), 0, dp(a, 20f), 0)
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(0x33FFFFFF) })
                addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { setColor(0x22FFFFFF) })
            }
            setOnClickListener { click() }
        }
        val ic = ImageView(a).apply { setColorFilter(Color.WHITE) }
        when {
            checked != null -> { ic.setImageResource(R.drawable.ic_check); ic.visibility = if (checked) View.VISIBLE else View.INVISIBLE }
            icon != null -> ic.setImageResource(icon)
        }
        if (icon != null || checked != null) row.addView(ic, LinearLayout.LayoutParams(dp(a, 24f), dp(a, 24f)).apply { marginEnd = dp(a, 20f) })
        row.addView(TextView(a).apply { text = label; setTextColor(Color.WHITE); textSize = if (tv) 17f else 15.5f; maxLines = 1
            if (checked == true) typeface = Typeface.DEFAULT_BOLD
            ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        if (hint != null) row.addView(TextView(a).apply { text = hint; setTextColor(0xFFAAAAAA.toInt()); textSize = 14f; maxLines = 1 })
        row.layoutParams = LinearLayout.LayoutParams(-1, dp(a, if (tv) 56f else 50f))
        return row
    }

    private fun divider(a: Activity) = View(a).apply {
        setBackgroundColor(0x22FFFFFF)
        layoutParams = LinearLayout.LayoutParams(-1, 1).apply { topMargin = dp(a, 4f); bottomMargin = dp(a, 4f) }
    }

    /** Пункт меню ⋮: значок и подпись (и серая подсказка справа). */
    class Item(val icon: Int, val label: String, val hint: String? = null, val action: () -> Unit)

    /** Меню ⋮ как в YouTube: снизу панель со значками, без заголовка (на ТВ — справа). */
    fun menu(a: Activity, items: List<Item>, title: String? = null): Dialog {
        val tv = isTv(a)
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(a, 4f), 0, dp(a, 4f)) }
        lateinit var d: Dialog
        for (it in items) list.addView(row(a, it.icon, it.label, null, it.hint) { d.dismiss(); it.action() })
        d = show(a, title, list, wrap = true)
        if (tv) list.post { list.getChildAt(0)?.requestFocus() }
        return d
    }

    /** Выбор одного из вариантов (качество, скорость, субтитры…): ✓ у выбранного, как в YouTube. */
    fun choice(a: Activity, title: String, labels: List<String>, selected: Int, extra: Item? = null, pick: (Int) -> Unit): Dialog {
        val tv = isTv(a)
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(a, 4f), 0, dp(a, 4f)) }
        lateinit var d: Dialog
        labels.forEachIndexed { i, l -> list.addView(row(a, null, l, i == selected) { d.dismiss(); pick(i) }) }
        if (extra != null) { list.addView(divider(a)); list.addView(row(a, extra.icon, extra.label, null, extra.hint) { d.dismiss(); extra.action() }) }
        d = show(a, title, list, wrap = true)
        if (tv) list.post { (list.getChildAt(selected.coerceAtLeast(0)) ?: list.getChildAt(0))?.requestFocus() }
        return d
    }

    /** Строка комментария: аватар, «@автор · когда», текст, 👍. */
    fun comment(a: Activity, author: String, date: String, text: String, likes: Int, avatar: String?): View {
        val row = LinearLayout(a).apply { setPadding(dp(a, 16f), dp(a, 10f), dp(a, 16f), dp(a, 10f)); isFocusable = true }
        val av = ImageView(a).apply { clipToOutline = true; outlineProvider = circle(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
        if (avatar != null) ImageLoader.load(av, avatar)
        row.addView(av, LinearLayout.LayoutParams(dp(a, 32f), dp(a, 32f)).apply { marginEnd = dp(a, 12f) })
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(a).apply { this.text = listOf(author, date).filter { it.isNotBlank() }.joinToString(" · "); setTextColor(0xFFAAAAAA.toInt()); textSize = 12.5f })
        col.addView(TextView(a).apply { this.text = text; setTextColor(Color.WHITE); textSize = 14.5f; setPadding(0, dp(a, 2f), 0, dp(a, 6f)) })
        col.addView(TextView(a).apply {
            this.text = "👍  " + (if (likes > 0) Num.short(likes.toLong()) else "") + "      👎      💬"
            setTextColor(0xFFDDDDDD.toInt()); textSize = 12.5f
        })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    fun circle() = object : android.view.ViewOutlineProvider() {
        override fun getOutline(v: View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height) }
    }

    /** Белая кнопка «Подписаться» / серая «Вы подписаны» — как в YouTube. */
    fun paintSub(t: TextView, on: Boolean) {
        t.tag = on
        t.text = if (on) "Вы подписаны" else "Подписаться"
        t.setTextColor(if (on) Color.WHITE else Color.BLACK)
        t.background = GradientDrawable().apply { setColor(if (on) 0x33FFFFFF else Color.WHITE); cornerRadius = 18f * t.resources.displayMetrics.density }
    }

    fun subscribeButton(a: Activity, subscribed: Boolean, click: (TextView) -> Unit) = TextView(a).apply {
        fun paint(on: Boolean) = paintSub(this, on)
        paint(subscribed)
        textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setPadding(dp(a, 16f), dp(a, 8f), dp(a, 16f), dp(a, 8f)); isFocusable = true
        setOnClickListener { val on = !(tag as Boolean); paint(on); click(this) }
    }

    val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
}

/** «12 тыс.», «1,6 млн» — как пишет YouTube. */
object Num {
    fun short(n: Long): String = when {
        n >= 1_000_000_000 -> fmt(n / 1e9) + " млрд"
        n >= 1_000_000 -> fmt(n / 1e6) + " млн"
        n >= 1_000 -> fmt(n / 1e3) + " тыс."
        else -> n.toString()
    }
    private fun fmt(v: Double) = if (v >= 10) v.toLong().toString() else String.format(java.util.Locale.US, "%.1f", v).removeSuffix(".0").replace('.', ',')
}
