package com.kino.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Режим разработчика: ошибки приложения всплывают на экране в момент, когда случились.
 * Источник — журнал своего процесса (уровень «ошибка» + наши заметки KinoYT/KinoPlay «нет звука», «видео пропало»…).
 * Нажал на всплывашку — подробности с журналом вокруг ошибки; отправить в свой секретный gist, поделиться или скопировать.
 * Перед отправкой из текста вырезаются ссылки с параметрами (подписи потоков), cookies, токены и пароли.
 */
object DevErrors {
    class Err(val time: Long, val tag: String, val msg: String, var count: Int, var context: String, val sig: String) {
        @Volatile var sent = false   // уже ушла в gist (автоотправка)
    }

    private const val MAX = 100
    val list = ArrayList<Err>()          // новые сверху
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    @Volatile private var thread: Thread? = null
    @Volatile var top: Activity? = null
        private set
    private val recent = ArrayDeque<String>()   // журнал вокруг ошибки (последние строки)

    /** Какие предупреждения (не ошибки) тоже считаем ошибкой: наши собственные заметки о сбоях. */
    private val warnTags = setOf("KinoYT", "KinoPlay", "KinoEp", "KinoSync", "KinoCloud")
    /** Шум системы и WebView, который ни на что не влияет. */
    private val noiseTags = setOf("chromium", "cr_media", "cr_AwContents", "OpenGLRenderer", "AdrenoGLES", "libc", "BufferQueueProducer",
        "Gralloc4", "qdgralloc", "ion", "MediaCodec", "CCodec", "Codec2Client", "ACodec", "ResourceManagerService", "AudioTrack",
        "ExoPlayerImpl", "SurfaceComposerClient", "FrameEvents", "BLASTBufferQueue", "HwBinder", "TrafficStats", "ziparchive",
        "Perf", "AppOps", "TurboSchedMonitor", "MiuiProcessManager", "BoostFramework", "OplusAppHeap", "Looper", "MIUIInput", "VLC", "libvlc", "VLC/LibVLC", "OplusCustomizeRestrictionManager", "MiuiFrameRateSyncManager", "libEGL", "EGL_emulation", "vulkan")

    fun enabled(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE).let {
        it.getBoolean("dev_mode", false) && it.getBoolean("dev_errors", true)
    }

