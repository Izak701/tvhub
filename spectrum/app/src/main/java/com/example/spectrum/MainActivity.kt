package com.example.spectrum

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class MainActivity : Activity() {

    private lateinit var cfg: Cfg
    private lateinit var engine: AudioEngine
    private val led by lazy { LedLink(cfg) { engine.analyzer } }
    private lateinit var vis: VisualizerView
    private lateinit var panel: SettingsPanel
    private lateinit var root: FrameLayout
    private lateinit var label: TextView
    private lateinit var message: LinearLayout
    private lateinit var messageText: TextView
    private var resumed = false

    private val d get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        CrashLog.offer(this)
        WhatsNew.check(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        cfg = Cfg(this)
        // нет микрофона (проектор, приставка) — по умолчанию слушаем телефон по Wi‑Fi
        if (!cfg.hasSource() && !packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) { cfg.source = 2; cfg.save() }
        applyOrientation()
        engine = AudioEngine(this, cfg) { msg ->
            runOnUiThread { showMessage(msg, "Открыть настройки") { message.visibility = View.GONE; showPanel(true) } }
        }
        engine.status = { st -> runOnUiThread { flashLabel(st) } }

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        vis = VisualizerView(this, cfg) { engine.analyzer }
        root.addView(vis, FrameLayout.LayoutParams(-1, -1))


        label = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; alpha = 0f
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = GradientDrawable().apply { setColor(Color.parseColor("#99000000")); cornerRadius = dp(20).toFloat() }
        }
        root.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(24) })

        messageText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER }
        message = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            setPadding(dp(24), dp(20), dp(24), dp(20))
            background = GradientDrawable().apply { setColor(Color.parseColor("#E6121218")); cornerRadius = dp(18).toFloat() }
            addView(messageText)
        }
        root.addView(message, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply { leftMargin = dp(24); rightMargin = dp(24) })

        panel = SettingsPanel(this, cfg, onAudioChange = { restartAudio() }, onClose = { showPanel(false) }, extra = object : SettingsPanel.Extra {
            override fun audioInfo() = engine.description.ifBlank { "Источник не запущен" }
            override fun checkUpdates() = Updater.check(this@MainActivity, manual = true)
            override fun version() = Updater.versionName(this@MainActivity)
            override fun applyOrientation() = this@MainActivity.applyOrientation()
            override fun setShare(on: Boolean) = this@MainActivity.setShare(on)
            override fun setLed(on: Boolean) { if (on) led.start() else led.stop() }
            override fun ledInfo() = "Порт UDP ${LedLink.PORT} · отправлено кадров: ${led.sent}"
            override fun shareInfo(): String {
                val ips = localIps().joinToString(", ").ifBlank { "нет сети" }
                val err = MicShareService.error
                return "IP этого телефона: $ips\nСлушают устройств: ${MicShareService.listeners}" + (err?.let { "\n$it" } ?: "")
            }
        })
        panel.visibility = View.GONE
        root.addView(panel)
        layoutPanel()

        setContentView(root)

        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { showPanel(!panel.visible()); return true }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val dx = e2.x - (e1?.x ?: e2.x)
                if (abs(vx) > abs(vy) && abs(dx) > dp(60)) { switchMode(if (dx < 0) 1 else -1); return true }
                return false
            }
        })
        vis.setOnTouchListener { _, ev -> gd.onTouchEvent(ev) }
        if (cfg.autoUpdate) Updater.autoCheck(this)
    }

    private fun isTv() = !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) ||
        packageManager.hasSystemFeature("android.software.leanback")

    fun applyOrientation() {
        requestedOrientation = when (cfg.orientation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
    }

    // ---------------- звук ----------------

    private fun hasMic() = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startAudio() {
        // звук по Wi‑Fi микрофон этого устройства не использует
        if (cfg.source != 2 && !hasMic()) {
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        message.visibility = View.GONE
        engine.start()
    }

    private fun restartAudio() {
        engine.stop()
        if (resumed) startAudio()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 2) {
            if (pendingShare && hasMic()) { pendingShare = false; setShare(true); panel.build() }
            else if (!hasMic()) showMessage("Без доступа к микрофону раздавать звук нельзя.")
            return
        }
        if (requestCode != 1) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startAudio()
        else showMessage("Нужен доступ к микрофону, чтобы слышать звук.", "Открыть настройки") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun showMessage(text: String, button: String? = null, action: (() -> Unit)? = null) {
        messageText.text = text
        while (message.childCount > 1) message.removeViewAt(1)
        if (button != null && action != null) {
            message.addView(TextView(this).apply {
                this.text = button; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
                setPadding(dp(18), dp(10), dp(18), dp(10))
                background = GradientDrawable().apply { setColor(Family.accent(this@MainActivity)); cornerRadius = dp(14).toFloat() }
                isFocusable = true; isClickable = true
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14); gravity = Gravity.CENTER })
        }
        message.visibility = View.VISIBLE
        message.postDelayed({ if (button == null) message.visibility = View.GONE }, 6000)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        hideSystemUi()
        startAudio()
        if (cfg.ledOn) led.start()
    }

    override fun onPause() {
        resumed = false
        led.stop()
        engine.stop()
        cfg.save()
        CloudLite.autoUpload(this)
        super.onPause()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        CloudLite.onResult(this, requestCode, resultCode, data)
    }

    // ---------------- раздача микрофона ----------------

    private var pendingShare = false

    fun setShare(on: Boolean) {
        if (!on) { MicShareService.stop(this); restartAudio(); return }
        val need = ArrayList<String>()
        if (!hasMic()) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty() && Build.VERSION.SDK_INT >= 23) { pendingShare = true; requestPermissions(need.toTypedArray(), 2); return }
        engine.stop() // микрофон переходит к службе
        MicShareService.start(this)
        message.postDelayed({ restartAudio() }, 400)
    }

    private fun localIps(): List<String> = runCatching {
        java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())
            .filter { it.isUp && !it.isLoopback }
            .flatMap { java.util.Collections.list(it.inetAddresses) }
            .filterIsInstance<java.net.Inet4Address>()
            .map { it.hostAddress ?: "" }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    // ---------------- интерфейс ----------------

    private fun flashLabel(text: String) {
        label.text = text
        label.animate().cancel()
        label.alpha = 1f
        label.animate().alpha(0f).setStartDelay(2200).setDuration(600).start()
    }


    private fun switchMode(delta: Int) {
        val n = Modes.NAMES.size
        cfg.selectMode(((cfg.mode + delta) % n + n) % n)
        label.text = Modes.NAMES[cfg.mode]
        label.animate().cancel()
        label.alpha = 1f
        label.animate().alpha(0f).setStartDelay(900).setDuration(500).start()
        if (panel.visible()) panel.build()
    }

    private fun showPanel(show: Boolean) {
        if (show == panel.visible()) return
        if (show) {
            panel.build()
            panel.visibility = View.VISIBLE
            panel.alpha = 0f
            panel.animate().alpha(1f).setDuration(180).start()
            panel.focusFirst()
        } else {
            panel.animate().alpha(0f).setDuration(150).withEndAction { panel.visibility = View.GONE }.start()
            cfg.save()
        }
    }


    /** Альбомная — панель справа, портретная — снизу. */
    private fun layoutPanel() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val lp = if (land) {
            val wpx = minOf(dp(420), (resources.displayMetrics.widthPixels * 0.5f).toInt())
            FrameLayout.LayoutParams(wpx, -1, Gravity.END).apply { setMargins(0, dp(12), dp(12), dp(12)) }
        } else {
            FrameLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.6f).toInt(), Gravity.BOTTOM)
                .apply { setMargins(dp(8), 0, dp(8), dp(8)) }
        }
        panel.layoutParams = lp
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layoutPanel()
        hideSystemUi()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!panel.visible()) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { switchMode(-1); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT -> { switchMode(1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (message.visibility == View.VISIBLE && message.childCount > 1) return super.onKeyDown(keyCode, event)
                    showPanel(true); return true
                }
            }
        } else if (keyCode == KeyEvent.KEYCODE_MENU) { showPanel(false); return true }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (panel.visible()) showPanel(false) else super.onBackPressed()
    }
}
