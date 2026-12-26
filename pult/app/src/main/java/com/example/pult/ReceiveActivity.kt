package com.example.pult

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView

/** «Принять управление»: это устройство будут держать в руках с другого телефона. */
class ReceiveActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var info: TextView
    private lateinit var steps: LinearLayout
    private val REQ = 55
    private var tick = true

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // экран открыт системе (кабель) — чужое приложение приём так не включит
        if (intent.action == android.hardware.usb.UsbManager.ACTION_USB_ACCESSORY_ATTACHED && !Wire.Phone.toReceive(this)) { finish(); return }
        Ui.accent = Ui.readAccent(this)
        val (sv, root) = Ui.page(this, L.t("Принять управление"), L.t("Это устройство можно будет вести с другого телефона"))
        info = Ui.label(this, "", 20f, Color.WHITE, true)
        info.background = Ui.glass(this, 20f)
        info.setPadding(Ui.dp(this, 18f), Ui.dp(this, 16f), Ui.dp(this, 18f), Ui.dp(this, 16f))
        Ui.add(root, info, 14f)
        steps = LinearLayout(this)
        steps.orientation = LinearLayout.VERTICAL
        Ui.add(root, steps, 10f)
        setContentView(sv)
        ServerService.start(this)
        val pp = getSharedPreferences("pult", MODE_PRIVATE)
        pp.edit().putBoolean("recv_boot", true).apply()
        if (intent.getBooleanExtra("grant", false) && Session.capture?.ready != true) {
            askCapture()
        }
    }

    private fun askCapture() {
        try {
            val m = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            Session.askAt = System.currentTimeMillis()
            Ui.startSafe(this, m.createScreenCaptureIntent(), REQ) {
                Ui.confirm(this, L.t("Показ экрана недоступен"), L.t("На этом устройстве нет системного окна разрешения записи экрана (так бывает на проекторах и ТВ). Управление мышью, клавишами и кнопками работает, а картинку этого устройства получить нельзя."), L.t("Понятно"), L.t("Закрыть"), {})
            }
        } catch (e: Throwable) {
            Dbg.log("показ экрана: ${e}")
        }
    }

    private fun openAccessibility() {
        Ui.startSafe(this, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) {
            val cmd = "adb shell \"settings put secure enabled_accessibility_services \\\"\\$(settings get secure enabled_accessibility_services):com.example.pult/com.example.pult.PultAccessibility\\\"\"\nadb shell settings put secure accessibility_enabled 1"
            Ui.confirm(
                this, L.t("Нет окна специальных возможностей"),
                L.f("На этом устройстве нет такого экрана в настройках. Включите службу через ADB (первая команда добавляет службу к уже включённым, например к службе лаунчера; команды можно скопировать):\n\n{}", cmd),
                L.t("Скопировать"), L.t("Закрыть"),
                {
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("adb", cmd))
                }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        tick = true
        refresh()
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        refresh()
    }

    override fun onPause() {
        tick = false
        super.onPause()
    }

    private fun ip(): String {
        try {
            for (ni in java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name.lowercase()
                if (!(n.startsWith("wlan") || n.startsWith("eth") || n.startsWith("ap") || n.startsWith("swlan"))) continue
                for (a in ni.inetAddresses) if (a is java.net.Inet4Address && !a.isLoopbackAddress) return a.hostAddress ?: ""
            }
        } catch (e: Throwable) {
        }
        return L.t("нет сети")
    }

    private fun refresh() {
        info.text = L.f("PIN-код:  {}\nАдрес:  {}", ServerService.pin(this), ip())
        steps.removeAllViews()
        val a11y = PultAccessibility.inst != null
        Ui.add(steps, Ui.row(this, if (a11y) L.t("✓ Управление включено") else L.t("1. Включить управление"),
            if (a11y) L.t("готово") else L.t("нажмите"),
            L.t("Нужна служба «Пульт» в Специальных возможностях — через неё приходят касания, клавиши и кнопки.")) {
            openAccessibility()
        }, 8f)
        val cap = Session.capture?.ready == true
        Ui.add(steps, Ui.row(this, if (cap) L.t("✓ Показ экрана разрешён") else L.t("2. Разрешить показ экрана"),
            if (cap) L.t("готово") else L.t("нажмите"),
            L.t("Нужно, чтобы управляющий телефон видел картинку этого устройства. Можно пропустить, если картинка не нужна.")) {
            if (!cap) askCapture()
        }, 8f)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val p2p = Direct.allowed(this)
            Ui.add(steps, Ui.row(this, if (p2p) L.t("✓ Wi‑Fi Direct разрешён") else L.t("3. Разрешить Wi‑Fi Direct"),
                if (p2p) L.t("готово") else L.t("нажмите"),
                L.t("Для игр с телефона: прямое соединение без роутера, задержка меньше. Можно пропустить — тогда игра пойдёт через роутер.")) {
                if (!p2p) requestPermissions(Direct.permissions(), 56)
            }, 8f)
        }
        Wire.Phone.receive(this)
        val wired = Wire.receiving
        if (wired || Wire.Tv.supported(this)) {
            Ui.add(steps, Ui.row(this, if (wired) L.t("✓ Телефон по кабелю") else L.t("Телефон по кабелю"),
                if (wired) L.t("готово") else L.t("нажмите"),
                if (Wire.Phone.ready) L.t("Телефон на кабеле — подключайтесь с него") else Wire.Tv.status.ifEmpty { L.t("Воткните телефон USB-кабелем в это устройство и нажмите. Картинка и управление пойдут по проводу, без Wi‑Fi.") }) {
                if (!wired) Wire.Tv.connect(this)
                refresh()
            }, 8f)
        }
        Ui.add(steps, Ui.row(this, L.t("Новый PIN-код"), L.t("обновить"),
            L.t("Все ранее подключённые телефоны потеряют доступ и должны будут ввести новый PIN.")) {
            ServerService.newPin(this)
            refresh()
        }, 8f)
        Ui.add(steps, Ui.button(this, if (ServerService.running) L.t("Остановить приём") else L.t("Запустить приём")) {
            if (ServerService.running) ServerService.stop(this) else {
                getSharedPreferences("pult", MODE_PRIVATE).edit().putBoolean("recv_boot", true).apply()
                ServerService.start(this)
            }
            ui.postDelayed({ refresh() }, 400)
        }, 12f)
        Ui.hint(steps, L.t("Пока этот экран и служба работают, другой телефон найдёт устройство в сети (раздел «Управлять Android-устройством») и спросит PIN."))
        ui.postDelayed({ if (tick) refresh() }, 3000)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == REQ && res == RESULT_OK && data != null) {
            CaptureService.start(this, res, data)
            ui.postDelayed({ refresh() }, 800)
            if (intent.getBooleanExtra("grant", false)) ui.postDelayed({ finish() }, 1200)
        }
    }
}
