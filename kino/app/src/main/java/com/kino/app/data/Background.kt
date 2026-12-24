package com.kino.app.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.kino.app.R

/**
 * Kino в фоне: на проекторе приложение тихо ждёт «Продолжить на другом устройстве» с телефона
 * и сразу включает видео. Запускается при включении устройства и при старте лаунчера.
 */
object Background {
    const val ACTION = "com.kino.app.BACKGROUND"
    private const val LAUNCHER = "com.example.tvlauncher"

    fun enabled(c: Context): Boolean = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        .getBoolean("bg_on", com.kino.app.ui.isTv(c))

    fun setEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("bg_on", on).apply()
        if (on) start(c) else c.stopService(Intent(c, Keeper::class.java))
    }

    fun start(c: Context) {
        if (!enabled(c)) return
        runCatching {
            val i = Intent(c, Keeper::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
    }

    /**
     * Включить видео, когда Kino не на экране. Android не даёт приложению в фоне открывать окна,
     * поэтому просим лаунчер (ему можно: у него служба спец. возможностей) или окно «поверх других».
     */
    fun launch(c: Context, i: Intent): Boolean {
        if (Build.VERSION.SDK_INT < 29 || android.provider.Settings.canDrawOverlays(c)) {
            if (runCatching { c.startActivity(i) }.isSuccess) return true
        }
        val viaLauncher = runCatching {
            c.sendBroadcast(Intent("$LAUNCHER.START_KINO").setPackage(LAUNCHER)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES).putExtra("play", i))
        }.isSuccess && runCatching { c.packageManager.getPackageInfo(LAUNCHER, 0) }.isSuccess
        return viaLauncher
    }

    /**
     * «Очистка» в лаунчере: закрыть Kino целиком. Приёмник живёт в процессе (не в манифесте), чтобы закрытый Kino не запускался ради этого.
     * Идёт скачивание — не трогаем, иначе файл оборвётся.
     */
    fun listenClose(c: Context) {
        androidx.core.content.ContextCompat.registerReceiver(c, object : BroadcastReceiver() {
            override fun onReceive(x: Context, i: Intent) {
                if (com.kino.app.player.DownloadService.running) return
                com.kino.app.player.PlaybackService.instance?.close()
                listOf(Keeper::class.java, com.kino.app.player.PlaybackService::class.java, com.kino.app.ht.HtSender::class.java, com.kino.app.ht.HtSpeaker::class.java)
                    .forEach { s -> runCatching { c.stopService(Intent(c, s)) } }
                // 1,5 с — дописать историю на диск
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 1500)
            }
        }, android.content.IntentFilter("com.kino.app.CLOSE"), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
    }

    /** Держит процесс и обмен по Wi‑Fi живыми. */
    class Keeper : Service() {
        override fun onBind(i: Intent?): IBinder? = null

        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26)
                nm.createNotificationChannel(NotificationChannel("bg", "Kino в фоне", NotificationManager.IMPORTANCE_MIN))
            val n = NotificationCompat.Builder(this, "bg")
                .setSmallIcon(R.drawable.ic_play)
                .setContentTitle("Kino ждёт видео")
                .setContentText("«Продолжить на другом устройстве» с телефона включит видео здесь")
                .setPriority(NotificationCompat.PRIORITY_MIN).setOngoing(true).build()
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) startForeground(78, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else startForeground(78, n)
            }
            if (!Background.enabled(this)) { stopSelf(); return START_NOT_STICKY }
            if (Sync.enabled(this)) Sync.start()
            return START_STICKY
        }
    }

    /** Включение устройства и сигнал от лаунчера. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = start(c)
    }
}
