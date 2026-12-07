package com.kino.app.ht

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.kino.app.R
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentSkipListMap

/**
 * Это устройство — колонка домашнего кинотеатра.
 * Принимает звук от источника и играет его точно в назначенный момент (часы сверяются по Wi‑Fi).
 */
/** Домашний кинотеатр работает с Android 6 (вход в раздел закрыт на более старых). */
@android.annotation.TargetApi(23)
class HtSpeaker : Service() {

    companion object {
        @Volatile var running = false; private set
        @Volatile var status = ""; private set

        fun start(c: Context) {
            val i = Intent(c, HtSpeaker::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
        fun stop(c: Context) = c.stopService(Intent(c, HtSpeaker::class.java))

        fun id(c: Context): String {
            val p = c.getSharedPreferences("ht", Context.MODE_PRIVATE)
            return p.getString("my_id", null) ?: java.util.UUID.randomUUID().toString().take(8).also { p.edit().putString("my_id", it).apply() }
        }
        fun name(c: Context) = c.getSharedPreferences("ht", Context.MODE_PRIVATE).getString("my_name", null) ?: Build.MODEL
        fun setName(c: Context, n: String) = c.getSharedPreferences("ht", Context.MODE_PRIVATE).edit().putString("my_name", n).apply()
    }

    private var sock: DatagramSocket? = null
    private var track: AudioTrack? = null
    private var wake: PowerManager.WakeLock? = null
    @Volatile private var alive = false
    @Volatile private var source: InetAddress? = null
    @Volatile private var lastAudio = 0L
    private val clock = Ht.Clock()
    private val queue = ConcurrentSkipListMap<Long, ShortArray>()  // момент (наши часы, мкс) → звук

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        if (alive) return START_STICKY
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("ht", "Домашний кинотеатр", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 2, Intent(this, HtSpeaker::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, "ht").setSmallIcon(R.drawable.ic_tv)
            .setContentTitle("Колонка домашнего кинотеатра").setContentText(name(this))
            .addAction(0, "Выключить", stop).setOngoing(true).build()
        ServiceCompat.startForeground(this, 78, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)

        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kino:ht").apply { acquire(6 * 3600_000L) }
        sock = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(Ht.SPK_PORT)) }
        track = makeTrack()
        alive = true; running = true; status = "ждёт источник"
        Thread(::receive, "ht-rx").apply { priority = Thread.MAX_PRIORITY }.start()
        Thread(::pinger, "ht-ping").start()
        Thread(::player, "ht-play").apply { priority = Thread.MAX_PRIORITY }.start()
        return START_STICKY
    }

    override fun onDestroy() {
        alive = false; running = false; status = ""
        runCatching { sock?.close() }
        runCatching { track?.stop(); track?.release() }
        runCatching { wake?.release() }
        super.onDestroy()
    }

    private fun makeTrack(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(Dsp.FS, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val b = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .apply { if (Build.VERSION.SDK_INT >= 29) setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE) }.build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Dsp.FS).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, Dsp.FS * 2 / 20)) // ~50 мс
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= 26) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        return b.build().also { it.play() }
    }

    private fun receive() {
        val buf = ByteArray(4096)
        val pkt = DatagramPacket(buf, buf.size)
        while (alive) {
            try { sock!!.receive(pkt) } catch (e: Throwable) { if (!alive) break else continue }
            val len = pkt.length
            when (Ht.tag(buf, len)) {
                "HTD?" -> {
                    if (source != pkt.address) { source = pkt.address; clock.reset() }
                    Ht.send(sock!!, pkt.address, Ht.SRC_PORT, Ht.msg("HTD!", JSONObject().put("id", id(this)).put("name", name(this)).put("kind", "android")))
                }
                "HTP!" -> clock.onPong(buf, len)
                "HTA1" -> if (len >= 18 && clock.synced) {
                    val bb = Ht.wrap(buf, len); bb.position(8)
                    val at = bb.long; val n = bb.short.toInt()
                    if (n <= 0 || len < 18 + n * 2) continue
                    val pcm = ShortArray(n) { bb.short }
                    queue[at - clock.offset] = pcm
                    lastAudio = Ht.now()
                    if (source == null) source = pkt.address
                    while (queue.size > 200) queue.pollFirstEntry()
                }
            }
        }
    }

    private fun pinger() {
        var k = 0
        while (alive) {
            val s = source
            if (s != null) Ht.send(sock ?: break, s, Ht.SRC_PORT, clock.ping())
            status = when {
                s == null -> "ждёт источник"
                Ht.now() - lastAudio < 2_000_000 -> "играет · ${s.hostAddress}"
                else -> "на связи · ${s.hostAddress}"
            }
            try { Thread.sleep(if (k++ < 20) 200 else 2000) } catch (e: InterruptedException) { break }
        }
    }

    private fun player() {
        val t = track ?: return
        val ts = AudioTimestamp()
        val silence = ShortArray(Ht.FRAME)
        var written = 0L
        fun nextPlayTime(): Long {  // когда прозвучит следующий записанный отсчёт (наши часы, мкс)
            return if (Build.VERSION.SDK_INT >= 19 && t.getTimestamp(ts) && ts.framePosition > 0)
                ts.nanoTime / 1000 + (written - ts.framePosition) * 1_000_000L / Dsp.FS
            else Ht.now() + (written - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL)) * 1_000_000L / Dsp.FS + 20_000
        }
        while (alive) {
            val e = queue.firstEntry()
            if (e == null) {
                // тишина, чтобы звук не прерывался и часы аудио шли
                if (nextPlayTime() - Ht.now() < 40_000) { t.write(silence, 0, silence.size); written += silence.size }
                else Thread.sleep(2)
                continue
            }
            val diff = e.key - nextPlayTime()
            when {
                diff < -20_000 -> queue.remove(e.key)  // опоздали — пропускаем
                diff > 15_000 -> {                       // рано — добавляем тишину
                    val k = minOf(Ht.FRAME.toLong(), diff * Dsp.FS / 1_000_000L).toInt()
                    t.write(silence, 0, k); written += k
                }
                else -> {
                    queue.remove(e.key)
                    var pcm = e.value
                    // мелкая подстройка: ±1 отсчёт за пакет (≈ 0,2 %), незаметно на слух
                    if (diff > 300) pcm = shortArrayOf(pcm[0]) + pcm
                    else if (diff < -300 && pcm.size > 1) pcm = pcm.copyOfRange(1, pcm.size)
                    t.write(pcm, 0, pcm.size); written += pcm.size
                }
            }
        }
    }
}
