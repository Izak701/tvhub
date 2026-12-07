package com.example.peredacha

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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Состояние передач для всего приложения: шкала на экране, уведомление в шторке,
 * итог «завершено / прервано» — даже если пользователь вышел из приложения.
 */
object Transfers {
    /** result: 0 — идёт, 1 — успешно, 2 — прервано */
    data class State(
        val label: String, val done: Long, val total: Long, val speed: Double,
        val result: Int, val message: String, val time: Long
    ) {
        val percent get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
        val etaSec get() = if (speed > 1 && total > done) ((total - done) / speed).toLong() else -1L
    }

    @Volatile var state: State? = null; private set
    @Volatile var active = 0; private set
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()
    private var app: Context? = null
    private var lastBytes = 0L
    private var lastT = 0L
    private var speed = 0.0
    private val lock = Any()

    /** Приём, начатый в этом потоке (ask → received/error идут в одном потоке). */
    val receiving = ThreadLocal<Boolean>()

    fun listen(l: (State) -> Unit) { listeners += l }
    fun unlisten(l: (State) -> Unit) { listeners -= l }

    private fun prefs(c: Context) = c.getSharedPreferences("transfers", Context.MODE_PRIVATE)

    private fun emit(s: State) {
        state = s
        for (l in listeners) runCatching { l(s) }
        TransferService.update(s)
    }

    fun begin(ctx: Context, label: String, total: Long) {
        val c = ctx.applicationContext
        synchronized(lock) {
            app = c
            active++
            lastBytes = 0; lastT = System.currentTimeMillis(); speed = 0.0
        }
        prefs(c).edit().putString("running", label).apply()
        TransferService.start(c)
        emit(State(label, 0, total, 0.0, 0, "", System.currentTimeMillis()))
    }

    fun progress(label: String, done: Long, total: Long) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val dt = (now - lastT) / 1000.0
            if (done < lastBytes) { lastBytes = 0; lastT = now }
            else if (dt >= 0.3) {
                val inst = (done - lastBytes) / dt
                speed = if (speed <= 0) inst else speed * 0.7 + inst * 0.3
                lastBytes = done; lastT = now
            }
        }
        emit(State(label, done, total, speed, 0, "", now))
    }

    fun end(ok: Boolean, message: String) {
        val c = app
        synchronized(lock) { active = (active - 1).coerceAtLeast(0) }
        val prev = state
        val s = State(prev?.label ?: "", if (ok) prev?.total ?: 0 else prev?.done ?: 0, prev?.total ?: 0, 0.0,
            if (ok) 1 else 2, message, System.currentTimeMillis())
        if (c != null && active == 0) prefs(c).edit().remove("running").apply()
        emit(s)
        if (active == 0) TransferService.finish(s)
    }

    /** Передача не закончилась, а приложение закрыли (система остановила процесс). */
    fun checkInterrupted(ctx: Context): String? {
        val p = prefs(ctx)
        val label = p.getString("running", null) ?: return null
        p.edit().remove("running").apply()
        if (active > 0) return null
        val s = State(label, 0, 0, 0.0, 2, L.t("Прервано: приложение было закрыто"), System.currentTimeMillis())
        state = s
        return label
    }

    fun fmtSpeed(bps: Double) = Proto.fmt(bps.toLong()) + L.t("/с")

    fun fmtEta(sec: Long): String = when {
        sec < 0 -> ""
        sec < 60 -> L.f("{} с", sec)
        sec < 3600 -> L.f("{} мин {} с", sec / 60, sec % 60)
        else -> L.f("{} ч {} мин", sec / 3600, sec % 3600 / 60)
    }
}

/**
 * Держит приложение живым, пока идёт передача (можно выйти из приложения и выключить экран),
 * показывает шкалу в шторке и итог: «Передача завершена» или «Передача прервана».
 */
class TransferService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        channels(this)
        val n = build(this, Transfers.state)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, n)
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "peredacha:transfer").apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "peredacha:transfer").apply { setReferenceCounted(false); acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Transfers.active == 0) Transfers.state?.let { if (it.result != 0) finish(it) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        runCatching { wake?.release() }; runCatching { wifi?.release() }
        super.onDestroy()
    }

    companion object {
        private const val CH_RUN = "transfer_run"
        private const val CH_DONE = "transfer_done"
        private const val ID = 7001
        private const val ID_DONE = 7002
        @Volatile private var instance: TransferService? = null
        @Volatile private var lastNotify = 0L

        fun start(c: Context) {
            if (instance != null) return
            val i = Intent(c, TransferService::class.java)
            runCatching { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) }
        }

        private fun channels(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CH_RUN, L.t("Идёт передача"), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_DONE, L.t("Итог передачи"), NotificationManager.IMPORTANCE_DEFAULT))
        }

        private fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(c, 0,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        @Suppress("DEPRECATION")
        private fun build(c: Context, s: Transfers.State?): Notification {
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, CH_RUN) else Notification.Builder(c)
            b.setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(openApp(c))
            if (s == null || s.result != 0) {
                b.setContentTitle(L.t("Передача")).setContentText(L.t("Подготовка…")).setProgress(0, 0, true)
            } else {
                val parts = listOf(
                    "${s.percent}%", Proto.fmt(s.done) + L.t(" из ") + Proto.fmt(s.total),
                    if (s.speed > 1) Transfers.fmtSpeed(s.speed) else "",
                    Transfers.fmtEta(s.etaSec).let { if (it.isEmpty()) "" else L.t("осталось ") + it }
                ).filter { it.isNotEmpty() }
                b.setContentTitle(s.label).setContentText(parts.joinToString(" · "))
                    .setProgress(1000, if (s.total > 0) (s.done * 1000 / s.total).toInt() else 0, s.total <= 0)
                if (s.label.startsWith(L.t("Приём"))) b.setSmallIcon(android.R.drawable.stat_sys_download)
            }
            return b.build()
        }

        fun update(s: Transfers.State) {
            val svc = instance ?: return
            if (s.result != 0) return
            val now = System.currentTimeMillis()
            if (now - lastNotify < 500) return
            lastNotify = now
            runCatching { (svc.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, build(svc, s)) }
        }

        /** Все передачи закончились: итоговое уведомление и остановка службы. */
        @Suppress("DEPRECATION")
        fun finish(s: Transfers.State) {
            val svc = instance ?: return
            val ok = s.result == 1
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(svc, CH_DONE) else Notification.Builder(svc)
            b.setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                .setContentTitle(if (ok) L.t("✓ Передача завершена") else L.t("✗ Передача прервана"))
                .setContentText(s.message.ifEmpty { s.label })
                .setStyle(Notification.BigTextStyle().bigText(s.message.ifEmpty { s.label }))
                .setAutoCancel(true)
                .setContentIntent(openApp(svc))
            val nm = svc.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            runCatching { nm.notify(ID_DONE, b.build()) }
            if (Build.VERSION.SDK_INT >= 24) svc.stopForeground(Service.STOP_FOREGROUND_REMOVE) else svc.stopForeground(true)
            svc.stopSelf()
        }
    }
}
