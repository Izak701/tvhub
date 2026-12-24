package com.example.tvlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Кнопка «Домой» всегда ведёт в наш лаунчер. Если всплывает чужая оболочка
 * или окно выбора («Всегда / Только сейчас»), возвращаем наш экран.
 */
class LauncherAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var inst: LauncherAccessibilityService? = null
        /** до этого момента (uptime) окно установщика нажимаем сами — идёт автообновление */
        @Volatile
        var autoInstallUntil = 0L
        fun allowAutoInstall(ms: Long = 10 * 60_000L) { autoInstallUntil = SystemClock.uptimeMillis() + ms }
    }

    /** Автообновление: в окне системного установщика нажать «Установить/Обновить», затем «Готово». */
    private fun autoInstallClick(n: Int, done: Boolean = false) {
        if (SystemClock.uptimeMillis() > autoInstallUntil) return
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString().orEmpty()
        if (root != null && pkg.contains("installer", true)) {
            val words = if (done) listOf("Готово", "Done", "ГОТОВО", "DONE") else listOf("Установить", "Обновить", "Install", "Update", "УСТАНОВИТЬ", "ОБНОВИТЬ", "INSTALL", "UPDATE")
            for (w in words) {
                val node = root.findAccessibilityNodeInfosByText(w)?.firstOrNull { it.text?.toString()?.trim().equals(w, true) && it.isEnabled }
                var c = node
                while (c != null && !c.isClickable) c = c.parent
                if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    // после «Установить» ждём экран «Приложение установлено» и жмём «Готово»
                    if (!done) h.postDelayed({ autoInstallClick(0, done = true) }, 2500)
                    return
                }
            }
        }
        if (n < (if (done) 25 else 10)) h.postDelayed({ autoInstallClick(n + 1, done) }, if (done) 800L else 500L)
    }

    private val h = Handler(Looper.getMainLooper())
    private var busy = false
    private val labelsStop = listOf("Принудительно остановить", "Остановить", "Force stop")
    private val labelsOk = listOf("ОК", "OK", "Да", "Yes", "Остановить", "Force stop")

    override fun onServiceConnected() {
        super.onServiceConnected()
        inst = this
        Keys.migrate(this)
        KinoRelay.wakeKino(this) // при включении устройства: Kino в фоне ждёт видео с телефона
        h.removeCallbacks(saverCheck)
        h.postDelayed(saverCheck, 20_000)
        // служба стартует вместе с системой: после включения открываем лаунчер, даже если широковещание не дошло
        try {
            val p = getSharedPreferences("launcher", MODE_PRIVATE)
            if (p.getBoolean("launcher_boot", true) && SystemClock.elapsedRealtime() < 3 * 60_000L) {
                h.postDelayed({ launchOurs() }, 3000)
                h.postDelayed({ if (SystemClock.uptimeMillis() - lastOurs > 4000) launchOurs() }, 9000)
            }
        } catch (e: Throwable) {
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        inst = null
        Cursor.hide(this)
        h.removeCallbacks(saverCheck)
        return super.onUnbind(intent)
    }

    private fun tryClick(labels: List<String>, tries: Int, cb: (Boolean) -> Unit) {
        h.postDelayed({
            var clicked = false
            val root = rootInActiveWindow
            if (root != null) {
                loop@ for (l in labels) {
                    for (n in root.findAccessibilityNodeInfosByText(l)) {
                        if (!n.isEnabled) continue
                        var t: AccessibilityNodeInfo? = n
                        while (t != null && !t.isClickable) t = t.parent
                        if (t != null && t.isEnabled && t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            clicked = true
                            break@loop
                        }
                    }
                }
            }
            if (clicked) cb(true) else if (tries > 1) tryClick(labels, tries - 1, cb) else cb(false)
        }, 450)
    }

    /** Меню питания → «Выключить» (и подтверждение, если система спросит). done(false) — кнопка не нашлась. */
    fun powerOff(done: (Boolean) -> Unit) {
        if (!performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)) { done(false); return }
        // меню питания — системное окно: чтобы его прочитать, на эти секунды просим доступ ко всем окнам
        val old = serviceInfo?.flags ?: 0
        fun flags(f: Int) = runCatching { serviceInfo = serviceInfo.apply { flags = f } }
        flags(old or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS)
        fun click(labels: List<String>): Boolean {
            val roots = runCatching { windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(rootInActiveWindow) }
                .filter { it.packageName?.toString() != packageName }   // не нажать кнопку в своём окне
            for (l in labels) for (r in roots) for (n in r.findAccessibilityNodeInfosByText(l).orEmpty()) {
                // только точная надпись: «Выключить», а не «Выключить звук»
                val same = l.equals(n.text?.toString()?.trim(), true) || l.equals(n.contentDescription?.toString()?.trim(), true)
                if (!same) continue
                var t: AccessibilityNodeInfo? = n
                while (t != null && !t.isClickable) t = t.parent
                if (t != null && t.isEnabled && t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            return false
        }
        val off = listOf("Выключить", "Выключить питание", "Отключить питание", "Выключение", "Завершение работы", "Завершить работу",
            "Выключить устройство", "Power off", "Shut down", "Turn off", "Power Off", "Вимкнути", "Өшіру", "Kapat", "Éteindre")
        fun step(n: Int, clicked: Boolean) {
            h.postDelayed({
                when {
                    !clicked && click(off) -> step(4, true)                       // дальше бывает вопрос «Выключить?»
                    clicked && (click(off) || click(listOf("ОК", "OK", "Да", "Yes"))) -> { flags(old); done(true) }
                    n > 1 -> step(n - 1, clicked)
                    else -> { flags(old); done(clicked) }
                }
            }, 500)
        }
        step(8, false)
    }

    /** По очереди открывает «О приложении» и нажимает «Остановить». Возвращает, сколько закрыто. */
    fun forceStopAll(pkgs: List<String>, done: (Int) -> Unit) {
        if (busy) return
        busy = true
        val q = ArrayDeque(pkgs)
        var ok = 0
        fun next() {
            val p = q.removeFirstOrNull()
            if (p == null) {
                busy = false
                launchOurs()
                done(ok)
                return
            }
            try {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", p, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Throwable) {
                h.post { next() }
                return
            }
            tryClick(labelsStop, 8) { clicked ->
                if (!clicked) {
                    h.postDelayed({ next() }, 300)
                } else {
                    h.postDelayed({
                        tryClick(labelsOk, 6) { c2 ->
                            if (c2) ok++
                            h.postDelayed({ next() }, 500)
                        }
                    }, 600)
                }
            }
        }
        next()
    }
    private var lastHome = 0L
    private var lastOurs = 0L
    private var lastBounce = 0L
    private var homeComps: Set<String> = emptySet()
    private var homeAt = 0L

    private fun enabled(): Boolean =
        getSharedPreferences("launcher", MODE_PRIVATE).getBoolean("home_override", true)

    /** Точные экраны «Домой» чужих оболочек (пакет/класс), а не весь пакет: настройки не трогаем. */
    private fun foreignHomes(): Set<String> {
        val now = SystemClock.uptimeMillis()
        if (now - homeAt > 30_000L || homeComps.isEmpty()) {
            homeAt = now
            homeComps = try {
                val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                packageManager.queryIntentActivities(i, 0)
                    .mapNotNull { r ->
                        val a = r.activityInfo ?: return@mapNotNull null
                        if (a.packageName == packageName || a.packageName == "android") null
                        else a.packageName + "/" + a.name
                    }
                    .toSet()
            } catch (e: Throwable) {
                emptySet()
            }
        }
        return homeComps
    }

    /** «Домой» с назначенной кнопки: сразу наш экран; окно выбора лаунчера, если система его покажет, закроем. */
    fun goHome() {
        lastHome = SystemClock.uptimeMillis()
        launchOurs()
    }

    private fun launchOurs() {
        try {
            val i = Intent(this, MainActivity::class.java)
            i.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
            startActivity(i)
        } catch (e: Throwable) {
        }
    }

    // ---------- заставка «Спектр» в любом приложении ----------
    @Volatile private var lastKey = SystemClock.uptimeMillis()
    /** Kino: видео грузится или идёт (без звука ещё) — считаем, что экран занят */
    fun keepAwake() { lastKey = SystemClock.uptimeMillis() }
    /** Приложение на экране (для «Управления»: в Kino геймпад работает сам). */
    var fgPkg = ""
        private set
    private var fgCls = ""

    /** Заставка на экране, а видео снова играет (кнопка гарнитуры, «Продолжить» с телефона) — убираем заставку. */
    private val wakeCheck = object : Runnable {
        override fun run() {
            val onTop = fgPkg == packageName && fgCls.contains("Saver")
            if (!onTop) return
            if (SpectrumSaver.mediaPlaying(this@LauncherAccessibilityService)) {
                lastKey = SystemClock.uptimeMillis()
                performGlobalAction(GLOBAL_ACTION_BACK)
                return
            }
            h.postDelayed(this, 1000)
        }
    }
    private var lastSaver = 0L

    private val saverCheck = object : Runnable {
        override fun run() {
            h.postDelayed(this, 20_000)
            val p = getSharedPreferences("launcher", MODE_PRIVATE)
            val min = p.getInt("saver_min", 0)
            val ctx = this@LauncherAccessibilityService
            if (min <= 0 || !(SpectrumSaver.active(ctx) || ClockSaver.active(ctx))) return
            val now = SystemClock.uptimeMillis()
            if (now - lastKey < min * 60_000L || now - lastSaver < min * 60_000L) return
            // на своём экране лаунчер включает заставку сам; при воспроизведении — не мешаем
            if (fgPkg == packageName || fgPkg.isEmpty()) return
            if (SpectrumSaver.mediaPlaying(this@LauncherAccessibilityService)) { lastKey = now; return }
            lastSaver = now
            if (ClockSaver.active(ctx)) ClockSaver.launch(ctx) else SpectrumSaver.launch(ctx)
            h.removeCallbacks(wakeCheck)
            h.postDelayed(wakeCheck, 3000)
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        lastKey = SystemClock.uptimeMillis()
        // ошибка в переназначении кнопок не должна ронять лаунчер
        val r = runCatching { Keys.onKey(this, event) }
        r.exceptionOrNull()?.let { android.util.Log.e("keys", "onKey failed", it) }
        if (r.getOrDefault(false)) return true
        if (event.keyCode != KeyEvent.KEYCODE_HOME || !enabled()) return false
        if (event.action == KeyEvent.ACTION_UP) {
            goHome()
        }
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            SystemClock.uptimeMillis() < autoInstallUntil && event.packageName?.toString()?.contains("installer", true) == true)
            h.postDelayed({ autoInstallClick(0) }, 400)
        if (busy) return
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""
        val now = SystemClock.uptimeMillis()
        // какое приложение на экране (системные всплывашки не считаем)
        if (pkg != "android" && pkg != "com.android.systemui") {
            if (pkg != fgPkg) lastKey = now // сменилось приложение — это действие пользователя
            fgPkg = pkg
            if (pkg == Keys.KINO) Cleaner.kinoClosed = false
            fgCls = cls
        }
        if (pkg == packageName) {
            lastOurs = now
            return
        }
        // детский замок: закрытое приложение открыли не с плитки (Недавние, поиск, другое приложение)
        if (Parental.needsPin(this, pkg)) {
            runCatching { startActivity(Intent(this, ParentalLockActivity::class.java).putExtra("pkg", pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }
            return
        }
        if (!enabled() && now - lastHome > 6000) return
        val chooser = pkg == "android" &&
            (cls.contains("Resolver", true) || cls.contains("Chooser", true))
        val full = if (cls.startsWith(".")) pkg + "/" + pkg + cls else "${pkg}/${cls}"
        val stock = full in foreignHomes()
        val recent = now - lastHome < 6000 || now - lastOurs < 2500 || now < 150_000L
        if (!((stock || chooser) && recent)) return
        if (now - lastBounce < 800) return
        lastBounce = now
        if (chooser) performGlobalAction(GLOBAL_ACTION_BACK)
        h.postDelayed({ launchOurs() }, 150)
    }

    override fun onInterrupt() {}
}
