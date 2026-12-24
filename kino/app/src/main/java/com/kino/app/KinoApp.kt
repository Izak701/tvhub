package com.kino.app

import android.app.Application
import com.kino.app.data.Repo
import com.kino.app.ui.ImageLoader

class KinoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        com.kino.app.CrashLog.install(this)
        com.kino.app.CrashLog.onFreeze = { com.kino.app.DevErrors.external("Зависание", it) }
        // режим разработчика: вылет прошлого запуска — во всплывашку и в список (там же «В gist»)
        com.kino.app.CrashLog.onOffer = { a, freeze, text -> com.kino.app.DevErrors.enabled(a).also { on ->
            if (on) com.kino.app.DevErrors.external(if (freeze) "Зависание (прошлый запуск)" else "Вылет (прошлый запуск)", text) } }
        // вошли в GitHub — отчёт уходит прямо в свой секретный gist, браузер не нужен (на проекторе его нет)
        com.kino.app.CrashLog.direct = { if (com.kino.app.data.Cloud.signedIn()) ({ t: String -> com.kino.app.data.Cloud.addErrorReport(t) }) else null }
        com.kino.app.DevErrors.init(this)   // режим разработчика: ошибки всплывают на экране
        com.kino.app.Trail.init(this)       // события за последние 15 минут (старое удаляется само)
        com.kino.app.data.Profiles.init(this) // до загрузки истории: у профиля свои файлы
        Repo.init(this)
        runCatching { com.kino.app.data.Sites.ensurePresets(this) }   // плитка HDrezka на главной (один раз, можно удалить)
        ImageLoader.init(this)
        com.kino.app.ui.home.Covers.init(this)
        com.kino.app.data.AdBlock.init(this)
        // первый браузер в Kino открывался на полсекунды дольше: движок WebView подгружаем заранее, когда приложение простаивает
        // слабое устройство (проектор, 1 ГБ): движок WebView заранее не грузим — это 60–100 МБ, их отняли бы у плеера
        if (com.kino.app.data.DeviceTier.strong(this)) android.os.Looper.myQueue().addIdleHandler {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { android.webkit.WebView(this).destroy() }
            }, 3000)
            false
        }
        com.kino.app.data.Cloud.init(this)
        com.kino.app.player.Vk.init(this)
        com.kino.app.data.Devices.init(this)
        com.kino.app.ui.DevicesUi.install()
        com.kino.app.data.Sync.init(this)
        // браузер помнит, откуда в него зашли: кнопка 🏠 ведёт на главный экран того раздела
        registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: android.app.Activity) {
                Trail.add("экран", a.javaClass.simpleName)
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
            Thread { runCatching { com.kino.app.data.Backup.autoIfDue(this) } }.apply { priority = Thread.MIN_PRIORITY }.start()
        }, 20_000)
        com.kino.app.ui.MiniPlayer.init(this)
        com.kino.app.data.AutoUpdate.init(this)   // автообновление по расписанию (если включено)
        // автотесты: вход тестового аккаунта YouTube подкладывается файлом (только отладочная сборка)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            java.io.File(filesDir, "e2e_yt_cookies").takeIf { it.exists() }?.let { f ->
                runCatching { com.kino.app.player.YtAccount.importLogin(f.readText()) }; f.delete() }
        com.kino.app.player.YtAccount.init(this)
        com.kino.app.data.NewEpisodes.schedule(this)
        com.kino.app.data.Background.listenClose(this)
        com.kino.app.data.Background.start(this) // на ТВ — ждать видео с телефона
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
