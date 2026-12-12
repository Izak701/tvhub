package com.example.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Kino обновляется сам и просит нажать «Установить» в окне системы (только если в Лаунчере включено автообновление). */
class AutoInstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (Updater.silentOn(ctx)) LauncherAccessibilityService.allowAutoInstall(3 * 60_000L)
    }
}
