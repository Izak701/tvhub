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

    // Возможности конкретного приложения (этот файл общий и при каждой сборке копируется заново — свой код сюда не вписывать):
    /** зависание записано (фоновый поток) */
    @Volatile var onFreeze: ((String) -> Unit)? = null
    /** есть ошибка прошлого запуска; true — приложение разобралось само, окно не нужно */
    @Volatile var onOffer: ((Activity, Boolean, String) -> Boolean)? = null
    /** отправка прямо из приложения, без браузера (фоновый поток, ошибка — исключением); null — сейчас нельзя */
    @Volatile var direct: (() -> ((String) -> Unit)?)? = null

    /** приложение падает прямо сейчас (для безопасного режима) */
    @Volatile var onCrash: (() -> Unit)? = null

    private fun file(c: Context) = File(c.filesDir, "crash.txt")
    /** последняя ошибка остаётся и после показа — для ручного отчёта */
    private fun last(c: Context) = File(c.filesDir, "crash_last.txt")

    private fun header(c: Context): String {
        val v = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()
        return "${c.packageName} $v · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}"
    }

    /** Вызвать как можно раньше (Application.onCreate или первая Activity). */
    fun install(c: Context) {
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, prev))
        watchFreezes(app)
    }

    // ---------- зависания ----------

    @Volatile private var watching = false

    /**
     * Сторож зависаний: раз в секунду «стучимся» в главный поток. Не ответил 6 секунд — экран завис:
     * записываем, где именно он стоит. При следующем запуске это предложат отправить, как и падение.
     */
    private fun watchFreezes(c: Context) {
        if (watching) return
        watching = true
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            var reported = false
            while (true) {
                val answered = java.util.concurrent.atomic.AtomicBoolean(false)
                main.post { answered.set(true) }
                Thread.sleep(6000)
                if (answered.get()) { reported = false; continue }
                if (reported) continue
                reported = true
                runCatching {
                    val mt = android.os.Looper.getMainLooper().thread
                    val st = mt.stackTrace.joinToString("\n") { "\tat $it" }
                    val mem = Runtime.getRuntime().let { r -> "память: занято ${(r.totalMemory() - r.freeMemory()) / 1048576} из ${r.maxMemory() / 1048576} МБ" }
                    file(c).writeText(header(c) + "\nЗАВИСАНИЕ: экран не отвечал больше 6 секунд · $mem\n\n" + st.take(15000))
                    onFreeze?.invoke("Экран не отвечал больше 6 секунд · $mem\n" + st.take(6000))
                }
            }
        }.apply { isDaemon = true; name = "freeze-watch"; priority = Thread.MIN_PRIORITY }.start()
    }

    private class Handler(val c: Context, val prev: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                val sw = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(sw))
                file(c).writeText(header(c) + "\n" + "Поток: ${t.name}\n\n" + sw.toString().take(20000))
            }
            runCatching { onCrash?.invoke() }
            prev?.uncaughtException(t, e)
        }
    }

    /** Вызвать в onCreate главного экрана: если было падение — предложить отправить. */
    fun offer(a: Activity) {
        val f = file(a)
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrDefault("")
        runCatching { last(a).writeText(text) }
        f.delete()
        if (text.isBlank()) return
        val freeze = text.contains("ЗАВИСАНИЕ")
        if (onOffer?.invoke(a, freeze, text) == true) return
        val title = if (freeze) "Зависание: " + (text.lineSequence().firstOrNull { it.contains("at ") && !it.contains("android.") && !it.contains("java.") }?.trim()?.removePrefix("at ")?.take(80) ?: "экран не отвечал")
            else text.lineSequence().drop(3).firstOrNull { it.isNotBlank() }?.take(90) ?: "Падение"
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (freeze) "Приложение зависало" else "Приложение закрылось с ошибкой")
            .setMessage("Отправьте её автору — так ошибку исправят быстрее.\n\n" + text.take(600))
            .sendButtons(a, title, text)
            .setNegativeButton("Не надо", null).show()
    }

    // ---------- отчёт вручную ----------

    /**
     * «Сообщить об ошибке» из настроек: что случилось (своими словами) + сведения об устройстве,
     * последняя ошибка или зависание и свежий журнал самого приложения. Отправить на GitHub, поделиться или скопировать.
     */
    fun report(a: Activity) {
        val input = android.widget.EditText(a).apply {
            hint = "Что случилось и что делали перед этим?"
            minLines = 3; gravity = android.view.Gravity.TOP
        }
        val box = android.widget.FrameLayout(a).apply {
            val p = (20 * a.resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0); addView(input)
        }
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Сообщить об ошибке")
            .setMessage("К описанию приложится: версия, устройство, память, последняя ошибка и журнал приложения за последние минуты. Личных данных там нет.")
            .setView(box)
            .setPositiveButton("Далее") { _, _ ->
                val what = input.text.toString().trim()
                val wait = android.widget.Toast.makeText(a, "Собираю отчёт…", android.widget.Toast.LENGTH_SHORT); wait.show()
                Thread {
                    val text = collect(a, what)
                    a.runOnUiThread { send(a, (what.ifBlank { "Отчёт об ошибке" }).take(80), text) }
                }.start()
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun collect(a: Activity, what: String): String {
        val sb = StringBuilder()
        sb.append(header(a)).append("\n")
        val am = a.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val r = Runtime.getRuntime()
        sb.append("Память устройства: свободно ${mi.availMem / 1048576} из ${mi.totalMem / 1048576} МБ${if (mi.lowMemory) " (мало!)" else ""} · ")
            .append("приложение: ${(r.totalMemory() - r.freeMemory()) / 1048576} из ${r.maxMemory() / 1048576} МБ\n")
        sb.append("Время: ").append(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.US).format(java.util.Date())).append("\n\n")
        if (what.isNotBlank()) sb.append("Что случилось: ").append(what).append("\n\n")
        runCatching { last(a).takeIf { it.exists() }?.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
            sb.append("--- Последняя ошибка ---\n").append(it.take(4000)).append("\n\n")
        }
        // журнал своего процесса (чужие приложения Android читать не даёт — и не надо)
        val log = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "400", "-v", "time", "--pid=${android.os.Process.myPid()}"))
            p.inputStream.bufferedReader().readText().also { p.destroy() }
        }.getOrNull().orEmpty()
        if (log.isNotBlank()) sb.append("--- Журнал ---\n").append(log.takeLast(12000))
        return sb.toString()
    }

    private fun send(a: Activity, title: String, text: String) {
        if (a.isFinishing || a.isDestroyed) return
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Отчёт готов")
            .setMessage(text.take(700) + if (text.length > 700) "\n…" else "")
            .sendButtons(a, title, text)
            .setNegativeButton("Скопировать") { _, _ -> copy(a, text) }
            .show()
    }

    /** Кнопки отправки: прямо из приложения, если оно это умеет, иначе — GitHub в браузере и «Поделиться». */
    private fun AlertDialog.Builder.sendButtons(a: Activity, title: String, text: String): AlertDialog.Builder {
        val send = runCatching { direct?.invoke() }.getOrNull()
        if (send != null) {
            setPositiveButton("Отправить") { _, _ -> sendDirect(a, title, text, send) }
            setNeutralButton("Другой способ") { _, _ -> otherWays(a, title, text, null) }
        } else {
            setPositiveButton("На GitHub") { _, _ -> github(a, title, text) }
            setNeutralButton("Поделиться") { _, _ -> share(a, title, text) }
        }
        return this
    }

    private fun sendDirect(a: Activity, title: String, text: String, send: (String) -> Unit) {
        android.widget.Toast.makeText(a, "Отправляю…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            val e = runCatching { send(text) }.exceptionOrNull()
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                if (e != null) { otherWays(a, title, text, "Не отправилось: ${e.message ?: "нет связи"}"); return@runOnUiThread }
                runCatching { AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle("Отправлено ✓")
                    .setMessage("Отчёт лежит в вашем облаке GitHub (gist).").setPositiveButton("ОК", null).show() }
            }
        }.start()
    }

    private fun otherWays(a: Activity, title: String, text: String, why: String?) {
        runCatching {
            AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle(why ?: "Как отправить")
                .setItems(arrayOf("На GitHub (откроется браузер)", "Поделиться", "Скопировать")) { _, w ->
                    when (w) { 0 -> github(a, title, text); 1 -> share(a, title, text); else -> copy(a, text) }
                }.setNegativeButton("Отмена", null).show()
        }
    }

    private fun github(a: Activity, title: String, text: String) {
        val body = "```\n" + text.take(5500) + "\n```\n\nЧто делали перед ошибкой: "
        val url = "https://github.com/$REPO/issues/new?title=" + URLEncoder.encode(title, "UTF-8") + "&body=" + URLEncoder.encode(body, "UTF-8")
        copy(a, text) // полный текст — в буфер: в ссылку GitHub влезает только начало
        runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { noApp(a, "браузера") }
    }

    private fun share(a: Activity, title: String, text: String) {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
        runCatching { a.startActivity(Intent.createChooser(i, "Отправить отчёт")) }.onFailure { copy(a, text); noApp(a, "подходящего приложения") }
    }

    /** Раньше окно просто закрывалось — казалось, что приложение «вылетело». */
    private fun noApp(a: Activity, what: String) {
        runCatching {
            AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle("Отчёт не отправлен")
                .setMessage("На этом устройстве нет $what. Текст отчёта скопирован.").setPositiveButton("ОК", null).show()
        }
    }

    private fun copy(a: Activity, text: String) {
        runCatching { (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("crash", text)) }
        android.widget.Toast.makeText(a, "Текст ошибки скопирован", android.widget.Toast.LENGTH_LONG).show()
    }
}
