package com.kino.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout

/** Настройки регуляторов яркости и громкости в плеере (Ещё → Плеер → «Регуляторы яркости и звука»). */
object GestureCfg {
    private fun p(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun on(ctx: Context) = p(ctx).getBoolean("g_on", true)
    fun width(ctx: Context) = p(ctx).getInt("g_w", 10)          // толщина полосы, dp
    fun height(ctx: Context) = p(ctx).getInt("g_h", 45)         // высота, % экрана
    fun edge(ctx: Context) = p(ctx).getInt("g_edge", 28)        // отступ от края, dp
    fun vpos(ctx: Context) = p(ctx).getInt("g_vpos", 50)        // положение по вертикали, % (0 — верх, 100 — низ)
    fun zone(ctx: Context) = p(ctx).getInt("g_zone", 40)        // зона жеста у каждого края, % ширины
    fun swap(ctx: Context) = p(ctx).getBoolean("g_swap", false) // яркость справа, громкость слева
    fun set(ctx: Context, key: String, v: Int) = p(ctx).edit().putInt(key, v).apply()
    fun setBool(ctx: Context, key: String, v: Boolean) = p(ctx).edit().putBoolean(key, v).apply()
    fun reset(ctx: Context) = p(ctx).edit().remove("g_w").remove("g_h").remove("g_edge").remove("g_vpos").remove("g_zone").remove("g_swap").apply()
}

/** Вертикальный регулятор: дорожка, заполнение с переливом, значок и проценты. */
class SideBar(ctx: Context, private val icon: String, private val c1: Int, private val c2: Int) : View(ctx) {
    var level = 0.5f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private val d = ctx.resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 13 * d; isFakeBoldText = true; setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt()) }
    private val ico = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 18 * d }
    var barWidthPx = 10 * d

    init { alpha = 0f; visibility = GONE }

    override fun onDraw(c: Canvas) {
        val top = 30 * d; val bottom = height - 26 * d
        val cx = width / 2f
        val r = RectF(cx - barWidthPx / 2, top, cx + barWidthPx / 2, bottom)
        val rad = barWidthPx / 2
        c.drawRoundRect(r, rad, rad, track)
        val ft = bottom - (bottom - top) * level
        fill.shader = LinearGradient(0f, top, 0f, bottom, c1, c2, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(r.left, ft, r.right, bottom), rad, rad, fill)
        c.drawText(icon, cx, top - 8 * d, ico)
        c.drawText("${(level * 100).toInt()}%", cx, bottom + 18 * d, text)
    }

    private val hide = Runnable { animate().alpha(0f).setDuration(250).withEndAction { visibility = GONE }.start() }

    fun flash() {
        removeCallbacks(hide)
        if (visibility != VISIBLE) { visibility = VISIBLE; animate().alpha(1f).setDuration(120).start() } else alpha = 1f
        postDelayed(hide, 900)
    }

    /** Расставить по настройкам. left — у левого края. */
    fun place(parent: FrameLayout, left: Boolean) {
        val ctx = context
        barWidthPx = GestureCfg.width(ctx) * d
        val h = (parent.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) * GestureCfg.height(ctx) / 100
        val total = parent.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val w = (barWidthPx + 40 * d).toInt()
        val lp = FrameLayout.LayoutParams(w, h, (if (left) Gravity.START else Gravity.END) or Gravity.TOP)
        val edge = (GestureCfg.edge(ctx) * d).toInt()
        if (left) lp.leftMargin = edge else lp.rightMargin = edge
        lp.topMargin = ((total - h) * GestureCfg.vpos(ctx) / 100).coerceAtLeast(0)
        if (this.parent == null) parent.addView(this, lp) else layoutParams = lp
        invalidate()
    }
}
