package com.example.pult

import android.annotation.TargetApi
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * Пульт по USB-кабелю (Android Open Accessory). Главный на шине просит вторую сторону перейти в режим «аксессуар»,
 * дальше обе стороны пишут в провод через [WireMux].
 * Приставка, проектор и ТВ всегда главные. Между телефоном и планшетом (USB‑C с обеих сторон) главным может оказаться
 * любой из них, поэтому кто кем управляет, решает не USB, а нажатая кнопка: [MODEL] — главный принимает управление, [MODEL_RX] — главный управляет.
 * Wi‑Fi и отладка по USB не нужны. Обычный переходник USB‑C → HDMI здесь ни при чём: он ждёт готовый видеосигнал.
 */
object Wire {
    /** Вместо IP-адреса: «это устройство — на проводе». */
    const val HOST = "usb"
    const val MAKER = "Izak701"
    const val MODEL = "Pult"
    /** Главный на шине — управляющий телефон, а «аксессуар» принимает управление. */
    const val MODEL_RX = "PultRx"
    private const val PERM = "com.example.pult.USB_PERMISSION"

    fun addr(host: String): InetSocketAddress =
        if (host == HOST) InetSocketAddress("127.0.0.1", port()) else InetSocketAddress(host, P.PORT)

    /** Провод, через который это устройство управляет другим. Порт 1 закрыт: «провода нет» = обычный отказ в соединении. */
    private fun port() = Phone.port().takeIf { it > 0 } ?: Tv.port().takeIf { it > 0 } ?: 1
    /** По проводу можно управлять другим устройством. */
    val canControl: Boolean get() = Phone.port() > 0 || Tv.port() > 0
    /** По проводу управляют этим устройством. */
    val receiving: Boolean get() = (Phone.ready && Phone.port() == 0) || (Tv.ready && Tv.port() == 0)

    private fun usb(c: Context) = c.getSystemService(Context.USB_SERVICE) as? UsbManager

    private fun permIntent(c: Context) = PendingIntent.getBroadcast(c, 40, Intent(PERM).setPackage(c.packageName),
        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)

    private fun listen(c: Context, r: BroadcastReceiver, vararg actions: String) {
        val f = IntentFilter().apply { actions.forEach { addAction(it) } }
        // PERM шлёт сама система от нашего имени, остальное — системные сообщения: чужим приложениям приёмник не открыт
        if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else c.registerReceiver(r, f)
    }

    // ======================= «аксессуар»: телефон на приставке или планшет на телефоне =======================

    object Phone {
        @Volatile private var mux: WireMux? = null
        @Volatile private var pfd: ParcelFileDescriptor? = null
        private var receiver = false
        private var waiting: ((Boolean) -> Unit)? = null

        val ready: Boolean get() = mux?.alive == true
        fun port() = mux?.takeIf { it.alive }?.localPort ?: 0

        fun accessory(c: Context): UsbAccessory? = runCatching {
            usb(c)?.accessoryList?.firstOrNull { it.manufacturer == MAKER && (it.model == MODEL || it.model == MODEL_RX) }
        }.getOrNull()

        /** Нас подключили кабелем к телефону, который хочет управлять этим устройством. */
        fun toReceive(c: Context) = accessory(c)?.model == MODEL_RX
        private var askedFor: UsbAccessory? = null

        /** Открыть провод на приём управления. Спрашиваем один раз на каждое подключение кабеля. */
        fun receive(c: Context) {
            val a = accessory(c)
            if (a == null) { askedFor = null; return }
            if (a.model != MODEL_RX || ready || (a == askedFor && usb(c)?.hasPermission(a) != true)) return
            askedFor = a
            open(c) { }
        }

