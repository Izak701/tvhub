package com.kino.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.EditText
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * «Сообщить об ошибке» — для любого пользователя: письмо разработчику через почтовое приложение.
 * В письме: что случилось (своими словами), версия, устройство, пойманные ошибки и журнал Kino —
 * журнал очищается от ссылок с токенами, cookies, ключей и e-mail ([DevErrors.clean]). Письмо видно перед отправкой.
 * Адрес — из сборки (секрет KINO_BUG_EMAIL), в коде его нет.
 */
object BugReport {
    private val EMAIL_RX = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")

    fun open(a: Activity) {
        val input = EditText(a).apply { hint = "Что случилось и что вы делали перед этим"; minLines = 3 }
        val pad = (20 * a.resources.displayMetrics.density).toInt()
        MaterialAlertDialogBuilder(a).setTitle("Сообщить об ошибке")
            .setMessage("Откроется письмо разработчику — проверьте его перед отправкой. Журнал приложения прикладывается без паролей, cookies, ключей и адресов почты.")
            .setView(android.widget.FrameLayout(a).apply { setPadding(pad, 0, pad, 0); addView(input) })
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Дальше") { _, _ -> send(a, input.text.toString().trim()) }
            .show()
    }

    private fun send(a: Activity, what: String) {
        Toast.makeText(a, "Собираю журнал…", Toast.LENGTH_SHORT).show()
        val errs = DevErrors.list.toList().take(10)   // список меняется на главном потоке — снимок здесь
        Thread {
            val body = runCatching { body(a, what, errs) }.getOrElse { "${what}\n\n(журнал не собрался: ${it.message})" }
            a.runOnUiThread { mail(a, body) }
        }.start()
    }

    private fun body(c: Context, what: String, errs: List<DevErrors.Err>): String {
        val v = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()
        val sb = StringBuilder()
        sb.append(what.ifBlank { "(без описания)" }).append("\n\n---\n")
        sb.append("Kino $v · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
        sb.append(" · ${if (com.kino.app.ui.isTv(c)) "ТВ" else "телефон"}\n")
        if (errs.isNotEmpty()) {
            sb.append("\n--- Ошибки за этот запуск ---\n")
            val fmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            errs.forEach { sb.append(fmt.format(java.util.Date(it.time))).append(' ').append(it.tag).append(if (it.count > 1) " ×${it.count}" else "")
                .append(": ").append(it.msg.take(1500)).append('\n') }
        }
        // журнал только этого приложения (свой процесс читать можно без разрешений)
        val log = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "400", "--pid=${android.os.Process.myPid()}", "*:W"))
            p.inputStream.bufferedReader().readText().also { p.destroy() }
        }.getOrDefault("")
        if (log.isNotBlank()) sb.append("\n--- Журнал (предупреждения и ошибки) ---\n").append(log.takeLast(30_000))
        return EMAIL_RX.replace(DevErrors.clean(sb.toString()), "…@…")
    }

    private fun mail(a: Activity, body: String) {
        if (a.isFinishing || a.isDestroyed) return
        val to = BuildConfig.BUG_EMAIL
        val v = runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName }.getOrNull()
        val subject = "Kino $v: ошибка"
        if (to.isNotBlank()) {
            val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
                .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body)
            if (runCatching { a.startActivity(i) }.isSuccess) return
        }
        // нет почты (ТВ-приставка) или адрес не задан в сборке — «Поделиться» (Telegram, почта…), иначе копируем
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body)
            .apply { if (to.isNotBlank()) putExtra(Intent.EXTRA_EMAIL, arrayOf(to)) }
        if (runCatching { a.startActivity(Intent.createChooser(share, "Отправить разработчику")) }.isSuccess) return
        runCatching { (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Kino", body)) }
        Toast.makeText(a, "Почты на этом устройстве нет — отчёт скопирован. Отправьте его с телефона.", Toast.LENGTH_LONG).show()
    }
}
