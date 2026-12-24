package com.kino.app.ui

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.inspector.WindowInspector
import java.util.Collections
import java.util.WeakHashMap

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
        // экран потерял фокус — поверх него открылось меню или окно с вопросом: геймпад нужен и там
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            orig.onWindowFocusChanged(hasFocus)
            if (!hasFocus) ui.post { attachPopups() }
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private val done = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    /**
     * Диалоги и всплывающие меню — отдельные окна, [Wrap] экрана их кнопок не видит: стрелки работали, а «A» нет.
     * Кнопку, которую окно само не поняло, отдаём ему же как кнопку пульта. Android 10+ (раньше нет способа найти окна).
     */
    private fun attachPopups() {
        if (Build.VERSION.SDK_INT < 29) return
        runCatching {
            for (root in WindowInspector.getGlobalWindowViews()) {
                val type = (root.layoutParams as? WindowManager.LayoutParams)?.type
                if (type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION || !done.add(root)) continue
                root.addOnUnhandledKeyEventListener { v, e -> e.keyCode in MAP && v.dispatchKeyEvent(translate(e)) }
                // из одного меню открылось другое — экран при этом фокус не получал
                root.viewTreeObserver.addOnWindowFocusChangeListener { focused -> if (!focused) ui.post { attachPopups() } }
            }
        }
    }
}