        /** Открыть провод (при необходимости спросив разрешение). */
        fun open(c: Context, done: (Boolean) -> Unit) {
            if (ready) { done(true); return }
            val app = c.applicationContext
            val m = usb(app); val a = accessory(app)
            if (m == null || a == null) { done(false); return }
            if (!receiver) {
                receiver = true
                listen(app, object : BroadcastReceiver() {
                    override fun onReceive(x: Context, i: Intent) {
                        if (i.action == UsbManager.ACTION_USB_ACCESSORY_DETACHED) { askedFor = null; close(); return }
                        val w = waiting; waiting = null
                        w?.invoke(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && accessory(app)?.let { start(m, it) } == true)
                    }
                }, PERM, UsbManager.ACTION_USB_ACCESSORY_DETACHED)
            }
            if (m.hasPermission(a)) done(start(m, a)) else { waiting = done; m.requestPermission(a, permIntent(app)) }
        }

        private fun start(m: UsbManager, a: UsbAccessory): Boolean {
            close()
            val fd = runCatching { m.openAccessory(a) }.getOrNull() ?: run { Dbg.log("USB: аксессуар не открылся"); return false }
            pfd = fd
            val ins = FileInputStream(fd.fileDescriptor); val out = FileOutputStream(fd.fileDescriptor)
            val x = WireMux({ b -> ins.read(b) }, { b, n -> runCatching { out.write(b, 0, n) }.isSuccess },
                if (a.model == MODEL_RX) P.PORT else 0, Dbg::log)
            x.onClose = { runCatching { fd.close() }; Dbg.log("USB: провод отключён") }
            mux = x
            x.start()
            Dbg.log("USB: провод открыт (аксессуар ${a.model})")
            return true
        }

        fun close() {
            val x = mux; mux = null
            x?.close()
            runCatching { pfd?.close() }; pfd = null
        }
    }

    // ======================= главный на шине: приставка или управляющий телефон =======================

    object Tv {
        private val h = Handler(Looper.getMainLooper())
        private lateinit var app: Context
        private var started = false
        @Volatile private var mux: WireMux? = null
        @Volatile private var conn: UsbDeviceConnection? = null
        @Volatile private var opened: String? = null
        private val asked = HashSet<String>()
        /** нажали «Подключить телефон по кабелю» — до этого момента ищем телефон */
        private var until = 0L

        /** нажали «Подключить по USB-кабелю» на управляющем телефоне: главный — он */
        private var control = false

        @Volatile var status = ""; private set
        fun port() = mux?.takeIf { it.alive }?.localPort ?: 0
        val ready: Boolean get() = mux?.alive == true
        /** Телефон принимает геймпад по этому кабелю (Android Open Accessory 2.0). */
        val hid: Boolean get() = (ready && port() == 0 && aoa >= 2) || hidTest
        @Volatile private var aoa = 0
        /** Только автотест отладочной сборки: провода нет, запросы пишутся в журнал. */
        @Volatile private var hidTest = false

        /** Управляющий запрос телефону. Меньше 0 — не принят. */
        fun ctl(req: Int, value: Int, index: Int, data: ByteArray?): Int {
            if (hidTest) { android.util.Log.i("PultPad", "$req $value $index " + data?.joinToString("") { "%02x".format(it) }.orEmpty()); return data?.size ?: 0 }
            val c = conn ?: return -1
            return runCatching { c.controlTransfer(0x40, req, value, index, data, data?.size ?: 0, 500) }.getOrDefault(-1)
        }

        /** Чтение провода без потерь (UsbRequest.queue с ByteBuffer) появилось в Android 8. */
        fun supported(c: Context) = Build.VERSION.SDK_INT >= 26 && usb(c) != null   // метку «usb.host» приставки часто не ставят, хотя порт работает

        fun start(c: Context) {
            if (c.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) hidTest = java.io.File(c.filesDir, "pad_test").exists()
            if (started || !supported(c)) return
            started = true
            app = c.applicationContext
            listen(app, object : BroadcastReceiver() {
                override fun onReceive(x: Context, i: Intent) {
                    if (i.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                        @Suppress("DEPRECATION") val d = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                        if (d != null) { asked -= d.deviceName; if (d.deviceName == opened) close() }
                    } else h.postDelayed({ scan() }, 300)
                }
            }, PERM, UsbManager.ACTION_USB_DEVICE_ATTACHED, UsbManager.ACTION_USB_DEVICE_DETACHED)
            scan()
        }

