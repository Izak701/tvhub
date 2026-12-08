package com.example.tvlauncher

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

/**
 * «Проверка микрофона»: почему голосовой поиск не слышит. Показывает, какие микрофоны видит система,
 * какое распознавание речи установлено, доходит ли звук (полоска уровня) и какой код у кнопки микрофона.
 * Сфотографируйте экран — по нему видно, что чинить.
 */
class MicCheckActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var report: TextView
    private lateinit var level: ProgressBar
    private lateinit var levelText: TextView
    private val keys = LinkedHashSet<String>()
    @Volatile private var running = false
    private var peak = 0
    private var rec: Thread? = null
    private var sysResult = "не проверялось"

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF121216.toInt())
            setPadding(dp(32f), dp(24f), dp(32f), dp(24f))
        }
        root.addView(TextView(this).apply {
            text = L.t("Проверка микрофона"); textSize = 24f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = L.t("Зажмите кнопку микрофона на пульте и говорите. Полоска должна прыгать. Потом сфотографируйте экран.")
            textSize = 15f; setTextColor(0xFFCCCCCC.toInt()); setPadding(0, dp(6f), 0, dp(12f))
        })
        level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(level, LinearLayout.LayoutParams(-1, dp(18f)))
        levelText = TextView(this).apply { textSize = 14f; setTextColor(Color.WHITE); setPadding(0, dp(4f), 0, dp(10f)) }
        root.addView(levelText)
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f)); isFocusable = true; isClickable = true
            val bg = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(0x33FFFFFF) }
            background = bg
            setOnFocusChangeListener { _, f -> bg.setColor(if (f) Theme.accent else 0x33FFFFFF) }
            setOnClickListener { f() }
            btns.addView(this, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10f) })
        }
        btn(L.t("Слушать снова")) { startRecord() }
        btn(L.t("Проверить распознавание Google")) { sysTest() }
        btn(L.t("Закрыть")) { finish() }
        root.addView(btns)
        report = TextView(this).apply { textSize = 14f; setTextColor(0xFFE0E0E0.toInt()); setPadding(0, dp(14f), 0, 0); typeface = Typeface.MONOSPACE }
        root.addView(ScrollView(this).apply { addView(report) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        btns.getChildAt(0)?.requestFocus()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        else startRecord()
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startRecord(); render()
    }

    private fun typeName(t: Int): String = when (t) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "встроенный микрофон"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth (гарнитура)"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB-микрофон (донгл пульта?)"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-гарнитура"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "проводная гарнитура"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "служебный (remote submix)"
        AudioDeviceInfo.TYPE_TELEPHONY -> "телефония"
        AudioDeviceInfo.TYPE_FM_TUNER -> "FM"
        AudioDeviceInfo.TYPE_TV_TUNER -> "ТВ-тюнер"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_IP -> "по сети (IP)"
        AudioDeviceInfo.TYPE_BUS -> "шина (BUS)"
        26 -> "Bluetooth LE (гарнитура)"
        else -> "тип $t"
    }

    private fun render() {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val ins = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val sb = StringBuilder()
        sb.append(L.t("Устройство: ")).append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
            .append(" · Android ").append(android.os.Build.VERSION.RELEASE).append('\n')
        sb.append(L.t("Разрешение на микрофон: ")).append(if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "да" else "НЕТ").append("\n\n")
        sb.append(L.t("Микрофоны, которые видит система:")).append('\n')
        if (ins.isEmpty()) sb.append("  — ни одного\n")
        ins.forEach { d -> sb.append("  • ").append(typeName(d.type)).append(" — ").append(d.productName).append(" (id ").append(d.id).append(")\n") }
        sb.append('\n').append(L.t("Распознавание речи: ")).append(if (SpeechRecognizer.isRecognitionAvailable(this)) "есть" else "НЕТ").append('\n')
        val who = packageManager.queryIntentActivities(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0).joinToString { it.activityInfo.packageName }
        sb.append(L.t("  окно «Скажите»: ")).append(who.ifBlank { "нет" }).append('\n')
        sb.append(L.t("  результат проверки: ")).append(sysResult).append("\n\n")
        sb.append(L.t("Кнопки, нажатые здесь: ")).append(if (keys.isEmpty()) "пока ни одной" else keys.joinToString()).append('\n')
        sb.append(L.t("Пик громкости: ")).append(peak).append(" / 100\n")
        report.text = sb.toString()
    }

    private fun startRecord() {
        if (running) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { levelText.text = L.t("Нет разрешения на микрофон"); return }
        running = true; peak = 0
        rec = Thread {
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(2048)
            val r = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2) }.getOrNull()
            if (r == null || r.state != AudioRecord.STATE_INITIALIZED) {
                h.post { levelText.text = L.t("Не удалось открыть микрофон (занят или его нет)"); running = false }
                return@Thread
            }
            val buf = ShortArray(min)
            val end = System.currentTimeMillis() + 20_000
            try {
                r.startRecording()
                val dev = runCatching { r.routedDevice?.let { typeName(it.type) + " — " + it.productName } }.getOrNull() ?: "?"
                while (running && System.currentTimeMillis() < end) {
                    val n = r.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    var m = 0
                    for (i in 0 until n) { val v = abs(buf[i].toInt()); if (v > m) m = v }
                    val lv = (m * 100 / 32767).coerceIn(0, 100)
                    if (lv > peak) peak = lv
                    h.post {
                        level.progress = lv
                        levelText.text = L.t("Слушаю: ") + dev + " · " + L.t("уровень ") + lv + " · " + L.t("пик ") + peak +
                            if (peak < 3) "  — " + L.t("тишина: звук не доходит") else ""
                    }
                }
            } finally {
                runCatching { r.stop() }; r.release()
                running = false
                h.post { levelText.text = levelText.text.toString() + "  · " + L.t("готово"); render() }
            }
        }.also { it.start() }
    }

    private fun sysTest() {
        running = false
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
        try { @Suppress("DEPRECATION") startActivityForResult(i, 2) } catch (e: Throwable) { sysResult = "окна нет (${e.javaClass.simpleName})"; render() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val t = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        sysResult = if (t != null) "услышал «$t»" else "ничего (код $resultCode)"
        render()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val c = event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && c !in setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BACK)) {
            keys += KeyEvent.keyCodeToString(c).removePrefix("KEYCODE_") + " ($c)"
            if (!running) startRecord()
            render()
        }
        if (c == KeyEvent.KEYCODE_SEARCH || c == KeyEvent.KEYCODE_VOICE_ASSIST || c == KeyEvent.KEYCODE_ASSIST) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() { running = false; super.onDestroy() }
}
