package com.example.tvlauncher.spectrum

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Рисование в отдельном потоке по сигналу кадра (Choreographer) — плавно и не мешает интерфейсу.
 * Между обновлениями звука значения сглаживаются каждый кадр, поэтому движение без рывков на любой частоте экрана.
 */
class VisualizerView(ctx: Context, private val cfg: Cfg, private val source: () -> Analyzer?) :
    SurfaceView(ctx), SurfaceHolder.Callback {

    private val d = resources.displayMetrics.density
    private var renderThread: HandlerThread? = null
    @Volatile private var alive = false
    @Volatile private var w = 0
    @Volatile private var h = 0

    // ---- состояние ----
    private val target = FloatArray(Analyzer.MAX_BANDS)
    private val tmp = FloatArray(Analyzer.MAX_BANDS)
    private val cur = FloatArray(Analyzer.MAX_BANDS)
    private val peak = FloatArray(Analyzer.MAX_BANDS)
    private val peakVel = FloatArray(Analyzer.MAX_BANDS)
    private val peakHold = FloatArray(Analyzer.MAX_BANDS)
    private val colors = IntArray(Analyzer.MAX_BANDS)
    private var n = 0
    private var lastNs = 0L
    private var lastDrawNs = 0L
    private var hue = 0f
    private var rot = 0f
    private var flash = 0f
    private var lastBeats = 0
    private var beatNow = false
    private var bassSmooth = 0f
    private var scopeGain = 4f
    private val wave = FloatArray(4096)

    // fps
    private var fpsFrames = 0
    private var fpsT0 = 0L
    private var fpsShown = 0

    // ---- кисти ----
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 14f * resources.displayMetrics.density }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    /** сложение света — свечение линий ярче на тёмном фоне */
    private val addMode = PorterDuffXfermode(PorterDuff.Mode.ADD)

    /**
     * Неоновая линия: 3 слоя свечения (широкий → узкий, режим сложения света), основная линия и белая «сердцевина».
     */
    private fun neonPath(c: Canvas, p: Path, W: Float, lw: Float) {
        val ga = glowA()
        if (ga > 0f) {
            stroke.xfermode = addMode
            val layers = floatArrayOf(9f, 4.5f, 2.2f)
            val alphas = floatArrayOf(0.10f, 0.20f, 0.38f)
            for (k in layers.indices) {
                stroke.shader = hShader(0f, W, (alphas[k] * (0.4f + ga)).coerceAtMost(1f))
                stroke.strokeWidth = lw * (1f + layers[k] * ga)
                c.drawPath(p, stroke)
            }
            stroke.xfermode = null
        }
        stroke.shader = hShader(0f, W)
        stroke.strokeWidth = lw
        c.drawPath(p, stroke)
        if (ga >= 0.5f) {
            stroke.shader = null
            stroke.color = Palette.withAlpha(Color.WHITE, (ga - 0.4f) * 0.9f)
            stroke.strokeWidth = (lw * 0.35f).coerceAtLeast(1f)
            c.drawPath(p, stroke)
        }
        stroke.shader = null
    }
    private val rect = RectF()
    private val path = Path()
    private val path2 = Path()

    // ---- частицы ----
    private val P = 500
    private val px = FloatArray(P); private val py = FloatArray(P)
    private val pvx = FloatArray(P); private val pvy = FloatArray(P)
    private val plife = FloatArray(P); private val psize = FloatArray(P)
    private val pcol = IntArray(P)
    private var pNext = 0

    // ---- спектрограмма ----
    private var wfBmp: Bitmap? = null
    private var wfRow = 0
    private var wfPixels = IntArray(0)
    private var lastUpdates = -1L

    init {
        holder.addCallback(this)
        isFocusable = false
    }

    // ================= жизненный цикл =================

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        w = width; h = height
        if (renderThread == null) startRender()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) = stopRender()

    private fun startRender() {
        alive = true
        val t = HandlerThread("spectrum-render", android.os.Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
        renderThread = t
        Handler(t.looper).post {
            val ch = Choreographer.getInstance()
            ch.postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (!alive) return
                    val minGap = when (cfg.fps) { 0 -> 31_000_000L; 1 -> 15_500_000L; else -> 0L }
                    if (frameTimeNanos - lastDrawNs >= minGap) {
                        lastDrawNs = frameTimeNanos
                        drawFrame(frameTimeNanos)
                    }
                    ch.postFrameCallback(this)
                }
            })
        }
    }

    private fun stopRender() {
        alive = false
        renderThread?.quitSafely()
        runCatching { renderThread?.join(300) }
        renderThread = null
    }

    private fun drawFrame(ns: Long) {
        val c: Canvas = lockCanvas() ?: return
        try { render(c, ns) } catch (_: Exception) {} finally { runCatching { holder.unlockCanvasAndPost(c) } }
    }

    /** Аппаратный холст (быстрее), при сбое — обычный. */
    private var hwFailed = false
    private fun lockCanvas(): Canvas? {
        if (Build.VERSION.SDK_INT >= 26 && !hwFailed) {
            try { return holder.lockHardwareCanvas() } catch (e: Exception) { hwFailed = true }
        }
        return try { holder.lockCanvas() } catch (e: Exception) { null }
    }

    // ================= кадр =================

    private fun render(c: Canvas, ns: Long) {
        val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1e9f).coerceIn(0.001f, 0.1f)
        lastNs = ns
        val an = source()
        update(an, dt)
        drawBackground(c)

        val W = w.toFloat(); val H = h.toFloat()
        when (cfg.mode) {
            Modes.BARS -> drawBars(c, W, H)
            Modes.MIRROR -> drawMirror(c, W, H)
            Modes.LED -> drawLed(c, W, H)
            Modes.WAVE -> drawWave(c, W, H)
            Modes.CIRCLE -> drawCircle(c, W, H)
            Modes.SCOPE -> drawScope(c, W, H, an, dt)
            Modes.PARTICLES -> drawParticles(c, W, H, dt)
            Modes.WATERFALL -> drawWaterfall(c, W, H, an)
        }

        if (flash > 0.01f && cfg.beatFlash) {
            fill.shader = null
            fill.color = Palette.withAlpha(Palette.at(cfg.palette, 0.5f, hue, bright()), flash * 0.16f)
            c.drawRect(0f, 0f, W, H, fill)
        }
        if (cfg.showFps) {
            fpsFrames++
            if (ns - fpsT0 >= 1_000_000_000L) { fpsShown = fpsFrames; fpsFrames = 0; fpsT0 = ns }
            c.drawText("$fpsShown FPS", 12 * d, 24 * d, text)
        }
    }

    private fun bright() = cfg.brightness.coerceIn(20, 200) / 100f

    /** Сглаживание по времени, пики, цвета. */
    private fun update(an: Analyzer?, dt: Float) {
        val cnt = if (an != null) an.readLevels(tmp) else 0
        if (cnt != n) {
            n = cnt
            for (i in 0 until Analyzer.MAX_BANDS) { cur[i] = 0f; peak[i] = 0f; peakVel[i] = 0f }
        }
        // сглаживание между соседними полосами
        for (i in 0 until n) target[i] = tmp[i]
        repeat(cfg.spread.coerceIn(0, 3)) {
            var prev = target[0]
            for (i in 0 until n) {
                val nx = if (i + 1 < n) target[i + 1] else target[i]
                val v = prev * 0.25f + target[i] * 0.5f + nx * 0.25f
                prev = target[i]
                target[i] = max(v, target[i] * 0.85f)
            }
        }
        val kUp = 1f - exp(-dt * (2f + cfg.rise * 0.55f))
        val kDown = 1f - exp(-dt * (0.6f + cfg.fall * 0.16f))
        val g = 0.6f + cfg.peakFall * 0.07f
        for (i in 0 until n) {
            val t = target[i]
            cur[i] += (t - cur[i]) * (if (t > cur[i]) kUp else kDown)
            if (cur[i] >= peak[i]) { peak[i] = cur[i]; peakVel[i] = 0f; peakHold[i] = 0.35f }
            else if (peakHold[i] > 0f) peakHold[i] -= dt
            else { peakVel[i] += g * dt; peak[i] = max(cur[i], peak[i] - peakVel[i] * dt) }
        }
        hue += dt * cfg.hueSpeed * 0.004f
        if (hue > 1f) hue -= 1f
        rot += dt * cfg.rotation * 0.02f
        val beats = an?.beats ?: 0
        if (beats != lastBeats) { lastBeats = beats; flash = 1f; beatNow = true }
        flash *= exp(-dt * 7f)
        bassSmooth += ((an?.bass ?: 0f) - bassSmooth) * (1f - exp(-dt * 12f))
        val br = bright()
        val shift = if (cfg.hueSpeed > 0) hue else 0f
        for (i in 0 until n) {
            val t = when (cfg.colorMode) {
                2 -> cur[i]
                else -> if (n > 1) i / (n - 1f) else 0f
            }
            colors[i] = Palette.at(cfg.palette, t, shift, br)
        }
    }

    private fun shiftNow() = if (cfg.hueSpeed > 0) hue else 0f

    /** Вертикальный градиент палитры от y0 (низ, t=0) до y1 (верх, t=1). */
    private fun vShader(y0: Float, y1: Float, alpha: Float = 1f): Shader {
        val k = 8
        val cols = IntArray(k) { Palette.withAlpha(Palette.at(cfg.palette, it / (k - 1f), shiftNow(), bright()), alpha) }
        return LinearGradient(0f, y0, 0f, y1, cols, null, Shader.TileMode.CLAMP)
    }

    /** Горизонтальный градиент палитры через весь экран. */
    private fun hShader(x0: Float, x1: Float, alpha: Float = 1f): Shader {
        val k = 8
        val cols = IntArray(k) { Palette.withAlpha(Palette.at(cfg.palette, it / (k - 1f), shiftNow(), bright()), alpha) }
        return LinearGradient(x0, 0f, x1, 0f, cols, null, Shader.TileMode.CLAMP)
    }

    private fun drawBackground(c: Canvas) {
        val W = w.toFloat(); val H = h.toFloat()
        c.drawColor(Color.BLACK)
        when (cfg.background) {
            1 -> {
                fill.shader = LinearGradient(0f, 0f, 0f, H, Color.rgb(16, 16, 28), Color.BLACK, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, W, H, fill)
            }
            2 -> {
                val col = Palette.at(cfg.palette, 0.5f, shiftNow(), bright())
                val r = max(W, H) * (0.55f + bassSmooth * 0.25f)
                fill.shader = RadialGradient(W / 2, H * 0.65f, r, Palette.withAlpha(col, 0.10f + bassSmooth * 0.22f), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, W, H, fill)
            }
        }
        fill.shader = null
    }

    private fun glowA() = cfg.glow.coerceIn(0, 100) / 100f

    // ================= эффекты =================

    private fun barGeometry(W: Float, slots: Int): Triple<Float, Float, Float> {
        val mx = W * 0.03f
        val slot = (W - 2 * mx) / max(1, slots)
        val bw = max(1f, slot * (1f - cfg.gap.coerceIn(0, 90) / 100f))
        return Triple(mx + (slot - bw) / 2, slot, bw)
    }

    private fun drawBars(c: Canvas, W: Float, H: Float) {
        if (n == 0) return
        val base = if (cfg.reflection) H * 0.80f else H * 0.97f
        val maxH = (base - H * 0.04f) * cfg.scale / 100f
        val (x0, slot, bw) = barGeometry(W, n)
        val r = bw / 2 * cfg.round / 100f
        val vertical = cfg.colorMode == 1
        val ga = glowA()
        if (vertical) fill.shader = vShader(base, base - maxH)
        // свечение
        if (ga > 0f) {
            val inf = bw * 0.45f * ga
            for (i in 0 until n) {
                val bh = cur[i] * maxH
                if (bh < 1f) continue
                val x = x0 + i * slot
                if (!vertical) fill.color = colors[i]
                fill.alpha = (ga * 70).toInt()
                rect.set(x - inf, base - bh - inf, x + bw + inf, base)
                c.drawRoundRect(rect, r + inf, r + inf, fill)
            }
        }
        fill.alpha = 255
        for (i in 0 until n) {
            val x = x0 + i * slot
            val bh = max(cur[i] * maxH, if (cur[i] > 0.005f) 2 * d else 0f)
            if (!vertical) fill.color = colors[i]
            fill.alpha = 255
            rect.set(x, base - bh, x + bw, base)
            if (bh > 0f) c.drawRoundRect(rect, min(r, bh / 2), min(r, bh / 2), fill)
            if (cfg.reflection && bh > 0f) {
                fill.alpha = 55
                rect.set(x, base + 3 * d, x + bw, base + 3 * d + bh * 0.35f)
                c.drawRoundRect(rect, min(r, bh * 0.17f), min(r, bh * 0.17f), fill)
                fill.alpha = 255
            }
        }
        if (cfg.peaks) {
            val ph = max(2 * d, bw * 0.12f).coerceAtMost(5 * d)
            fill.shader = null
            for (i in 0 until n) {
                if (peak[i] < 0.02f) continue
                val x = x0 + i * slot
                val y = base - peak[i] * maxH - ph - 2 * d
                fill.color = if (vertical) Palette.at(cfg.palette, peak[i], shiftNow(), bright()) else colors[i]
                rect.set(x, y, x + bw, y + ph)
                c.drawRoundRect(rect, ph / 2, ph / 2, fill)
            }
        }
        fill.shader = null
    }

    private fun drawMirror(c: Canvas, W: Float, H: Float) {
        if (n == 0) return
        val cy = H / 2
        val maxH = H * 0.46f * cfg.scale / 100f
        val (x0, slot, bw) = barGeometry(W, n * 2)
        val r = bw / 2 * cfg.round / 100f
        val ga = glowA()
        val vertical = cfg.colorMode == 1
        if (vertical) fill.shader = vShader(cy, cy - maxH)
        for (pass in 0..1) {
            if (pass == 0 && ga <= 0f) continue
            val inf = if (pass == 0) bw * 0.5f * ga else 0f
            for (k in 0 until n * 2) {
                // басы в центре, высокие — к краям
                val i = if (k < n) n - 1 - k else k - n
                val bh = cur[i] * maxH
                if (bh < 0.5f) continue
                val x = x0 + k * slot
                if (!vertical) fill.color = colors[i]
                fill.alpha = if (pass == 0) (ga * 70).toInt() else 255
                rect.set(x - inf, cy - bh - inf, x + bw + inf, cy + bh + inf)
                c.drawRoundRect(rect, min(r + inf, bh), min(r + inf, bh), fill)
            }
        }
        fill.alpha = 255; fill.shader = null
    }

    private fun drawLed(c: Canvas, W: Float, H: Float) {
        if (n == 0) return
        val base = H * 0.95f
        val maxH = (base - H * 0.05f) * cfg.scale / 100f
        val segs = (maxH / (10 * d)).toInt().coerceIn(10, 40)
        val segH = maxH / segs
        val (x0, slot, bw) = barGeometry(W, n)
        val r = min(bw, segH) * 0.5f * cfg.round / 100f
        val ga = glowA()
        for (i in 0 until n) {
            val x = x0 + i * slot
            val lit = (cur[i] * segs + 0.001f).toInt()
            val pk = (peak[i] * segs).toInt().coerceAtMost(segs - 1)
            for (s in 0 until segs) {
                val y1 = base - s * segH
                val y0 = y1 - segH * 0.72f
                val col = if (cfg.colorMode == 0) colors[i] else Palette.at(cfg.palette, s / (segs - 1f), shiftNow(), bright())
                val on = s < lit || (cfg.peaks && s == pk && peak[i] > 0.03f)
                if (on && ga > 0f) {
                    fill.color = Palette.withAlpha(col, ga * 0.35f)
                    rect.set(x - 2 * d, y0 - 2 * d, x + bw + 2 * d, y1 + 2 * d)
                    c.drawRoundRect(rect, r + 2 * d, r + 2 * d, fill)
                }
                fill.color = if (on) col else Palette.withAlpha(col, 0.07f)
                rect.set(x, y0, x + bw, y1)
                c.drawRoundRect(rect, r, r, fill)
            }
        }
    }

    private fun buildCurve(p: Path, xs: (Int) -> Float, ys: (Int) -> Float, count: Int) {
        p.reset()
        p.moveTo(xs(0), ys(0))
        for (i in 1 until count) {
            val mxp = (xs(i - 1) + xs(i)) / 2
            val myp = (ys(i - 1) + ys(i)) / 2
            p.quadTo(xs(i - 1), ys(i - 1), mxp, myp)
        }
        p.lineTo(xs(count - 1), ys(count - 1))
    }

    private fun drawWave(c: Canvas, W: Float, H: Float) {
        if (n < 2) return
        val base = if (cfg.reflection) H * 0.70f else H * 0.95f
        val maxH = (base - H * 0.05f) * cfg.scale / 100f
        val mx = W * 0.02f
        val step = (W - 2 * mx) / (n - 1)
        val xs = { i: Int -> mx + i * step }
        val ys = { i: Int -> base - cur[i] * maxH }
        buildCurve(path, xs, ys, n)
        // заливка
        path2.set(path)
        path2.lineTo(xs(n - 1), base); path2.lineTo(xs(0), base); path2.close()
        fill.shader = vShader(base, base - maxH, 0.45f)
        c.drawPath(path2, fill)
        fill.shader = null
        if (cfg.reflection) {
            c.save()
            c.scale(1f, -0.4f, 0f, base)
            fill.shader = vShader(base, base - maxH, 0.18f)
            c.drawPath(path2, fill)
            fill.shader = null
            c.restore()
        }
        // линия
        neonPath(c, path, W, cfg.lineWidth * d)
    }

    private fun drawCircle(c: Canvas, W: Float, H: Float) {
        if (n == 0) return
        val cx = W / 2; val cy = H / 2
        val m = min(W, H)
        val r0 = m * 0.18f * (1f + bassSmooth * 0.15f)
        val len = m * 0.30f * cfg.scale / 100f
        val spokes = n * 2
        val sw = max(1.5f * d, (2f * PI.toFloat() * r0 / spokes) * (1f - cfg.gap.coerceIn(0, 90) / 100f))
        val ga = glowA()
        stroke.strokeCap = if (cfg.round >= 50) Paint.Cap.ROUND else Paint.Cap.BUTT
        for (pass in 0..1) {
            if (pass == 0 && ga <= 0f) continue
            stroke.strokeWidth = if (pass == 0) sw * (1.8f + 2.5f * ga) else sw
            for (k in 0 until spokes) {
                val i = if (k < n) k else spokes - 1 - k
                val a = rot + k * 2f * PI.toFloat() / spokes - PI.toFloat() / 2
                val l = max(cur[i] * len, 1.5f * d)
                val cs = cos(a); val sn = sin(a)
                stroke.color = Palette.withAlpha(colors[i], if (pass == 0) ga * 0.3f else 1f)
                c.drawLine(cx + cs * r0, cy + sn * r0, cx + cs * (r0 + l), cy + sn * (r0 + l), stroke)
                if (cfg.peaks && pass == 1 && peak[i] > 0.03f) {
                    val pr = r0 + peak[i] * len + 4 * d
                    fill.color = colors[i]
                    c.drawCircle(cx + cs * pr, cy + sn * pr, sw * 0.45f, fill)
                }
            }
        }
        stroke.strokeCap = Paint.Cap.ROUND
        // внутреннее кольцо дышит с басом
        stroke.strokeWidth = 2.5f * d
        stroke.color = Palette.withAlpha(Palette.at(cfg.palette, 0.5f, shiftNow(), bright()), 0.4f + bassSmooth * 0.6f)
        c.drawCircle(cx, cy, r0 - 6 * d, stroke)
        fill.color = Palette.withAlpha(Palette.at(cfg.palette, 0.2f, shiftNow(), bright()), 0.06f + bassSmooth * 0.18f)
        c.drawCircle(cx, cy, (r0 - 8 * d).coerceAtLeast(0f), fill)
    }

    private val scopeY = FloatArray(4096)
    private var scopePts = 0
    private val glowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD) // свечение складывается — ярче
    }

    private fun drawScope(c: Canvas, W: Float, H: Float, an: Analyzer?, dt: Float) {
        if (an == null) return
        val total = min(wave.size, 4096)
        an.readWave(wave, total)
        val show = min(2048, total / 2)
        // триггер: самый крутой переход через ноль вверх — картинка стоит на месте
        var start = total - show
        var best = 0f
        val th = 0.002f
        for (i in max(2, total - 2 * show) until total - show) {
            if (wave[i - 1] < 0f && wave[i] >= 0f) {
                val slope = wave[min(i + 2, total - 1)] - wave[i - 2]
                if (slope > best + th) { best = slope; start = i }
            }
        }
        var peakAbs = 0f
        for (k in start until start + show) { val a = abs(wave[k]); if (a > peakAbs) peakAbs = a }
        val targetGain = if (cfg.agc) (0.9f / max(peakAbs, 0.002f)).coerceIn(1f, 60f)
            else Math.pow(10.0, cfg.gain / 20.0).toFloat() * 2f
        scopeGain += (targetGain - scopeGain) * (1f - exp(-dt * 4f))
        val cy = H / 2
        val amp = H * 0.42f * cfg.scale / 100f
        val pts = (W / (2 * d)).toInt().coerceIn(64, min(show, scopeY.size))
        // послесвечение: точки плавно перетекают к новому кадру (без дрожания и «двойной» линии)
        val k = if (scopePts != pts) 1f else (1f - exp(-dt * (6f + cfg.fall * 0.5f))).coerceIn(0.05f, 1f)
        scopePts = pts
        path.reset()
        for (p in 0 until pts) {
            val idx = start + (p.toLong() * (show - 1) / (pts - 1)).toInt()
            val yNew = (wave[idx] * scopeGain).coerceIn(-1.2f, 1.2f)
            scopeY[p] += (yNew - scopeY[p]) * k
            val x = p * W / (pts - 1)
            val y = cy - scopeY[p] * amp
            if (p == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val lw = cfg.lineWidth * d
        val ga = glowA()
        val b = bright()
        if (ga > 0f) {
            // три слоя свечения: широкий мягкий, средний и яркий
            glowStroke.shader = hShader(0f, W, (0.10f * ga * b).coerceAtMost(0.6f))
            glowStroke.strokeWidth = lw * (5f + 10f * ga)
            c.drawPath(path, glowStroke)
            glowStroke.shader = hShader(0f, W, (0.22f * ga * b).coerceAtMost(0.8f))
            glowStroke.strokeWidth = lw * (2.2f + 3f * ga)
            c.drawPath(path, glowStroke)
        }
        stroke.shader = hShader(0f, W)
        stroke.strokeWidth = lw
        c.drawPath(path, stroke)
        stroke.shader = null
        if (ga > 0f) {
            // светлая «нить» по центру линии — как у лампового осциллографа
            glowStroke.shader = null
            glowStroke.color = Palette.withAlpha(Color.WHITE, (0.35f * ga * b).coerceAtMost(0.9f))
            glowStroke.strokeWidth = max(1f, lw * 0.35f)
            c.drawPath(path, glowStroke)
        }
        if (cfg.reflection) {
            stroke.color = Palette.withAlpha(Color.WHITE, 0.06f)
            stroke.strokeWidth = 1f * d
            c.drawLine(0f, cy, W, cy, stroke)
        }
    }

    private fun drawParticles(c: Canvas, W: Float, H: Float, dt: Float) {
        // слабые столбцы фоном
        if (n > 0) {
            val base = H
            val maxH = H * 0.35f * cfg.scale / 100f
            val (x0, slot, bw) = barGeometry(W, n)
            for (i in 0 until n) {
                fill.color = Palette.withAlpha(colors[i], 0.22f)
                rect.set(x0 + i * slot, base - cur[i] * maxH, x0 + i * slot + bw, base)
                c.drawRect(rect, fill)
            }
            // выпуск частиц с вершин столбцов
            for (i in 0 until n) {
                val v = cur[i]
                if (Random.nextFloat() < v * v * dt * 40f * (48f / n)) {
                    spawn(x0 + i * slot + bw / 2, base - v * maxH, (Random.nextFloat() - 0.5f) * 60 * d,
                        -(60f + 420f * v) * d, colors[i], 2f + 4f * v)
                }
            }
        }
        // удар — вспышка частиц из центра
        if (beatNow) {
            beatNow = false
            val col = Palette.at(cfg.palette, Random.nextFloat(), shiftNow(), bright())
            repeat(40) {
                val a = Random.nextFloat() * 2f * PI.toFloat()
                val sp = (120f + Random.nextFloat() * 380f) * d
                spawn(W / 2, H / 2, cos(a) * sp, sin(a) * sp, col, 2f + Random.nextFloat() * 3f)
            }
        }
        val ga = glowA()
        for (k in 0 until P) {
            if (plife[k] <= 0f) continue
            plife[k] -= dt * 0.7f
            pvy[k] += 60f * d * dt
            pvx[k] *= (1f - dt * 0.8f); pvy[k] *= (1f - dt * 0.4f)
            px[k] += pvx[k] * dt; py[k] += pvy[k] * dt
            val a = plife[k].coerceIn(0f, 1f)
            val s = psize[k] * d
            if (ga > 0f) {
                fill.color = Palette.withAlpha(pcol[k], a * ga * 0.25f)
                c.drawCircle(px[k], py[k], s * 3f, fill)
            }
            fill.color = Palette.withAlpha(pcol[k], a)
            c.drawCircle(px[k], py[k], s, fill)
        }
    }

    private fun spawn(x: Float, y: Float, vx: Float, vy: Float, col: Int, size: Float) {
        val k = pNext; pNext = (pNext + 1) % P
        px[k] = x; py[k] = y; pvx[k] = vx; pvy[k] = vy; pcol[k] = col; psize[k] = size
        plife[k] = 1f
    }

    private fun drawWaterfall(c: Canvas, W: Float, H: Float, an: Analyzer?) {
        if (n == 0) return
        val rows = 256
        var bmp = wfBmp
        if (bmp == null || bmp.width != n) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(n, rows, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.BLACK)
            wfBmp = bmp; wfRow = 0; wfPixels = IntArray(n)
        }
        // новая строка на каждое обновление звука (скорость не зависит от FPS)
        val u = an?.updates ?: 0L
        if (u != lastUpdates) {
            lastUpdates = u
            for (i in 0 until n) {
                val v = cur[i]
                wfPixels[i] = Palette.at(cfg.palette, v, shiftNow(), bright() * (0.15f + 0.85f * v))
            }
            bmp.setPixels(wfPixels, 0, n, 0, wfRow, n, 1)
            wfRow = (wfRow + 1) % rows
        }
        // старые строки — сверху, новые — снизу
        val top = rows - wfRow
        val hTop = H * top / rows
        val src = Rect(0, wfRow, n, rows)
        c.drawBitmap(bmp, src, RectF(0f, 0f, W, hTop), bmpPaint)
        if (wfRow > 0) c.drawBitmap(bmp, Rect(0, 0, n, wfRow), RectF(0f, hTop, W, H), bmpPaint)
    }
}
