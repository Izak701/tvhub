package com.example.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** Пульт показывает игру с телефона и забирает геймпад. Просьба действует 5 секунд, Пульт её повторяет. */
class PadBusyReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Keys.padBusyUntil = if (i.getBooleanExtra("on", false)) SystemClock.uptimeMillis() + 5000 else 0L
    }
}
