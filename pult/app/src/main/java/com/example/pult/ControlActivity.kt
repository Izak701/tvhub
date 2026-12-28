package com.example.pult

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.nio.ByteBuffer

/** Сенсорная панель: палец = мышь. */
class PadView(ctx: Context, private val sink: PadSink) : View(ctx) {
    interface PadSink {
        fun move(dx: Float, dy: Float)
        fun scroll(dx: Float, dy: Float)
        fun button(b: Int, down: Boolean)
        fun haptic()
    }

    var sens = 1.6f
    var scrollSpeed = 1.0f
    var reverse = false
    var tapClick = true
    var accelK = 1f

    private val slop = Ui.dp(ctx, 16f)
    private var downT = 0L
    private var lastTapUp = 0L
    private var startX = 0f
    private var startY = 0f
    private var lx = 0f
    private var ly = 0f
    private var moved = false
    private var maxPtr = 0
    private var dragging = false
    private var multi = false
    private val h = Handler(Looper.getMainLooper())

    init {
        background = Ui.glass(ctx, 22f, Color.parseColor("#22FFFFFF"))
    }

    private fun accel(d: Float): Float {
        val a = Math.abs(d)
        val k = sens * (1f + (a / 14f).coerceAtMost(1.6f) * accelK)
        return d * k
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downT = System.currentTimeMillis()
                startX = e.x
                startY = e.y
                lx = e.x
                ly = e.y
                moved = false
                multi = false
                maxPtr = 1
                if (tapClick && downT - lastTapUp < 280) {
                    dragging = true
                    sink.button(0, true)
                    sink.haptic()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // один из пальцев поднят: остальные не должны двигать курсор или кликать
                multi = true
                moved = true
                val keep = if (e.actionIndex == 0) 1 else 0
                if (e.pointerCount > keep) {
                    lx = e.getX(keep)
                    ly = e.getY(keep)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multi = true
                maxPtr = maxOf(maxPtr, e.pointerCount)
                lx = (e.getX(0) + e.getX(1)) / 2
                ly = (e.getY(0) + e.getY(1)) / 2
            }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount >= 2) {
                    val cx = (e.getX(0) + e.getX(1)) / 2
                    val cy = (e.getY(0) + e.getY(1)) / 2
                    val dx = cx - lx
                    val dy = cy - ly
                    lx = cx
                    ly = cy
                    moved = true
                    val s = scrollSpeed * (if (reverse) -1f else 1f)
                    // палец вверх → контент вверх (как на телефоне), значит прокрутка вниз
                    sink.scroll(-dx * s, -dy * s)
                } else if (multi) {
                    lx = e.x
                    ly = e.y
                } else {
                    val dx = e.x - lx
                    val dy = e.y - ly
                    lx = e.x
                    ly = e.y
                    if (!moved && Math.hypot((e.x - startX).toDouble(), (e.y - startY).toDouble()) > slop) moved = true
                    if (moved) sink.move(accel(dx), accel(dy))
                }
            }
            MotionEvent.ACTION_UP -> {
                val now = System.currentTimeMillis()
                if (dragging) {
                    sink.button(0, false)
                    dragging = false
                    lastTapUp = 0
                } else if (!moved && !multi && now - downT < 380 && tapClick) {
                    if (maxPtr >= 2) {
                        sink.button(1, true)
                        h.postDelayed({ sink.button(1, false) }, 45)
                    } else {
                        sink.button(0, true)
                        h.postDelayed({ sink.button(0, false) }, 45)
                        lastTapUp = now
                    }
                    sink.haptic()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) sink.button(0, false)
                dragging = false
            }
        }
        return true
    }
}

/** Круглая крестовина пульта: стрелки и «OK». */
class DPadView(ctx: Context, private val onKey: (String) -> Unit) : View(ctx) {
    private val ring = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val glow = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val txt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var pressed = ""
    private val h = Handler(Looper.getMainLooper())
    private var repeat: Runnable? = null

    init {
        ring.color = Color.parseColor("#2EFFFFFF")
        line.color = Color.parseColor("#55FFFFFF")
        line.style = android.graphics.Paint.Style.STROKE
        line.strokeWidth = Ui.dp(ctx, 2f).toFloat()
        glow.color = Ui.tint(0x99)
        txt.color = Color.WHITE
        txt.textAlign = android.graphics.Paint.Align.CENTER
        txt.isFakeBoldText = true
        txt.textSize = Ui.dp(ctx, 22f).toFloat()
    }

    private fun geo(): Triple<Float, Float, Float> {
        val r = minOf(width, height) / 2f - Ui.dp(context, 4f)
        return Triple(width / 2f, height / 2f, r)
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val (cx, cy, r) = geo()
        c.drawCircle(cx, cy, r, ring)
        c.drawCircle(cx, cy, r, line)
        val inner = r * 0.4f
        val box = android.graphics.RectF(cx - r, cy - r, cx + r, cy + r)
        when (pressed) {
            "right" -> c.drawArc(box, -45f, 90f, true, glow)
            "down" -> c.drawArc(box, 45f, 90f, true, glow)
            "left" -> c.drawArc(box, 135f, 90f, true, glow)
            "up" -> c.drawArc(box, 225f, 90f, true, glow)
        }
        // центр
        val ip = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        ip.color = if (pressed == "ok") Ui.tint(0xFF) else Ui.tint(0x77)
        c.drawCircle(cx, cy, inner, ip)
        c.drawCircle(cx, cy, inner, line)
        c.drawText("OK", cx, cy + txt.textSize / 3f, txt)
        // стрелки
        val d = r * 0.72f
        val s = r * 0.1f
        val p = android.graphics.Path()
        fun tri(x: Float, y: Float, dx: Float, dy: Float) {
            p.reset()
            p.moveTo(x + dx * s * 1.3f, y + dy * s * 1.3f)
            p.lineTo(x - dy * s - dx * s * 0.6f, y + dx * s - dy * s * 0.6f)
            p.lineTo(x + dy * s - dx * s * 0.6f, y - dx * s - dy * s * 0.6f)
            p.close()
            c.drawPath(p, txt)
        }
        tri(cx, cy - d, 0f, -1f)
        tri(cx, cy + d, 0f, 1f)
        tri(cx - d, cy, -1f, 0f)
        tri(cx + d, cy, 1f, 0f)
    }

    private fun zone(x: Float, y: Float): String {
        val (cx, cy, r) = geo()
        val dx = x - cx
        val dy = y - cy
        val d = Math.hypot(dx.toDouble(), dy.toDouble())
        if (d > r) return ""
        if (d < r * 0.4) return "ok"
        return if (Math.abs(dx) > Math.abs(dy)) (if (dx > 0) "right" else "left") else (if (dy > 0) "down" else "up")
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val z = zone(e.x, e.y)
                if (z.isEmpty()) return false
                pressed = z
                invalidate()
                onKey(z)
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                if (z != "ok") {
                    val r = object : Runnable {
                        override fun run() {
                            onKey(z)
                            h.postDelayed(this, 130)
                        }
                    }
                    repeat = r
                    h.postDelayed(r, 420)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                repeat?.let { h.removeCallbacks(it) }
                repeat = null
                pressed = ""
                invalidate()
            }
        }
        return true
    }
}

