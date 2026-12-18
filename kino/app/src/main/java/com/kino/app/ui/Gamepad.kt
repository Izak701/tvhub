package com.kino.app.ui

import android.app.Activity
import android.view.KeyEvent
import android.view.Window

/**
 * Геймпад во всём Kino — как пульт: A — ОК (в плеере пауза), B — назад, X — пауза/продолжить.
 * Крестовина и левый стик Android и так превращает в стрелки. Кнопки подменяются до того, как их увидит экран,
 * поэтому всё, что умеет ОК/«Назад» пульта, работает и с геймпада (и с лаунчером, который отдаёт эти кнопки Kino).
 */
object Gamepad {
    private val MAP = mapOf(
        KeyEvent.KEYCODE_BUTTON_A to KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_BUTTON_B to KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_BUTTON_X to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)

    fun translate(e: KeyEvent): KeyEvent {
        val to = MAP[e.keyCode] ?: return e
        return KeyEvent(e.downTime, e.eventTime, e.action, to, e.repeatCount, e.metaState, e.deviceId, e.scanCode, e.flags, e.source)
    }

    /** Подключить к экрану (из KinoApp для каждого Activity). */
    fun attach(a: Activity) {
        val w = a.window ?: return
        val orig = w.callback ?: return
        if (orig is Wrap) return
        w.callback = Wrap(orig)
    }

    private class Wrap(val orig: Window.Callback) : Window.Callback by orig {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = orig.dispatchKeyEvent(translate(event))
    }
}
