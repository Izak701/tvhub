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

    fun show(a: Activity, title: String, body: View): Dialog {
        val tv = isTv(a)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF212121.toInt())
                val r = dp(a, 14f).toFloat()
                cornerRadii = if (tv) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        if (!tv) box.addView(View(a).apply { background = GradientDrawable().apply { setColor(0x55FFFFFF); cornerRadius = dp(a, 3f).toFloat() } },
            LinearLayout.LayoutParams(dp(a, 40f), dp(a, 4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(a, 8f) })
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(a, 16f), dp(a, 8f), dp(a, 4f), dp(a, 4f)) }
        head.addView(TextView(a).apply { text = title; setTextColor(Color.WHITE); textSize = if (tv) 20f else 17f; typeface = Typeface.DEFAULT_BOLD },
            LinearLayout.LayoutParams(0, -2, 1f))
        val d = Dialog(a, android.R.style.Theme_Translucent_NoTitleBar)
        head.addView(ImageButton(a).apply {
            setImageResource(R.drawable.ic_close_x); setBackgroundColor(Color.TRANSPARENT); setColorFilter(Color.WHITE)
            contentDescription = "Закрыть"; setOnClickListener { d.dismiss() }
        }, LinearLayout.LayoutParams(dp(a, 48f), dp(a, 48f)))
        box.addView(head)
        box.addView(View(a).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
        box.addView(ScrollView(a).apply { addView(body); isFillViewport = true }, LinearLayout.LayoutParams(-1, 0, 1f))
        val root = FrameLayout(a).apply { setBackgroundColor(0x66000000); setOnClickListener { d.dismiss() } }
        box.isClickable = true
        val m = a.resources.displayMetrics
        val lp = if (tv) FrameLayout.LayoutParams((m.widthPixels * 0.42f).toInt(), -1, Gravity.END)
            else FrameLayout.LayoutParams(-1, (m.heightPixels * if (m.widthPixels > m.heightPixels) 0.85f else 0.68f).toInt(), Gravity.BOTTOM)
        root.addView(box, lp)
        d.setContentView(root)
        d.show()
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