class ControlActivity : Activity(), PadView.PadSink {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var link: Link
    private lateinit var info: JSONObject
    private var isPc = false
    private lateinit var rootFrame: FrameLayout
    private lateinit var column: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var status: TextView
    private lateinit var tabsRow: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var floatBar: LinearLayout
    private lateinit var menuBtn: TextView
    private val bars = ArrayList<LinearLayout>()
    private var tab = -1
    private var accX = 0f
    private var accY = 0f
    private var scX = 0f
    private var scY = 0f
    private var flushing = false
    private var decoder: VideoDecoder? = null
    private var videoOn = false
    private var rtt = 0L
    private var pushOn = false
        set(v) { field = v; pushing = v; Tiles.refresh(this) }
    private var vib = true
    private val REQ_PROJ = 77
    private var pendingPush = false

    // игра на устройстве: геймпад у телефона, экран и звук телефона — на устройство
    private val REQ_GAME = 79
    private var pendingGame = false
    private var gameOn = false
    private var gamePermAsked = false
    /** Куда идёт экран телефона: основное соединение или прямое по Wi‑Fi Direct. */
    private var pushLink: Link? = null
    private var p2pWait: ((String) -> Unit)? = null
    private var lastGamePlan: Plan? = null

    // подстройка битрейта под сеть: очередь растёт (ответ дольше 120 мс) — снижаем, сеть свободна — возвращаем
    private var rateMax = 0
    @Volatile
    private var rateNow = 0
    private var rateGood = 0
    private var rateCut = 0L
    @Volatile
    private var sidePong = 0L
    private var full = false
    private var floatHide: Runnable? = null

    // экран устройства
    private var aspect = 16f / 9f
    private var boxRef: FrameLayout? = null
    private var svRef: SurfaceView? = null
    private var overlay: TextView? = null
    private var videoFrames = 0
    private var retried = false
    private var videoAsked = 0L

    private fun land() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    private fun dpx(v: Float) = Ui.dp(this, v)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Ui.accent = Ui.readAccent(this)
        Ui.loadScale(this)
        val l = Session.out
        val inf = Session.outInfo
        if (l == null || inf == null) {
            finish()
            return
        }
        link = l
        info = inf
        isPc = info.optString("os") != "android"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        vib = getSharedPreferences("pult", MODE_PRIVATE).getBoolean("vibe", true)

        rootFrame = FrameLayout(this)
        rootFrame.background = Ui.gradient()
        column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        status = Ui.label(this, L.f("Подключено: {}", info.optString("name")), 14f, Color.parseColor("#B3FFFFFF"), true)
        topBar = LinearLayout(this)
        topBar.orientation = LinearLayout.HORIZONTAL
        topBar.gravity = android.view.Gravity.CENTER_VERTICAL
        topBar.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        val closeBt = Ui.button(this, "✕") { link.send(P.BYE); link.close() }
        closeBt.textSize = 15f
        topBar.addView(closeBt)
        column.addView(topBar)
        tabsRow = makeTabs()
        val tlp = LinearLayout.LayoutParams(-1, -2)
        tlp.setMargins(0, dpx(6f), 0, dpx(6f))
        column.addView(tabsRow, tlp)
        content = FrameLayout(this)
        column.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        rootFrame.addView(column, FrameLayout.LayoutParams(-1, -1))

        // плавающая панель для полноэкранного режима
        floatBar = LinearLayout(this)
        floatBar.orientation = LinearLayout.VERTICAL
        floatBar.background = Ui.glass(this, 22f, Color.parseColor("#E6101820"))
        floatBar.setPadding(dpx(8f), dpx(8f), dpx(8f), dpx(8f))
        floatBar.visibility = View.GONE
        floatBar.addView(makeTabs())
        if (!isPc) floatBar.addView(Ui.keys(this, L.t("◀ Назад") to { key("back") }, L.t("● Домой") to { key("home") }, L.t("▣ Задачи") to { key("recents") }))
        floatBar.addView(Ui.keys(this, L.t("Отключиться") to { link.send(P.BYE); link.close() }))
        val flp = FrameLayout.LayoutParams(-1, -2)
        flp.gravity = android.view.Gravity.TOP
        flp.setMargins(dpx(10f), dpx(10f), dpx(10f), 0)
        rootFrame.addView(floatBar, flp)
        menuBtn = Ui.key(this, "☰", false, 16f) { toggleFloat() }
        menuBtn.minHeight = 0
        menuBtn.alpha = 0.55f
        menuBtn.visibility = View.GONE
        val mlp = FrameLayout.LayoutParams(dpx(46f * Ui.scale), dpx(46f * Ui.scale))
        mlp.gravity = android.view.Gravity.TOP or android.view.Gravity.START
        mlp.setMargins(dpx(10f), dpx(10f), 0, 0)
        rootFrame.addView(menuBtn, mlp)
        setContentView(rootFrame)
        applyPadding(false)

