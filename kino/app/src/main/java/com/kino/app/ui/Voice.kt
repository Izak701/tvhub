package com.kino.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Голосовой ввод прямо в Kino. Сначала — распознавание внутри приложения (речь уходит к нам, а не в Ассистента,
 * который сам открывал Google или обычный YouTube). Не вышло (нет звука, сервис занят) — запасной путь
 * через окно распознавания устройства с возвратом текста в Kino.
 */
object Voice {
    // какой микрофон: auto — телефон: встроенный, ТВ/приставка: по Wi‑Fi (телефон с Пультом); builtin; wifi
    const val AUTO = "auto"; const val BUILTIN = "builtin"; const val WIFI = "wifi"
    private val names = listOf(AUTO to "Авто (рекомендуется)", BUILTIN to "Встроенный / микрофон пульта", WIFI to "По Wi‑Fi — телефон с Пультом")
    private fun prefs(c: android.content.Context) = c.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    fun mode(c: android.content.Context): String = prefs(c).getString("voice_mic", null) ?: AUTO
    fun modeName(c: android.content.Context) = names.first { it.first == mode(c) }.second

    /** Выбор микрофона (первый голосовой поиск и «Настройки» → «Микрофон для голосового поиска»). */
    fun chooseMic(a: Activity, then: (() -> Unit)? = null) {
        val cur = names.indexOfFirst { it.first == mode(a) }.coerceAtLeast(0)
        var pick = cur
        MaterialAlertDialogBuilder(a).setTitle("Микрофон для голосового поиска")
            .setSingleChoiceItems(names.map { it.second }.toTypedArray(), cur) { _, w -> pick = w }
            .setPositiveButton("Готово") { _, _ -> prefs(a).edit().putString("voice_mic", names[pick].first).apply(); then?.invoke() }
            .setOnCancelListener { if (!prefs(a).contains("voice_mic")) { prefs(a).edit().putString("voice_mic", AUTO).apply(); then?.invoke() } }
            .show()
    }

    fun listen(a: Activity, prompt: String = "Говорите…", done: (String) -> Unit) {
        if (!prefs(a).contains("voice_mic")) { chooseMic(a) { listen(a, prompt, done) }; return }
        val wifi = when (mode(a)) { WIFI -> true; BUILTIN -> false; else -> isTv(a) }
        if (wifi) remote(a, prompt, done) else local(a, prompt, done)
    }

    /** По Wi‑Fi: телефон с Пультом распознаёт речь и присылает текст. Не нашёлся — встроенный микрофон. */
    private fun remote(a: Activity, prompt: String, done: (String) -> Unit) {
        val d = a.resources.displayMetrics.density
        val tv = TextView(a).apply { text = "📱 Ищу телефон…"; textSize = 20f; setPadding((24 * d).toInt(), (20 * d).toInt(), (24 * d).toInt(), (8 * d).toInt()) }
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        var ask: com.kino.app.data.VoiceAsk? = null
        var heard = ""          // последнее, что услышал телефон
        var finished = false
        lateinit var dlg: androidx.appcompat.app.AlertDialog
        fun accept(t: String) {
            if (finished) return
            finished = true; ui.removeCallbacksAndMessages(null); ask?.cancel()
            runCatching { dlg.dismiss() }
            if (!a.isFinishing && t.isNotBlank()) done(t.trim())
        }
        // фраза не меняется 2 секунды — считаем, что договорили (на случай, если телефон не завершил сам)
        val settle = Runnable { if (heard.isNotBlank()) accept(heard) }
        dlg = MaterialAlertDialogBuilder(a).setTitle(prompt).setView(tv)
            .setPositiveButton("Готово", null)
            .setNegativeButton("Отмена") { _, _ -> finished = true; ui.removeCallbacksAndMessages(null); ask?.cancel() }
            .setNeutralButton("Микрофон…") { _, _ -> finished = true; ui.removeCallbacksAndMessages(null); ask?.cancel(); chooseMic(a) }
            .setOnCancelListener { finished = true; ui.removeCallbacksAndMessages(null); ask?.cancel() }
            .show()
        val ok = dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
        ok?.isEnabled = false
        ok?.setOnClickListener { accept(heard) }
        ask = com.kino.app.data.VoiceAsk(a,
            onListening = { phone -> tv.text = "🎤 Говорите в телефон\n«$phone»" },
            onPartial = { t ->
                heard = t; tv.text = "🎤 $t"
                ok?.isEnabled = true; ok?.requestFocus()
                ui.removeCallbacks(settle); ui.postDelayed(settle, 2000)
            },
            onText = { t -> accept(t.ifBlank { heard }) },
            onFail = { why ->
                if (heard.isNotBlank()) accept(heard)   // что-то уже услышали — ищем это
                else if (!finished) {
                    finished = true; runCatching { dlg.dismiss() }
                    if (!a.isFinishing) {
                        android.widget.Toast.makeText(a, why, android.widget.Toast.LENGTH_LONG).show()
                        // телефона нет в сети — пробуем встроенный (микрофон пульта); «не расслышал» — не переключаем
                        if (why.startsWith("Телефон не найден")) local(a, prompt, done)
                    }
                }
            }).start()
    }

