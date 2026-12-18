package com.example.tvlauncher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * Курсор-мышь поверх любого приложения (через службу лаунчера): для сайтов и приложений, которые не понимают пульт.
 * Включается назначенной кнопкой (действие «курсор-мышь»). В режиме курсора:
 *  стрелки (пульт, клавиатура, крестовина геймпада) — двигать; ОК / Enter / A — нажать (держать — долгое нажатие);
 *  упёрлись в край — страница прокручивается; «Назад» / B — выйти из режима курсора.
 * Касания делает служба (dispatchGesture, Android 7+); нажатия кнопок нигде не сохраняются.
 */
object Cursor {
    @Volatile var active = false
        private set

    private var view: View? = null
    private var x = 0f
    private var y = 0f
    private var okDownAt = 0L

    private fun prefs(c: Context) = c.getSharedPreferences("keys", Context.MODE_PRIVATE)
    /** Скорость: 1 — медленно, 2 — обычно, 3 — быстро. */
    fun speed(c: Context) = prefs(c).getInt("cursor_speed", 2).coerceIn(1, 3)
    fun setSpeed(c: Context, v: Int) = prefs(c).edit().putInt("cursor_speed", v.coerceIn(1, 3)).apply()
    fun speedName(c: Context) = L.t(when (speed(c)) { 1 -> "медленно"; 3 -> "быстро"; else -> "обычно" })

    fun toggle(s: AccessibilityService) = if (active) hide(s) else show(s)

    private fun dm(c: Context) = c.resources.displayMetrics

    private var arrow: View? = null
    private var svc: AccessibilityService? = null

    /**
     * Курсор — это прозрачное окно на весь экран, которое забирает себе кнопки (пульт, клавиатура, геймпад)
     * и движения стиков/крестовины, но пропускает касания насквозь. Так курсор слушается кнопок, даже если
     * Android не отдаёт их службе (раньше курсор появлялся, но не двигался). Нажатия — жестом службы в точку курсора.
     */
    fun show(s: AccessibilityService) {
        if (Build.VERSION.SDK_INT < 24) { toast(s, "Курсор работает с Android 7"); return }
        if (active) return
        val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val d = dm(s)
        if (x == 0f && y == 0f) { x = d.widthPixels / 2f; y = d.heightPixels / 2f }
        val size = (36 * d.density).toInt()
        val a = Arrow(s)
        val root = object : android.widget.FrameLayout(s) {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean = handle(s, e) || super.dispatchKeyEvent(e)
            override fun dispatchGenericMotionEvent(e: android.view.MotionEvent): Boolean = stick(s, e) || super.dispatchGenericMotionEvent(e)
        }.apply { isFocusable = true; isFocusableInTouchMode = true }
        root.addView(a, android.widget.FrameLayout.LayoutParams(size, size))
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // без NOT_FOCUSABLE: окно получает кнопки; NOT_TOUCHABLE — касания (и наши жесты) проходят к приложению под ним
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
        if (runCatching { wm.addView(root, lp) }.isFailure) { toast(s, "Не удалось показать курсор"); return }
        view = root; arrow = a; svc = s; active = true
        place(s)
        root.post { root.requestFocus() }
        toast(s, "Курсор: стрелки или стик — двигать, ОК — нажать, «Назад» — выйти")
    }

    fun hide(s: Context) {
        val v = view
        view = null; arrow = null; active = false
        tick.let { h.removeCallbacks(it) }; vx = 0f; vy = 0f
        if (v != null) runCatching { (s.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) }
    }

    private fun place(@Suppress("UNUSED_PARAMETER") s: Context) {
        val a = arrow ?: return
        a.translationX = x; a.translationY = y
    }

    // ---- стики и крестовина геймпада (движения, не кнопки) ----
    private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private var vx = 0f
    private var vy = 0f
    private val tick = object : Runnable {
        override fun run() {
            val s = svc ?: return
            if (!active || (vx == 0f && vy == 0f)) return
            val d = dm(s)
            val k = d.density * (4f + 4f * speed(s))
            move(s, vx * k, vy * k)
            h.postDelayed(this, 16)
        }
    }

    private fun axis(e: android.view.MotionEvent, a: Int): Float { val v = e.getAxisValue(a); return if (kotlin.math.abs(v) < 0.18f) 0f else v }

    private fun stick(s: AccessibilityService, e: android.view.MotionEvent): Boolean {
        if (e.action != android.view.MotionEvent.ACTION_MOVE) return false
        // любой стик или крестовина: что отклонено сильнее
        val xs = listOf(axis(e, android.view.MotionEvent.AXIS_X), axis(e, android.view.MotionEvent.AXIS_Z), axis(e, android.view.MotionEvent.AXIS_HAT_X))
        val ys = listOf(axis(e, android.view.MotionEvent.AXIS_Y), axis(e, android.view.MotionEvent.AXIS_RZ), axis(e, android.view.MotionEvent.AXIS_HAT_Y))
        val nx = xs.maxByOrNull { kotlin.math.abs(it) } ?: 0f
        val ny = ys.maxByOrNull { kotlin.math.abs(it) } ?: 0f
        val was = vx != 0f || vy != 0f
        vx = nx * kotlin.math.abs(nx); vy = ny * kotlin.math.abs(ny)   // плавнее у центра, быстрее у края
        if (!was && (vx != 0f || vy != 0f)) { h.removeCallbacks(tick); h.post(tick) }
        return true
    }

