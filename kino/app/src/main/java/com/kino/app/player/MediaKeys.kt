package com.kino.app.player

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * Кнопки наушников и колонок.
 * Одна кнопка (гарнитура): 1 нажатие — пауза/продолжить, 2 — следующее, 3 — предыдущее.
 * Отдельные кнопки «Следующее/Предыдущее», «Вперёд/Назад» — как обычно.
 */
class MediaKeys(
    private val toggle: () -> Unit,
    private val play: () -> Unit,
    private val pause: () -> Unit,
    private val next: () -> Unit,
    private val prev: () -> Unit,
    private val seek: (Long) -> Unit
) {
    private val h = Handler(Looper.getMainLooper())
    private var taps = 0
    private val fire = Runnable {
        when (taps) {
            1 -> toggle()
            2 -> next()
            else -> prev()
        }
        taps = 0
    }

    /** @return true, если кнопка обработана. Вызывать для ACTION_DOWN. */
    fun handle(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return isMedia(e.keyCode)
        if (e.repeatCount > 0) return isMedia(e.keyCode)
        when (e.keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                taps++
                h.removeCallbacks(fire)
                if (taps >= 3) fire.run() else h.postDelayed(fire, 380)
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> play()
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> pause()
            KeyEvent.KEYCODE_MEDIA_NEXT -> next()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> prev()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> seek(30_000)
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> seek(-10_000)
            else -> return false
        }
        return true
    }

    companion object {
        fun isMedia(code: Int) = code == KeyEvent.KEYCODE_HEADSETHOOK || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PAUSE || code == KeyEvent.KEYCODE_MEDIA_STOP ||
            code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS ||
            code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND ||
            code == KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD || code == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD ||
            code == KeyEvent.KEYCODE_MEDIA_STEP_FORWARD || code == KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD
    }
}
