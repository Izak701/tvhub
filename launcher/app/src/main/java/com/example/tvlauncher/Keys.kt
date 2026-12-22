package com.example.tvlauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast

/**
 * Кнопки пульта: любой кнопке — своё действие на короткое и на долгое нажатие.
 * Работает везде (через службу спец. возможностей лаунчера), не только на главном экране.
 */
object Keys {
    private fun p(c: Context) = c.getSharedPreferences("keys", Context.MODE_PRIVATE)
    private val h = Handler(Looper.getMainLooper())

    /** id действия → название. */
    val ACTIONS = linkedMapOf(
        "def" to "как обычно",
        "none" to "ничего",
        "voice" to "голосовой поиск",
        "kino" to "открыть Kino",
        "kino_search" to "поиск в Kino",
        "apps" to "все приложения",
        "tune" to "настройка лаунчера",
        "settings" to "настройки системы",
        "home" to "главный экран",
        "back" to "назад",
        "recents" to "недавние приложения",
        "play" to "пауза / продолжить",
        "next" to "следующая серия",
        "prev" to "предыдущая серия",
        "ff" to "перемотка вперёд",
        "rew" to "перемотка назад",
        "iptv" to "IPTV",
        "mute" to "без звука",
        "power" to "меню питания",
        "sleep" to "сон: выключить экран",
        "spectrum" to "Спектр на весь экран",
        "saver" to "заставка",
        "ok" to "нажать (как ОК)",
        "up" to "стрелка ↑", "down" to "стрелка ↓", "left" to "стрелка ←", "right" to "стрелка →",
        "cursor" to "курсор-мышь: вкл / выкл",
        "vol_up" to "громче", "vol_down" to "тише", "vol_show" to "показать громкость",
        "clean" to "очистить память",
        "app" to "открыть приложение…"
    )

    /** Значок действия (в меню «Управление»). */
    val ICONS = mapOf(
        "def" to "↺", "none" to "⛔", "voice" to "🎙", "kino" to "🎬", "kino_search" to "🔎", "apps" to "▦", "tune" to "🎨",
        "settings" to "⚙", "home" to "🏠", "back" to "↩", "recents" to "🗂", "play" to "⏯", "next" to "⏭", "prev" to "⏮",
        "ff" to "⏩", "rew" to "⏪", "iptv" to "📺", "mute" to "🔇", "power" to "⏻", "sleep" to "💤", "spectrum" to "🎶", "saver" to "🌙", "ok" to "🆗",
        "up" to "⬆", "down" to "⬇", "left" to "⬅", "right" to "➡", "cursor" to "🖱", "vol_up" to "🔊", "vol_down" to "🔉",
        "vol_show" to "🎚", "clean" to "🧹", "app" to "📱")

    /** Действия по группам — так их легче найти. */
    private val GROUPS = listOf(
        "Навигация" to listOf("ok", "back", "home", "up", "down", "left", "right", "recents", "cursor"),
        "Видео и звук" to listOf("play", "next", "prev", "ff", "rew", "vol_up", "vol_down", "mute", "vol_show"),
        "Приложения" to listOf("kino", "kino_search", "voice", "apps", "iptv", "spectrum", "app"),
        "Система" to listOf("power", "sleep", "clean", "settings", "tune", "saver"),
        "Особое" to listOf("def", "none"))
    private const val C_NAV = 0xFF2962FF.toInt()
    private const val C_MEDIA = 0xFFE53935.toInt()
    private const val C_APP = 0xFF43A047.toInt()
    private const val C_SYS = 0xFF8E24AA.toInt()
    private const val C_ETC = 0x55FFFFFF
    private fun groupColor(g: String) = when (g) { "Навигация" -> C_NAV; "Видео и звук" -> C_MEDIA; "Приложения" -> C_APP; "Система" -> C_SYS; else -> C_ETC }
    private fun iconOf(a: String) = if (a.startsWith("app:")) "📱" else ICONS[a] ?: "•"
    private fun colorOf(a: String) = if (a.startsWith("app:")) C_APP else GROUPS.firstOrNull { a in it.second }?.first?.let { groupColor(it) } ?: C_ETC

