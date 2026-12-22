package com.kino.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.kino.app.data.Cloud
import com.kino.app.data.Sync
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Журнал событий за последние [KEEP_MIN] минут: экраны, страницы, найденные потоки, решения плеера, ошибки.
 * Пишется всегда, старое само удаляется. Отчёт собирается только кнопкой в режиме разработчика,
 * после копирования или отправки журнал стирается. Ссылки — без параметров, без cookies и ключей ([DevErrors.clean]).
 */
object Trail {
    const val KEEP_MIN = 15
    private const val KEEP_MS = KEEP_MIN * 60_000L
    private const val MAX_LINES = 1500
    private const val SEP = '\t'

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "kino-trail").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val lines = ArrayDeque<Pair<Long, String>>()   // только из потока io
    @Volatile private var file: File? = null
    /** раньше этого момента ничего не показываем: журнал уже отправлен */
    @Volatile private var clearedAt = 0L

    fun init(c: Context) {
        val f = File(c.applicationContext.filesDir, "trail.log")
        file = f
        io.execute {
            runCatching {
                if (f.exists()) f.forEachLine { l ->
                    val t = l.substringBefore(SEP).toLongOrNull()
                    if (t != null) lines.addLast(t to l.substringAfter(SEP))
                }
            }
            trim(); save()
        }
        add("app", "запуск Kino ${version(c)}")
        // без событий журнал всё равно стареет — раз в 5 минут убираем лишнее и с диска
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        h.postDelayed(object : Runnable {
            override fun run() { io.execute { if (trim()) save() }; h.postDelayed(this, 5 * 60_000L) }
        }, 5 * 60_000L)
    }

    fun add(tag: String, msg: String) {
        val f = file ?: return
        val now = System.currentTimeMillis()
        io.execute {
            val s = tag + ": " + DevErrors.clean(msg).replace('\n', ' ').replace(SEP, ' ').take(600)
            lines.addLast(now to s)
            // дописываем строку; целиком файл переписываем, только когда удалили старое
            if (trim()) save() else runCatching { f.appendText("$now$SEP$s\n") }
        }
    }

    /** Адрес для журнала: сервер и путь видны, вместо значений параметров — только их имена. */
    fun link(u: String?): String {
        if (u.isNullOrBlank()) return "—"
        if (!u.startsWith("http")) return u.take(60)
        val p = runCatching { android.net.Uri.parse(u) }.getOrNull() ?: return "?"
        val names = runCatching { p.queryParameterNames.take(12).joinToString(",") }.getOrDefault("")
        return "${p.host}${p.path.orEmpty().take(140)}" + if (names.isEmpty()) "" else " [$names]"
    }

    private fun trim(): Boolean {
        val old = System.currentTimeMillis() - KEEP_MS
        var cut = false
        while (lines.isNotEmpty() && (lines.first().first < old || lines.size > MAX_LINES)) { lines.removeFirst(); cut = true }
        return cut
    }

    private fun save() {
        val f = file ?: return
        runCatching { if (lines.isEmpty()) f.delete() else f.writeText(lines.joinToString("") { "${it.first}$SEP${it.second}\n" }) }
    }

    /** Стереть собранное (после отправки). */
    fun clear() {
        clearedAt = System.currentTimeMillis()
        io.execute { lines.clear(); save() }
    }

    private fun version(c: Context) = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull().orEmpty()

    private fun webView(c: Context): String = runCatching {
        if (Build.VERSION.SDK_INT >= 26) android.webkit.WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "нет"
        else c.packageManager.getPackageInfo("com.google.android.webview", 0).versionName
    }.getOrNull() ?: "?"

    /** Собрать отчёт. Не из главного потока. */
    fun report(c: Context): String {
        val from = maxOf(System.currentTimeMillis() - KEEP_MS, clearedAt)
        val hms = SimpleDateFormat("HH:mm:ss", Locale.US)
        val events = io.submit<List<String>> { trim(); lines.filter { it.first >= from }.map { hms.format(Date(it.first)) + " " + it.second } }.get()
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val dm = c.resources.displayMetrics
        val sb = StringBuilder("KINO-ОТЧЁТ за $KEEP_MIN мин · ").append(SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US).format(Date())).append('\n')
        sb.append("Kino ${version(c)} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} · ")
            .append(if (com.kino.app.ui.isTv(c)) "режим ТВ" else "режим телефона").append('\n')
        sb.append("WebView: ${webView(c)} · скрипт в начале страницы: ")
            .append(runCatching { androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)).append('\n')
        sb.append("Экран ${dm.widthPixels}x${dm.heightPixels} · память: свободно ${mi.availMem / 1048576} из ${mi.totalMem / 1048576} МБ${if (mi.lowMemory) " (мало!)" else ""}\n")
        sb.append("\n--- События (${events.size}) ---\n").append(events.joinToString("\n").ifBlank { "пусто" })
        val errs = DevErrors.list.toList().filter { it.time >= from }
        if (errs.isNotEmpty()) sb.append("\n\n--- Ошибки ---\n").append(errs.take(10).joinToString("\n") {
            "${hms.format(Date(it.time))} ${it.tag}${if (it.count > 1) " ×${it.count}" else ""}: ${it.msg.take(1200)}" })
        val log = logcat(from)
        if (log.isNotBlank()) sb.append("\n\n--- Журнал Android ---\n").append(log)
        return DevErrors.clean(sb.toString())
    }

    /** Свой журнал Android за то же время: метки Kino — все, остальное — только предупреждения и ошибки. */
    private fun logcat(from: Long): String = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "3000", "-v", "threadtime", "--pid=${android.os.Process.myPid()}"))
        val all = p.inputStream.bufferedReader().readLines(); p.destroy()
        // время в журнале — «MM-dd HH:mm:ss.mmm»: сравниваем строками, формат одинаковой длины
        val since = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(from))
        all.filter { it.length > 33 && it[2] == '-' && it.take(18) >= since && (it.contains(" Kino") || Regex("""\s[WEF]\s""").containsMatchIn(it.substring(18, minOf(it.length, 40)))) }
            .joinToString("\n") { it.take(400) }.takeLast(24_000)
    }.getOrDefault("")

    // ---------------- окно отчёта (только режим разработчика) ----------------

    fun allowed(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("dev_mode", false)

    fun open(a: Activity) {
        if (!allowed(a)) return
        Toast.makeText(a, "Собираю отчёт…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { report(a) }
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                r.onSuccess { show(a, it) }.onFailure { Toast.makeText(a, "Отчёт не собрался: ${it.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun view(a: Activity, text: String): ScrollView {
        val pad = (16 * a.resources.displayMetrics.density).toInt()
        return ScrollView(a).apply {
            isFocusable = true   // пультом можно пролистать
            addView(TextView(a).apply {
                // весь отчёт в окне тормозит слабый проектор — показываем начало, копируется целиком
                this.text = if (text.length > 6000) text.take(6000) + "\n…" else text
                textSize = 11f; setTextColor(0xFFDDDDDD.toInt()); typeface = Typeface.MONOSPACE; setPadding(pad, pad / 2, pad, pad / 2)
            })
        }
    }

    private fun show(a: Activity, text: String) {
        val d = AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Отчёт за $KEEP_MIN минут").setView(view(a, text))
            .setPositiveButton("Скопировать") { _, _ -> copy(a, text); clear() }
            .setNeutralButton("Отправить…") { _, _ -> sendMenu(a, text) }
            .setNegativeButton("Закрыть", null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun sendMenu(a: Activity, text: String) {
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle("Куда отправить")
            .setItems(arrayOf("На мой телефон (Kino на нём открыт, та же Wi‑Fi)", "В мой gist (kino-errors.txt)", "Поделиться")) { _, w ->
                when (w) {
                    0 -> job(a, "Отчёт на телефоне ✓") {
                        val devs = Sync.discover()
                        if (devs.isEmpty()) error("Kino на телефоне не найден — откройте его в той же Wi‑Fi")
                        val err = devs.map { d -> runCatching { Sync.sendReport(d, text) }.exceptionOrNull() }
                        if (err.none { it == null }) throw err.first()!!
                    }
                    1 -> if (Cloud.signedIn()) job(a, "Отчёт в gist ✓") { Cloud.addErrorReport(text) }
                        else Toast.makeText(a, "Нет входа в GitHub (Ещё → Синхронизация)", Toast.LENGTH_LONG).show()
                    2 -> runCatching {
                        a.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND)
                            .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text), "Отправить отчёт"))
                        clear()
                    }.onFailure { copy(a, text) }
                }
            }.setNegativeButton("Отмена", null).show()
    }

    /** Журнал стираем, только если отправка удалась. */
    private fun job(a: Activity, ok: String, f: () -> Unit) {
        Toast.makeText(a, "Отправляю…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching(f)
            if (r.isSuccess) clear()
            a.runOnUiThread { Toast.makeText(a, if (r.isSuccess) ok else "Не отправилось: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show() }
        }.start()
    }

    /** Отчёт пришёл с другого своего устройства — показать и дать скопировать. */
    fun received(a: Activity, from: String, text: String) {
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Отчёт с «$from»").setView(view(a, text))
            .setPositiveButton("Скопировать") { _, _ -> copy(a, text) }
            .setNegativeButton("Закрыть", null).show()
    }

    private fun copy(a: Activity, text: String) {
        val r = runCatching { (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("kino-report", text)) }
        Toast.makeText(a, if (r.isSuccess) "Отчёт скопирован" else "Не скопировалось: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
    }
}
