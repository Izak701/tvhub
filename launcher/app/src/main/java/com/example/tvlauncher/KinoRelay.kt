package com.example.tvlauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Kino в фоне получил видео с телефона, но сам открыть окно не может (Android запрещает фоновым
 * приложениям). Лаунчеру можно — у него служба спец. возможностей, — он и включает видео.
 */
class KinoRelay : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        @Suppress("DEPRECATION")
        val play = i.getParcelableExtra<Intent>("play") ?: return
        // открываем только окна самого Kino
        val pkg = play.component?.packageName ?: play.`package`
        if (pkg != KINO) return
        runCatching { c.startActivity(Intent(play).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    companion object {
        const val KINO = "com.kino.app"

        /** Разбудить Kino, чтобы он ждал видео с телефона (если в Kino включено «Работать в фоне»). */
        fun wakeKino(c: Context) {
            runCatching {
                c.sendBroadcast(Intent("com.kino.app.BACKGROUND").setPackage(KINO).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
            }
        }
    }
}
