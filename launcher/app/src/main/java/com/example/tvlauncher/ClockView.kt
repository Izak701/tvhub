package com.example.tvlauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Круглые цифровые часы. Рисуются раз в секунду и только пока видны. */
class ClockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val d = resources.displayMetrics.density

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x40FFFFFF
        strokeWidth = d
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val cal = Calendar.getInstance()
    private val hBuf = CharArray(2)
    private val mBuf = CharArray(2)
    private val dotX = FloatArray(60)
    private val dotY = FloatArray(60)
    private var shader: Shader? = null
    private var active = true
    private var attached = false

    private val ticker = object : Runnable {
        override fun run() {
            invalidate()
            if (active && attached) postDelayed(this, 1000)
        }
    }

    /** Пауза, когда часы не видны (шапка уехала или включена заставка). */
    fun setActive(a: Boolean) {
        if (active == a) return
        active = a
        removeCallbacks(ticker)
        if (a && attached) post(ticker)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        if (active) post(ticker)
    }

    override fun onDetachedFromWindow() {
        attached = false
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val outer = min(w, h) / 2f
        val cx = w / 2f
        val cy = h / 2f
        val rr = outer * 0.95f
        for (i in 0 until 60) {
            val a = Math.toRadians(i * 6.0 - 90.0)
            dotX[i] = cx + (rr * cos(a)).toFloat()
            dotY[i] = cy + (rr * sin(a)).toFloat()
        }
        val r = outer * 0.80f
        shader = RadialGradient(
            cx - r * 0.35f, cy - r * 0.35f, r * 1.5f,
            intArrayOf(0xFF3A7BD5.toInt(), 0xFF111B3D.toInt(), 0xFF05070F.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val outer = min(w, h) / 2f
        cal.timeInMillis = System.currentTimeMillis()

        for (i in 0 until 60) {
            val big = i % 5 == 0
            dotPaint.alpha = if (big) 210 else 90
            c.drawCircle(dotX[i], dotY[i], if (big) d * 1.4f else d * 0.8f, dotPaint)
        }

        val r = outer * 0.80f
        discPaint.shader = shader
        c.drawCircle(cx, cy, r, discPaint)
        c.drawCircle(cx, cy, r, ringPaint)

        val hr = cal.get(Calendar.HOUR_OF_DAY)
        val mn = cal.get(Calendar.MINUTE)
        hBuf[0] = '0' + hr / 10
        hBuf[1] = '0' + hr % 10
        mBuf[0] = '0' + mn / 10
        mBuf[1] = '0' + mn % 10
        textPaint.textSize = r * 0.95f
        val fm = textPaint.fontMetrics
        val off = -(fm.ascent + fm.descent) / 2f
        c.drawText(hBuf, 0, 2, cx, cy - r * 0.37f + off, textPaint)
        c.drawText(mBuf, 0, 2, cx, cy + r * 0.37f + off, textPaint)

        val sec = cal.get(Calendar.SECOND)
        val sx = dotX[sec]
        val sy = dotY[sec]
        dotPaint.alpha = 255
        c.drawCircle(sx, sy, d * 3f, dotPaint)
    }
}