    fun init(c: Context) {
        app = c.applicationContext
        (app as android.app.Application).registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { top = a; pending?.let { e -> pending = null; main.postDelayed({ banner(e) }, 600) } }
            override fun onActivityPaused(a: Activity) { if (top === a) { top = null; main.removeCallbacks(hideBanner); bannerView?.let { removeBanner(it) }; bannerView = null } }
            override fun onActivityCreated(a: Activity, b: android.os.Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        refresh()
    }

    /** Включить/выключить слежение по настройке. */
    fun refresh() {
        if (!::app.isInitialized) return
        if (enabled(app)) start() else thread?.interrupt().also { thread = null }
    }

    /** Ошибка из кода (необязательно: всё, что пишется в журнал как ошибка, ловится и так). */
    fun note(tag: String, msg: String) = android.util.Log.e(tag, msg)

    private fun start() {
        if (thread?.isAlive == true) return
        thread = Thread {
            var p: Process? = null
            try {
                // только свой процесс, с этой минуты (старое не всплывает)
                p = Runtime.getRuntime().exec(arrayOf("logcat", "-v", "threadtime", "-T", "1", "--pid=${android.os.Process.myPid()}", "*:W"))
                val r = p.inputStream.bufferedReader()
                val trace = StringBuilder(); var traceTag = ""
                fun flush() { if (trace.isNotEmpty()) { add(traceTag, trace.toString()); trace.setLength(0) } }
                while (!Thread.currentThread().isInterrupted) {
                    // стек ошибки приходит пачкой строк: если новых строк нет 0,4 с — ошибка дописана, показываем
                    if (trace.isNotEmpty() && !r.ready()) { Thread.sleep(400); if (!r.ready()) flush() }
                    val line = r.readLine() ?: break
                    synchronized(recent) { recent.addLast(line); while (recent.size > 200) recent.removeFirst() }
                    val m = LINE.find(line) ?: continue
                    val lvl = m.groupValues[1]; val tag = m.groupValues[2].trim(); val msg = m.groupValues[3]
                    if (tag in noiseTags || tag.startsWith("cr_")) continue
                    // только наше: свои метки Kino*, вылеты, исключения в нашем коде. Системные «ошибки» прокрутки, графики,
                    // сети (SplineOverScroller и т.п. на Xiaomi) — шум, на экран не выводим (в журнале вокруг ошибки они остаются)
                    val ours = tag.startsWith("Kino") || tag in setOf("AndroidRuntime", "DEBUG", "CrashLog", "DevErr") ||
                        Regex("""(\bat com\.kino\.app\.|Exception|Error:)""").containsMatchIn(msg) && msg.contains("com.kino.app") || (tag == "System.err" && (msg.contains("Exception") || msg.contains("Error")))
                    val inTrace = tag == traceTag && trace.isNotEmpty()
                    if (!ours && !inTrace) continue
                    val isErr = lvl == "E" || lvl == "F" || (lvl == "W" && tag in warnTags)
                    if (!isErr) continue
                    val cont = msg.startsWith("\tat ") || msg.startsWith("at ") || msg.startsWith("Caused by") || msg.startsWith("\t...") || msg.startsWith("\tSuppressed")
                    if (cont && tag == traceTag && trace.isNotEmpty()) { if (trace.length < 6000) trace.append('\n').append(msg); continue }
                    flush()
                    trace.append(msg); traceTag = tag
                }
                flush()
            } catch (_: Exception) {
            } finally { p?.destroy() }
        }.apply { isDaemon = true; name = "dev-errors"; priority = Thread.MIN_PRIORITY; start() }
    }

    private val LINE = Regex("""^\S+\s+\S+\s+\d+\s+\d+\s+([VDIWEF])\s+([^:]+?)\s*:\s?(.*)$""")

    // ---------------- автоотправка в gist ----------------
    // Новые ошибки копятся и через 10 минут после первой уходят в gist одной пачкой (kino-errors.txt), очищенные [clean].
    fun autoGist(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("dev_auto_gist", true)
    private val autoRun = Runnable { flushAuto() }
    private var autoQueued = false

    private fun scheduleAuto() {
        if (autoQueued || !autoGist(app) || !com.kino.app.data.Cloud.signedIn()) return
        autoQueued = true
        main.postDelayed(autoRun, 10 * 60_000L)
    }

    /** Отправить всё неотправленное сейчас (и из меню «Отправить сейчас»). */
    fun flushAuto(done: ((Boolean) -> Unit)? = null) {
        autoQueued = false
        if (!::app.isInitialized) return
        val batch = list.filter { !it.sent }.reversed()   // по порядку: старые сверху
        if (batch.isEmpty() || !com.kino.app.data.Cloud.signedIn()) { done?.invoke(batch.isEmpty()); return }
        val text = batch.joinToString("\n\n========\n\n") { report(app, it) }
        Thread {
            val ok = runCatching { com.kino.app.data.Cloud.addErrorReport("Автоотправка: ${batch.size} шт.\n\n" + text) }.isSuccess
            main.post {
                if (ok) batch.forEach { it.sent = true } else scheduleAuto()   // нет сети — попробуем через 10 минут
                done?.invoke(ok)
            }
        }.start()
    }

    /** Ошибка не из журнала: вылет прошлого запуска, зависание экрана. */
    fun external(tag: String, msg: String) { if (::app.isInitialized && enabled(app)) add(tag, msg) }

    private fun add(tag: String, msg: String) {
        val sig = tag + ":" + msg.lineSequence().first().replace(Regex("\\d+"), "#").take(80)
        val ctx = synchronized(recent) { recent.takeLast(120).joinToString("\n") }
        main.post {
            val now = System.currentTimeMillis()
            val same = list.firstOrNull { it.sig == sig }
            if (same != null) {
                same.count++; same.sent = false
                if (now - same.time < 60_000) return@post   // повтор той же ошибки — не мельтешить, только счётчик
                list.remove(same)
            }
            val e = Err(now, tag, msg, same?.count ?: 1, ctx, sig)
            list.add(0, e); while (list.size > MAX) list.removeAt(list.lastIndex)
            banner(e)
            scheduleAuto()
        }
    }

    // ---------------- всплывашка ----------------

    private var bannerView: View? = null
    private fun removeBanner(v: View) { runCatching { (v.context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).removeView(v) } }
    private val hideBanner = Runnable { bannerView?.let { v -> v.animate().alpha(0f).setDuration(250).withEndAction { removeBanner(v) }.start() }; bannerView = null }

    private fun dp(a: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.resources.displayMetrics).toInt()

    private var pending: Err? = null
    private fun banner(e: Err) {
        val a = top ?: run { pending = e; return }
        if (a.isFinishing) return
        if (a.window?.decorView?.windowToken == null) { pending = e; return }
        bannerView?.let { removeBanner(it) }
        main.removeCallbacks(hideBanner)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 14f), dp(a, 10f), dp(a, 14f), dp(a, 10f))
            background = GradientDrawable().apply { setColor(0xF0301417.toInt()); cornerRadius = dp(a, 14f).toFloat(); setStroke(dp(a, 1f), 0xFFFF4D5E.toInt()) }
            elevation = dp(a, 12f).toFloat()
            addView(TextView(a).apply {
                text = "⚠ ${e.tag}" + (if (e.count > 1) "  ×${e.count}" else "") + "  · нажмите — подробности"
                setTextColor(0xFFFF8A95.toInt()); textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(a).apply {
                text = e.msg.lineSequence().first().take(220); setTextColor(Color.WHITE); textSize = 13f; maxLines = 3
                setPadding(0, dp(a, 3f), 0, 0)
            })
            setOnClickListener { main.removeCallbacks(hideBanner); hideBanner.run(); details(a, e) }
        }
        // своё окно поверх всего приложения (и поверх окна ошибки): иначе диалог перекрывает и не даёт нажать
        val sb = a.resources.getIdentifier("status_bar_height", "dimen", "android").takeIf { it > 0 }?.let { a.resources.getDimensionPixelSize(it) } ?: 0
        val wrap = FrameLayout(a).apply { setPadding(dp(a, 10f), sb + dp(a, 6f), dp(a, 10f), 0); addView(box, FrameLayout.LayoutParams(-1, -2)) }
        val lp = android.view.WindowManager.LayoutParams(
            android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.WRAP_CONTENT,
            android.view.WindowManager.LayoutParams.TYPE_APPLICATION,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            android.graphics.PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP; title = "dev-error" }   // токен окна приложения подставит сам WindowManager экрана
        runCatching { a.windowManager.addView(wrap, lp) }.onFailure { android.util.Log.w("DevErr", "banner: $it"); return }
        wrap.alpha = 0f; wrap.animate().alpha(1f).setDuration(200).start()
        bannerView = wrap
        main.postDelayed(hideBanner, 6000)
    }

