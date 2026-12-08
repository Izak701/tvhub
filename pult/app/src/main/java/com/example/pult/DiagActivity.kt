package com.example.pult

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.TextView

/** «Ошибки и журнал»: всё, что нужно, чтобы понять, почему что-то не работает. */
class DiagActivity : Activity() {
    private lateinit var body: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Ui.accent = Ui.readAccent(this)
        val (sv, root) = Ui.page(this, "Ошибки и журнал", "Скопируйте и отправьте разработчику или покажите нейросети")
        body = Ui.label(this, "", 12f, Color.parseColor("#E6FFFFFF"))
        body.typeface = android.graphics.Typeface.MONOSPACE
        body.setTextIsSelectable(true)
        body.background = Ui.glass(this, 18f, Color.parseColor("#26FFFFFF"))
        body.setPadding(Ui.dp(this, 14f), Ui.dp(this, 12f), Ui.dp(this, 14f), Ui.dp(this, 12f))
        Ui.add(root, Ui.button(this, "Сообщить об ошибке…") { CrashLog.report(this) }, 12f)
        Ui.add(root, Ui.button(this, "Скопировать всё") {
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("pult", report()))
            Ui.toast(this, "Скопировано")
        }, 12f)
        Ui.add(root, Ui.button(this, "Отправить…") {
            val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report())
            startActivity(Intent.createChooser(i, "Отправить журнал"))
        }, 8f)
        Ui.add(root, Ui.button(this, "Обновить") { refresh() }, 8f)
        Ui.add(root, Ui.button(this, "Очистить журнал и ошибки") {
            Dbg.clearLog()
            Dbg.clearCrash()
            refresh()
        }, 8f)
        Ui.add(root, body, 12f)
        setContentView(sv)
        refresh()
    }

    private fun report(): String {
        val ver = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Throwable) {
            "?"
        }
        val sb = StringBuilder()
        sb.append("== СОСТОЯНИЕ ==\n")
        sb.append("Пульт $ver\n")
        sb.append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n")
        sb.append("Служба управления (спец. возможности): ${if (PultAccessibility.inst != null) "включена" else "ВЫКЛЮЧЕНА"}\n")
        sb.append("Показ экрана разрешён: ${if (Session.capture?.ready == true) "да" else "нет"}\n")
        sb.append("Приём управления запущен: ${if (ServerService.running) "да" else "нет"}\n")
        sb.append("Я управляю: ${Session.out?.let { if (it.alive) "да, " + Session.outInfo?.optString("name") else "соединение закрыто" } ?: "нет"}\n")
        sb.append("Меня контролируют: ${Session.inc?.let { if (it.alive) "да, " + it.peer else "нет" } ?: "нет"}\n")
        val caps = try { Hw.analyze(this).report() } catch (e: Throwable) { "анализ не удался: $e" }
        sb.append("\n== ЖЕЛЕЗО ==\n").append(caps).append("\n")
        val crash = Dbg.crashText()
        sb.append("\n== АВАРИЯ ==\n").append(if (crash.isEmpty()) "нет" else crash).append("\n")
        sb.append("\n== ЖУРНАЛ ==\n").append(Dbg.text().ifEmpty { "пусто" })
        return sb.toString()
    }

    private fun refresh() {
        body.text = report()
    }
}
