package com.example.pult

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import java.nio.ByteBuffer

/**
 * Исполнитель команд на управляемом Android-устройстве: курсор, касания, жесты, ввод текста,
 * кнопки «Назад/Домой», а также окно показа экрана телефона поверх всего.
 */
class PultAccessibility : AccessibilityService() {

    companion object {
        @Volatile
        var inst: PultAccessibility? = null
    }

    private val h = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var cursor: View? = null
    private var cursorLp: WindowManager.LayoutParams? = null
    private var cx = 300f
    private var cy = 300f
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var leftDown = false
    private var absStartX = 0f
    private var absStartY = 0f
    private var scrollAcc = 0f
    private var scrollPending = false
    private var lastScrollAt = 0L
    private var navMode = false
    private var cursorHide: Runnable? = null

    // окно показа экрана телефона
    private var viewer: FrameLayout? = null
    private var decoder: VideoDecoder? = null

    private fun screenW() = resources.displayMetrics.widthPixels
    private fun screenH() = resources.displayMetrics.heightPixels

    override fun onServiceConnected() {
        super.onServiceConnected()
        inst = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        cx = screenW() / 2f
        cy = screenH() / 2f
    }

    /** Кнопки громкости — пока экран погашен (ScreenOff): включают его. В остальное время кнопки не трогаем. */
    fun filterKeys(on: Boolean) {
        val i = serviceInfo ?: return
        i.flags = if (on) i.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            else i.flags and android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        serviceInfo = i
    }

