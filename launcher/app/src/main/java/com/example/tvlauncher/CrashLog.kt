package com.example.tvlauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.io.File
import java.net.URLEncoder

/**
 * Журнал падений. Если приложение закрылось с ошибкой, при следующем запуске предлагает отправить её автору:
 * создать issue на GitHub (текст ошибки уже вписан), поделиться (например, через «Передачу») или скопировать.
 * Общий код семейства: common/CrashLog.kt.tpl → tools/sync-common.sh.
 */
object CrashLog {
    private const val REPO = "Izak701/tvhub"
    private fun file(c: Context) = File(c.filesDir, "crash.txt")

    /** Вызвать как можно раньше (Application.onCreate или первая Activity). */
    fun install(c: Context) {
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, prev))
    }

    private class Handler(val c: Context, val prev: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                val v = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()
                val sw = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(sw))
                file(c).writeText("${c.packageName} $v · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                    "Поток: ${t.name}\n\n" + sw.toString().take(20000))
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** Вызвать в onCreate главного экрана: если было падение — предложить отправить. */
    fun offer(a: Activity) {
        val f = file(a)
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrDefault("")
        f.delete()
        if (text.isBlank()) return
        val title = text.lineSequence().drop(3).firstOrNull { it.isNotBlank() }?.take(90) ?: "Падение"
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Приложение закрылось с ошибкой")
            .setMessage("Отправьте её автору — так ошибку исправят быстрее.\n\n" + text.take(600))
            .setPositiveButton("На GitHub") { _, _ ->
                val body = "```\n" + text.take(5500) + "\n```\n\nЧто делали перед ошибкой: "
                val url = "https://github.com/$REPO/issues/new?title=" + URLEncoder.encode(title, "UTF-8") + "&body=" + URLEncoder.encode(body, "UTF-8")
                runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { copy(a, text) }
            }
            .setNeutralButton("Поделиться") { _, _ ->
                runCatching {
                    a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text), "Отправить ошибку"))
                }.onFailure { copy(a, text) }
            }
            .setNegativeButton("Не надо", null).show()
    }

    private fun copy(a: Activity, text: String) {
        runCatching { (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("crash", text)) }
        android.widget.Toast.makeText(a, "Текст ошибки скопирован", android.widget.Toast.LENGTH_LONG).show()
    }
}