    // ---------------- подробности и отправка ----------------

    fun details(a: Activity, e: Err) {
        val text = report(a, e)
        val tv = TextView(a).apply {
            this.text = text; textSize = 11f; setTextColor(0xFFDDDDDD.toInt()); typeface = Typeface.MONOSPACE
            setTextIsSelectable(true); setPadding(dp(a, 16f), dp(a, 8f), dp(a, 16f), dp(a, 8f))
        }
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("${e.tag}" + if (e.count > 1) " ×${e.count}" else "")
            .setView(ScrollView(a).apply { addView(tv) })
            .setPositiveButton("В gist") { _, _ -> toGist(a, text) }
            .setNeutralButton("Поделиться") { _, _ -> share(a, e.tag, text) }
            .setNegativeButton("Скопировать") { _, _ -> copy(a, text) }
            .show()
    }

    /** Список всех пойманных ошибок (Ещё → Для разработчика). */
    fun showAll(a: Activity) {
        if (list.isEmpty()) { Toast.makeText(a, "Ошибок пока нет", Toast.LENGTH_SHORT).show(); return }
        val items = list.toList()
        val fmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Ошибки (${items.size})")
            .setItems(items.map { "${fmt.format(java.util.Date(it.time))}  ${it.tag}${if (it.count > 1) " ×${it.count}" else ""}\n" + it.msg.lineSequence().first().take(120) }.toTypedArray()) { _, i -> details(a, items[i]) }
            .setPositiveButton("Всё в gist") { _, _ -> toGist(a, items.joinToString("\n\n========\n\n") { report(a, it, withLog = false) } + "\n\n--- Журнал ---\n" + clean(synchronized(recent) { recent.joinToString("\n") })) }
            .setNeutralButton("Очистить") { _, _ -> list.clear() }
            .setNegativeButton("Закрыть", null).show()
    }

