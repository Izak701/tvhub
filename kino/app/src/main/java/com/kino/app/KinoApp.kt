package com.kino.app

import android.app.Application
import com.kino.app.data.Repo
import com.kino.app.ui.ImageLoader

class KinoApp : Application() {
    /**
     * Вылеты, которых Java не видит (падение внутри VLC или WebView, нехватка памяти): Android 11+ помнит причину.
     * Записываем её как обычную ошибку — она попадёт в «Сообщить об ошибке».
     */
    private fun noteLastExit(trail: List<String>) {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        Thread {
            runCatching {
                val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
                val x = am.getHistoricalProcessExitReasons(packageName, 0, 5).firstOrNull { it.processName == packageName } ?: return@runCatching
                val p = getSharedPreferences("exit_info", MODE_PRIVATE)
                if (x.timestamp <= p.getLong("at", 0L)) return@runCatching
                p.edit().putLong("at", x.timestamp).apply()
                if (System.currentTimeMillis() - x.timestamp > 24 * 3600_000L) return@runCatching
                val visible = x.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                val why = when (x.reason) {
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "падение внутри плеера или WebView"
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "Android закрыл Kino: не хватило памяти"
                    android.app.ApplicationExitInfo.REASON_SIGNALED -> "система закрыла Kino (сигнал ${x.status})"
                    else -> return@runCatching
                }
                if (!visible && x.reason != android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) return@runCatching   // закрыли в фоне — это обычное дело
                val hms = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                // что было перед вылетом: журнал прошлого запуска до этого момента
                val before = trail.mapNotNull { l -> l.substringBefore('\t').toLongOrNull()?.takeIf { it in (x.timestamp - 15 * 60_000L)..(x.timestamp + 1000) }?.let { hms.format(java.util.Date(it)) + " " + l.substringAfter('\t') } }
                val screen = before.lastOrNull { " экран: " in it }?.substringAfter(" экран: ")
                val where = if (x.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE && android.os.Build.VERSION.SDK_INT >= 31)
                    runCatching { x.traceInputStream?.let { NativeCrash.read(it) } }.getOrNull()
                    // Android 11 отчёт приложению не отдаёт — место падения берём из журнала падений
                    else if (x.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) runCatching {
                        val pr = Runtime.getRuntime().exec(arrayOf("logcat", "-b", "crash", "-d", "-t", "60", "-v", "time"))
                        pr.inputStream.bufferedReader().readText().also { pr.destroy() }.takeIf { it.contains("backtrace") }?.take(6000)
                    }.getOrNull() else null
                if (screen == "PlayerActivity" && System.currentTimeMillis() - x.timestamp < 10 * 60_000L) resumeAfterCrash = true
                val head = "$why · память Kino ${x.pss / 1024} МБ · ${x.description.orEmpty()}"
                val line = head + "\nБыло в ${hms.format(java.util.Date(x.timestamp))}" + (screen?.let { ", экран $it" } ?: "") +
                    (where?.let { "\n\n--- Где упало ---\n$it" } ?: "") +
                    (if (before.isEmpty()) "" else "\n\n--- Перед вылетом ---\n" + before.takeLast(25).joinToString("\n"))
                com.kino.app.Trail.add("вылет", head)
                android.util.Log.w("KinoExit", line)
                val v = packageManager.getPackageInfo(packageName, 0).versionName
                val f = java.io.File(filesDir, "crash_last.txt")
                f.writeText("$packageName $v · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\nПрошлый запуск: $line")
                if (com.kino.app.DevErrors.enabled(this)) com.kino.app.DevErrors.external("Вылет (прошлый запуск)", line)
            }
        }.start()
    }

    /** Kino упал посреди фильма и только что запустился снова — предложить продолжить (один раз). */
    @Volatile private var resumeAfterCrash = false