    /** Стрелки и ОК не трогаем: без них не выйти из меню. */
    private val LOCKED = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER
    )

    /**
     * Микрофон пульта Android включает только системному голосовому поиску (Google): перехваченная кнопка
     * открывала наше окно, но звук не приходил. Снимаем такой перехват один раз — кнопка снова работает как раньше.
     */
    fun migrate(c: Context) {
        val sp = p(c)
        if (sp.getBoolean("mig_mic", false)) return
        val e = sp.edit()
        for (k in listOf(KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST))
            if (sp.getString("s_$k", null) == "voice") e.remove("s_$k")
        e.putBoolean("mig_mic", true).apply()
    }

    fun short(c: Context, code: Int) = p(c).getString("s_$code", "def") ?: "def"
    fun long(c: Context, code: Int) = p(c).getString("l_$code", "def") ?: "def"
    fun double(c: Context, code: Int) = p(c).getString("d_$code", "def") ?: "def"
    fun codes(c: Context): List<Int> = p(c).all.keys.mapNotNull { it.substringAfter('_').toIntOrNull() }.distinct().sorted()

    fun keyName(code: Int): String = when (code) {
        KeyEvent.KEYCODE_SEARCH -> "Поиск / микрофон"
        KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> "Микрофон"
        KeyEvent.KEYCODE_MENU -> "Меню ☰"
        KeyEvent.KEYCODE_BACK -> "Назад"
        KeyEvent.KEYCODE_HOME -> "Домой"
        KeyEvent.KEYCODE_SETTINGS -> "Настройки ⚙"
        KeyEvent.KEYCODE_ALL_APPS -> "Все приложения ▦"
        KeyEvent.KEYCODE_TV_INPUT -> "Вход"
        KeyEvent.KEYCODE_VOLUME_MUTE -> "Без звука"
        KeyEvent.KEYCODE_VOLUME_UP -> "Громче"
        KeyEvent.KEYCODE_VOLUME_DOWN -> "Тише"
        KeyEvent.KEYCODE_POWER -> "Питание"
        KeyEvent.KEYCODE_BUTTON_A -> "Геймпад A"
        KeyEvent.KEYCODE_BUTTON_B -> "Геймпад B"
        KeyEvent.KEYCODE_BUTTON_X -> "Геймпад X"
        KeyEvent.KEYCODE_BUTTON_Y -> "Геймпад Y"
        KeyEvent.KEYCODE_BUTTON_L1 -> "Геймпад L1"
        KeyEvent.KEYCODE_BUTTON_R1 -> "Геймпад R1"
        KeyEvent.KEYCODE_BUTTON_L2 -> "Геймпад L2"
        KeyEvent.KEYCODE_BUTTON_R2 -> "Геймпад R2"
        KeyEvent.KEYCODE_BUTTON_THUMBL -> "Геймпад: нажатие левого стика"
        KeyEvent.KEYCODE_BUTTON_THUMBR -> "Геймпад: нажатие правого стика"
        KeyEvent.KEYCODE_BUTTON_START -> "Геймпад Start"
        KeyEvent.KEYCODE_BUTTON_SELECT -> "Геймпад Select"
        KeyEvent.KEYCODE_BUTTON_MODE -> "Геймпад: центральная кнопка"
        else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").lowercase().replace('_', ' ')
    }

    fun actName(c: Context, a: String): String =
        if (a.startsWith("app:")) {
            val pkg = a.removePrefix("app:")
            runCatching { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        } else L.t(ACTIONS[a] ?: a)

    // ---------------- служба: перехват ----------------

    /** Ждём кнопку для настройки. */
    @Volatile var learn: ((Int) -> Unit)? = null
    /** С какого устройства пришла последняя нажатая при настройке кнопка: «Пульт», «Геймпад «…»», «Клавиатура». */
    @Volatile var learnDevice: String = ""

    fun deviceName(e: KeyEvent): String {
        val d = e.device ?: return L.t("пульт")
        val src = d.sources
        val kind = when {
            src and android.view.InputDevice.SOURCE_GAMEPAD == android.view.InputDevice.SOURCE_GAMEPAD ||
                src and android.view.InputDevice.SOURCE_JOYSTICK == android.view.InputDevice.SOURCE_JOYSTICK -> L.t("геймпад")
            src and android.view.InputDevice.SOURCE_MOUSE == android.view.InputDevice.SOURCE_MOUSE -> L.t("мышь")
            d.keyboardType == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC -> L.t("клавиатура")
            else -> L.t("пульт")
        }
        return kind + (d.name?.takeIf { it.isNotBlank() }?.let { " «$it»" } ?: "")
    }

    /** Как Kino сам понимает геймпад: A — ОК, B — назад, X — пауза. Совпадает с настройкой — отдаём кнопку Kino. */
    private val KINO_PAD = mapOf(KeyEvent.KEYCODE_BUTTON_A to "ok", KeyEvent.KEYCODE_BUTTON_B to "back", KeyEvent.KEYCODE_BUTTON_X to "play")

    // двойное нажатие: первое отпускание ждёт второе 300 мс
    private var pendingSingle: Runnable? = null
    private var pendingCode = 0

    /** до этого момента (uptime) нажатия геймпада принадлежат Пульту */
    @Volatile var padBusyUntil = 0L
    private fun isPad(e: KeyEvent) = KeyEvent.isGamepadButton(e.keyCode) ||
        e.device?.let { it.supportsSource(android.view.InputDevice.SOURCE_JOYSTICK) || it.supportsSource(android.view.InputDevice.SOURCE_GAMEPAD) } == true

    private var downCode = 0
    private var longDone = false
    private var longTask: Runnable? = null

    /** true — событие наше, системе не отдаём. */
    fun onKey(s: LauncherAccessibilityService, e: KeyEvent): Boolean {
        val code = e.keyCode
        learn?.let { cb ->
            if (code in LOCKED) return false
            if (e.action == KeyEvent.ACTION_UP) { learn = null; learnDevice = deviceName(e); h.post { cb(code) } }
            return true
        }
        // геймпад сейчас у телефона (Пульт показывает его игру) — ничего не переназначаем
        if (SystemClock.uptimeMillis() < padBusyUntil && isPad(e)) return false
        // режим курсора-мыши: стрелки двигают курсор, ОК — нажатие, «Назад» — выход
        if (Cursor.active && Cursor.onKey(s, e)) return true
        if (code in LOCKED) return false
        val sa = short(s, code)
        val la = long(s, code)
        val da = double(s, code)
        if (sa == "def" && la == "def" && da == "def") return false
        // Kino сам понимает геймпад (A — ОК/пауза, B — назад…): кнопки «как пульт» отдаём ему как есть
        if (s.fgPkg == KINO && la == "def" && da == "def" && KINO_PAD[code] == sa) return false
        if (e.action == KeyEvent.ACTION_DOWN) {
            if (e.repeatCount == 0) {
                downCode = code
                longDone = false
                longTask?.let { h.removeCallbacks(it) }
                // Голос — сразу при нажатии: пульт передаёт звук, только пока кнопка зажата
                if (sa == "voice") { longDone = true; doAction(s, sa, code); return true }
                if (la != "def") {
                    val t = Runnable { longDone = true; doAction(s, la, code) }
                    longTask = t
                    h.postDelayed(t, 550)
                }
            }
            return true
        }
        if (e.action == KeyEvent.ACTION_UP && code == downCode) {
            longTask?.let { h.removeCallbacks(it) }
            longTask = null
            if (longDone) return true
            if (da == "def") { doAction(s, sa, code); return true }
            // есть действие на двойное: второе нажатие в течение 300 мс — двойное, иначе — обычное
            val ps = pendingSingle
            if (ps != null && pendingCode == code) { h.removeCallbacks(ps); pendingSingle = null; doAction(s, da, code) }
            else {
                ps?.let { h.removeCallbacks(it); it.run() }
                val r = Runnable { pendingSingle = null; doAction(s, sa, code) }
                pendingSingle = r; pendingCode = code
                h.postDelayed(r, 300)
            }
        }
        return true
    }

    private fun doAction(s: LauncherAccessibilityService, a: String, code: Int) {
        if (a == "def") { if (!emulate(s, code)) logI("кнопка ${keyName(code)}: обычное действие недоступно при перехвате"); return }
        act(s, a)
    }

    /** Обычное действие кнопки, если её перехватили ради долгого нажатия. */
    private fun emulate(s: LauncherAccessibilityService, code: Int): Boolean {
        val am = s.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (code) {
            KeyEvent.KEYCODE_BACK -> s.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            KeyEvent.KEYCODE_HOME -> s.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            KeyEvent.KEYCODE_VOLUME_UP -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            KeyEvent.KEYCODE_VOLUME_DOWN -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            KeyEvent.KEYCODE_VOLUME_MUTE -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            KeyEvent.KEYCODE_SETTINGS -> start(s, Intent(Settings.ACTION_SETTINGS))
            KeyEvent.KEYCODE_POWER -> s.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            else -> if (code in MEDIA) media(am, code) else return false
        }
        return true
    }

    // KeyEvent.isMediaSessionKey есть только в новых Android — свой список
    private val MEDIA = setOf(
        KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_HEADSETHOOK,
        KeyEvent.KEYCODE_MUTE, KeyEvent.KEYCODE_MEDIA_RECORD, KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK,
        KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
        KeyEvent.KEYCODE_MEDIA_STEP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD
    )

    private fun media(am: AudioManager, code: Int) {
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    private fun start(c: Context, i: Intent) = runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    private fun home(c: Context, extra: String? = null) = start(c,
        Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (extra != null) putExtra("keys_action", extra) })

    fun act(s: LauncherAccessibilityService, a: String) {
        val am = s.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when {
            a == "none" -> {}
            a == "voice" -> start(s, Intent(s, VoiceActivity::class.java))
            a == "kino" -> s.packageManager.getLeanbackLaunchIntentForPackage(KINO)?.let { start(s, it) }
                ?: s.packageManager.getLaunchIntentForPackage(KINO)?.let { start(s, it) } ?: toast(s, "Kino не установлено")
            a == "kino_search" -> kinoSearch(s, null)
            a == "apps" -> home(s, "apps")
            a == "tune" -> home(s, "tune")
            a == "settings" -> start(s, Intent(Settings.ACTION_SETTINGS))
            a == "home" -> home(s)
            a == "back" -> s.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            a == "recents" -> s.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
            a == "play" -> media(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            a == "next" -> media(am, KeyEvent.KEYCODE_MEDIA_NEXT)
            a == "prev" -> media(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            a == "ff" -> media(am, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            a == "rew" -> media(am, KeyEvent.KEYCODE_MEDIA_REWIND)
            a == "iptv" -> home(s, "iptv")
            a == "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            a == "power" -> s.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            a == "sleep" -> h.post { Power.sleep(s) { toast(s, "Нажмите «Сон» на главном экране лаунчера — он попросит нужное право") } }
            a == "spectrum" -> SpectrumSaver.open(s)
            // ОК: нажать то, что в фокусе; фокуса нет (видео на весь экран) — пауза/продолжить, как ОК пульта в плеере
            a == "ok" -> if (!Cursor.clickFocused(s)) media(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            a == "vol_up" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            a == "vol_down" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            a == "vol_show" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
            a == "clean" -> clean(s)
            a == "up" -> Cursor.moveFocus(s, android.view.View.FOCUS_UP)
            a == "down" -> Cursor.moveFocus(s, android.view.View.FOCUS_DOWN)
            a == "left" -> Cursor.moveFocus(s, android.view.View.FOCUS_LEFT)
            a == "right" -> Cursor.moveFocus(s, android.view.View.FOCUS_RIGHT)
            a == "cursor" -> h.post { Cursor.toggle(s) }
            a == "saver" -> if (ClockSaver.active(s)) ClockSaver.launch(s) else SpectrumSaver.launch(s)
            a.startsWith("app:") -> {
                val pkg = a.removePrefix("app:")
                (s.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: s.packageManager.getLaunchIntentForPackage(pkg))?.let { start(s, it) }
            }
        }
    }

    const val KINO = "com.kino.app"

    /** Очистить память: закрыть фоновые приложения (кроме того, что на экране, Kino, Пульта и Передачи) и показать, сколько освободилось. */
    private fun clean(s: LauncherAccessibilityService) {
        val am = s.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        fun avail() = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem shr 20
        val before = avail()
        val keep = setOf(s.packageName, s.fgPkg, KINO, "com.example.pult", "com.example.peredacha", "com.example.spectrum")
        val pm = s.packageManager
        val q = listOf(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        q.flatMap { runCatching { pm.queryIntentActivities(it, 0) }.getOrDefault(emptyList()) }.map { it.activityInfo.packageName }.distinct()
            .filter { it !in keep }.forEach { runCatching { am.killBackgroundProcesses(it) } }
        toast(s, "Очищаю память…")
        h.postDelayed({ val d = avail() - before; toast(s, if (d > 0) L.f("Освобождено ≈ {} МБ", d) else L.t("Память уже свободна")) }, 1500)
    }

    fun kinoSearch(c: Context, q: String?): Boolean {
        val i = Intent("com.kino.app.SEARCH").setPackage(KINO)
        if (q != null) i.putExtra("query", q)
        return start(c, i) || run { toast(c, "Kino не установлено или старое — обновите"); false }
    }

    private fun toast(c: Context, t: String) = h.post { Toast.makeText(c, L.t(t), Toast.LENGTH_LONG).show() }

    private fun logI(t: String) = android.util.Log.i("keys", t)

    // ---------------- настройка ----------------

    fun label(c: Context): String {
        val n = codes(c).size
        return if (n == 0) L.t("пульт, клавиатура, геймпад, курсор-мышь") else L.f("настроено кнопок: {}", n)
    }

    /**
     * «Управление»: всё про кнопки в одном месте, по шагам.
     * 1) служба включена? 2) нажмите кнопку — увидите, что это и с какого устройства; 3) три строки: коротко / долго / дважды.
     */
    fun menu(a: Activity) {
        UiDialogs.screen { menu(a) }
        val on = LauncherAccessibilityService.inst != null
        val list = codes(a)
        val entries = ArrayList<MenuEntry>()
        val acts = ArrayList<() -> Unit>()
        fun add(e: MenuEntry, f: () -> Unit) { entries += e; acts += f }
        fun ic(icon: String, color: Int, t: String, sub: String?, danger: Boolean = false, f: () -> Unit) =
            add(MenuEntry(L.t(t), sub, danger = danger, icon = icon, iconColor = color), f)
        fun head(t: String) = add(MenuEntry(L.t(t), header = true)) {}
        if (!on) ic("⚠", 0xFFE53935.toInt(), "Включить службу лаунчера", L.t("без неё кнопки и курсор работают только на главном экране лаунчера"), danger = true) { openA11y(a) }
        head("Кнопки")
        ic("➕", C_NAV, "Настроить кнопку", L.t("нажмите её на пульте, клавиатуре или геймпаде — затем выберите действие")) { learnKey(a) }
        for (code in list) ic(keyIcon(code), 0x33FFFFFF, keyName(code), summary(a, code)) { keyMenu(a, code) }
        head("Готовые наборы")
        ic("📡", C_APP, "Под мой пульт", L.t("▦ — приложения, ☰ долго — Kino, ↩ долго — домой")) { preset(a) }
        ic("🎮", C_APP, "Геймпад как пульт", L.t("A — ОК, B — назад, X — пауза, Y — голос, Start — домой, Select — курсор, L1/R1 — перемотка")) { gamepadPreset(a) }
        head("Курсор-мышь")
        ic("🖱", C_NAV, "Показать курсор сейчас", L.t("стрелки — двигать, ОК — нажать (держать — долгое), край — прокрутка, «Назад» — выйти")) {
            val s = LauncherAccessibilityService.inst
            if (s == null) openA11y(a) else { UiDialogs.dismissCurrent(); Cursor.show(s) }
        }
        ic("🎯", C_NAV, "Кнопка для курсора", L.t("назначьте любой кнопке действие «курсор-мышь» (в наборе геймпада — Select)")) { learnKey(a) }
        ic("⚡", C_NAV, "Скорость курсора", Cursor.speedName(a)) {
            UiDialogs.pick(a, L.t("Скорость курсора"), listOf(L.t("медленно"), L.t("обычно"), L.t("быстро")), Cursor.speed(a) - 1) { i -> Cursor.setSpeed(a, i + 1) }
        }
        ic("⌨", C_NAV, "Мышь и клавиатура", L.t("USB/Bluetooth мышь работает сразу; кнопки клавиатуры и мыши настраиваются так же — «Настроить кнопку»")) { learnKey(a) }
        head("Голос")
        ic("🗣", C_APP, "Как говорить", L.t("«открой YouTube», «найди Интерстеллар», «настройки»")) { voiceHelp(a) }
        ic("🎙", C_APP, "Микрофон для голосового поиска", VoiceActivity.modeName(a)) { VoiceActivity.chooseMic(a) }
        ic("🩺", C_APP, "Проверка микрофона", L.t("почему голос не слышит — уровень звука, микрофоны, кнопка")) { a.startActivity(Intent(a, MicCheckActivity::class.java)) }
        if (list.isNotEmpty()) add(MenuEntry(L.t("Сбросить все кнопки"), L.t("все кнопки снова как на заводе"), danger = true, icon = "🗑", iconColor = 0xFFE53935.toInt())) {
            val keep = p(a).getInt("cursor_speed", 2)
            p(a).edit().clear().putBoolean("mig_mic", true).putInt("cursor_speed", keep).apply()
        }
        UiDialogs.menuEx(a, L.t("Управление: пульт, клавиатура, геймпад, мышь"), entries) { i -> acts[i]() }
    }

    private fun openA11y(a: Activity) {
        Toast.makeText(a, L.t("Найдите «Лаунчер» и включите. Служба только перехватывает кнопки и нажимает на экран по вашей команде; ничего не записывает и никуда не отправляет."), Toast.LENGTH_LONG).show()
        runCatching { a.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    private fun summary(c: Context, code: Int): String = listOf(
        L.t("коротко: ") + actName(c, short(c, code)),
        L.t("долго: ") + actName(c, long(c, code)),
        L.t("дважды: ") + actName(c, double(c, code))).joinToString(" · ")

    private fun learnKey(a: Activity) {
        if (LauncherAccessibilityService.inst == null) { openA11y(a); return }
        learn = { code -> UiDialogs.dismissCurrent(); if (!a.isFinishing) keyMenu(a, code) }
        UiDialogs.pick(a, L.t("Нажмите кнопку на пульте, клавиатуре или геймпаде…"), listOf(L.t("Отмена (ОК)")), -1) { learn = null }
    }

    private fun keyIcon(code: Int): String = when {
        KeyEvent.isGamepadButton(code) -> "🎮"
        code in MEDIA -> "⏯"
        code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE -> "🔊"
        code == KeyEvent.KEYCODE_BACK -> "↩"
        code == KeyEvent.KEYCODE_HOME -> "🏠"
        code == KeyEvent.KEYCODE_MENU -> "☰"
        code == KeyEvent.KEYCODE_SEARCH || code == KeyEvent.KEYCODE_VOICE_ASSIST || code == KeyEvent.KEYCODE_ASSIST -> "🎙"
        code == KeyEvent.KEYCODE_POWER -> "⏻"
        else -> "⌨"
    }

    private fun keyMenu(a: Activity, code: Int) {
        UiDialogs.screen { keyMenu(a, code) }
        val dev = learnDevice.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        val s = short(a, code); val l = long(a, code); val d = double(a, code)
        val entries = listOf(
            MenuEntry(L.t("Одно нажатие"), actName(a, s), icon = iconOf(s), iconColor = colorOf(s)),
            MenuEntry(L.t("Долгое нажатие"), actName(a, l), icon = iconOf(l), iconColor = colorOf(l)),
            MenuEntry(L.t("Двойное нажатие"), actName(a, d), icon = iconOf(d), iconColor = colorOf(d)),
            MenuEntry(L.t("Как было (убрать настройку)"), danger = true, icon = "↺", iconColor = 0x55FFFFFF))
        UiDialogs.menuEx(a, keyName(code) + dev, entries) { w ->
            when (w) {
                0 -> pickAction(a, keyName(code) + L.t(" — одно нажатие")) { v -> set(a, "s_$code", v) }
                1 -> pickAction(a, keyName(code) + L.t(" — долгое нажатие")) { v -> set(a, "l_$code", v) }
                2 -> pickAction(a, keyName(code) + L.t(" — двойное нажатие")) { v -> set(a, "d_$code", v) }
                else -> p(a).edit().remove("s_$code").remove("l_$code").remove("d_$code").apply()
            }
        }
    }

    /** Геймпад как пульт: кнопки — действия пульта (стрелки — крестовина или левый стик, их Android понимает сам). */
    private fun gamepadPreset(a: Activity) {
        val e = p(a).edit()
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_A}", "ok")
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_B}", "back")
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_X}", "play")
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_Y}", "voice")
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_START}", "home")
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_SELECT}", "cursor")
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_THUMBR}", "cursor")
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_L1}", "rew")
        e.putString("s_${KeyEvent.KEYCODE_BUTTON_R1}", "ff")
        e.putString("l_${KeyEvent.KEYCODE_BUTTON_START}", "apps")
        e.apply()
        Toast.makeText(a, L.t("Готово: A — ОК, B — назад, Select — курсор. Любую кнопку можно перенастроить"), Toast.LENGTH_LONG).show()
    }

    private fun set(c: Context, k: String, v: String) {
        val e = p(c).edit()
        if (v == "def") e.remove(k) else e.putString(k, v)
        e.apply()
    }

    private fun pickAction(a: Activity, title: String, done: (String) -> Unit) {
        val entries = ArrayList<MenuEntry>(); val ids = ArrayList<String?>()
        for ((g, list) in GROUPS) {
            entries += MenuEntry(L.t(g), header = true); ids += null
            for (id in list) { entries += MenuEntry(L.t(ACTIONS[id] ?: id), icon = ICONS[id], iconColor = groupColor(g)); ids += id }
        }
        UiDialogs.menuEx(a, title, entries) { i ->
            val id = ids[i] ?: return@menuEx
            if (id != "app") { done(id); return@menuEx }
            val pm = a.packageManager
            val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            val q2 = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = (pm.queryIntentActivities(q, 0) + pm.queryIntentActivities(q2, 0))
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }.filter { it.first != a.packageName }.sortedBy { it.second.lowercase() }
            UiDialogs.pick(a, L.t("Приложение"), apps.map { it.second }, -1) { k -> done("app:" + apps[k].first) }
        }
    }

    /** Типичный голосовой пульт: ▦ → все приложения, ☰ долго → Kino, ↩ долго → домой. Микрофон — системный (Google). */
    private fun preset(a: Activity) {
        val e = p(a).edit()
        // кнопку микрофона не трогаем: микрофон пульта включает только Google (система), не чужое приложение
        e.putString("s_${KeyEvent.KEYCODE_ALL_APPS}", "apps")
        e.putString("l_${KeyEvent.KEYCODE_MENU}", "kino")
        e.putString("l_${KeyEvent.KEYCODE_BACK}", "home")
        e.putString("l_${KeyEvent.KEYCODE_VOLUME_MUTE}", "play")
        e.apply()
        Toast.makeText(a, L.t("Готово. Если какая-то кнопка не сработала — «Настроить кнопку» и нажмите её"), Toast.LENGTH_LONG).show()
    }

    private fun voiceHelp(a: Activity) {
        UiDialogs.screen { voiceHelp(a) }
        UiDialogs.pick(a, L.t("Голосовой поиск"), listOf(
            L.t("«Открой YouTube» / «запусти Пульт» — приложение"),
            L.t("«Найди Интерстеллар» или просто название — поиск в Kino"),
            L.t("«Настройки», «домой», «все приложения»"),
            L.t("«Пауза», «тише», «громче», «без звука»"),
            L.t("Говорить в телефон: Пульт → «🎙 Команда для ТВ» (микрофон пульта ТВ слушает только Google)"),
            L.t("Проверить сейчас")
        ), -1) { i -> if (i == 5) a.startActivity(Intent(a, VoiceActivity::class.java)) }
    }
}
