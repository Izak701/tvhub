package com.example.tvlauncher.spectrum

import com.example.tvlauncher.MicSender
import com.example.tvlauncher.RemoteMic
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Раздача микрофона этого устройства по Wi‑Fi (телефон рядом с колонкой → проектор/ТВ).
 * Работает в фоне и при выключенном экране; остановить — из шторки или в настройках.
 */
class MicShareService : Service() {

    private var sender: MicSender? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        createChannel()
        val n = notif(0)
        if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(ID, n)
        if (sender == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spectrum:mic").apply { setReferenceCounted(false); acquire() }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "spectrum:mic").apply { setReferenceCounted(false); acquire() }
            sender = MicSender(this, onStatus = { count, err ->
                listeners = count; error = err
                runCatching { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, notif(count, err)) }
            }, onLocal = { buf, cnt, rate -> local?.invoke(buf, cnt, rate) },
                allow = { pkg -> MicAccess.isAllowed(this, pkg) }).apply {
                micType = Cfg(this@MicShareService).micType
                start()
            }
            running = true
            instance = this
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false; listeners = 0; instance = null
        sender?.stop(); sender = null
        runCatching { wake?.release() }; runCatching { wifi?.release() }
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL, "Микрофон по Wi‑Fi", NotificationManager.IMPORTANCE_LOW))
    }

    @Suppress("DEPRECATION")
    private fun notif(count: Int, err: String? = null): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, MicShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 2, Intent(this, SpectrumActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Микрофон раздаётся по Wi‑Fi")
            .setContentText(err ?: if (count == 0) "Ждём проектор или ТВ…" else "Слушают устройств: $count")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(0, "Остановить", stop).build())
            .build()
    }

    companion object {
        const val CHANNEL = "mic_share"
        const val ID = 31
        const val ACTION_STOP = "com.example.tvlauncher.MIC_STOP"
        @Volatile var running = false; private set
        @Volatile var listeners = 0; private set
        @Volatile var error: String? = null; private set
        /** приёмник звука внутри приложения (эффект на самом телефоне без второго открытия микрофона) */
        @Volatile var local: ((FloatArray, Int, Int) -> Unit)? = null
        @Volatile private var instance: MicShareService? = null

        /** Кто сейчас просит звук (для списка в настройках). */
        fun clients(): List<RemoteMic.Client> = instance?.sender?.seen?.values?.toList().orEmpty()

        fun start(ctx: Context) {
            val i = Intent(ctx, MicShareService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, MicShareService::class.java))
    }
}
