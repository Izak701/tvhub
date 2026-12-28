package com.example.pult

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * «Найти телефон». Телефон слышит просьбу, если в нём открыто управление этим устройством (соединение Пульта)
 * или включена раздача микрофона по Wi‑Fi. Звонит как будильник — слышно и в беззвучном режиме.
 */
object FindPhone {
    private const val ID = 32
    private const val STOP = "com.example.pult.FIND_STOP"
    private val ui = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var oldVolume = -1
    private var app: Context? = null
    private val timeout = Runnable { app?.let { stop(it) } }

    // ---------- телефон ----------

    /** Главный поток. Полминуты звонка; остановить — кнопкой в уведомлении. */
    fun ring(ctx: Context) {
        if (player != null) return
        val c = ctx.applicationContext; app = c
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) ?: return
        val m = MediaPlayer()
        player = m
        runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM); val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
            if (cur < max * 8 / 10) { oldVolume = cur; am.setStreamVolume(AudioManager.STREAM_ALARM, max * 8 / 10, 0) }
        }
        runCatching {
            m.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            m.setDataSource(c, uri); m.isLooping = true
            m.setOnPreparedListener { if (player === m) it.start() }
            m.prepareAsync()
        }.onFailure { Dbg.log("найти телефон: $it"); stop(c); return }
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("find", L.t("Найти телефон"), NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) })
        val off = PendingIntent.getBroadcast(c, 40, Intent(c, FindReceiver::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, "find") else Notification.Builder(c).setPriority(Notification.PRIORITY_MAX)
        nm.notify(ID, b.setSmallIcon(android.R.drawable.ic_menu_search).setContentTitle(L.t("Я здесь!")).setContentText(L.t("Нажмите, чтобы остановить звонок"))
            .setContentIntent(off).setDeleteIntent(off).setAutoCancel(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_delete, L.t("Остановить"), off).build()).build())
        ui.postDelayed(timeout, 30_000)
    }

    fun stop(c: Context) {
        ui.removeCallbacks(timeout)
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        if (oldVolume >= 0) runCatching { (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0) }
        oldVolume = -1
        (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID)
    }

    // ---------- ТВ ----------

    /** Позвать телефон всеми путями; [done] — нашёлся ли хоть один (не в главном потоке). */
    private fun call(c: Context, done: (Boolean) -> Unit) = Thread {
        val link = Session.inc?.takeIf { it.alive }
        link?.send(P.FIND, P.EMPTY)
        var found = link != null
        val lock = runCatching { (c.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createMulticastLock("find").apply { setReferenceCounted(false); acquire() } }.getOrNull()
        runCatching {
            DatagramSocket(null).apply { reuseAddress = true; broadcast = true; soTimeout = 700; bind(InetSocketAddress(RemoteMic.DISCOVERY_PORT)) }.use { s ->
                val seen = HashSet<String>(); val end = System.currentTimeMillis() + 3000; val buf = ByteArray(512)
                while (System.currentTimeMillis() < end) try {
                    val p = DatagramPacket(buf, buf.size); s.receive(p)
                    val a = String(p.data, 0, p.length).split('|')
                    val port = a.getOrNull(2)?.toIntOrNull() ?: continue
                    if (a[0] != RemoteMic.BEACON || !seen.add("${p.address.hostAddress}:$port")) continue
                    val m = "${RemoteMic.FIND}|${c.packageName}".toByteArray()
                    s.send(DatagramPacket(m, m.size, p.address, port)); found = true
                } catch (_: SocketTimeoutException) {}
            }
        }.onFailure { Dbg.log("найти телефон: $it") }
        runCatching { lock?.release() }
        done(found)
    }.start()

    class FindReceiver : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == STOP) { stop(c); return }
            val r = goAsync(); val a = c.applicationContext
            call(a) { ok ->
                ui.post { Toast.makeText(a, if (ok) L.t("Телефон звонит") else L.t("Телефон не на связи: в нём должен быть открыт Пульт или включён «Микрофон»"), Toast.LENGTH_LONG).show() }
                r.finish()
            }
        }
    }
}