    private fun offerResume(a: android.app.Activity) {
        if (!resumeAfterCrash || SafeMode.on || a.isFinishing || a.isDestroyed) return
        val r = Repo.recent.maxByOrNull { it.time } ?: return
        val p = Repo.savedPosition(r.uri, r.name, r.page)?.takeIf { !it.watched && it.position > 5000 } ?: return
        resumeAfterCrash = false
        com.google.android.material.dialog.MaterialAlertDialogBuilder(a).setTitle("Плеер закрылся из-за ошибки")
            .setMessage("${r.name}\n\nПродолжить с ${com.kino.app.ui.PlayerActivity.fmt(p.position)}?")
            .setPositiveButton("Продолжить") { _, _ ->
                com.kino.app.ui.PlayerActivity.open(a, listOf(r.uri), listOf(r.name), 0, referer = r.page, startAt = p.position) }
            .setNegativeButton("Не сейчас", null)
            .show().getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    override fun onCreate() {
        super.onCreate()
        SafeMode.init(this)
        com.kino.app.CrashLog.install(this)
        com.kino.app.CrashLog.onFreeze = { com.kino.app.DevErrors.external("Зависание", it) }
        // режим разработчика: вылет прошлого запуска — во всплывашку и в список (там же «В gist»)
        com.kino.app.CrashLog.onOffer = { a, freeze, text -> com.kino.app.DevErrors.enabled(a).also { on ->
            if (on) com.kino.app.DevErrors.external(if (freeze) "Зависание (прошлый запуск)" else "Вылет (прошлый запуск)", text) } }
        // вошли в GitHub — отчёт уходит прямо в свой секретный gist, браузер не нужен (на проекторе его нет)
        com.kino.app.CrashLog.direct = { if (com.kino.app.data.Cloud.signedIn()) ({ t: String -> com.kino.app.data.Cloud.addErrorReport(t) }) else null }
        com.kino.app.DevErrors.init(this)   // режим разработчика: ошибки всплывают на экране
        // журнал прошлого запуска — до Trail.init: он удаляет старые записи
        val trail = if (android.os.Build.VERSION.SDK_INT >= 30) runCatching { java.io.File(filesDir, "trail.log").readLines() }.getOrDefault(emptyList()) else emptyList()
        com.kino.app.Trail.init(this)       // события за последние 15 минут (старое удаляется само)
        noteLastExit(trail)
        com.kino.app.data.Profiles.init(this) // до загрузки истории: у профиля свои файлы
        Repo.init(this)
        runCatching { com.kino.app.data.Sites.ensurePresets(this) }   // плитка HDrezka на главной (один раз, можно удалить)
        ImageLoader.init(this)
        com.kino.app.ui.home.Covers.init(this)
        com.kino.app.data.AdBlock.init(this)
        // первый браузер в Kino открывался на полсекунды дольше: движок WebView подгружаем заранее, когда приложение простаивает
        // слабое устройство (проектор, 1 ГБ): движок WebView заранее не грузим — это 60–100 МБ, их отняли бы у плеера
        if (!SafeMode.on && com.kino.app.data.DeviceTier.strong(this)) android.os.Looper.myQueue().addIdleHandler {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { android.webkit.WebView(this).destroy() }
            }, 3000)
            false
        }
        com.kino.app.data.Cloud.init(this)
        com.kino.app.player.Vk.init(this)
        com.kino.app.player.Downloads.init(this)
        com.kino.app.data.Devices.init(this)
        com.kino.app.ui.DevicesUi.install()
        com.kino.app.data.Sync.init(this)
        // браузер помнит, откуда в него зашли: кнопка 🏠 ведёт на главный экран того раздела
        registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: android.app.Activity) {
                Trail.add("экран", a.javaClass.simpleName)
                // прерванная закрытием Kino загрузка продолжается, как только Kino на экране
                if (!com.kino.app.player.DownloadService.running) com.kino.app.player.Downloads.kick()
                // причину вылета читает фоновый поток — даём ему полторы секунды
                if (a is com.kino.app.ui.tv.TvMainActivity || a is com.kino.app.ui.MainActivity)
                    a.window.decorView.postDelayed({ if (a.hasWindowFocus()) offerResume(a) }, 1500)
                if (a is com.kino.app.ui.WebPlayerActivity) return
                com.kino.app.ui.WebPlayerActivity.prevScreen = a.javaClass.name
                com.kino.app.ui.WebPlayerActivity.prevVk = a.intent?.getBooleanExtra("vk", false) == true
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) { runCatching { com.kino.app.ui.Gamepad.attach(a) } }
            override fun onActivityStarted(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        // обновление поставилось — его копия в «Загрузки/Kino» больше не нужна (старые версии там не копим)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            Thread { com.kino.app.data.Updater.cleanupDownloads(this, keepNewer = true) }.start()
        }, 15_000)
        // авто-копия в «Загрузки/Kino» раз в сутки (после загрузки данных, не мешая запуску)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (!SafeMode.on) Thread { runCatching { com.kino.app.data.Backup.autoIfDue(this) } }.apply { priority = Thread.MIN_PRIORITY }.start()
        }, 20_000)
        com.kino.app.ui.MiniPlayer.init(this)
        com.kino.app.ui.SeasonPrep.init(this)
        com.kino.app.data.AutoUpdate.init(this)   // автообновление по расписанию (если включено)
        // автотесты: вход тестового аккаунта YouTube подкладывается файлом (только отладочная сборка)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            java.io.File(filesDir, "e2e_yt_cookies").takeIf { it.exists() }?.let { f ->
                runCatching { com.kino.app.player.YtAccount.importLogin(f.readText()) }; f.delete() }
        com.kino.app.player.YtAccount.init(this)
        com.kino.app.data.NewEpisodes.schedule(this)
        com.kino.app.data.Background.listenClose(this)
        if (!SafeMode.on) com.kino.app.data.Background.start(this) // на ТВ — ждать видео с телефона
    }

    /**
     * Android просит отдать память (мало свободной, приложение ушло в фон): сбрасываем то, что легко загрузить заново.
     * На 1 ГБ (проектор) иначе система закрывает Kino целиком — и плеер в фоне, и «ждать видео с телефона».
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ImageLoader.trim(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) runCatching { com.kino.app.player.YouTube.forgetCaches() }
    }

    override fun onLowMemory() { super.onLowMemory(); onTrimMemory(TRIM_MEMORY_COMPLETE) }
}
