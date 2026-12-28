package com.example.tvlauncher

import android.app.Activity
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.KeyEvent
import android.widget.Toast

/**
 * Голосовой поиск с кнопки микрофона: системное распознавание речи (микрофон пульта),
 * дальше — открыть приложение, искать в Kino или простая команда.
 */
class VoiceActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        // готовая команда (голос с телефона через Пульт) — без распознавания
        intent.getStringExtra("text")?.takeIf { it.isNotBlank() }?.let { handle(it); finish(); return }
        if (!prefs(this).contains("voice_mic")) { chooseMic(this, first = true) { start() }; return }
        start()
    }

    private fun start() {
        val wifi = when (mode(this)) { WIFI -> true; BUILTIN -> false; else -> isTvDevice(this) }
        if (wifi) remote() else local()
    }

    /** По Wi‑Fi: телефон с Пультом распознаёт речь и присылает текст. Телефона нет — встроенный микрофон (пульт). */
    private fun remote() {
        val d = resources.displayMetrics.density
        val tv = android.widget.TextView(this).apply {
            text = L.t("📱 Ищу телефон…"); textSize = 22f; setTextColor(0xFFFFFFFF.toInt())
            setPadding((28 * d).toInt(), (24 * d).toInt(), (28 * d).toInt(), (12 * d).toInt())
        }
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        var ask: VoiceAsk? = null
        var heard = ""
        var done = false
        val dlg = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(L.t("Скажите: «открой YouTube» или название фильма")).setView(tv)
            .setPositiveButton(L.t("Готово"), null)
            .setNegativeButton(L.t("Отмена"), null)
            .setNeutralButton(L.t("Микрофон…"), null)
            .create()
        fun accept(t: String) {
            if (done) return
            done = true; ui.removeCallbacksAndMessages(null); ask?.cancel()
            runCatching { dlg.dismiss() }
            if (t.isNotBlank()) handle(t.trim())
            finish()
        }
        val settle = Runnable { if (heard.isNotBlank()) accept(heard) }
        dlg.setOnDismissListener { if (!done) { done = true; ui.removeCallbacksAndMessages(null); ask?.cancel(); finish() } }
        dlg.show()
        val ok = dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        ok?.isEnabled = false
        ok?.setOnClickListener { accept(heard) }
        dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            done = true; ui.removeCallbacksAndMessages(null); ask?.cancel(); dlg.dismiss(); chooseMic(this) { start() }
        }
        ask = VoiceAsk(this,
            onListening = { phone -> tv.text = L.t("🎤 Говорите в телефон") + "\n«$phone»" },
            onPartial = { t ->
                heard = t; tv.text = "🎤 $t"
                ok?.isEnabled = true; ok?.requestFocus()
                ui.removeCallbacks(settle); ui.postDelayed(settle, 2000)
            },
            onText = { t -> accept(t.ifBlank { heard }) },
            onFail = { why ->
                if (heard.isNotBlank()) accept(heard)
                else if (!done) {
                    done = true; runCatching { dlg.dismiss() }
                    Toast.makeText(this, L.t(why), Toast.LENGTH_LONG).show()
                    if (why.startsWith("Телефон не найден")) local() else finish()
                }
            }).start()
    }

    private fun local() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, L.t("Скажите: «открой YouTube» или название фильма"))
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, 1)
        } catch (e: Throwable) {
            Toast.makeText(this, L.t("Нет распознавания речи. Установите «Google» или «Яндекс» из магазина приложений"), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    companion object {
        const val AUTO = "auto"; const val BUILTIN = "builtin"; const val WIFI = "wifi"
        private val modes = listOf(AUTO, BUILTIN, WIFI)
        private fun names() = listOf(L.t("Авто (рекомендуется)"), L.t("Встроенный / микрофон пульта"), L.t("По Wi‑Fi — телефон с Пультом"))
        private fun prefs(c: android.content.Context) = c.getSharedPreferences("voice", android.content.Context.MODE_PRIVATE)
        fun mode(c: android.content.Context): String = prefs(c).getString("voice_mic", null) ?: AUTO
        fun modeName(c: android.content.Context): String = names()[modes.indexOf(mode(c)).coerceAtLeast(0)]

        /** ТВ/приставка/проектор (для «Авто»): Wi‑Fi; телефон — встроенный. */
        fun isTvDevice(c: android.content.Context): Boolean {
            val um = c.getSystemService(android.content.Context.UI_MODE_SERVICE) as android.app.UiModeManager
            return um.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
                !c.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
        }

        /** Выбор микрофона: при первом голосовом поиске и в «Кнопки пульта» → «Голос». */
        fun chooseMic(a: Activity, first: Boolean = false, then: () -> Unit = {}) {
            val cur = modes.indexOf(mode(a)).coerceAtLeast(0)
            var picked = false
            val dlg = android.app.AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(L.t("Микрофон для голосового поиска"))
                .setSingleChoiceItems(names().toTypedArray(), cur) { d, w ->
                    picked = true; prefs(a).edit().putString("voice_mic", modes[w]).apply(); d.dismiss(); then()
                }.create()
            dlg.setOnDismissListener {
                if (picked) return@setOnDismissListener
                if (first) { prefs(a).edit().putString("voice_mic", AUTO).apply(); then() }
                else if (a is VoiceActivity) a.finish()
            }
            dlg.show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (resultCode == RESULT_OK && text.isNotEmpty()) handle(text)
        else Toast.makeText(this, L.t("Не расслышал. Держите кнопку микрофона, пока говорите"), Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun handle(raw: String) {
        val t = raw.lowercase().replace('ё', 'е').trim(' ', '.', '!', '?')
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        fun media(code: Int) {
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        }
        fun home(extra: String? = null) = startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (extra != null) putExtra("keys_action", extra) })

        when (t) {
            "домой", "главная", "на главную", "главный экран" -> return home()
            "настройки", "открой настройки" -> return run { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            "найди телефон", "найти телефон", "где телефон", "где мой телефон" -> return sendBroadcast(Intent("com.example.pult.FIND_PHONE").setPackage("com.example.pult").addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
            "все приложения", "приложения" -> return home("apps")
            "пауза", "стоп", "продолжи", "играй", "дальше" -> return media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "громче" -> return am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "тише" -> return am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "без звука", "выключи звук", "включи звук" -> return am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            "следующая серия", "следующая", "вперед" -> return media(KeyEvent.KEYCODE_MEDIA_NEXT)
            "предыдущая серия", "предыдущая", "назад" -> return media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        val open = Regex("^(открой|запусти|включи приложение|покажи)\\s+(.+)$").find(t)?.groupValues?.get(2)
        if (open != null && openApp(open)) return
        val q = Regex("^(найди|найти|поиск|ищи|включи|покажи|смотреть|хочу посмотреть)\\s+(.+)$").find(t)?.groupValues?.get(2) ?: open ?: t
        // название приложения без «открой» тоже открывает его
        if (open == null && openApp(q, exact = true)) return
        Keys.kinoSearch(this, q)
    }

    /** Ищем приложение по названию (транслит «ютуб» → YouTube и т.п. — по известным словам). */
    private fun openApp(name: String, exact: Boolean = false): Boolean {
        val alias = mapOf("ютуб" to "youtube", "ютюб" to "youtube", "кино" to "kino", "пульт" to "пульт",
            "спектр" to "спектр", "передача" to "передача", "нетфликс" to "netflix", "кинопоиск" to "кинопоиск",
            "вк видео" to "vk видео", "телеграм" to "telegram", "браузер" to "browser")
        val n = alias[name] ?: name
        val pm = packageManager
        val all = (pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0) +
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0))
            .distinctBy { it.activityInfo.packageName }
        val hit = all.firstOrNull { it.loadLabel(pm).toString().lowercase() == n }
            ?: if (exact) null else all.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(n) }
        val pkg = hit?.activityInfo?.packageName ?: return false
        val i = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: return false
        return runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
}