    override fun onKeyEvent(e: KeyEvent): Boolean {
        if (!ScreenOff.shown) return false
        if (e.keyCode != KeyEvent.KEYCODE_VOLUME_UP && e.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (e.action == KeyEvent.ACTION_UP) h.post { ScreenOff.hide(this) }
        return true
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        ScreenOff.hide(this)
        inst = null
        removeCursor()
        removeSel()
        viewerStop()
        return super.onUnbind(intent)
    }

    private var lastKey = ""
    private var lastKeyAt = 0L
    private var lastFix = 0L

    private fun hasText(n: AccessibilityNodeInfo?, sub: String, depth: Int = 0): Boolean {
        if (n == null || depth > 12) return false
        val t = (n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")
        if (t.contains(sub, true)) return true
        for (i in 0 until n.childCount) if (hasText(n.getChild(i), sub, depth + 1)) return true
        return false
    }

    private val startWords = listOf("начать сейчас", "начать", "start now", "start", "başlat", "почати", "бастау", "démarrer")

    private fun findClickable(n: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (n == null || depth > 14) return null
        val t = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).trim().lowercase()
        if (t.isNotEmpty() && startWords.any { t == it } ) {
            var p: AccessibilityNodeInfo? = n
            while (p != null && !p.isClickable) p = p.parent
            if (p != null) return p
        }
        for (i in 0 until n.childCount) findClickable(n.getChild(i), depth + 1)?.let { return it }
        return null
    }

    /** Системное окно «Начать запись/трансляцию экрана», которое мы сами только что вызвали: нажимаем «Начать». */
    private fun autoCapture(pkg: String): Boolean {
        if (System.currentTimeMillis() - Session.askAt > 20000) return false
        if (!getSharedPreferences("pult", MODE_PRIVATE).getBoolean("auto_capture", true)) return false
        if (!(pkg.contains("systemui", true) || pkg == "android" || pkg.contains("miui", true) || pkg.contains("permissioncontroller", true))) return false
        val btn = findClickable(rootInActiveWindow) ?: return false
        Session.askAt = 0L
        Dbg.log("авто-подтверждение показа экрана")
        h.postDelayed({ try { btn.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (e: Throwable) {} }, 300)
        return true
    }

    /** Окно «Назначьте приложение главным» мешает управлению: записываем, что его вызвало, и закрываем. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""
        if (autoCapture(pkg)) return
        if (pkg != "android" || !(cls.contains("Resolver", true) || cls.contains("Chooser", true))) return
        val root = rootInActiveWindow
        val isHomeAsk = hasText(root, "главным") || hasText(root, "home app") || hasText(root, "default home")
        if (!isHomeAsk) return
        val ago = (System.currentTimeMillis() - lastKeyAt) / 1000
        Dbg.log("окно выбора главного экрана (${cls}); последняя команда Пульта: «${lastKey}» ${ago} с назад")
        val now = System.currentTimeMillis()
        if (getSharedPreferences("pult", MODE_PRIVATE).getBoolean("fix_chooser", true) && now - lastFix > 1500) {
            lastFix = now
            performGlobalAction(GLOBAL_ACTION_BACK)
            h.postDelayed({ goHome() }, 250)
        }
    }
    override fun onInterrupt() {}

    // ---------- курсор ----------

    /** Вид курсора, который можно выбрать в настройках: кольцо, стрелка, точка, прицел. */
    private class CursorView(ctx: Context, private val style: Int, private val accent: Int) : View(ctx) {
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

        init {
            stroke.style = android.graphics.Paint.Style.STROKE
        }

        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val sw = w * 0.13f
            stroke.strokeWidth = sw
            when (style) {
                1 -> { // стрелка (кончик в левом верхнем углу)
                    val p = android.graphics.Path()
                    p.moveTo(sw, sw)
                    p.lineTo(sw, h * 0.86f)
                    p.lineTo(w * 0.30f, h * 0.64f)
                    p.lineTo(w * 0.48f, h * 0.96f)
                    p.lineTo(w * 0.62f, h * 0.88f)
                    p.lineTo(w * 0.44f, h * 0.58f)
                    p.lineTo(w * 0.80f, h * 0.58f)
                    p.close()
                    fill.color = Color.WHITE
                    stroke.color = Color.BLACK
                    c.drawPath(p, fill)
                    c.drawPath(p, stroke)
                }
                2 -> { // точка
                    fill.color = accent
                    stroke.color = Color.WHITE
                    c.drawCircle(w / 2, h / 2, w / 2 - sw, fill)
                    c.drawCircle(w / 2, h / 2, w / 2 - sw, stroke)
                }
                3 -> { // прицел
                    stroke.color = accent
                    c.drawCircle(w / 2, h / 2, w * 0.32f, stroke)
                    c.drawLine(w / 2, sw, w / 2, h - sw, stroke)
                    c.drawLine(sw, h / 2, w - sw, h / 2, stroke)
                }
                else -> { // кольцо
                    fill.color = Color.parseColor("#CCFFFFFF")
                    stroke.color = accent
                    c.drawCircle(w / 2, h / 2, w / 2 - sw, fill)
                    c.drawCircle(w / 2, h / 2, w / 2 - sw, stroke)
                }
            }
        }
    }

    private var cursorKey = ""
    private var cursorTopLeft = false

    private fun showCursor() {
        val prefs = getSharedPreferences("pult", MODE_PRIVATE)
        if (!prefs.getBoolean("show_cursor", true)) return
        val style = prefs.getInt("cursor_style", 0)
        val sizeDp = prefs.getInt("cursor_size", 24)
        val key = "${style}/${sizeDp}"
        if (cursor != null && key != cursorKey) removeCursor()
        if (cursor == null) {
            val d = (resources.displayMetrics.density * sizeDp).toInt()
            val v = CursorView(this, style, Ui.readAccent(this))
            val lp = WindowManager.LayoutParams(
                d, d,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP or Gravity.START
            try {
                wm.addView(v, lp)
                cursor = v
                cursorLp = lp
                cursorKey = key
                cursorTopLeft = style == 1
            } catch (e: Throwable) {
                return
            }
        }
        moveCursorView()
        cursor?.visibility = View.VISIBLE
        cursorHide?.let { h.removeCallbacks(it) }
        val r = Runnable { cursor?.visibility = View.GONE }
        cursorHide = r
        h.postDelayed(r, 6000)
    }

    private fun moveCursorView() {
        val v = cursor ?: return
        val lp = cursorLp ?: return
        lp.x = if (cursorTopLeft) cx.toInt() else (cx - lp.width / 2f).toInt()
        lp.y = if (cursorTopLeft) cy.toInt() else (cy - lp.height / 2f).toInt()
        try {
            wm.updateViewLayout(v, lp)
        } catch (e: Throwable) {
        }
    }

    private fun removeCursor() {
        try {
            cursor?.let { wm.removeView(it) }
        } catch (e: Throwable) {
        }
        cursor = null
    }

    // ---------- жесты ----------

    private fun gesture(path: Path, durMs: Long) {
        try {
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durMs.coerceIn(1L, 5000L)))
                .build()
            dispatchGesture(g, null, null)
        } catch (e: Throwable) {
        }
    }