        /** На кабеле есть кого подключать (или он как раз переподключается). */
        val searching: Boolean get() = started && !failed && (System.currentTimeMillis() - switchedAt < 15_000 ||
            usb(app)?.deviceList?.values?.any { isAccessory(it) || looksLikePhone(it) } == true)
        @Volatile private var switchedAt = 0L
        @Volatile private var failed = false
        private fun fail(s: String) { status = s; failed = true; Dbg.log("USB: $s") }

        /** Кнопка в «Принять управление»; [toControl] — «Подключить по USB-кабелю» на управляющем телефоне. */
        fun connect(c: Context, toControl: Boolean = false) {
            start(c)
            if (!started || ready) return
            control = toControl
            until = System.currentTimeMillis() + 60_000
            asked.clear(); failed = false
            status = L.t("Ищу телефон на кабеле…")
            scan()
            if (usb(app)?.deviceList?.values?.none { isAccessory(it) || looksLikePhone(it) } != false)
                status = L.t("Телефон на кабеле не виден. Нужен кабель с передачей данных. Если это планшет, начните с телефона: Пульт → «Android-устройство» → «Подключить по USB-кабелю».")
        }

        private fun isAccessory(d: UsbDevice) = d.vendorId == 0x18D1 && d.productId in 0x2D00..0x2D05 && d.productId != 0x2D02 && d.productId != 0x2D03

        /** Не флешка, не мышь, не камера и не разветвитель — значит, похоже на телефон. */
        private fun looksLikePhone(d: UsbDevice): Boolean {
            if (d.deviceClass == UsbConstants.USB_CLASS_HUB || d.interfaceCount == 0) return false
            val foreign = setOf(UsbConstants.USB_CLASS_HID, UsbConstants.USB_CLASS_MASS_STORAGE, UsbConstants.USB_CLASS_VIDEO,
                UsbConstants.USB_CLASS_PRINTER, UsbConstants.USB_CLASS_HUB, UsbConstants.USB_CLASS_WIRELESS_CONTROLLER)
            return (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass in setOf(UsbConstants.USB_CLASS_STILL_IMAGE, UsbConstants.USB_CLASS_VENDOR_SPEC) } &&
                (0 until d.interfaceCount).none { d.getInterface(it).interfaceClass in foreign }
        }

        private fun prefs() = app.getSharedPreferences("pult", Context.MODE_PRIVATE)
        /** Кем мы были, когда переключали то, что сейчас на кабеле: вторая сторона помнит это до переподключения кабеля. */
        private fun linkedToControl() = prefs().getBoolean("wire_control", false)
        /** этот телефон уже подключали кнопкой — дальше сам, как только воткнули */
        private fun known(d: UsbDevice) = prefs().getInt("wire_vid", 0) == d.vendorId

        @TargetApi(26)
        private fun scan() {
            if (ready) return
            val m = usb(app) ?: return
            for (d in m.deviceList.values) {
                val acc = isAccessory(d)
                if (!acc && !(looksLikePhone(d) && (System.currentTimeMillis() < until || known(d)))) continue
                if (!m.hasPermission(d)) {
                    if (asked.add(d.deviceName)) { status = L.t("Разрешите Пульту доступ к телефону"); m.requestPermission(d, permIntent(app)) }
                    return
                }
                if (acc && System.currentTimeMillis() < until && linkedToControl() != control) { fail(L.t("Выньте кабель и вставьте снова.")); return }
                thread(isDaemon = true, name = "wire-open") { if (acc) open(m, d) else switch(m, d) }
                return
            }
        }