        link.onMsg = { t, p -> onMsg(t, p) }
        link.onClose = {
            Dbg.log("соединение закрыто")
            ui.post { if (!isFinishing) { Ui.toast(this, L.t("Соединение закрыто")); finish() } }
        }
        link.start()
        select(0)
        ping()
        running = true
        Tiles.refresh(this)
    }

    /** Нажали «Мой экран» в шторке, когда Пульт уже подключён. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_TOGGLE_PUSH, false) == true) ui.postDelayed({ if (!isFinishing) togglePush() }, 300)
    }

    companion object {
        /** Для кнопок в шторке: есть ли подключение и показывается ли экран телефона. */
        @Volatile var running = false; private set
        @Volatile var pushing = false; private set
        const val EXTRA_TOGGLE_PUSH = "toggle_push"
        val TABS = listOf("pad" to L.t("Мышь"), "kbd" to L.t("Клавиши"), "remote" to L.t("Пульт"), "screen" to L.t("Экран"), "more" to L.t("Ещё"))
    }

    private fun applyPadding(fullMode: Boolean) {
        if (fullMode) column.setPadding(0, 0, 0, 0)
        else column.setPadding(dpx(12f), dpx(24f), dpx(12f), dpx(10f))
    }

    /** Панель вкладок: ◀ Мышь Клавиши Пульт Экран Ещё ▶ — видно, куда можно перейти. */
    private fun makeTabs(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        row.background = Ui.glass(this, 26f, Color.parseColor("#22FFFFFF"))
        row.setPadding(dpx(4f), dpx(4f), dpx(4f), dpx(4f))
        fun item(text: String, w: Float, go: () -> Unit): TextView {
            val bt = Ui.label(this, text, 14f * Ui.scale, Color.WHITE, true)
            bt.gravity = android.view.Gravity.CENTER
            bt.setPadding(0, dpx(11f * Ui.scale), 0, dpx(11f * Ui.scale))
            bt.isFocusable = true
            bt.isClickable = true
            bt.setOnClickListener { go() }
            row.addView(bt, LinearLayout.LayoutParams(0, -2, w))
            return bt
        }
        item("◀", 0.45f) { select((tab - 1 + TABS.size) % TABS.size) }.alpha = 0.7f
        for ((i, n) in TABS.withIndex()) item(n.second, 1f) { select(i) }
        item("▶", 0.45f) { select((tab + 1) % TABS.size) }.alpha = 0.7f
        bars.add(row)
        return row
    }

    private fun highlightTabs(i: Int) {
        for (bar in bars) {
            for (j in 0 until TABS.size) {
                val v = bar.getChildAt(j + 1)
                v.background = if (j == i) Ui.glass(this, 22f, Ui.tint(0x99)) else null
                v.alpha = if (j == i) 1f else 0.6f
            }
        }
    }

    private fun toggleFloat() {
        floatHide?.let { ui.removeCallbacks(it) }
        if (floatBar.visibility == View.VISIBLE) {
            floatBar.visibility = View.GONE
        } else {
            floatBar.visibility = View.VISIBLE
            val r = Runnable { floatBar.visibility = View.GONE }
            floatHide = r
            ui.postDelayed(r, 6000)
        }
    }

    private fun setFull(on: Boolean) {
        full = on
        try {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (on)
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            else View.SYSTEM_UI_FLAG_VISIBLE
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                val a = window.attributes
                a.layoutInDisplayCutoutMode = if (on) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                window.attributes = a
            }
        } catch (e: Throwable) {
            Dbg.log("полный экран: ${e}")
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && full) setFull(true)
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if (tab >= 0 && TABS[tab].first != "screen") select(tab) else fitVideo()
    }

    private fun select(i: Int) {
        val k = TABS[i].first
        if (tab >= 0 && TABS[tab].first == "screen" && k != "screen") stopVideo()
        tab = i
        content.removeAllViews()
        highlightTabs(i)
        floatBar.visibility = View.GONE
        val fs = k == "screen"
        requestedOrientation = if (fs) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
        else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        setFull(fs)
        applyPadding(fs)
        topBar.visibility = if (k == "pad" || k == "kbd" || fs) View.GONE else View.VISIBLE
        tabsRow.visibility = if (fs) View.GONE else View.VISIBLE
        menuBtn.visibility = if (fs) View.VISIBLE else View.GONE
        when (k) {
            "pad" -> buildPad()
            "kbd" -> buildKbd()
            "remote" -> buildRemote()
            "screen" -> buildScreen()
            "more" -> buildMore()
        }
    }

    // ---------- трекпад ----------
    private fun mouseButton(name: String, code: Int): TextView {
        val bt = Ui.key(this, name, code == 0, 15f) { }
        bt.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { bt.alpha = 0.6f; button(code, true); haptic() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { bt.alpha = 1f; button(code, false) }
            }
            true
        }
        return bt
    }

    private fun buildPad() {
        val p = getSharedPreferences("pult", MODE_PRIVATE)
        val pad = PadView(this, this)
        pad.sens = p.getInt("sens2", 35) / 100f
        pad.accelK = listOf(0f, 0.5f, 1f)[p.getInt("accel", 1).coerceIn(0, 2)]
        pad.scrollSpeed = p.getInt("scroll2", 10) / 10f
        pad.reverse = p.getBoolean("rev", false)
        pad.tapClick = p.getBoolean("tap", true)

        val padBox = FrameLayout(this)
        padBox.addView(pad, FrameLayout.LayoutParams(-1, -1))
        val hint = Ui.label(this, L.t("ТРЕКПАД\nпалец — мышь · касание — клик\nдва пальца — прокрутка"), 13f, Color.parseColor("#40FFFFFF"))
        hint.gravity = android.view.Gravity.CENTER
        padBox.addView(hint, FrameLayout.LayoutParams(-1, -1))

        val strip = PadView(this, object : PadView.PadSink {
            override fun move(dx: Float, dy: Float) {
                this@ControlActivity.scroll(0f, dy * 0.7f * (p.getInt("scroll2", 10) / 10f))
            }
            override fun scroll(dx: Float, dy: Float) {}
            override fun button(b: Int, down: Boolean) {}
            override fun haptic() {}
        })
        strip.tapClick = false
        strip.sens = 1.0f
        strip.accelK = 0f

        val outer = LinearLayout(this)
        if (land()) {
            outer.orientation = LinearLayout.HORIZONTAL
            outer.addView(padBox, LinearLayout.LayoutParams(0, -1, 1f))
            val slp = LinearLayout.LayoutParams(dpx(46f * Ui.scale), -1)
            slp.leftMargin = dpx(8f)
            outer.addView(strip, slp)
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            for ((name, code) in listOf(L.t("Левая") to 0, L.t("Средняя") to 2, L.t("Правая") to 1)) {
                val lp = LinearLayout.LayoutParams(dpx(104f * Ui.scale), 0, if (code == 2) 0.55f else 1f)
                lp.setMargins(dpx(8f), 0, 0, dpx(8f))
                col.addView(mouseButton(name, code), lp)
            }
            outer.addView(col, LinearLayout.LayoutParams(-2, -1))
        } else {
            outer.orientation = LinearLayout.VERTICAL
            val top = LinearLayout(this)
            top.addView(padBox, LinearLayout.LayoutParams(0, -1, 1f))
            val slp = LinearLayout.LayoutParams(dpx(46f * Ui.scale), -1)
            slp.leftMargin = dpx(8f)
            top.addView(strip, slp)
            outer.addView(top, LinearLayout.LayoutParams(-1, 0, 1f))
            val row = LinearLayout(this)
            for ((name, code) in listOf(L.t("Левая") to 0, L.t("Средняя") to 2, L.t("Правая") to 1)) {
                val lp = LinearLayout.LayoutParams(0, dpx(60f * Ui.scale), if (code == 2) 0.6f else 1f)
                lp.setMargins(dpx(3f), dpx(8f), dpx(3f), 0)
                row.addView(mouseButton(name, code), lp)
            }
            outer.addView(row)
        }
        content.addView(outer, FrameLayout.LayoutParams(-1, -1))
    }

    override fun move(dx: Float, dy: Float) {
        accX += dx
        accY += dy
        flush()
    }

    override fun scroll(dx: Float, dy: Float) {
        scX += dx
        scY += dy
        flush()
    }

    private fun flush() {
        if (flushing) return
        flushing = true
        ui.postDelayed({
            flushing = false
            val mx = accX.toInt()
            val my = accY.toInt()
            if (mx != 0 || my != 0) {
                accX -= mx
                accY -= my
                link.send(P.MOVE, ByteBuffer.allocate(4).putShort(mx.coerceIn(-32000, 32000).toShort()).putShort(my.coerceIn(-32000, 32000).toShort()).array())
            }
            val sx = scX.toInt()
            val sy = scY.toInt()
            if (sx != 0 || sy != 0) {
                scX -= sx
                scY -= sy
                link.send(P.SCROLL, ByteBuffer.allocate(4).putShort(sx.coerceIn(-32000, 32000).toShort()).putShort(sy.coerceIn(-32000, 32000).toShort()).array())
            }
        }, 8)
    }

    override fun button(b: Int, down: Boolean) {
        flushNow()
        link.send(P.BTN, byteArrayOf(b.toByte(), if (down) 1 else 0))
    }

    private fun flushNow() {
        val mx = accX.toInt()
        val my = accY.toInt()
        if (mx != 0 || my != 0) {
            accX -= mx
            accY -= my
            link.send(P.MOVE, ByteBuffer.allocate(4).putShort(mx.toShort()).putShort(my.toShort()).array())
        }
    }

    override fun haptic() {
        if (!vib) return
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (android.os.Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(12, 80)) else v.vibrate(12)
        } catch (e: Throwable) {
        }
    }

    // ---------- клавиатура на весь экран ----------
    private fun key(n: String) {
        link.send(P.KEY, n)
        haptic()
    }

    private fun kr(vararg pairs: Pair<String, String>): LinearLayout =
        Ui.keys(this, *pairs.map { (t, k) -> t to { key(k) } }.toTypedArray())

    private var kLayer = 0          // 0 — английская, 1 — русская, 2 — цифры и знаки
    private var kShift = 0          // 0 — нет, 1 — на одну букву, 2 — постоянно
    private var kCtrl = false
    private var kAlt = false
    private var kWin = false

    private val enRows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val ruRows = listOf(L.t("йцукенгшщзх"), L.t("фывапролджэ"), L.t("ячсмитьбю"))
    private val symRows = listOf("1234567890", "-/:;()$&@\"", ".,?!'#%+=")

    private fun buildKbd() {
        val holder = LinearLayout(this)
        holder.orientation = LinearLayout.VERTICAL
        holder.setPadding(0, dpx(2f), 0, dpx(2f))
        content.addView(holder, FrameLayout.LayoutParams(-1, -1))
        renderKbd(holder)
    }

    private fun kkey(text: String, w: Float, hi: Boolean = false, onTap: () -> Unit): TextView {
        val k = Ui.key(this, text, hi, if (text.length > 3) 13f else 20f) { onTap() }
        k.minHeight = 0
        k.setPadding(0, 0, 0, 0)
        val lp = LinearLayout.LayoutParams(0, -1, w)
        lp.setMargins(dpx(2f), dpx(2f), dpx(2f), dpx(2f))
        k.layoutParams = lp
        return k
    }

    private fun krow(h: Float): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.layoutParams = LinearLayout.LayoutParams(-1, 0, h)
        return r
    }

    private fun typeChar(c: String, holder: LinearLayout) {
        val ascii = c.length == 1 && c[0] in 'a'..'z'
        if (isPc && (kCtrl || kAlt || kWin) && ascii) {
            val parts = ArrayList<String>()
            if (kCtrl) parts.add("ctrl")
            if (kAlt) parts.add("alt")
            if (kWin) parts.add("win")
            parts.add(c)
            link.send(P.KEY, parts.joinToString("+"))
            kCtrl = false
            kAlt = false
            kWin = false
            haptic()
            renderKbd(holder)
            return
        }
        link.send(P.TEXT, c)
        haptic()
        if (kShift == 1) {
            kShift = 0
            renderKbd(holder)
        }
    }

    private fun renderKbd(holder: LinearLayout) {
        holder.removeAllViews()
        // верхний ряд: служебные клавиши
        val top = krow(0.8f)
        top.addView(kkey("Esc", 1f) { key("esc") })
        top.addView(kkey("Tab", 1f) { key("tab") })
        if (isPc) {
            top.addView(kkey("Ctrl", 1f, kCtrl) { kCtrl = !kCtrl; renderKbd(holder) })
            top.addView(kkey("Alt", 1f, kAlt) { kAlt = !kAlt; renderKbd(holder) })
            top.addView(kkey("Win", 1f, kWin) { kWin = !kWin; renderKbd(holder) })
        }
        top.addView(kkey("◀", 0.9f) { key("left") })
        top.addView(kkey("▲", 0.9f) { key("up") })
        top.addView(kkey("▼", 0.9f) { key("down") })
        top.addView(kkey("▶", 0.9f) { key("right") })
        holder.addView(top)

        val rows = when (kLayer) {
            1 -> ruRows
            2 -> symRows
            else -> enRows
        }
        val width1 = rows[0].length
        for ((ri, chars) in rows.withIndex()) {
            val r = krow(1f)
            if (ri == 2) {
                val shiftLabel = when (kShift) { 0 -> "⇧"; 1 -> "⬆"; else -> "⇪" }
                if (kLayer == 2) r.addView(kkey("", 1.4f) { }.also { it.alpha = 0f })
                else r.addView(kkey(shiftLabel, 1.4f, kShift > 0) { kShift = (kShift + 1) % 3; renderKbd(holder) })
            } else if (ri == 1 && chars.length < width1) {
                val sp = (width1 - chars.length) / 2f
                r.addView(View(this), LinearLayout.LayoutParams(0, -1, sp))
            }
            for (ch in chars) {
                val shown = if (kLayer != 2 && kShift > 0) ch.uppercaseChar().toString() else ch.toString()
                r.addView(kkey(shown, 1f) { typeChar(shown, holder) })
            }
            if (ri == 2) {
                val bs = kkey("⌫", 1.4f) { }
                var rep: Runnable? = null
                bs.setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            v.alpha = 0.6f
                            key("backspace")
                            val run = object : Runnable {
                                override fun run() {
                                    link.send(P.KEY, "backspace")
                                    ui.postDelayed(this, 55)
                                }
                            }
                            rep = run
                            ui.postDelayed(run, 380)
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            v.alpha = 1f
                            rep?.let { ui.removeCallbacks(it) }
                            rep = null
                        }
                    }
                    true
                }
                r.addView(bs)
            } else if (ri == 1 && chars.length < width1) {
                val sp = (width1 - chars.length) / 2f
                r.addView(View(this), LinearLayout.LayoutParams(0, -1, sp))
            }
            holder.addView(r)
        }
        val bottom = krow(1f)
        bottom.addView(kkey(if (kLayer == 2) "ABC" else "123", 1.3f) { kLayer = if (kLayer == 2) 0 else 2; renderKbd(holder) })
        bottom.addView(kkey(if (kLayer == 1) "RU" else "EN", 1.1f) { kLayer = if (kLayer == 1) 0 else 1; renderKbd(holder) })
        bottom.addView(kkey("🎤", 1.1f) { voice(false) })
        bottom.addView(kkey(L.t("пробел"), 3.4f) { link.send(P.TEXT, " "); haptic() })
        bottom.addView(kkey(",", 0.9f) { link.send(P.TEXT, ","); haptic() })
        bottom.addView(kkey(".", 0.9f) { link.send(P.TEXT, "."); haptic() })
        bottom.addView(kkey("↵", 1.5f, true) { key("enter") })
        holder.addView(bottom)
        if (isPc) {
            val ex = krow(0.8f)
            ex.addView(kkey(L.t("Копир."), 1f) { key("ctrl+c") })
            ex.addView(kkey(L.t("Встав."), 1f) { key("ctrl+v") })
            ex.addView(kkey(L.t("Всё"), 1f) { key("ctrl+a") })
            ex.addView(kkey(L.t("Отмена"), 1f) { key("ctrl+z") })
            ex.addView(kkey("Del", 1f) { key("delete") })
            holder.addView(ex)
        }
    }

    // ---------- пульт ----------
    private fun buildRemote() {
        val sz = dpx(250f * Ui.scale)
        val nav = if (isPc) kr("Esc" to "esc", "Win" to "win", "Alt+Tab" to "alt+tab")
        else kr(L.t("◀ Назад") to "back", L.t("● Домой") to "home", L.t("▣ Задачи") to "recents")
        val dpad = DPadView(this) { key(if (it == "ok") "ok" else "nav_${it}") }
        val keysCol = LinearLayout(this)
        keysCol.orientation = LinearLayout.VERTICAL
        keysCol.addView(Ui.keys(this, L.t("🎤 Голосом") to { voice(false) }, L.t("🎤 Найти голосом") to { voice(true) }))
        keysCol.addView(Ui.keys(this, L.t("🎙 Команда для ТВ: «открой YouTube», «найди…»") to { voiceCmd = true; voice(false) }))
        keysCol.addView(Ui.keys(this, L.t("📋 Открыть скопированное на устройстве") to { openClip() }))
        if (!isPc) keysCol.addView(Ui.keys(this, L.t("🎬 Сценарий «Кино»") to { cinema() }, L.t("⚙ Настроить") to { cinemaSetup() }))
        keysCol.addView(kr(L.t("− Тише") to "vol_down", L.t("Без звука") to "mute", L.t("+ Громче") to "vol_up"))
        keysCol.addView(kr("⏮" to "prev", "⏯" to "play_pause", "⏭" to "next"))
        if (isPc) keysCol.addView(kr("Enter" to "enter", "Del" to "delete", "F5" to "f5"))
        else keysCol.addView(kr(L.t("Шторка") to "notifications", L.t("Быстрые") to "quick", L.t("Блокировка") to "lock"))

        val col = LinearLayout(this)
        col.setPadding(0, dpx(4f), 0, dpx(12f))
        if (land()) {
            col.orientation = LinearLayout.HORIZONTAL
            val left = LinearLayout(this)
            left.orientation = LinearLayout.VERTICAL
            left.gravity = android.view.Gravity.CENTER
            left.addView(dpad, LinearLayout.LayoutParams(sz, sz))
            col.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            val right = LinearLayout(this)
            right.orientation = LinearLayout.VERTICAL
            right.gravity = android.view.Gravity.CENTER_VERTICAL
            right.addView(nav)
            right.addView(keysCol)
            col.addView(right, LinearLayout.LayoutParams(0, -2, 1.1f))
        } else {
            col.orientation = LinearLayout.VERTICAL
            col.gravity = android.view.Gravity.CENTER_HORIZONTAL
            col.addView(nav)
            val dlp = LinearLayout.LayoutParams(sz, sz)
            dlp.setMargins(0, dpx(14f), 0, dpx(14f))
            col.addView(dpad, dlp)
            col.addView(keysCol)
        }
        val sc = android.widget.ScrollView(this)
        sc.isFillViewport = true
        sc.addView(col)
        content.addView(sc, FrameLayout.LayoutParams(-1, -1))
    }

    // ---------- экран устройства (на весь экран) ----------
    private fun fitVideo() {
        val box = boxRef ?: return
        val sv = svRef ?: return
        val bw = box.width
        val bh = box.height
        if (bw <= 0 || bh <= 0) return
        var w = bw
        var h = (bw / aspect).toInt()
        if (h > bh) {
            h = bh
            w = (bh * aspect).toInt()
        }
        val cur = sv.layoutParams
        if (cur == null || cur.width != w || cur.height != h) {
            val l2 = FrameLayout.LayoutParams(w, h)
            l2.gravity = android.view.Gravity.CENTER
            sv.layoutParams = l2
        }
    }

    private fun buildScreen() {
        val sv = SurfaceView(this)
        svRef = sv
        val box = FrameLayout(this)
        box.setBackgroundColor(Color.BLACK)
        boxRef = box
        val down = Plan.fromJson(info.getJSONObject("down"))
        aspect = down.w.toFloat() / down.h.toFloat()
        box.addView(sv, FrameLayout.LayoutParams(-1, -1).also { it.gravity = android.view.Gravity.CENTER })
        val ov = Ui.label(this, L.t("Запрашиваю картинку…"), 14f, Color.WHITE, true)
        ov.gravity = android.view.Gravity.CENTER
        ov.setPadding(dpx(20f), 0, dpx(20f), 0)
        overlay = ov
        box.addView(ov, FrameLayout.LayoutParams(-1, -1))
        content.addView(box, FrameLayout.LayoutParams(-1, -1))
        box.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitVideo() }
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                startVideo(holder, down)
            }

            override fun surfaceChanged(holder: SurfaceHolder, f: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                stopVideo()
            }
        })
        sv.setOnTouchListener { v, ev ->
            if (v.width > 0) {
                val x = (ev.x / v.width).coerceIn(0f, 1f)
                val y = (ev.y / v.height).coerceIn(0f, 1f)
                if (!isPc) {
                    val act = when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> 1
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 2
                        else -> 0
                    }
                    link.send(P.ABS, ByteBuffer.allocate(9).putFloat(x).putFloat(y).put(act.toByte()).array())
                } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    link.send(P.ABS, ByteBuffer.allocate(9).putFloat(x).putFloat(y).put(2).array())
                }
            }
            true
        }
    }

    private fun askVideo(plan: Plan) {
        Dbg.log("запрашиваю экран ${plan.w}x${plan.h} ${plan.fps}fps ${plan.kbps}kbps")
        videoAsked = System.currentTimeMillis()
        link.send(P.VIDEO_REQ, JSONObject().put("on", true).put("w", plan.w).put("h", plan.h).put("fps", plan.fps).put("kbps", plan.kbps).toString())
    }

    private fun startVideo(h: SurfaceHolder, plan: Plan) {
        stopVideo()
        val d = VideoDecoder(h.surface, plan.w, plan.h)
        d.start()
        decoder = d
        videoOn = true
        retried = false
        videoFrames = 0
        askVideo(plan)
        watchVideo(plan, d)
    }

    private fun watchVideo(plan: Plan, d: VideoDecoder) {
        ui.postDelayed(object : Runnable {
            override fun run() {
                if (decoder !== d || isFinishing) return
                val ov = overlay
                if (d.shown > 0) {
                    ov?.visibility = View.GONE
                } else {
                    ov?.visibility = View.VISIBLE
                    val waited = (System.currentTimeMillis() - videoAsked) / 1000
                    ov?.text = when {
                        d.error.isNotEmpty() -> d.error
                        videoFrames == 0 -> L.f("Жду картинку от устройства… {} с\nЕсли долго — на устройстве нужно разрешить показ экрана", waited)
                        else -> L.f("Получено кадров: {}, показано: {}", videoFrames, d.shown)
                    }
                    if (videoFrames == 0 && waited >= 4 && !retried) {
                        retried = true
                        Dbg.log("картинки нет 4 с — пробую облегчённый режим")
                        val lite = Plan(((minOf(plan.w, 1280)) / 16 * 16).coerceAtLeast(16), (minOf(plan.w, 1280) * plan.h / plan.w / 16 * 16).coerceAtLeast(16), 24, 2500, L.t("облегчённый"))
                        askVideo(lite)
                    }
                }
                ui.postDelayed(this, 700)
            }
        }, 700)
    }

    private fun stopVideo() {
        if (videoOn) {
            videoOn = false
            if (link.alive) link.send(P.VIDEO_REQ, JSONObject().put("on", false).toString())
        }
        decoder?.stop()
        decoder = null
    }

    // ---------- ещё ----------
    private fun buildMore() {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val up = Plan.fromJson(info.getJSONObject("up"))
        val sv = android.widget.ScrollView(this)
        col.addView(Ui.card(this, L.t("Связь"), L.f("Задержка: {}\nУстройство: {} ({})", if (rtt > 0) L.f("{} мс", rtt) else L.t("измеряю…"), info.optString("name"), info.optString("ip"))))
        val pushBtn = Ui.button(this, if (pushOn) L.t("Остановить показ моего экрана") else L.t("Показать мой экран на устройстве")) { togglePush() }
        Ui.add(col, pushBtn, 12f)
        Ui.hint(col, L.f("Экран телефона: {}. {}", up.text(), up.why))
        if (!isPc) Ui.add(col, Ui.button(this, if (gameOn) L.t("Остановить игру на устройстве") else L.t("🎮 Игра на устройстве")) { toggleGame() }, 12f)
        if (!isPc) Ui.hint(col, L.t("Подключите геймпад к телефону по Bluetooth и запустите игру. Картинка и звук пойдут на устройство с минимальной задержкой, а нажатия обрабатывает сам телефон. Качество, звук и соединение — в Настройках.\n\nЧтобы погасить экран телефона и играть дальше (например, на зарядке): при запуске в окне записи выберите «Одно приложение» → игру, а в игре опустите шторку и нажмите «Погасить экран» в уведомлении Пульта. Включить экран — двойное касание (или кнопка громкости, если Пульт включён в «Специальных возможностях»: тогда гаснет и шторка с полоской навигации). Кнопку питания не нажимайте: Android тогда останавливает игру."))
        if (!isPc && info.optString("ip") == Wire.HOST && !Wire.Tv.ready) Ui.hint(col, L.t("Телефон на кабеле: геймпад можно воткнуть в USB проектора или приставки. Пока там показан экран телефона, он управляет телефоном."))
        Ui.add(col, Ui.button(this, L.t("Ошибки и журнал")) { startActivity(Intent(this, DiagActivity::class.java)) }, 12f)
        Ui.add(col, Ui.button(this, L.t("Настройки")) { startActivity(Intent(this, SettingsActivity::class.java)) }, 12f)
        Ui.add(col, Ui.button(this, L.t("Отключиться")) { link.send(P.BYE); link.close() }, 12f)
        sv.addView(col)
        content.addView(sv, FrameLayout.LayoutParams(-1, -1))
    }

    private fun stopPush() {
        Dbg.log("показ экрана телефона остановлен")
        ScreenOff.hide(this)
        pushOn = false
        gameOn = false
        p2pWait = null
        GameAudio.stopCapture()
        Session.capture?.stopEncode()
        val pl = pushLink ?: link
        pushLink = null
        if (pl.alive) pl.send(P.PUSH_REQ, JSONObject().put("on", false).toString())
        if (pl !== link) {
            ui.postDelayed({ pl.close() }, 300)
            Direct.leave(this)
        }
    }

    private fun toggleGame() {
        if (gameOn) { stopPush(); select(tab); return }
        if (pushOn) stopPush()
        val p = getSharedPreferences("pult", MODE_PRIVATE)
        val need = ArrayList<String>()
        if (android.os.Build.VERSION.SDK_INT >= 29 && p.getInt("game_snd", 0) == 0 &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) need += android.Manifest.permission.RECORD_AUDIO
        if (android.os.Build.VERSION.SDK_INT >= 29 && p.getInt("game_net", 0) == 0 && !Direct.allowed(this)) need += Direct.permissions()
        if (need.isNotEmpty() && !gamePermAsked) {
            gamePermAsked = true
            requestPermissions(need.toTypedArray(), REQ_GAME)
            return
        }
        if (!ScreenOff.full && !p.getBoolean("asked_a11y_dark", false)) {
            p.edit().putBoolean("asked_a11y_dark", true).apply()
            Ui.confirm(this, L.t("Гасить весь экран во время игры?"),
                L.t("Включите Пульт в «Специальных возможностях» телефона — тогда «Погасить экран» закроет чёрным весь экран вместе со шторкой и полоской навигации, а вернуть экран можно двойным касанием или кнопкой громкости.\n\nСпецвозможность даёт Пульту видеть экран и нажимать за вас — ею пользуется только сам Пульт, никуда не отправляет. Потом нажмите «🎮 Игра на устройстве» ещё раз."),
                L.t("Открыть настройки"), L.t("Не сейчас"), {
                    Ui.startSafe(this, Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) {}
                }, { pendingGame = true; togglePush() })
            return
        }
        if (!ScreenOff.canShow(this) && !p.getBoolean("asked_overlay", false)) {
            p.edit().putBoolean("asked_overlay", true).apply()
            Ui.confirm(this, L.t("Гасить экран во время игры?"),
                L.t("Чтобы погасить экран телефона, а игра продолжалась на проекторе, Пульту нужно разрешение «Поверх других приложений». Потом нажмите «🎮 Игра на устройстве» ещё раз."),
                L.t("Разрешить"), L.t("Не сейчас"), {
                    Ui.startSafe(this, Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName"))) {}
                }, { pendingGame = true; togglePush() })
            return
        }
        pendingGame = true
        togglePush()
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (req == REQ_GAME) toggleGame()
    }

    private fun togglePush() {
        if (pushOn) {
            stopPush()
            select(tab)
            return
        }
        val cap = Session.capture
        if (cap != null && cap.ready) {
            startPush()
        } else {
            pendingPush = true
            val m = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            Session.askAt = System.currentTimeMillis()
            Ui.startSafe(this, m.createScreenCaptureIntent(), REQ_PROJ) {
                pendingPush = false
                pendingGame = false
                Ui.toast(this, L.t("На этом устройстве нельзя записать экран"))
            }
        }
    }

    // ---------- голосовой ввод: говорите в телефон — текст печатается на устройстве ----------
    private val REQ_VOICE = 78
    private var voiceEnter = false
    /** Голос телефона → команда лаунчеру на ТВ (микрофон пульта ТВ работает только с Google). */
    private var voiceCmd = false

    /** Скопированное на телефоне: ссылка откроется на ТВ (видео — в Kino), текст — вставится и ляжет в буфер ТВ. */
    private fun openClip() {
        val t = runCatching {
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        }.getOrNull()
        if (t.isNullOrEmpty()) { Ui.toast(this, L.t("Буфер обмена пуст — сначала скопируйте ссылку или текст")); return }
        link.send(P.OPEN, t)
        Ui.toast(this, L.f("Отправлено: {}", t.take(60)))
    }

    /** Одной кнопкой: громкость, подсветка за ТВ и Kino. */
    private fun cinema() {
        val p = getSharedPreferences("pult", MODE_PRIVATE)
        link.send(P.SCENE, JSONObject().put("vol", p.getInt("scene_vol", 40)).put("light", p.getBoolean("scene_light", true)).toString())
        haptic()
    }

    private fun cinemaSetup() {
        val p = getSharedPreferences("pult", MODE_PRIVATE)
        val vol = p.getInt("scene_vol", 40); val light = p.getBoolean("scene_light", true)
        Ui.pick(this, L.t("Сценарий «Кино»"), listOf(
            L.t("Громкость: ") + if (vol < 0) L.t("не менять") else "$vol%",
            L.t("Подсветка за ТВ: ") + if (light) L.t("включить") else L.t("выключить")
        )) { w ->
            if (w == 1) { p.edit().putBoolean("scene_light", !light).apply(); cinemaSetup(); return@pick }
            val v = listOf(-1, 20, 30, 40, 50, 60, 70, 80, 100)
            Ui.pick(this, L.t("Громкость"), v.map { if (it < 0) L.t("не менять") else "$it%" }) { k -> p.edit().putInt("scene_vol", v[k]).apply(); cinemaSetup() }
        }
    }

    private fun voice(enter: Boolean) {
        voiceEnter = enter
        val lang = when {
            kLayer == 1 -> "ru-RU"
            kLayer == 0 && java.util.Locale.getDefault().language == "en" -> "en-US"
            else -> java.util.Locale.getDefault().toLanguageTag()
        }
        val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT,
                if (enter) L.t("Скажите, что найти") else L.t("Скажите, что напечатать"))
        Ui.startSafe(this, i, REQ_VOICE) { Ui.toast(this, L.t("На телефоне нет распознавания речи (нужно приложение Google или Яндекс)")) }
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == REQ_VOICE) {
            val text = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (res == RESULT_OK && !text.isNullOrEmpty() && voiceCmd) {
                voiceCmd = false
                link.send(P.VOICE, text)
                Ui.toast(this, L.f("На ТВ: {}", text))
                return
            }
            voiceCmd = false
            if (res == RESULT_OK && !text.isNullOrEmpty()) {
                link.send(P.TEXT, text)
                if (voiceEnter) ui.postDelayed({ key("enter") }, 250)
                Ui.toast(this, L.f("Напечатано: {}", text))
            }
            return
        }
        if (req == REQ_PROJ && res == RESULT_OK && data != null) {
            CaptureService.start(this, res, data)
            ui.postDelayed({ if (pendingPush) startPush() }, 700)
        } else if (req == REQ_PROJ) {
            pendingPush = false
            pendingGame = false
        }
    }

    private fun startPush() {
        pendingPush = false
        val cap = Session.capture
        if (cap == null) {
            pendingGame = false
            Ui.toast(this, L.t("Разрешение на показ экрана не получено"))
            return
        }
        if (!pendingGame) {
            beginPush(link, Plan.fromJson(info.getJSONObject("up")), false)
            return
        }
        pendingGame = false
        val p = getSharedPreferences("pult", MODE_PRIVATE)
        val plan = gamePlan(p.getInt("game_q", 0))
        lastGamePlan = plan
        if (p.getInt("game_net", 0) == 0 && android.os.Build.VERSION.SDK_INT >= 29 && info.optString("ip") != Wire.HOST) {
            Ui.toast(this, L.t("Соединяюсь с устройством напрямую (Wi‑Fi Direct)…"))
            openDirect { l ->
                if (isFinishing || !link.alive) { l?.close(); return@openDirect }
                if (l == null) Ui.toast(this, L.t("Напрямую не вышло — игра идёт через роутер"))
                beginPush(l ?: link, plan, true)
            }
        } else beginPush(link, plan, true)
    }

    /** Игра: 720p 60 кадров/с (по умолчанию) или 1080p 30 — по короткой стороне экрана телефона. */
    private fun gamePlan(q: Int): Plan {
        val short = if (q == 1) 1080 else 720
        val fps = if (q == 1) 30 else 60
        val dm = resources.displayMetrics
        val s = minOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1)
        // длинная сторона — не больше 1920: вытянутый экран (2400 точек) декодеры простых планшетов и ТВ не принимают
        val f = minOf(1f, short.toFloat() / s, 1920f / maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(1))
        val w = maxOf(16, (dm.widthPixels * f).toInt() / 16 * 16)
        val h = maxOf(16, (dm.heightPixels * f).toInt() / 16 * 16)
        return Plan(w, h, fps, if (q == 1) 10000 else 8000, L.t("игровой режим"))
    }

    private fun beginPush(pl: Link, up: Plan, game: Boolean) {
        val cap = Session.capture
        if (cap == null || !cap.ready) {
            Ui.toast(this, L.t("Разрешение на показ экрана не получено"))
            if (pl !== link) { pl.close(); Direct.leave(this) }
            return
        }
        pushLink = pl
        val stats = getSharedPreferences("pult", MODE_PRIVATE).getBoolean("lat_stats", false)
        pl.send(P.PUSH_REQ, JSONObject().put("on", true).put("w", up.w).put("h", up.h).put("stats", stats).toString())
        // в игре держим в очереди не больше 2 кадров: лучше пропустить кадр, чем отстать
        val st = Streamer(pl, P.PUSH, cap, if (game) 2 else 6)
        pushOn = cap.startEncode(up.w, up.h, up.fps, up.kbps, st::sink)
        if (pushOn) {
            // маленький буфер отправки: иначе в нём молча копятся секунды видео, если Wi‑Fi не успевает
            try { pl.sock.sendBufferSize = 64 * 1024 } catch (e: Throwable) {}
            rateMax = up.kbps
            rateNow = up.kbps
            rateGood = 0
            rateLoop(pl)
            gameOn = game
            cap.onResize = { nw, nh -> try { pl.send(P.PUSH_REQ, JSONObject().put("on", true).put("w", nw).put("h", nh).put("stats", stats).toString()) } catch (e: Throwable) {} }
            if (stats) statLoop(pl)
            cap.followRotation(cap.isLand())
            if (game && getSharedPreferences("pult", MODE_PRIVATE).getInt("game_snd", 0) == 0) {
                val ok = android.os.Build.VERSION.SDK_INT >= 29 && GameAudio.capture(this, cap.projection, pl)
                if (!ok) Ui.toast(this, L.t("Звук записать нельзя — он остаётся на телефоне"))
            }
            if (game) Dbg.log("игра: ${up.w}x${up.h} ${up.fps} к/с ${up.kbps} кбит/с, " + if (pl === link) "через роутер" else "Wi‑Fi Direct")
        } else {
            pushLink = null
            if (pl !== link) { pl.close(); Direct.leave(this) }
            Ui.toast(this, L.t("Не удалось запустить передачу экрана: ") + cap.lastError)
        }
        if (tab >= 0) select(tab)
    }

    /** Своя группа Wi‑Fi Direct → устройство входит в неё → второе соединение по ней. null — не вышло. */
    private fun openDirect(done: (Link?) -> Unit) {
        var finished = false
        val fin = { l: Link? ->
            ui.post {
                if (finished) { l?.close() } else {
                    finished = true
                    p2pWait = null
                    if (l == null) Direct.leave(this)
                    done(l)
                }
            }
        }
        ui.postDelayed({ fin(null) }, 20_000)
        Direct.host(this) { ssid, pass ->
            if (ssid == null || pass == null) { fin(null); return@host }
            p2pWait = { ip -> if (ip.isEmpty()) fin(null) else Thread { fin(sideConnect(ip)) }.start() }
            link.send(P.P2P, JSONObject().put("ssid", ssid).put("pass", pass).toString())
        }
    }

    private fun rateLoop(pl: Link) {
        ui.postDelayed({
            if (!pushOn || pushLink !== pl || !pl.alive) return@postDelayed
            pl.send(P.PING, ByteBuffer.allocate(8).putLong(System.nanoTime()).array())
            rateLoop(pl)
        }, 500)
    }

    /** Ответ на пинг по каналу видео: столько кадр стоит в очереди до устройства и обратно. */
    private fun ratePong(p: ByteArray) {
        if (p.size < 8 || rateMax <= 0) return
        val sent = ByteBuffer.wrap(p).long
        val rtt = (System.nanoTime() - sent) / 1_000_000
        val now = System.currentTimeMillis()
        val min = (rateMax / 6).coerceAtLeast(1000)
        if (rtt > 120 && now - rateCut > 1000 && rateNow > min) {
            rateNow = (rateNow * 0.7).toInt().coerceAtLeast(min)
            rateCut = now
            rateGood = 0
            Session.capture?.setBitrate(rateNow)
            Dbg.log("сеть не успевает (ответ $rtt мс) — битрейт ${rateNow} кбит/с")
        } else if (rtt < 50) {
            if (++rateGood >= 6 && rateNow < rateMax) {
                rateNow = (rateNow * 1.1).toInt().coerceAtMost(rateMax)
                rateGood = 0
                Session.capture?.setBitrate(rateNow)
            }
        } else rateGood = 0
    }

    /** Замер задержки: раз в секунду сообщаем устройству, сколько кадр кодируется на телефоне. */
    private fun statLoop(pl: Link) {
        ui.postDelayed({
            if (!pushOn || pushLink !== pl || !pl.alive) return@postDelayed
            val enc = Session.capture?.encMs ?: 0f
            pl.send(P.STAT, JSONObject().put("enc", enc.toDouble()).put("kbps", rateNow).toString())
            statLoop(pl)
        }, 1000)
    }

    /** Раз в секунду проверяем прямое соединение: 3,5 с без ответа — считаем оборванным (сам TCP это заметит через минуты). */
    private fun sideBeat(l: Link) {
        ui.postDelayed({
            if (!l.alive || isFinishing) return@postDelayed
            if (System.currentTimeMillis() - sidePong > 3500) {
                Dbg.log("игра: прямое соединение не отвечает 3 с")
                l.close()
                return@postDelayed
            }
            l.send(P.PING, ByteBuffer.allocate(8).putLong(System.nanoTime()).array())
            sideBeat(l)
        }, 1000)
    }

    private fun sideConnect(ip: String): Link? = try {
        val s = java.net.Socket()
        s.connect(java.net.InetSocketAddress(ip, P.PORT), 4000)
        s.tcpNoDelay = true
        s.soTimeout = 8000
        val l = Link(s)
        val tok = getSharedPreferences("pult", MODE_PRIVATE).getString("tok_" + info.optString("ip"), "") ?: ""
        l.sendDirect(P.HELLO, JSONObject().put("role", "controller").put("side", true).put("name", android.os.Build.MODEL).put("token", tok).toString().toByteArray())
        val (t, p) = l.readFrame()
        if (t != P.WELCOME || !JSONObject(String(p, Charsets.UTF_8)).optBoolean("ok")) {
            s.close()
            null
        } else {
            s.soTimeout = 0
            l.onMsg = { type, p ->
                if (type == P.PONG) {
                    sidePong = System.currentTimeMillis()
                    if (pushLink === l) ui.post { ratePong(p) }
                }
                else if (type == P.PING) l.send(P.PONG, p)
                else if (type == P.KEYFRAME && pushOn) Session.capture?.requestKey()
            }
            l.onClose = {
                ui.post {
                    if (gameOn && pushLink === l && !isFinishing) {
                        // прямое соединение оборвалось — игра продолжается через роутер, а не гаснет
                        Dbg.log("игра: прямое соединение пропало — продолжаю через роутер")
                        Direct.leave(this)
                        if (link.alive) {
                            Ui.toast(this, L.t("Wi‑Fi Direct пропал — продолжаю через роутер"))
                            beginPush(link, lastGamePlan ?: gamePlan(0), true)
                        } else stopPush()
                    }
                }
            }
            l.start()
            sidePong = System.currentTimeMillis()
            ui.post { sideBeat(l) }
            l
        }
    } catch (e: Throwable) {
        Dbg.log("игра: прямое соединение не удалось: $e")
        null
    }

    // ---------- входящие ----------
    private fun onMsg(t: Int, p: ByteArray) {
        when (t) {
            P.VIDEO -> if (p.size > 1) {
                if (videoFrames++ == 0) Dbg.log("получен первый кадр от устройства (${p.size} байт)")
                decoder?.feed(p.copyOfRange(1, p.size), p[0].toInt() == 1)
            }
            P.VIDEO_INFO -> try {
                val o = JSONObject(String(p, Charsets.UTF_8))
                val w = o.optInt("w")
                val h = o.optInt("h")
                if (w > 0 && h > 0) {
                    aspect = w.toFloat() / h
                    Dbg.log("устройство кодирует ${w}x${h}")
                    ui.post { fitVideo() }
                }
            } catch (e: Throwable) {
            }
            P.FIND -> ui.post { FindPhone.ring(this) }
            P.NOTICE -> {
                val msg = String(p, Charsets.UTF_8)
                Dbg.log("сообщение от устройства: ${msg}")
                ui.post { Ui.toast(this, msg) }
            }
            P.PONG -> {
                if (pushLink === link) ui.post { ratePong(p) }
                if (p.size >= 8) {
                    rtt = (System.nanoTime() - ByteBuffer.wrap(p).long) / 1_000_000
                    ui.post { if (!videoOn) status.text = L.f("Подключено: {} · {} мс", info.optString("name"), rtt) }
                }
            }
            P.KEYFRAME -> if (pushOn) Session.capture?.requestKey()
            P.PING -> link.send(P.PONG, p)
            P.LOG -> Dbg.log("проектор: " + String(p, Charsets.UTF_8))
            P.P2P -> {
                val ip = try { JSONObject(String(p, Charsets.UTF_8)).optString("ip") } catch (e: Throwable) { "" }
                ui.post { p2pWait?.invoke(ip) }
            }
        }
    }

    private fun ping() {
        ui.postDelayed({
            if (isFinishing || !link.alive) return@postDelayed
            link.send(P.PING, ByteBuffer.allocate(8).putLong(System.nanoTime()).array())
            ping()
        }, 2000)
    }

    override fun onDestroy() {
        // Android выгрузил Пульт из памяти, а экран открыли из «Недавних»: связи уже нет, закрываться не из чего (раньше тут был вылет)
        if (!::link.isInitialized) { super.onDestroy(); return }
        running = false
        pushing = false
        Tiles.refresh(this)
        stopVideo()
        if (pushOn) stopPush()
        if (Session.out === link) {
            link.send(P.BYE)
            link.close()
            Session.out = null
        }
        // управляющий телефон: после выхода никаких фоновых служб и уведомлений
        if (Session.inc == null && !ServerService.running) {
            try { CaptureService.stop(this) } catch (e: Throwable) {}
        }
        super.onDestroy()
    }
}