    private fun tap(x: Float, y: Float, dur: Long = 40) {
        val p = Path()
        p.moveTo(x, y)
        p.lineTo(x + 1f, y + 1f)
        gesture(p, dur)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, dur: Long) {
        val p = Path()
        p.moveTo(x1, y1)
        p.lineTo(x2, y2)
        gesture(p, dur)
    }

    // ---------- входящие команды ----------

    fun input(type: Int, p: ByteArray) {
        h.post { handle(type, p) }
    }

    private fun handle(type: Int, p: ByteArray) {
        val b = ByteBuffer.wrap(p)
        when (type) {
            P.MOVE -> {
                navMode = false
                selView?.visibility = View.GONE
                cx = (cx + b.short).coerceIn(0f, screenW() - 1f)
                cy = (cy + b.short).coerceIn(0f, screenH() - 1f)
                showCursor()
            }
            P.BTN -> {
                val btn = b.get().toInt()
                val down = b.get().toInt() == 1
                showCursor()
                when (btn) {
                    0 -> if (down) {
                        leftDown = true
                        downX = cx
                        downY = cy
                        downAt = System.currentTimeMillis()
                    } else if (leftDown) {
                        leftDown = false
                        val dt = System.currentTimeMillis() - downAt
                        val dist = Math.hypot((cx - downX).toDouble(), (cy - downY).toDouble())
                        if (dist > 24) swipe(downX, downY, cx, cy, dt.coerceIn(120, 1500))
                        else { Dbg.log("клик (${cx.toInt()},${cy.toInt()})"); tap(cx, cy, if (dt > 500) dt.coerceAtMost(1500) else 90) }
                    }
                    1 -> if (down) performGlobalAction(GLOBAL_ACTION_BACK)
                    else -> if (down) performGlobalAction(GLOBAL_ACTION_HOME)
                }
            }
            P.SCROLL -> {
                b.short
                val nowS = System.currentTimeMillis()
                if (nowS - lastScrollAt > 350) scrollAcc = 0f
                lastScrollAt = nowS
                scrollAcc += b.short
                if (!scrollPending) {
                    scrollPending = true
                    h.postDelayed({
                        scrollPending = false
                        val d = scrollAcc.coerceIn(-700f, 700f)
                        // слишком маленькое смещение копим дальше: короткий «свайп» выглядел бы как касание
                        if (Math.abs(d) >= 40f) {
                            scrollAcc = 0f
                            // положительное значение — листаем вниз: палец едет вверх
                            swipe(cx, cy, cx, (cy - d).coerceIn(1f, screenH() - 1f), 140)
                        }
                    }, 90)
                }
                showCursor()
            }
            P.ABS -> {
                navMode = false
                selView?.visibility = View.GONE
                val x = b.float * screenW()
                val y = b.float * screenH()
                val act = b.get().toInt()
                cx = x
                cy = y
                showCursor()
                when (act) {
                    1 -> {
                        absStartX = x
                        absStartY = y
                        downAt = System.currentTimeMillis()
                    }
                    2 -> {
                        val dt = System.currentTimeMillis() - downAt
                        val dist = Math.hypot((x - absStartX).toDouble(), (y - absStartY).toDouble())
                        if (dist > 24) swipe(absStartX, absStartY, x, y, dt.coerceIn(100, 1500))
                        else tap(x, y, if (dt > 500) dt.coerceAtMost(1500) else 40)
                    }
                }
            }
            P.TEXT -> {
                val t = String(p, Charsets.UTF_8)
                // заодно в буфер обмена устройства: на ТВ иначе не скопировать
                runCatching { (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("pult", t)) }
                typeText(t)
            }
            P.KEY -> key(String(p, Charsets.UTF_8))
        }
    }

