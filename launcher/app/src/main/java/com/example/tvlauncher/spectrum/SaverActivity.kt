package com.example.tvlauncher.spectrum

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Заставка: эффект «Спектра» поверх любого приложения.
 * Включается после простоя. Любая кнопка или касание — закрыть, под ней остаётся прежнее приложение.
 * Extra "mode": номер эффекта (0…7), -1 — последний выбранный в «Спектре».
 */
class SaverActivity : Activity() {
    private lateinit var cfg: Cfg
    private lateinit var engine: AudioEngine
    private var startedAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cfg = Cfg(this)
        if (!cfg.hasSource() && !packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) cfg.source = 2
        cfg.previewMode(intent.getIntExtra("mode", -1))
        engine = AudioEngine(this, cfg) { }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(VisualizerView(this, cfg) { engine.analyzer }, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        startedAt = System.currentTimeMillis()
    }

    override fun onResume() {
        super.onResume()
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val micOk = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (cfg.source == 2 || micOk) engine.start()
    }

    override fun onPause() {
        engine.stop()
        super.onPause()
        if (!isFinishing) finish() // ушли с заставки — она больше не нужна
    }

    // первые полсекунды не реагируем: нажатие, на котором лаунчер мог её запустить, не должно её сразу закрыть
    private fun ready() = System.currentTimeMillis() - startedAt > 600

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP && ready()) close()
        return true // кнопка только закрывает заставку и дальше не идёт
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_UP && ready()) close()
        return true
    }

    private fun close() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, android.R.anim.fade_out)
    }
}
