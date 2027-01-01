package com.example.tvlauncher

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/** Кнопки гарнитуры, колонок и пульта. Одна кнопка: 1 нажатие — пауза, 2 — следующее, 3 — предыдущее. Как в остальных приложениях. */
class Headset(private val play: (Boolean?) -> Unit, private val go: (Int) -> Unit, private val seek: (Long) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var taps = 0
    private val fire = Runnable { val n = taps; taps = 0; if (n == 1) play(null) else go(if (n == 2) 1 else -1) }

    /** true — кнопка наша. */
    fun handle(e: KeyEvent): Boolean {
        val act: () -> Unit = when (e.keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> ({ taps++; main.removeCallbacks(fire); if (taps >= 3) fire.run() else main.postDelayed(fire, 380) })
            KeyEvent.KEYCODE_MEDIA_PLAY -> ({ play(true) })
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> ({ play(false) })
            KeyEvent.KEYCODE_MEDIA_NEXT -> ({ go(1) })
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> ({ go(-1) })
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> ({ seek(30_000) })
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> ({ seek(-10_000) })
            else -> return false
        }
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) act()
        return true
    }

    fun stop() = main.removeCallbacks(fire)
}
