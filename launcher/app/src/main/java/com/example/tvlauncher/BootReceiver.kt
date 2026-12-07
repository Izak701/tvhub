package com.example.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** После включения устройства открывает лаунчер (если включён «Автозапуск лаунчера»). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        try {
            if (!c.getSharedPreferences("launcher", Context.MODE_PRIVATE).getBoolean("launcher_boot", true)) return
            val go = Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            c.startActivity(go)
        } catch (e: Throwable) {
        }
    }
}
