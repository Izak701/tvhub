package com.example.pult

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** После включения устройства (и после обновления приложения) сам запускает приём управления. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        try {
            val p = c.getSharedPreferences("pult", Context.MODE_PRIVATE)
            // по умолчанию выключено: на управляющем телефоне ничего не запускаем
            // включается само, когда на устройстве открыли «Принять управление»
            if (!p.getBoolean("recv_boot", false)) return
            ServerService.start(c)
        } catch (e: Throwable) {
        }
    }
}