    private fun move(s: AccessibilityService, dx: Float, dy: Float) {
        val d = dm(s)
        val nx = x + dx; val ny = y + dy
        val maxX = d.widthPixels - 2f; val maxY = d.heightPixels - 2f
        if (ny < 0 || ny > maxY || nx < 0 || nx > maxX) scrollThrottled(s, dx, dy)
        x = nx.coerceIn(0f, maxX); y = ny.coerceIn(0f, maxY)
        place(s)
    }

    private var lastScroll = 0L
    private fun scrollThrottled(s: AccessibilityService, dx: Float, dy: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastScroll < 350) return
        lastScroll = now; scroll(s, dx, dy)
    }

    /** Кнопка со службы (если Android отдаёт кнопки ей) — то же, что в окне курсора. */
    fun onKey(s: AccessibilityService, e: KeyEvent): Boolean = active && handle(s, e)

    private val UP = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_W)
    private val DOWN = setOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_S)
    private val LEFT = setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_A)
    private val RIGHT = setOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_D)
    private val OK = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_SPACE)
    private val EXIT = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE)

    /** Кнопка в режиме курсора. true — наша. */
    private fun handle(s: AccessibilityService, e: KeyEvent): Boolean {
        if (!active || Build.VERSION.SDK_INT < 24) return false
        val c = e.keyCode
        val d = dm(s)
        val step = d.density * (6f + 6f * speed(s)) * (1f + minOf(e.repeatCount, 24) / 6f)   // держите — ускоряется
        when {
            c in UP || c in DOWN || c in LEFT || c in RIGHT -> {
                if (e.action != KeyEvent.ACTION_DOWN) return true
                val dx = if (c in LEFT) -step else if (c in RIGHT) step else 0f
                val dy = if (c in UP) -step else if (c in DOWN) step else 0f
                move(s, dx, dy)   // упёрлись в край — страница прокручивается в ту сторону
                return true
            }
            c in OK -> {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) okDownAt = e.eventTime
                if (e.action == KeyEvent.ACTION_UP) tap(s, x, y, if (e.eventTime - okDownAt > 600) 800L else 60L)
                return true
            }
            Keys.short(s, c) == "cursor" -> { if (e.action == KeyEvent.ACTION_UP) { hide(s); toast(s, "Курсор выключен") }; return true }   // та же кнопка, что включила
            c in EXIT -> { if (e.action == KeyEvent.ACTION_UP) { hide(s); toast(s, "Курсор выключен") }; return true }
        }
        return false   // остальные кнопки (громкость и т.п.) — как обычно
    }

    @android.annotation.TargetApi(24)
    private fun tap(s: AccessibilityService, px: Float, py: Float, ms: Long) {
        val p = Path().apply { moveTo(px + 1, py + 1) }   // кончик стрелки
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build()
        runCatching { s.dispatchGesture(g, null, null) }
    }

    @android.annotation.TargetApi(24)
    private fun scroll(s: AccessibilityService, dx: Float, dy: Float) {
        val d = dm(s)
        val cx = d.widthPixels / 2f; val cy = d.heightPixels / 2f
        val len = minOf(d.widthPixels, d.heightPixels) / 3f
        // палец ведём в обратную сторону: курсор вниз у края — содержимое едет вверх (как колесо мыши)
        val sx = if (dx > 0) cx + len / 2 else if (dx < 0) cx - len / 2 else cx
        val sy = if (dy > 0) cy + len / 2 else if (dy < 0) cy - len / 2 else cy
        val ex = if (dx > 0) cx - len / 2 else if (dx < 0) cx + len / 2 else cx
        val ey = if (dy > 0) cy - len / 2 else if (dy < 0) cy + len / 2 else cy
        val p = Path().apply { moveTo(sx, sy); lineTo(ex, ey) }
        runCatching { s.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 250)).build(), null, null) }
    }

    // ---------------- пульт без курсора: ОК и стрелки через фокус приложения ----------------

    /** Нажать то, что сейчас в фокусе (для кнопки геймпада «A» и т.п.). */
    fun clickFocused(s: AccessibilityService): Boolean {
        val f = s.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        var n: AccessibilityNodeInfo? = f
        while (n != null && !n.isClickable) n = n.parent
        return (n ?: f).performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Перевести фокус в сторону (View.FOCUS_UP/DOWN/LEFT/RIGHT). */
    fun moveFocus(s: AccessibilityService, dir: Int): Boolean {
        val root = s.rootInActiveWindow ?: return false
        val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val next = f?.focusSearch(dir) ?: firstFocusable(root)
        return next?.performAction(AccessibilityNodeInfo.ACTION_FOCUS) == true
    }

    private fun firstFocusable(n: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (n.isFocusable && n.isVisibleToUser) return n
        if (depth > 25) return null
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> firstFocusable(c, depth + 1)?.let { return it } }
        return null
    }

    private fun toast(c: Context, t: String) = android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(c, L.t(t), Toast.LENGTH_SHORT).show() }

    /** Стрелка-курсор: белая с тёмной обводкой (видна на любом фоне). */
    private class Arrow(c: Context) : View(c) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE0000000.toInt(); style = Paint.Style.STROKE; strokeWidth = c.resources.displayMetrics.density * 1.6f; strokeJoin = Paint.Join.ROUND }
        override fun onDraw(cv: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val p = Path().apply {
                moveTo(2f, 2f); lineTo(2f, h * 0.82f); lineTo(w * 0.28f, h * 0.62f); lineTo(w * 0.45f, h * 0.95f)
                lineTo(w * 0.58f, h * 0.88f); lineTo(w * 0.42f, h * 0.56f); lineTo(w * 0.72f, h * 0.56f); close()
            }
            cv.drawPath(p, fill); cv.drawPath(p, edge)
        }
    }
}