    private fun report(c: Context, e: Err, withLog: Boolean = true): String {
        val v = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull()
        val fmt = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss", java.util.Locale.US)
        val sb = StringBuilder()
        sb.append("Kino $v · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n")
        sb.append(fmt.format(java.util.Date(e.time))).append(" · ").append(e.tag).append(if (e.count > 1) " · повторов ${e.count}" else "").append("\n")
        top?.let { sb.append("Экран: ").append(it.javaClass.simpleName).append("\n") }
        sb.append("\n").append(e.msg).append("\n")
        if (withLog) sb.append("\n--- Журнал перед ошибкой ---\n").append(e.context)
        return clean(sb.toString())
    }

    /** Вырезать всё, что даёт доступ к аккаунтам: параметры ссылок (подписи, токены), cookies, заголовки авторизации. */
    fun clean(s: String): String = s
        .replace(Regex("""(https?://[^\s?"']+)\?[^\s"']*"""), "$1?…")
        .replace(Regex("""(?i)(authorization|cookie|set-cookie|x-goog-authuser|sapisidhash)\s*[:=]\s*[^\n]*"""), "$1: …")
        .replace(Regex("""(?i)\b(token|access_token|refresh_token|password|pass|pwd|key|sig|signature|sid|ssid|hsid|apisid|sapisid|secure-[13]psid\w*|login_info)\s*[=:]\s*[^\s&;,"']+"""), "$1=…")
        .replace(Regex("""(?i)bearer\s+[A-Za-z0-9._\-]+"""), "Bearer …")
        .replace(Regex("""\b(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})"""), "…")
        .replace(Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}"""), "…@…")   // адреса почты

    private fun toGist(a: Activity, text: String) {
        if (!com.kino.app.data.Cloud.signedIn()) { Toast.makeText(a, "Нет входа в GitHub (Ещё → Синхронизация) — поделитесь или скопируйте", Toast.LENGTH_LONG).show(); return }
        Toast.makeText(a, "Отправляю…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { com.kino.app.data.Cloud.addErrorReport(text) }
            a.runOnUiThread { Toast.makeText(a, if (r.isSuccess) "Отправлено в gist (kino-errors.txt)" else "Не отправилось: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show() }
        }.start()
    }

    private fun share(a: Activity, tag: String, text: String) = runCatching {
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Ошибка Kino: $tag").putExtra(Intent.EXTRA_TEXT, text), "Отправить ошибку"))
    }.onFailure { copy(a, text) }

    private fun copy(a: Activity, text: String) {
        runCatching { (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("error", text)) }
        Toast.makeText(a, "Скопировано", Toast.LENGTH_SHORT).show()
    }
}
