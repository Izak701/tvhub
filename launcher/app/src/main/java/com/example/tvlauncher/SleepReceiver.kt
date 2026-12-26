package com.example.tvlauncher

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent

/** Срабатывает по таймеру сна: ставит воспроизведение на паузу и выключает экран. */
class SleepReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
            .edit().remove("sleep_end").apply()

        // 1. пауза музыки и видео
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val t = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        } catch (e: Throwable) {
        }

        // 2. экран: полностью, если есть права администратора
        try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (dpm.isAdminActive(ComponentName(context, AdminReceiver::class.java))) {
                Power.stayAwake(context)
                dpm.lockNow()
                return
            }
        } catch (e: Throwable) {
        }

        // иначе открываем лаунчер с чёрным экраном
        try {
            val i = Intent(context, MainActivity::class.java)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            i.putExtra("sleep", true)
            context.startActivity(i)
        } catch (e: Throwable) {
        }
    }
}
