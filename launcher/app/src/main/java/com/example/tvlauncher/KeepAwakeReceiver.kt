package com.example.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Kino шлёт, пока видео идёт или грузится (и не на паузе): заставку не включать. */
class KeepAwakeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        LauncherAccessibilityService.inst?.keepAwake()
    }
}