    private fun focusedInput(): AccessibilityNodeInfo? {
        return try {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (e: Throwable) {
            null
        }
    }

    private fun setText(n: AccessibilityNodeInfo, t: String) {
        val a = Bundle()
        a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t)
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, a)
    }

    private fun typeText(t: String) {
        val n = focusedInput()
        if (n == null) {
            // нет поля ввода в фокусе — пробуем нажать туда, где курсор
            tap(cx, cy)
            return
        }
        val cur = if (Build.VERSION.SDK_INT >= 26 && n.isShowingHintText) "" else (n.text?.toString() ?: "")
        setText(n, cur + t)
    }

    private fun backspace() {
        val n = focusedInput() ?: return
        val cur = if (Build.VERSION.SDK_INT >= 26 && n.isShowingHintText) "" else (n.text?.toString() ?: "")
        if (cur.isNotEmpty()) setText(n, cur.dropLast(1))
    }

    private fun media(code: Int) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        } catch (e: Throwable) {
        }
    }

    private fun volume(dir: Int) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
        } catch (e: Throwable) {
        }
    }

    /** Стрелки на клавиатуре: в текстовом поле двигают курсор ввода. */
    private fun caret(name: String): Boolean {
        try {
            val root = rootInActiveWindow ?: return false
            val inp = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            if (!inp.isEditable) return false
            val horizontal = name == "left" || name == "right"
            val args = Bundle()
            args.putInt(
                AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT,
                if (horizontal) AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER else AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE
            )
            args.putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, false)
            val act = if (name == "left" || name == "up") AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
            else AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
            return inp.performAction(act, args)
        } catch (e: Throwable) {
            return false
        }
    }

    private fun scrollFallback(name: String) {
        val w = screenW().toFloat()
        val hh = screenH().toFloat()
        when (name) {
            "up" -> swipe(cx, cy, cx, (cy + hh * 0.25f).coerceAtMost(hh - 1), 200)
            "down" -> swipe(cx, cy, cx, (cy - hh * 0.25f).coerceAtLeast(1f), 200)
            "left" -> swipe(cx, cy, (cx + w * 0.25f).coerceAtMost(w - 1), cy, 200)
            else -> swipe(cx, cy, (cx - w * 0.25f).coerceAtLeast(1f), cy, 200)
        }
    }

    // ---------- «пульт»: переход выделения между элементами экрана ----------
    private class Cand(val rect: android.graphics.Rect, val node: AccessibilityNodeInfo)

    private var selRect: android.graphics.Rect? = null
    private var selView: View? = null
    private var selLp: WindowManager.LayoutParams? = null
    private var selHide: Runnable? = null

    private fun collect(n: AccessibilityNodeInfo?, out: MutableList<Cand>, depth: Int = 0) {
        if (n == null || depth > 40 || out.size > 600) return
        val r = android.graphics.Rect()
        n.getBoundsInScreen(r)
        val big = r.width() >= screenW() * 0.95f && r.height() >= screenH() * 0.8f
        if (n.isVisibleToUser && n.isEnabled && (n.isClickable || n.isFocusable || n.isEditable) &&
            r.width() > 8 && r.height() > 8 && !big
        ) out.add(Cand(r, n))
        for (i in 0 until n.childCount) collect(n.getChild(i), out, depth + 1)
    }

    private fun candidates(root: AccessibilityNodeInfo): List<Cand> {
        val all = ArrayList<Cand>()
        collect(root, all)
        // оставляем самые «внутренние» элементы: контейнер вокруг кнопки не нужен
        return all.filter { c -> all.none { o -> o !== c && o.rect != c.rect && c.rect.contains(o.rect) } }
    }

    private fun score(c: android.graphics.Rect, r: android.graphics.Rect, dir: String): Double {
        val horiz = dir == "left" || dir == "right"
        val ok = when (dir) {
            "right" -> r.centerX() > c.centerX() + 2
            "left" -> r.centerX() < c.centerX() - 2
            "down" -> r.centerY() > c.centerY() + 2
            else -> r.centerY() < c.centerY() - 2
        }
        if (!ok) return Double.MAX_VALUE
        val primary = when (dir) {
            "right" -> maxOf(0, r.left - c.right)
            "left" -> maxOf(0, c.left - r.right)
            "down" -> maxOf(0, r.top - c.bottom)
            else -> maxOf(0, c.top - r.bottom)
        }.toDouble()
        val perp = (if (horiz) Math.abs(r.centerY() - c.centerY()) else Math.abs(r.centerX() - c.centerX())).toDouble()
        val overlap = if (horiz) (r.top < c.bottom && r.bottom > c.top) else (r.left < c.right && r.right > c.left)
        return primary + perp * (if (overlap) 0.5 else 3.0)
    }

    private var selNode: AccessibilityNodeInfo? = null

    private fun navigate(dir: String) {
        try {
            val root = rootInActiveWindow
            val cands = if (root != null) candidates(root) else emptyList()
            if (cands.isEmpty()) {
                scrollFallback(dir)
                return
            }
            // Истина — реальный фокус приложения (лаунчер сам двигает и анимирует рамку), а не наша старая рамка.
            val fr = android.graphics.Rect()
            var haveF = false
            try {
                val f = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (f != null) {
                    f.refresh()
                    f.getBoundsInScreen(fr)
                    haveF = !fr.isEmpty
                }
            } catch (e: Throwable) {
            }
            if (!haveF) {
                selNode?.let { n ->
                    try {
                        if (n.refresh()) {
                            n.getBoundsInScreen(fr)
                            haveF = !fr.isEmpty
                        }
                    } catch (e: Throwable) {
                    }
                }
            }
            val cur = if (haveF) fr else selRect
            if (cur == null || (!haveF && cands.none { it.rect == cur })) {
                // начало: элемент с фокусом ввода или ближайший к курсору
                val inp = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val start = if (inp != null) {
                    val r = android.graphics.Rect()
                    inp.getBoundsInScreen(r)
                    cands.minByOrNull { Math.abs(it.rect.centerX() - r.centerX()) + Math.abs(it.rect.centerY() - r.centerY()) }
                } else {
                    cands.minByOrNull { Math.abs(it.rect.centerX() - cx) + Math.abs(it.rect.centerY() - cy) }
                }
                if (start != null) select(start)
                return
            }
            var best: Cand? = null
            var bs = Double.MAX_VALUE
            for (c in cands) {
                if (c.rect == cur || (Math.abs(c.rect.centerX() - cur.centerX()) < 8 && Math.abs(c.rect.centerY() - cur.centerY()) < 8)) continue
                val sc = score(cur, c.rect, dir)
                if (sc < bs) {
                    bs = sc
                    best = c
                }
            }
            if (best != null) select(best) else scrollFallback(dir)
        } catch (e: Throwable) {
            Dbg.log("переход стрелкой: ${e}")
        }
    }

    private fun select(c: Cand) {
        selRect = android.graphics.Rect(c.rect)
        selNode = c.node
        navMode = true
        try {
            if (c.node.isFocusable) c.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        } catch (e: Throwable) {
        }
        showSel(c.rect)
        // лаунчер после фокуса двигает/увеличивает карточку и прокручивает ряд — подтягиваем рамку к реальному месту
        for (d in longArrayOf(120, 350, 800)) h.postDelayed({
            try {
                val n = selNode ?: return@postDelayed
                if (n != c.node) return@postDelayed
                if (n.refresh()) {
                    val r = android.graphics.Rect()
                    n.getBoundsInScreen(r)
                    if (!r.isEmpty) {
                        selRect = android.graphics.Rect(r)
                        showSel(r)
                    }
                }
            } catch (e: Throwable) {
            }
        }, d)
    }

    private fun showSel(r: android.graphics.Rect) {
        if (true) return // рамку не рисуем: фокус показывает сама система/лаунчер
        if (selView == null) {
            val v = View(this)
            val g = GradientDrawable()
            g.setColor(Color.parseColor("#1AFFFFFF"))
            g.setStroke((resources.displayMetrics.density * 4).toInt(), Ui.readAccent(this))
            g.cornerRadius = resources.displayMetrics.density * 10
            v.background = g
            val lp = WindowManager.LayoutParams(
                r.width(), r.height(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP or Gravity.START
            lp.x = r.left
            lp.y = r.top
            try {
                wm.addView(v, lp)
                selView = v
                selLp = lp
            } catch (e: Throwable) {
                return
            }
        } else {
            val lp = selLp ?: return
            lp.x = r.left
            lp.y = r.top
            lp.width = r.width()
            lp.height = r.height()
            try {
                wm.updateViewLayout(selView, lp)
            } catch (e: Throwable) {
            }
        }
        selView?.visibility = View.VISIBLE
        selHide?.let { h.removeCallbacks(it) }
        val hr = Runnable { selView?.visibility = View.GONE }
        selHide = hr
        h.postDelayed(hr, 8000)
    }

    private fun removeSel() {
        try {
            selView?.let { wm.removeView(it) }
        } catch (e: Throwable) {
        }
        selView = null
        selLp = null
        selRect = null
    }

    /** «OK»: нажать выделенный элемент. */
    private fun clickSelected(): Boolean {
        val r = selRect ?: return false
        try {
            val root = rootInActiveWindow
            val c = if (root != null) candidates(root).firstOrNull { it.rect == r } else null
            if (c != null && c.node.isClickable && c.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            tap(r.centerX().toFloat(), r.centerY().toFloat())
            return true
        } catch (e: Throwable) {
            return false
        }
    }

    private fun clickFocused(): Boolean = try {
        val root = rootInActiveWindow
        val f = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: root?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        f != null && f.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    } catch (e: Throwable) {
        false
    }

    private fun key(name: String) {
        lastKey = name
        lastKeyAt = System.currentTimeMillis()
        val w = screenW().toFloat()
        val hh = screenH().toFloat()
        when (name) {
            "back", "esc" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> goHome()
            "shell" -> openBuiltinShell()
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "lock" -> if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            "power_off" -> powerOff()
            "backspace" -> backspace()
            "enter", "ok" -> {
                val n = focusedInput()
                if (n != null && Build.VERSION.SDK_INT >= 30 && name == "enter") {
                    n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                } else if (navMode && clickSelected()) {
                    // нажали «OK» на элементе, куда перешли стрелками
                } else {
                    tap(cx, cy)
                }
            }
            "vol_up" -> volume(AudioManager.ADJUST_RAISE)
            "vol_down" -> volume(AudioManager.ADJUST_LOWER)
            "mute" -> volume(AudioManager.ADJUST_TOGGLE_MUTE)
            "play_pause" -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> media(KeyEvent.KEYCODE_MEDIA_NEXT)
            "prev" -> media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "up", "down", "left", "right" -> if (!caret(name)) scrollFallback(name)
            "nav_up" -> navigate("up")
            "nav_down" -> navigate("down")
            "nav_left" -> navigate("left")
            "nav_right" -> navigate("right")
        }
        if (!name.startsWith("nav_") && name != "ok") showCursor()
    }

    /**
     * Настоящий сон приставки: только он шлёт по HDMI‑CEC «выключись» проектору/телевизору.
     * Блокировка экрана гасит лишь картинку. Открываем системное меню питания и жмём «Спящий режим»
     * (или «Выключить»), не нашли — хотя бы гасим экран.
     */
    private fun powerOff() {
        performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        val h = android.os.Handler(mainLooper)
        val words = listOf("спящий", "режим сна", "сон", "ожидани", "standby", "sleep", "выключить", "выключение", "отключить", "power off", "shut down")
        var tries = 0
        lateinit var step: Runnable
        step = Runnable {
            val roots = buildList {
                rootInActiveWindow?.let { add(it) }
                runCatching { windows.mapNotNull { it.root } }.getOrNull()?.let { addAll(it) }
            }
            var hit: AccessibilityNodeInfo? = null
            for (w in words) {
                for (r in roots) {
                    hit = r.findAccessibilityNodeInfosByText(w).firstOrNull { n ->
                        val t = (n.text ?: n.contentDescription)?.toString()?.lowercase() ?: ""
                        t.contains(w) && !t.contains("перезагруз") && !t.contains("restart") && !t.contains("reboot")
                    }
                    if (hit != null) break
                }
                if (hit != null) break
            }
            var n = hit
            while (n != null && !n.isClickable) n = n.parent
            if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Dbg.log("питание: нажал «${hit?.text ?: hit?.contentDescription}»")
            } else if (++tries < 6) {
                h.postDelayed(step, 400)
            } else {
                Dbg.log("питание: в меню нет пункта сна/выключения — гашу экран")
                performGlobalAction(GLOBAL_ACTION_BACK)
                if (Build.VERSION.SDK_INT >= 28) h.postDelayed({ performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) }, 300)
            }
        }
        h.postDelayed(step, 600)
    }

    /** Встроенная оболочка устройства (родной лаунчер), а не наш лаунчер. */
    private fun openBuiltinShell() {
        try {
            val q = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            val list = packageManager.queryIntentActivities(q, 0)
            val own = setOf("com.example.tvlauncher", packageName)
            val pick = list.firstOrNull { it.activityInfo.packageName !in own }
            if (pick != null) {
                val i = android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_HOME)
                    .setClassName(pick.activityInfo.packageName, pick.activityInfo.name)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                startActivity(i)
                return
            }
        } catch (e: Throwable) {
            Dbg.log("оболочка: ${e}")
        }
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    /** «Домой»: открываем наш лаунчер напрямую — так система не спрашивает, какой лаунчер главный. */
    private fun goHome() {
        try {
            val i = packageManager.getLaunchIntentForPackage("com.example.tvlauncher")
            if (i != null) {
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                startActivity(i)
                return
            }
        } catch (e: Throwable) {
            Dbg.log("домой: ${e}")
        }
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    // ---------- показ экрана телефона поверх всего ----------

    fun viewerStart(w: Int, hgt: Int) {
        h.post {
            viewerStop("новый размер картинки")
            try {
                val root = Pads.Root(this)
                root.setBackgroundColor(Color.BLACK)
                // обычный SurfaceView (под окном, окно «прорезает» дыру) — так же, как у плееров.
                // setZOrderOnTop на ТВ-чипах с отдельным видеослоем давал чёрный экран: видео оказывалось под нашим чёрным фоном
                val sv = SurfaceView(this)
                val sw = screenW()
                val sh = screenH()
                val ar = w.toFloat() / hgt
                var vw = sw
                var vh = (sw / ar).toInt()
                if (vh > sh) {
                    vh = sh
                    vw = (sh * ar).toInt()
                }
                val flp = FrameLayout.LayoutParams(vw, vh)
                flp.gravity = Gravity.CENTER
                root.addView(sv, flp)
                val note = android.widget.TextView(this)
                note.setTextColor(Color.WHITE)
                note.textSize = 18f
                note.gravity = Gravity.CENTER
                note.text = L.t("Жду картинку с телефона…")
                root.addView(note, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
                val stats = android.widget.TextView(this)
                stats.setTextColor(Color.WHITE)
                stats.setShadowLayer(4f, 0f, 0f, Color.BLACK)
                stats.textSize = 13f
                stats.visibility = if (Lat.on) android.view.View.VISIBLE else android.view.View.GONE
                root.addView(stats, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(24, 16, 0, 0) })
                statsView = stats
                Lat.rtt = 0f
                Lat.enc = 0f
                viewerNote(note, 0)
                sv.holder.addCallback(object : SurfaceHolder.Callback {
                    /** Декодер именно этого окна: старое окно закрывается с опозданием и не должно гасить новый. */
                    var mine: VideoDecoder? = null

                    override fun surfaceCreated(holder: SurfaceHolder) {
                        val d = VideoDecoder(holder.surface, w, hgt)
                        var asked = 0L
                        d.onNeedKey = {
                            val now = System.currentTimeMillis()
                            if (now - asked > 300) {
                                asked = now
                                try { Session.inc?.send(P.KEYFRAME, byteArrayOf(1)) } catch (e: Throwable) {}
                            }
                        }
                        d.start()
                        mine = d
                        decoder = d
                        Dbg.log("показ экрана: окно готово, прошу ключевой кадр")
                        askKey(d, 0)
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        val d = mine ?: return
                        mine = null
                        d.stop()
                        if (decoder === d) decoder = null
                    }
                })
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT
                )
                wm.addView(root, lp)
                viewer = root
                Pads.attach(root, wm, lp)   // геймпад, воткнутый сюда, — телефону
            } catch (e: Throwable) {
                viewer = null
            }
        }
    }

    /** Просим телефон прислать ключевой кадр, пока картинка не пошла (первый мог прийти раньше, чем окно создалось). */
    private fun askKey(d: VideoDecoder, n: Int) {
        h.postDelayed({
            if (decoder !== d) return@postDelayed
            if (d.shown == 0 && n < 12) {
                try {
                    Session.inc?.send(P.KEYFRAME, byteArrayOf(1))
                } catch (e: Throwable) {
                }
                if (n == 3) Dbg.log("показ экрана: кадров пока нет (получено ${d.fed})")
                askKey(d, n + 1)
            }
        }, 600)
    }

    /** Пока картинки нет — пишем на экране, что происходит, и через 5 с сообщаем на телефон. */
    private var statsView: android.widget.TextView? = null
    private var lastShown = 0

    private fun viewerNote(note: android.widget.TextView, n: Int) {
        h.postDelayed({
            if (viewer == null || note.parent !== viewer) return@postDelayed
            val d = decoder
            val st = statsView
            if (Lat.on && st != null && n % 2 == 0) {
                Lat.ping()
                val shown = d?.shown ?: 0
                st.text = Lat.text(d?.decMs ?: 0f, (shown - lastShown).coerceAtLeast(0))
                lastShown = shown
            }
            if (d != null && d.shown > 0) {
                // картинка шла и прервалась: пишем на экране, просим телефон продолжить
                val stalled = System.currentTimeMillis() - d.lastFeed > 2500
                if (stalled && note.visibility != android.view.View.VISIBLE) {
                    Dbg.log("показ экрана: кадры перестали приходить (показано ${d.shown})")
                    try { Session.inc?.send(P.NOTICE, L.t("Проектор: картинка с телефона перестала приходить")) } catch (e: Throwable) {}
                }
                if (stalled) {
                    note.text = L.t("Картинка с телефона прервалась — жду…")
                    note.visibility = android.view.View.VISIBLE
                    if (n % 4 == 0) try { Session.inc?.send(P.KEYFRAME, byteArrayOf(1)) } catch (e: Throwable) {}
                } else note.visibility = android.view.View.GONE
                viewerNote(note, n + 1)
                return@postDelayed
            }
            val msg = when {
                d == null -> L.t("Готовлю показ…")
                d.error.isNotEmpty() -> d.error
                d.fed == 0 -> L.t("Телефон пока не прислал ни одного кадра")
                else -> L.f("Кадров получено: {}, но декодер ничего не показал", d.fed)
            }
            note.text = msg
            if (n == 10) {
                Dbg.log("показ экрана: через 5 с картинки нет — $msg")
                try { Session.inc?.send(P.NOTICE, L.t("Проектор: ") + msg) } catch (e: Throwable) {}
            }
            viewerNote(note, n + 1)
        }, 500)
    }

    fun viewerFeed(data: ByteArray, key: Boolean) {
        decoder?.feed(data, key)
    }

    fun viewerStop(why: String = "") {
        if (viewer != null) Dbg.log("показ экрана: окно закрыто" + if (why.isEmpty()) "" else " — $why")
        val run = Runnable {
            Pads.detach()
            try {
                viewer?.let { wm.removeView(it) }
            } catch (e: Throwable) {
            }
            viewer = null
            decoder?.stop()
            decoder = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else h.post(run)
    }
}
