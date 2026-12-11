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
        "saver" to "заставка",
        "app" to "открыть приложение…"
    )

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

    private var downCode = 0
    private var longDone = false
    private var longTask: Runnable? = null

    /** true — событие наше, системе не отдаём. */
    fun onKey(s: LauncherAccessibilityService, e: KeyEvent): Boolean {
        val code = e.keyCode
        learn?.let { cb ->
            if (code in LOCKED) return false
            if (e.action == KeyEvent.ACTION_UP) { learn = null; h.post { cb(code) } }
            return true
        }
        if (code in LOCKED) return false
        val sa = short(s, code)
        val la = long(s, code)
        if (sa == "def" && la == "def") return false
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
            if (!longDone) doAction(s, sa, code)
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
            a == "saver" -> if (ClockSaver.active(s)) ClockSaver.launch(s) else SpectrumSaver.launch(s)
            a.startsWith("app:") -> {
                val pkg = a.removePrefix("app:")
                (s.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: s.packageManager.getLaunchIntentForPackage(pkg))?.let { start(s, it) }
            }
        }
    }

    const val KINO = "com.kino.app"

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
        return if (n == 0) L.t("как на заводе") else L.f("настроено кнопок: {}", n)
    }

    fun menu(a: Activity) {
        UiDialogs.screen { menu(a) }
        val list = codes(a)
        val entries = ArrayList<MenuEntry>()
        val acts = ArrayList<() -> Unit>()
        entries += MenuEntry(L.t("Настроить кнопку"), L.t("нажмите её на пульте — увидите её имя")); acts += { learnKey(a) }
        entries += MenuEntry(L.t("Под мой пульт"), L.t("▦ — приложения, ☰ долго — Kino, ↩ долго — домой")); acts += { preset(a) }
        if (list.isNotEmpty()) entries += MenuEntry(L.t("Кнопки"), header = true).also { acts += {} }
        for (code in list) {
            entries += MenuEntry(keyName(code), L.t("коротко: ") + actName(a, short(a, code)) + " · " + L.t("долго: ") + actName(a, long(a, code)))
            acts += { keyMenu(a, code) }
        }
        entries += MenuEntry(L.t("Голос"), header = true).also { acts += {} }
        entries += MenuEntry(L.t("Как говорить"), L.t("«открой YouTube», «найди Интерстеллар», «настройки»")); acts += { voiceHelp(a) }
        entries += MenuEntry(L.t("Микрофон для голосового поиска"), VoiceActivity.modeName(a)); acts += { VoiceActivity.chooseMic(a) }
        entries += MenuEntry(L.t("Проверка микрофона"), L.t("почему голос не слышит — уровень звука, микрофоны, кнопка")); acts += { a.startActivity(Intent(a, MicCheckActivity::class.java)) }
        if (list.isNotEmpty()) { entries += MenuEntry(L.t("Сбросить все кнопки"), danger = true); acts += { p(a).edit().clear().apply() } }
        UiDialogs.menuEx(a, L.t("Кнопки пульта"), entries) { i -> acts[i]() }
    }

    private fun learnKey(a: Activity) {
        if (LauncherAccessibilityService.inst == null) {
            Toast.makeText(a, L.t("Включите службу лаунчера в «Специальных возможностях»"), Toast.LENGTH_LONG).show(); return
        }
        learn = { code -> UiDialogs.dismissCurrent(); if (!a.isFinishing) keyMenu(a, code) }
        UiDialogs.pick(a, L.t("Нажмите кнопку на пульте…"), listOf(L.t("Отмена (ОК)")), -1) { learn = null }
    }

    private fun keyMenu(a: Activity, code: Int) {
        UiDialogs.screen { keyMenu(a, code) }
        val items = listOf(
            L.t("Коротко: ") + actName(a, short(a, code)),
            L.t("Долго: ") + actName(a, long(a, code)),
            L.t("Как было (убрать)")
        )
        UiDialogs.pick(a, keyName(code) + " · " + code, items, -1) { w ->
            when (w) {
                0 -> pickAction(a, keyName(code) + L.t(" — коротко")) { v -> set(a, "s_$code", v) }
                1 -> pickAction(a, keyName(code) + L.t(" — долго")) { v -> set(a, "l_$code", v) }
                else -> p(a).edit().remove("s_$code").remove("l_$code").apply()
            }
        }
    }

    private fun set(c: Context, k: String, v: String) {
        val e = p(c).edit()
        if (v == "def") e.remove(k) else e.putString(k, v)
        e.apply()
    }

    private fun pickAction(a: Activity, title: String, done: (String) -> Unit) {
        val ids = ACTIONS.keys.toList()
        UiDialogs.pick(a, title, ids.map { L.t(ACTIONS[it]!!) }, -1) { i ->
            if (ids[i] != "app") { done(ids[i]); return@pick }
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
