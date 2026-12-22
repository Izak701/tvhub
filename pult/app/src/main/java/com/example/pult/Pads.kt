package com.example.pult

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Геймпад воткнут в проектор (хозяин USB — он), а игра идёт на телефоне по тому же кабелю.
 * Пока на экране картинка телефона, забираем нажатия себе и отдаём их телефону как настоящий USB-геймпад
 * (Android Open Accessory 2.0, HID). Права и настройки на телефоне не нужны.
 */
object Pads {
    private val main = Handler(Looper.getMainLooper())
    private val usb by lazy { Handler(HandlerThread("pult-pad").apply { start() }.looper) }

    private class Pad(val slot: Int) {
        val st = PadHid.State()
        @Volatile var last: ByteArray = st.report()
        @Volatile var queued = false
        @Volatile var ready = false   // трогаем только в потоке usb
    }
    private val pads = HashMap<Int, Pad>()       // id устройства → геймпад; главный поток
    private var root: Root? = null
    private var lp: WindowManager.LayoutParams? = null
    private var wm: WindowManager? = null
    private var grabbed = false
    private var warned = false

    /** Окно с картинкой телефона: с фокусом получает и кнопки, и стики. */
    class Root(ctx: Context) : FrameLayout(ctx) {
        override fun dispatchKeyEvent(e: KeyEvent) = key(e) || super.dispatchKeyEvent(e)
        override fun dispatchGenericMotionEvent(e: MotionEvent) = motion(e) || super.dispatchGenericMotionEvent(e)
    }

    fun isPad(d: InputDevice?): Boolean {
        if (d == null || d.isVirtual) return false
        return d.supportsSource(InputDevice.SOURCE_JOYSTICK) || (d.supportsSource(InputDevice.SOURCE_GAMEPAD) && d.hasKeys(KeyEvent.KEYCODE_BUTTON_A)[0])
    }

    private fun present() = InputDevice.getDeviceIds().any { isPad(InputDevice.getDevice(it)) }

    fun attach(r: Root, w: WindowManager, p: WindowManager.LayoutParams) {
        root = r; wm = w; lp = p; grabbed = false; warned = false
        main.removeCallbacks(watch); watch.run()
    }

    /** Геймпад или кабель могли появиться и пропасть уже во время показа. */
    private val watch = object : Runnable {
        override fun run() {
            val r = root ?: return
            val want = Wire.Tv.hid && present()
            if (want != grabbed) grab(r, want)
            if (grabbed) {
                tellLauncher(r.context, true)
                pads.keys.filter { InputDevice.getDevice(it) == null }.forEach { drop(it) }
            }
            main.postDelayed(this, 2000)
        }
    }

    private fun grab(r: Root, on: Boolean) {
        val p = lp ?: return
        grabbed = on
        p.flags = if (on) (p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            else p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        runCatching { wm?.updateViewLayout(r, p) }
        r.isFocusable = on; r.isFocusableInTouchMode = on
        if (on) r.requestFocus() else pads.keys.toList().forEach { drop(it) }
        tellLauncher(r.context, on)
        Dbg.log(if (on) "геймпад: нажатия идут на телефон по кабелю" else "геймпад: снова управляет этим устройством")
    }

    fun detach() {
        main.removeCallbacks(watch)
        pads.keys.toList().forEach { drop(it) }
        val r = root; root = null; lp = null; wm = null
        if (grabbed && r != null) tellLauncher(r.context, false)
        grabbed = false
    }

    /** Лаунчер умеет превращать геймпад в пульт — на время игры просим его не вмешиваться (просьба живёт 5 секунд). */
    private fun tellLauncher(c: Context, on: Boolean) = runCatching {
        c.sendBroadcast(Intent("com.example.tvlauncher.PAD_BUSY").setPackage("com.example.tvlauncher").putExtra("on", on))
    }

    // ---------- события ----------

    /** Служба доступности (Android 11 и старше) пересылает события от имени «пустого» устройства — ищем настоящий геймпад. */
    private fun source(e: InputEvent): InputDevice? {
        val d = e.device
        if (isPad(d)) return d
        if (d != null && !d.isVirtual) return null   // пульт, клавиатура
        if (!e.isFromSource(InputDevice.SOURCE_GAMEPAD) && !e.isFromSource(InputDevice.SOURCE_JOYSTICK)) return null
        return InputDevice.getDeviceIds().asSequence().mapNotNull { InputDevice.getDevice(it) }.firstOrNull { isPad(it) }
    }

    private fun pad(d: InputDevice): Pad? = pads[d.id] ?: run {
        val slot = (1..4).firstOrNull { n -> pads.values.none { it.slot == n } } ?: return null
        Pad(slot).also { p -> pads[d.id] = p; usb.post { register(p, d.name.orEmpty()) } }
    }

    private fun key(e: KeyEvent): Boolean {
        if (!grabbed) return false
        val d = source(e) ?: return false
        val down = e.action == KeyEvent.ACTION_DOWN
        val p = pad(d) ?: return true
        if (down && e.repeatCount > 0) return true
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> p.st.keyY = if (down) -1 else 0
            KeyEvent.KEYCODE_DPAD_DOWN -> p.st.keyY = if (down) 1 else 0
            KeyEvent.KEYCODE_DPAD_LEFT -> p.st.keyX = if (down) -1 else 0
            KeyEvent.KEYCODE_DPAD_RIGHT -> p.st.keyX = if (down) 1 else 0
            else -> p.st.button(BUTTONS[e.keyCode] ?: return false, down)   // громкость и прочее — системе
        }
        send(p)
        return true
    }