    private fun local(a: Activity, prompt: String, done: (String) -> Unit) {
        if (androidx.core.content.ContextCompat.checkSelfPermission(a, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            androidx.core.app.ActivityCompat.requestPermissions(a, arrayOf(Manifest.permission.RECORD_AUDIO), 77)
            android.widget.Toast.makeText(a, "Разрешите микрофон и нажмите ещё раз", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(a)) { fallback(a, prompt, done); return }
        val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(a) }.getOrNull() ?: run { fallback(a, prompt, done); return }
        val d = a.resources.displayMetrics.density
        val tv = TextView(a).apply { text = "🎤 $prompt"; textSize = 20f; setPadding((24 * d).toInt(), (20 * d).toInt(), (24 * d).toInt(), (8 * d).toInt()) }
        var finished = false
        val dlg = MaterialAlertDialogBuilder(a).setView(tv)
            .setNegativeButton("Отмена") { _, _ -> finished = true; runCatching { sr.cancel(); sr.destroy() } }
            .setOnCancelListener { finished = true; runCatching { sr.cancel(); sr.destroy() } }
            .show()
        fun end() { finished = true; runCatching { dlg.dismiss() }; a.window.decorView.post { runCatching { sr.destroy() } } }
        var heard = false
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { tv.text = "🎤 $prompt" }
            override fun onBeginningOfSpeech() { heard = true }
            override fun onRmsChanged(v: Float) { if (v > 2f) heard = true; tv.alpha = (0.6f + (v.coerceIn(0f, 10f) / 25f)) }
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { tv.text = "Распознаю…" }
            override fun onPartialResults(b: Bundle?) {
                b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { tv.text = "🎤 $it" }
            }
            override fun onEvent(t: Int, b: Bundle?) {}
            override fun onResults(b: Bundle?) {
                if (finished) return
                val r = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                end()
                if (!r.isNullOrBlank()) done(r) else android.widget.Toast.makeText(a, "Не расслышал — попробуйте ещё раз", android.widget.Toast.LENGTH_SHORT).show()
            }
            override fun onError(code: Int) {
                if (finished) return
                end()
                android.util.Log.w("KinoVoice", "recognizer error $code heard=$heard")
                when (code) {
                    // звук до нас не дошёл (микрофон пульта отдаёт голос только Ассистенту) или сервис не работает — запасной путь
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fallback(a, prompt, done)
                    SpeechRecognizer.ERROR_NO_MATCH -> if (heard) android.widget.Toast.makeText(a, "Не расслышал — попробуйте ещё раз", android.widget.Toast.LENGTH_SHORT).show() else fallback(a, prompt, done)
                    else -> fallback(a, prompt, done)
                }
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, a.packageName)
        runCatching { sr.startListening(i) }.onFailure { end(); fallback(a, prompt, done) }
    }

    /** Окно распознавания устройства; текст возвращается в Kino. */
    private fun fallback(a: Activity, prompt: String, done: (String) -> Unit) {
        val ca = a as? androidx.activity.ComponentActivity ?: return
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, a.packageName)
        val holder = arrayOfNulls<androidx.activity.result.ActivityResultLauncher<Intent>>(1)
        val launcher = ca.activityResultRegistry.register("voice" + System.nanoTime(),
            androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
            r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(done)
            holder[0]?.unregister()
        }
        holder[0] = launcher
        try { launcher.launch(i) } catch (e: Throwable) {
            launcher.unregister()
            android.widget.Toast.makeText(a, "Голосовой ввод на этом устройстве недоступен — скажите в приложении Пульт на телефоне", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