        /** Попросить телефон стать «аксессуаром» — после этого он переподключится уже с нашим проводом. */
        private fun switch(m: UsbManager, d: UsbDevice) {
            val toControl = control && System.currentTimeMillis() < until   // сам, без кнопки, — только приём управления, как раньше
            val c = runCatching { m.openDevice(d) }.getOrNull() ?: run { fail(L.t("Не удалось открыть USB")); return }
            try {
                val v = ByteArray(2)
                if (c.controlTransfer(0xC0, 51, 0, 0, v, 2, 1000) < 2 || (v[0].toInt() or v[1].toInt()) == 0) {
                    fail(L.t("Это устройство не умеет работать по кабелю")); return
                }
                listOf(MAKER, if (toControl) MODEL_RX else MODEL, "Пульт по кабелю", "1", "https://github.com/Izak701/tvhub", "1").forEachIndexed { i, s ->
                    val b = s.toByteArray(Charsets.UTF_8) + 0
                    c.controlTransfer(0x40, 52, 0, i, b, b.size, 1000)
                }
                if (c.controlTransfer(0x40, 53, 0, 0, null, 0, 1000) < 0) { fail(L.t("Телефон не ответил")); return }
                prefs().edit().putBoolean("wire_control", toControl).apply { if (!toControl) putInt("wire_vid", d.vendorId) }.apply()
                switchedAt = System.currentTimeMillis()
                status = L.t("Телефон переключается…")
                Dbg.log("USB: телефон переключён в режим провода")
            } finally { c.close() }
            for (i in 1..8) h.postDelayed({ scan() }, i * 1000L)   // о новом устройстве система сообщает не всегда
        }

        @Synchronized @TargetApi(26)
        private fun open(m: UsbManager, d: UsbDevice) {
            if (ready) return
            val toControl = linkedToControl()
            val f = (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { x ->
                x.endpointCount >= 2 && (0 until x.endpointCount).all { x.getEndpoint(it).type == UsbConstants.USB_ENDPOINT_XFER_BULK } } ?: return
            val c = runCatching { m.openDevice(d) }.getOrNull() ?: return
            if (!c.claimInterface(f, true)) { c.close(); fail(L.t("USB занят другим приложением")); return }
            val ver = ByteArray(2)
            aoa = if (c.controlTransfer(0xC0, 51, 0, 0, ver, 2, 1000) == 2) (ver[0].toInt() and 0xFF) or ((ver[1].toInt() and 0xFF) shl 8) else 0
            val eps = (0 until f.endpointCount).map { f.getEndpoint(it) }
            val epIn: UsbEndpoint = eps.first { it.direction == UsbConstants.USB_DIR_IN }
            val epOut: UsbEndpoint = eps.first { it.direction == UsbConstants.USB_DIR_OUT }
            val req = UsbRequest().apply { initialize(c, epIn) }
            val bb = ByteBuffer.allocateDirect(WireMux.TRANSFER)
            val x = WireMux({ b ->
                bb.clear()
                if (!req.queue(bb) || c.requestWait() !== req) -1 else { bb.flip(); val n = bb.remaining(); bb.get(b, 0, n); n }
            }, { b, n -> c.bulkTransfer(epOut, b, n, 4000) == n }, if (toControl) 0 else P.PORT, Dbg::log)
            x.onClose = {
                opened = null; status = L.t("Кабель отключён")
                runCatching { req.close() }; runCatching { c.releaseInterface(f) }; runCatching { c.close() }
                Dbg.log("USB: провод закрыт")
            }
            conn = c; opened = d.deviceName; mux = x
            x.start()
            status = if (toControl) "" else L.t("Телефон на кабеле — подключайтесь с него")
            Dbg.log("USB: провод открыт (главный, ${if (toControl) "управляю" else "принимаю"}), протокол $aoa")
        }

        fun close() { val x = mux; mux = null; conn = null; x?.close() }
    }
}
