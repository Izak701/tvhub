package com.example.pult

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private var langStamp = L.stamp

    override fun onResume() {
        super.onResume()
        if (langStamp != L.stamp) recreate()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        CrashLog.offer(this)
        WhatsNew.check(this)
        if (intent?.getBooleanExtra("tile_hint", false) == true)
            Ui.toast(this, L.t("Сначала подключитесь к устройству — потом кнопка «Мой экран» в шторке включит показ экрана"))
        langStamp = L.stamp
        try { Updater.auto(this, true, true) } catch (e: Throwable) {}
        Ui.accent = Ui.readAccent(this)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        val (sv, root) = Ui.page(this, L.t("Пульт"), L.t("Версия ") + try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Throwable) { "?" } + L.t(" · трекпад, клавиатура и экран"))
        val crash = Dbg.crashText()
        if (crash.isNotEmpty()) {
            val c = Ui.card(this, L.t("Приложение закрылось с ошибкой"), crash.take(1500))
            Ui.add(root, c, 12f)
            Ui.add(root, Ui.button(this, L.t("Скопировать ошибку")) {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("pult", crash))
                Ui.toast(this, L.t("Скопировано — отправьте разработчику или нейросети"))
            }, 8f)
            Ui.add(root, Ui.button(this, L.t("Убрать")) { Dbg.clearCrash(); recreate() }, 8f)
        }
        Ui.section(root, L.t("УПРАВЛЯТЬ"))
        Ui.add(root, Ui.row(this, L.t("Android-устройство"), "→", L.t("Телевизор, приставка, планшет или другой телефон. Поиск по Wi‑Fi сети.")) {
            startActivity(Intent(this, ConnectActivity::class.java).putExtra("kind", "android"))
        }, 8f)
        Ui.add(root, Ui.row(this, L.t("Компьютер"), "→", L.t("Windows, Linux или macOS. Нужна программа pult_pc.py на компьютере.")) {
            startActivity(Intent(this, ConnectActivity::class.java).putExtra("kind", "pc"))
        }, 8f)
        Ui.section(root, L.t("ПРИНЯТЬ"))
        Ui.add(root, Ui.row(this, L.t("Принять управление"), "→", L.t("Это устройство сможет вести другой телефон с этим же приложением.")) {
            startActivity(Intent(this, ReceiveActivity::class.java))
        }, 8f)
        Ui.section(root, L.t("ЕЩЁ"))
        Ui.add(root, Ui.row(this, L.t("Настройки"), "→", L.t("Качество картинки, скорость, трекпад, безопасность.")) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }, 8f)
        Ui.add(root, Ui.row(this, L.t("Ошибки и журнал"), "→", L.t("Если что-то не работает — тут видно почему. Можно отправить разработчику или проверить нейросетью.")) {
            startActivity(Intent(this, DiagActivity::class.java))
        }, 8f)
        Ui.add(root, Ui.row(this, L.t("Приложения автора"), "→", L.t("Лаунчер, Kino, Передача, Спектр: что установлено, установить недостающие")) {
            Updater.family(this)
        }, 8f)
        Ui.add(root, Ui.row(this, L.t("Алиса: телевизор"), AliceLink.label(this), L.t("Алиса управляет этим устройством как телевизором: громкость, пауза, серии, стрелки. Через MQTT‑мост (wqtt.ru).")) {
            AliceLink.menu(this)
        }, 8f)
        Ui.add(root, Ui.row(this, L.t("Облачная синхронизация"), if (CloudLite.connected(this)) "✓" else "→", L.t("Настройки Пульта переносятся на другие устройства через общий аккаунт (подключается в Kino).")) {
            CloudLite.menu(this)
        }, 8f)
        Ui.add(root, Ui.row(this, L.t("Автор и другие приложения"), "→", "github.com/Izak701/tvhub · " + L.t("Лаунчер, Kino, Передача, Спектр — скачать бесплатно")) {
            try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(CloudLite.REPO_URL))) } catch (e: Throwable) { Ui.toast(this, CloudLite.REPO_URL) }
        }, 8f)
        val rep = Ui.card(this, L.t("Анализ этого устройства"), L.t("Считаю…"))
        Ui.add(root, rep, 14f)
        Ui.add(root, Ui.row(this, L.t("Выключить Пульт"), "→", L.t("Остановить приём и показ экрана, закрыть соединения и выйти. Можно и принудительно остановить через настройки Android.")) {
            android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(L.t("Выключить Пульт"))
                .setItems(arrayOf(
                    L.t("Остановить и выйти"),
                    L.t("Остановить, выйти и отключить службу «Пульт»"),
                    L.t("Принудительная остановка (настройки Android)")
                )) { _, which ->
                    when (which) {
                        0 -> quitAll(false)
                        1 -> quitAll(true)
                        else -> try {
                            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
                        } catch (e: Throwable) {
                            Ui.toast(this, L.t("Настройки → Приложения → Пульт → Остановить"))
                        }
                    }
                }
                .setNegativeButton(L.t("Отмена"), null).show()
        }, 8f)
        setContentView(sv)
        thread(isDaemon = true) {
            val c = Hw.analyze(this)
            runOnUiThread {
                try {
                    (rep.getChildAt(1) as android.widget.TextView).text = c.report()
                } catch (e: Throwable) {
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        CloudLite.onResult(this, requestCode, resultCode, data)
    }

    override fun onPause() {
        super.onPause()
        CloudLite.autoUpload(this)
    }

    private fun quitAll(withAccessibility: Boolean) {
        try { getSharedPreferences("pult", MODE_PRIVATE).edit().putBoolean("recv_boot", false).apply() } catch (e: Throwable) {}
        try { Session.capture?.stopEncode() } catch (e: Throwable) {}
        try { Session.out?.close() } catch (e: Throwable) {}
        try { Session.inc?.close() } catch (e: Throwable) {}
        Session.out = null
        Session.inc = null
        Session.capture = null
        try { stopService(Intent(this, ServerService::class.java)) } catch (e: Throwable) {}
        try { stopService(Intent(this, CaptureService::class.java)) } catch (e: Throwable) {}
        try { PultAccessibility.inst?.viewerStop() } catch (e: Throwable) {}
        if (withAccessibility && android.os.Build.VERSION.SDK_INT >= 24) {
            try { PultAccessibility.inst?.disableSelf() } catch (e: Throwable) {}
        }
        finishAffinity()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
