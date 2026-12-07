package com.example.tvlauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Спектрометр внизу экрана. Эффекты (0..6):
 * 0 осциллограф, 1 спектр, 2 огонь, 3 радуга, 4 конфетти, 5 светлячки, 6 плазма.
 * Осциллограф: синхронизация по переходу через ноль (картинка не «дёргается»), автоусиление,
 * сглаживание по времени и по соседним точкам, кривая Безье.
 */
class SpectrometerView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    companion object {
        const val WN = 96
        const val BN = 48
        const val PN = 36
        const val FN = 14
    }

    var effect = 0
        set(v) {
            field = v
            invalidate()
        }

    /** Ширина (толщина) линии, dp. */
    var lineWidthDp = 3f
        set(v) {
            field = v
            invalidate()
        }

    /** Ширина на экране, доля 0.4..1. */
    var widthFrac = 1f
        set(v) {
            field = v
            invalidate()
        }

    /** Плавность осциллографа: 0 резкая, 1 средняя, 2 мягкая. */
    var smoothness = 2
        set(v) {
            field = v.coerceIn(0, 2)
            invalidate()
        }

    private val smooth: Float
        get() = when (smoothness) {
            0 -> 0.15f
            1 -> 0.5f
            else -> 0.85f
        }

    private val d = resources.displayMetrics.density
    private var colors = intArrayOf(0xFF00E676.toInt(), 0xFF1DE9B6.toInt())

    private val waveT = FloatArray(WN)
    private val waveC = FloatArray(WN)
    private val stage = FloatArray(WN)
    private val tmp = FloatArray(1024)
    private var peakEnv = 0f
    private val bandT = FloatArray(BN)
    private val bandC = FloatArray(BN)

    @Volatile private var levelT = 0f
    private var levelC = 0f
    @Volatile private var lastFeed = 0L
    @Volatile private var loopRunning = false

    private val px = FloatArray(WN)
    private val py = FloatArray(WN)
    private val path = Path()
    private val rect = RectF()
    private val mat = Matrix()

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG)

    private var palShader: Shader? = null
    private var fireShader: Shader? = null
    private var rainShader: LinearGradient? = null
    private val rainColors = intArrayOf(
        0xFFFF3B30.toInt(), 0xFFFFCC00.toInt(), 0xFF34C759.toInt(),
        0xFF00C7BE.toInt(), 0xFF0A84FF.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF3B30.toInt()
    )

    private var lastT = 0L
    private var time = 0f

    private val rnd = Random(7)
    private val cfX = FloatArray(PN)
    private val cfY = FloatArray(PN)
    private val cfLife = FloatArray(PN)
    private val cfSize = FloatArray(PN)
    private val cfCol = IntArray(PN)
    private var spawnAcc = 0f

    private val ffX = FloatArray(FN)
    private val ffY = FloatArray(FN)
    private val ffVX = FloatArray(FN)
    private val ffVY = FloatArray(FN)
    private val ffPh = FloatArray(FN)

    init {
        for (i in 0 until FN) {
            ffX[i] = rnd.nextFloat()
            ffY[i] = 0.25f + 0.5f * rnd.nextFloat()
            ffVX[i] = (rnd.nextFloat() - 0.5f) * 0.08f
            ffVY[i] = (rnd.nextFloat() - 0.5f) * 0.2f
            ffPh[i] = rnd.nextFloat() * 6.28f
        }
    }

    fun setPalette(c: IntArray) {
        colors = c
        buildShaders()
        invalidate()
    }

    private fun buildShaders() {
        if (width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val cols = if (colors.size == 1) intArrayOf(colors[0], colors[0]) else colors
        palShader = LinearGradient(0f, 0f, w, 0f, cols, null, Shader.TileMode.CLAMP)
        fireShader = LinearGradient(
            0f, h, 0f, 0f,
            intArrayOf(0xFFFF2D00.toInt(), 0xFFFF9500.toInt(), 0xFFFFE066.toInt()),
            null, Shader.TileMode.CLAMP
        )
        rainShader = LinearGradient(0f, 0f, w, 0f, rainColors, null, Shader.TileMode.REPEAT)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        buildShaders()
    }

    override fun onDetachedFromWindow() {
        loopRunning = false
        super.onDetachedFromWindow()
    }

    private fun marginX(w: Float): Float = max(d * 16f, w * (1f - widthFrac) / 2f)

    // ----- данные от Visualizer (приходят не из главного потока) -----

    private fun touch() {
        lastFeed = SystemClock.uptimeMillis()
        if (!loopRunning) {
            loopRunning = true
            postInvalidate()
        }
    }

    /** Осциллограмма: 8-битные отсчёты вокруг 128. */
    fun feedWave(b: ByteArray) {
        val n = min(b.size, tmp.size)
        if (n < 64) return

        var peak = 0f
        for (i in 0 until n) {
            val v = ((b[i].toInt() and 0xFF) - 128) / 128f
            tmp[i] = v
            val a = abs(v)
            if (a > peak) peak = a
        }
        // автоусиление: тихая музыка тоже рисуется крупно
        peakEnv = max(peak, peakEnv * 0.985f)
        val gain = (0.8f / max(peakEnv, 0.06f)).coerceIn(1f, 8f)

        // синхронизация, как на осциллографе: начинаем с подъёма через ноль
        var start = 0
        val lim = n / 3
        for (i in 1 until lim) {
            if (tmp[i - 1] < 0f && tmp[i] >= 0f) {
                start = i
                break
            }
        }
        val span = min(n - start - 2, 320).coerceAtLeast(16)

        // сжимаем до WN точек с интерполяцией
        for (i in 0 until WN) {
            val x = start + span * i.toFloat() / (WN - 1)
            val i0 = x.toInt()
            val f = x - i0
            val v = tmp[i0] * (1f - f) + tmp[min(i0 + 1, n - 1)] * f
            stage[i] = v * gain
        }

        // сглаживание по соседним точкам (фильтр 1-2-1), число проходов зависит от «плавности»
        val passes = 1 + (smooth * 2.2f).toInt()
        for (p in 0 until passes) {
            var prev = stage[0]
            for (i in 1 until WN - 1) {
                val cur = stage[i]
                stage[i] = (prev + 2f * cur + stage[i + 1]) * 0.25f
                prev = cur
            }
        }

        // плавное затухание к краям, чтобы линия красиво сходилась в центр
        var sum = 0f
        for (i in 0 until WN) {
            val t = i.toFloat() / (WN - 1)
            val e = min(t, 1f - t) / 0.12f
            val w = if (e >= 1f) 1f else e * e * (3f - 2f * e)
            val v = (stage[i] * w).coerceIn(-1f, 1f)
            waveT[i] = v
            sum += v * v
        }
        levelT = (sqrt(sum / WN) * 1.3f).coerceIn(0f, 1f)
        touch()
    }

    /** Спектр: пары (re, im) после двух служебных байт. */
    fun feedFft(f: ByteArray) {
        val bins = f.size / 2
        if (bins < 8) return
        val maxK = bins - 1
        var low = 0f
        for (b in 0 until BN) {
            val lo = 1 + ((maxK - 1) * Math.pow(b.toDouble() / BN, 2.0)).toInt()
            val hi = max(lo + 1, 1 + ((maxK - 1) * Math.pow((b + 1.0) / BN, 2.0)).toInt())
            var s = 0f
            var cnt = 0
            var k = lo
            while (k < hi && k < bins) {
                val re = f[2 * k].toInt()
                val im = f[2 * k + 1].toInt()
                s += sqrt((re * re + im * im).toFloat())
                cnt++
                k++
            }
            val avg = if (cnt > 0) s / cnt else 0f
            val v = sqrt(avg / 90f).coerceIn(0f, 1f)
            bandT[b] = v
            if (b < 8) low += v
        }
        levelT = (low / 8f * 1.15f).coerceIn(0f, 1f)
        touch()
    }

    // ----- помощники -----

    private fun paletteAt(t: Float): Int {
        val cs = colors
        if (cs.size == 1) return cs[0]
        val p = t.coerceIn(0f, 1f) * (cs.size - 1)
        val i = p.toInt().coerceAtMost(cs.size - 2)
        val f = p - i
        val a = cs[i]
        val b = cs[i + 1]
        val ar = a shr 16 and 255
        val ag = a shr 8 and 255
        val ab = a and 255
        val r = (ar + ((b shr 16 and 255) - ar) * f).toInt()
        val g = (ag + ((b shr 8 and 255) - ag) * f).toInt()
        val bl = (ab + ((b and 255) - ab) * f).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }

    private fun step(now: Long, dt: Float) {
        if (now - lastFeed > 300L) {
            for (i in 0 until WN) waveT[i] *= 0.88f
            for (i in 0 until BN) bandT[i] *= 0.85f
            levelT *= 0.85f
        }
        // сглаживание не зависит от частоты кадров
        val kw = 1f - exp(-dt * (30f - 20f * smooth))
        val kb = 1f - exp(-dt * 15f)
        for (i in 0 until WN) waveC[i] += (waveT[i] - waveC[i]) * kw
        for (i in 0 until BN) bandC[i] += (bandT[i] - bandC[i]) * kb
        levelC += (levelT - levelC) * kb
    }

    // ----- рисование -----

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        var dt = (now - lastT) / 1000f
        lastT = now
        if (dt > 0.1f) dt = 0.1f
        time += dt
        step(now, dt)

        val w = width.toFloat()
        val h = height.toFloat()
        when (effect) {
            0 -> drawWave(c, w, h)
            1 -> drawBars(c, w, h)
            2 -> drawFire(c, w, h)
            3 -> drawRainbow(c, w, h)
            4 -> drawConfetti(c, w, h, dt)
            5 -> drawFireflies(c, w, h, dt)
            else -> drawPlasma(c, w, h)
        }

        val active = now - lastFeed < 1500L || levelC > 0.01f || abs(waveC[WN / 2]) > 0.01f
        if (active) {
            postInvalidateDelayed(if (effect == 0) 28L else 33L)
        } else {
            loopRunning = false
        }
    }

    private fun drawWave(c: Canvas, w: Float, h: Float) {
        val m = marginX(w)
        val span = w - 2f * m
        val cy = h / 2f
        val amp = (h / 2f - d * 2f - d * lineWidthDp * 0.5f).coerceAtLeast(d * 2f)
        for (i in 0 until WN) {
            px[i] = m + span * i / (WN - 1)
            py[i] = cy - waveC[i] * amp
        }
        // кривая Катмулла-Рома через кубические Безье: линия гладкая без изломов
        path.rewind()
        path.moveTo(px[0], py[0])
        for (i in 0 until WN - 1) {
            val i0 = if (i == 0) 0 else i - 1
            val i3 = if (i + 2 >= WN) WN - 1 else i + 2
            val c1x = px[i] + (px[i + 1] - px[i0]) / 6f
            val c1y = py[i] + (py[i + 1] - py[i0]) / 6f
            val c2x = px[i + 1] - (px[i3] - px[i]) / 6f
            val c2y = py[i + 1] - (py[i3] - py[i]) / 6f
            path.cubicTo(c1x, c1y, c2x, c2y, px[i + 1], py[i + 1])
        }
        line.shader = palShader
        line.strokeWidth = d * lineWidthDp * 3.2f
        line.alpha = 45
        c.drawPath(path, line)
        line.strokeWidth = d * lineWidthDp
        line.alpha = 255
        c.drawPath(path, line)
    }

    private fun minHalf(): Float = max(d * 1.5f, d * lineWidthDp / 2f)

    private fun drawBars(c: Canvas, w: Float, h: Float) {
        val m = marginX(w)
        val gap = d * 2f
        val colW = (w - 2f * m - gap * (BN - 1)) / BN
        val cy = h / 2f
        val mh = minHalf()
        fill.shader = palShader
        for (i in 0 until BN) {
            val half = mh + bandC[i] * (h / 2f - mh)
            val x = m + i * (colW + gap)
            rect.set(x, cy - half, x + colW, cy + half)
            c.drawRoundRect(rect, colW / 2f, colW / 2f, fill)
        }
    }

    private fun drawFire(c: Canvas, w: Float, h: Float) {
        val m = marginX(w)
        val gap = d * 1f
        val colW = (w - 2f * m - gap * (BN - 1)) / BN
        fill.shader = fireShader
        for (i in 0 until BN) {
            val flick = 0.8f + 0.2f * sin(time * 9f + i * 1.9f) * cos(time * 4.3f + i * 0.7f)
            val heat = max(0.10f + bandC[i] * 0.9f, levelC * 0.45f)
            val hg = (heat * flick).coerceIn(0.05f, 1f) * (h - d * 2f)
            val x = m + i * (colW + gap)
            rect.set(x, h - d - hg, x + colW, h - d)
            c.drawRoundRect(rect, colW / 2f, colW / 2f, fill)
        }
    }

    private fun drawRainbow(c: Canvas, w: Float, h: Float) {
        val m = marginX(w)
        val cy = h / 2f
        val mh = minHalf()
        val half = mh + levelC * (h / 2f - mh)
        val rs = rainShader
        if (rs != null) {
            mat.setTranslate((time * w * 0.2f) % w, 0f)
            rs.setLocalMatrix(mat)
        }
        fill.shader = rs
        fill.alpha = (160 + levelC * 95f).toInt().coerceIn(0, 255)
        rect.set(m, cy - half, w - m, cy + half)
        c.drawRoundRect(rect, half, half, fill)
        fill.alpha = 255
    }

    private fun spawnConfetti() {
        for (i in 0 until PN) {
            if (cfLife[i] <= 0f) {
                cfX[i] = rnd.nextFloat()
                cfY[i] = 0.2f + 0.6f * rnd.nextFloat()
                cfLife[i] = 1f
                cfSize[i] = 2f + rnd.nextFloat() * 3f
                cfCol[i] = paletteAt(rnd.nextFloat())
                return
            }
        }
    }

    private fun drawConfetti(c: Canvas, w: Float, h: Float, dt: Float) {
        val m = marginX(w)
        val cy = h / 2f
        solid.color = 0x30FFFFFF
        rect.set(m, cy - d, w - m, cy + d)
        c.drawRoundRect(rect, d, d, solid)

        spawnAcc += levelC * 28f * dt
        while (spawnAcc >= 1f) {
            spawnAcc -= 1f
            spawnConfetti()
        }
        for (i in 0 until PN) {
            if (cfLife[i] <= 0f) continue
            cfLife[i] -= dt * 1.1f
            if (cfLife[i] <= 0f) continue
            val a = (cfLife[i] * 255f).toInt().coerceIn(0, 255)
            solid.color = (cfCol[i] and 0x00FFFFFF) or (a shl 24)
            val x = m + cfX[i] * (w - 2f * m)
            c.drawCircle(x, cfY[i] * h, cfSize[i] * d * (0.4f + 0.6f * cfLife[i]), solid)
        }
    }

    private fun drawFireflies(c: Canvas, w: Float, h: Float, dt: Float) {
        val m = marginX(w)
        val bright = 0.30f + 0.70f * levelC
        for (i in 0 until FN) {
            ffX[i] += ffVX[i] * dt * (0.5f + levelC * 2f)
            if (ffX[i] > 1f) ffX[i] -= 1f
            if (ffX[i] < 0f) ffX[i] += 1f
            ffY[i] += ffVY[i] * dt
            if (ffY[i] < 0.2f) {
                ffY[i] = 0.2f
                ffVY[i] = abs(ffVY[i])
            } else if (ffY[i] > 0.8f) {
                ffY[i] = 0.8f
                ffVY[i] = -abs(ffVY[i])
            }
            ffPh[i] += dt * (1.5f + (i % 3))
            val blink = 0.6f + 0.4f * sin(ffPh[i])
            val col = paletteAt(ffX[i]) and 0x00FFFFFF
            val x = m + ffX[i] * (w - 2f * m)
            val y = ffY[i] * h
            solid.color = col or ((bright * blink * 70f).toInt().coerceIn(0, 255) shl 24)
            c.drawCircle(x, y, d * 7f, solid)
            solid.color = col or ((bright * blink * 255f).toInt().coerceIn(0, 255) shl 24)
            c.drawCircle(x, y, d * 2.2f, solid)
        }
    }

    private fun drawPlasma(c: Canvas, w: Float, h: Float) {
        val m = marginX(w)
        val gap = d * 2f
        val colW = (w - 2f * m - gap * (BN - 1)) / BN
        val cy = h / 2f
        val mh = minHalf()
        for (i in 0 until BN) {
            val v = (sin(i * 0.25f + time * 1.3f) + sin(i * 0.11f - time * 0.9f)) * 0.25f + 0.5f
            solid.color = paletteAt(v)
            val amp = (0.5f + 0.5f * sin(i * 0.35f + time * 2.2f)) *
                (0.25f + 0.75f * levelC) * (0.6f + 0.4f * bandC[i])
            val half = mh + amp * (h / 2f - mh)
            val x = m + i * (colW + gap)
            rect.set(x, cy - half, x + colW, cy + half)
            c.drawRoundRect(rect, colW / 2f, colW / 2f, solid)
        }
    }
}
