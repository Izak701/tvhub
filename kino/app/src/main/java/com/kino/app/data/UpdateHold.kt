package com.kino.app.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.kino.app.R

/** Держит Kino живым, пока обновление качается в фоне, и показывает ход в шторке. */
class UpdateHold : Service() {
    override fun onBind(i: Intent?) = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        runCatching { ServiceCompat.startForeground(this, ID, going(this), if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0) }
        inst = this
        if (!Updater.bg) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() { inst = null; super.onDestroy() }

    companion object {
        private const val ID = 4740
        private var inst: UpdateHold? = null
        private var last = 0L
        private fun nm(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        fun start(c: Context) { runCatching { ContextCompat.startForegroundService(c, Intent(c, UpdateHold::class.java)) } }
        fun stop() { inst?.stopSelf() }
        fun update() {
            val c = inst ?: return
            val now = System.currentTimeMillis(); if (now - last < 1000) return
            last = now; nm(c).notify(ID, going(c))
        }
        /** не на главном экране: «скачано», по нажатию откроется Kino и предложит установить */
        fun done(c: Context) { runCatching { nm(c).notify(ID + 1, base(c).setSmallIcon(R.drawable.ic_download).setContentTitle("Обновление Kino скачано")
            .setContentText("Нажмите, чтобы установить").setAutoCancel(true).build()) } }
        fun clear(c: Context) { runCatching { nm(c).cancel(ID + 1) } }

        private fun going(c: Context) = base(c).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Обновление Kino скачивается")
            .setContentText(Updater.bgText).setProgress(100, Updater.bgPct.coerceAtLeast(0), Updater.bgPct < 0).setOngoing(true).build()

        private fun base(c: Context): NotificationCompat.Builder {
            if (Build.VERSION.SDK_INT >= 26) nm(c).createNotificationChannel(NotificationChannel("updates_bg", "Загрузка обновлений", NotificationManager.IMPORTANCE_LOW))
            val b = NotificationCompat.Builder(c, "updates_bg").setOnlyAlertOnce(true)
            val open = c.packageManager.getLaunchIntentForPackage(c.packageName) ?: c.packageManager.getLeanbackLaunchIntentForPackage(c.packageName)
            if (open != null) b.setContentIntent(PendingIntent.getActivity(c, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)))
            return b
        }
    }
}
