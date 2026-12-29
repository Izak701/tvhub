package com.kino.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * Заставка Kino: своё видео при запуске приложения (как приветствие).
 * Хранится только внутри Kino, на каждом устройстве своё: на телефоне можно вертикальное, на ТВ — горизонтальное.
 * ОК / любая кнопка пульта / тап — пропустить; досмотрел — Kino открывается сам.
 */
object Splash {
    private var shown = false

    fun file(c: Context) = File(File(c.filesDir, "splash").apply { mkdirs() }, "intro.mp4")
    private fun prefs(c: Context) = c.getSharedPreferences("splash", Context.MODE_PRIVATE)
    fun exists(c: Context) = file(c).let { it.exists() && it.length() > 1024 }
    fun enabled(c: Context) = prefs(c).getBoolean("on", true)
    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("on", on).apply()

    /** Вызывается из окон запуска Kino: один раз за запуск приложения. */
    fun maybeShow(a: Activity, savedInstanceState: Bundle?) {
        val i = a.intent
        val launch = i?.action == Intent.ACTION_MAIN || i?.getBooleanExtra("splash", false) == true
        if (shown || savedInstanceState != null || !launch) return
        shown = true
        if (com.kino.app.SafeMode.on || !exists(a) || !enabled(a)) return
        runCatching {
            a.startActivity(Intent(a, SplashActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
            a.overridePendingTransition(0, 0)
        }
    }

    /** «Сделать заставкой Kino»: копируем видео к себе. */
    fun set(act: Activity, uri: String, referer: String) {
        Toast.makeText(act, "Готовлю заставку…", Toast.LENGTH_SHORT).show()
        val app = act.applicationContext
        Thread {
            val r = runCatching { com.kino.app.player.VideoWallpaper.copy(app, uri, referer, file(app)) }
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                val e = r.exceptionOrNull()
                if (e != null) Toast.makeText(act, "Не удалось: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                else {
                    setEnabled(app, true)
                    Toast.makeText(act, "Заставка готова — покажется при следующем запуске Kino", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    fun remove(c: Context) { file(c).delete() }
}

class SplashActivity : Activity() {
    private var mp: MediaPlayer? = null
    private var tv: TextureView? = null
    private var vw = 0
    private var vh = 0
    private var done = false
    private var downKey = -1
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val t = TextureView(this)
        root.addView(t, FrameLayout.LayoutParams(-1, -1))
        // тихая подсказка внизу
        val hint = TextView(this).apply {
            text = if (isTv(this@SplashActivity)) "ОК — пропустить" else "Нажмите, чтобы пропустить"
            setTextColor(0x88FFFFFF.toInt()); textSize = 13f; alpha = 0f
        }
        root.addView(hint, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.END).apply {
            val m = (20 * resources.displayMetrics.density).toInt(); setMargins(m, m, m, m)
        })
        hint.animate().alpha(1f).setStartDelay(900).setDuration(500).start()
        setContentView(root)
        tv = t
        t.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
        t.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, hh: Int) = start(Surface(st))
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, hh: Int) = fit()
            // картинку отпускаем сами — после того, как плеер закрылся в фоне (иначе он пишет в уже удалённую)
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { release { st.release() }; return false }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        h.postDelayed({ finishSplash() }, 60_000) // страховка
    }

    private fun start(s: Surface) {
        val f = Splash.file(this)
        mp = runCatching {
            MediaPlayer().apply {
                setSurface(s)
                setDataSource(f.absolutePath)
                setOnVideoSizeChangedListener { _, w, hh -> vw = w; vh = hh; fit() }
                setOnPreparedListener { if (!done) runCatching { it.start() } }
                setOnCompletionListener { finishSplash() }
                setOnErrorListener { _, _, _ -> finishSplash(); true }
                prepareAsync()
            }
        }.getOrNull()
        if (mp == null) finishSplash()
    }

    /** Кадр на весь экран без полос (лишнее срезается по краям). */
    private fun fit() {
        val t = tv ?: return
        val w = t.width.toFloat(); val hh = t.height.toFloat()
        if (w <= 0 || hh <= 0 || vw <= 0 || vh <= 0) return
        val s = maxOf(w / vw, hh / vh)
        t.setTransform(Matrix().apply { setScale(vw * s / w, vh * s / hh, w / 2, hh / 2) })
    }

    // Пропуск — по отпусканию кнопки, чтобы ОК не «нажал» ничего в Kino под заставкой
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) downKey = e.keyCode
        else if (e.action == KeyEvent.ACTION_UP && e.keyCode == downKey) finishSplash()
        return true
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) finishSplash()
        return true
    }

    override fun onPause() {
        super.onPause()
        if (!done) finishSplash() // ушли из приложения — заставку не держим
    }

    private fun finishSplash() {
        if (done) return
        done = true
        h.removeCallbacksAndMessages(null)
        release()
        finish()
        overridePendingTransition(0, android.R.anim.fade_out)
    }

    /**
     * Закрыть плеер в фоне: на слабых проекторах (HA109) pause()/release() ждут декодер по несколько секунд —
     * на главном потоке экран зависал при пропуске заставки.
     */
    private fun release(then: () -> Unit = {}) {
        val m = mp; mp = null
        m?.setOnPreparedListener(null); m?.setOnCompletionListener(null); m?.setOnErrorListener(null); m?.setOnVideoSizeChangedListener(null)
        closer.execute { if (m != null) runCatching { m.setVolume(0f, 0f); m.release() }; runCatching(then) }
    }

    private companion object {
        /** Одна очередь: сначала закрывается плеер, потом — его картинка. */
        val closer: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "splash-close").apply { isDaemon = true } }
    }

    override fun onDestroy() {
        release()
        h.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