    private fun motion(e: MotionEvent): Boolean {
        if (!grabbed || !e.isFromSource(InputDevice.SOURCE_JOYSTICK)) return false
        val d = source(e) ?: return false
        val p = pad(d) ?: return true
        val s = p.st
        fun has(a: Int) = d.getMotionRange(a, InputDevice.SOURCE_JOYSTICK) != null
        fun ax(a: Int): Float {   // мёртвая зона самого геймпада, иначе в игре «ведёт» стик
            val v = e.getAxisValue(a); val f = d.getMotionRange(a, e.source)?.flat ?: 0f
            return if (Math.abs(v) <= f) 0f else v
        }
        s.x = ax(MotionEvent.AXIS_X); s.y = ax(MotionEvent.AXIS_Y)
        val named = has(MotionEvent.AXIS_LTRIGGER) || has(MotionEvent.AXIS_BRAKE)
        // геймпад без своей раскладки в Android: правый стик на RX/RY, а Z/RZ — курки
        if (!named && has(MotionEvent.AXIS_RX) && has(MotionEvent.AXIS_RY)) {
            s.z = ax(MotionEvent.AXIS_RX); s.rz = ax(MotionEvent.AXIS_RY)
            s.lt = half(d, MotionEvent.AXIS_Z, e); s.rt = half(d, MotionEvent.AXIS_RZ, e)
        } else {
            s.z = ax(MotionEvent.AXIS_Z); s.rz = ax(MotionEvent.AXIS_RZ)
            s.lt = maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE))
            s.rt = maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS))
        }
        s.hatX = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)); s.hatY = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y))
        send(p)
        return true
    }

    /** Курок на оси от −1 до 1 или от 0 до 1 → 0…1. */
    private fun half(d: InputDevice, a: Int, e: MotionEvent): Float {
        val r = d.getMotionRange(a, InputDevice.SOURCE_JOYSTICK) ?: return 0f
        return if (r.max > r.min) (e.getAxisValue(a) - r.min) / (r.max - r.min) else 0f
    }

    private val BUTTONS = mapOf(
        KeyEvent.KEYCODE_BUTTON_A to PadHid.A, KeyEvent.KEYCODE_BUTTON_B to PadHid.B, KeyEvent.KEYCODE_BUTTON_X to PadHid.X,
        KeyEvent.KEYCODE_BUTTON_Y to PadHid.Y, KeyEvent.KEYCODE_BUTTON_L1 to PadHid.L1, KeyEvent.KEYCODE_BUTTON_R1 to PadHid.R1,
        KeyEvent.KEYCODE_BUTTON_L2 to PadHid.L2, KeyEvent.KEYCODE_BUTTON_R2 to PadHid.R2, KeyEvent.KEYCODE_BUTTON_SELECT to PadHid.SELECT,
        KeyEvent.KEYCODE_BACK to PadHid.SELECT, KeyEvent.KEYCODE_BUTTON_START to PadHid.START, KeyEvent.KEYCODE_MENU to PadHid.START,
        KeyEvent.KEYCODE_BUTTON_MODE to PadHid.MODE, KeyEvent.KEYCODE_BUTTON_THUMBL to PadHid.THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR to PadHid.THUMBR)

    // ---------- USB (отдельный поток, по одному запросу) ----------

    private fun register(p: Pad, name: String) {
        // сначала снять оставшееся от прошлого показа: повторная регистрация того же номера — ошибка
        Wire.Tv.ctl(55, p.slot, 0, null)
        val ok = Wire.Tv.ctl(54, p.slot, PadHid.DESC.size, null) >= 0 && Wire.Tv.ctl(56, p.slot, 0, PadHid.DESC) == PadHid.DESC.size
        Dbg.log("геймпад «$name»: " + if (ok) "телефон принял" else "телефон не принял")
        if (!ok) {
            if (!warned) { warned = true; Session.inc?.send(P.NOTICE, L.t("Телефон не принял геймпад по кабелю. Подключите его к телефону по Bluetooth.")) }
            return
        }
        Thread.sleep(200)   // телефон создаёт устройство ввода не мгновенно
        p.ready = true
        flush(p)
    }

    private fun send(p: Pad) {
        p.last = p.st.report()
        if (p.queued) return   // отправка ещё в очереди — уйдёт сразу самое свежее состояние
        p.queued = true
        usb.post { flush(p) }
    }

    private fun flush(p: Pad) {
        p.queued = false
        if (p.ready) Wire.Tv.ctl(57, p.slot, 0, p.last)
    }

    private fun drop(id: Int) {
        val p = pads.remove(id) ?: return
        usb.post {
            if (p.ready) Wire.Tv.ctl(57, p.slot, 0, PadHid.State().report())   // отпустить всё
            p.ready = false
            Wire.Tv.ctl(55, p.slot, 0, null)
        }
    }
}
