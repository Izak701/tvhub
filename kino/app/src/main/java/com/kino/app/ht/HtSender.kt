package com.kino.app.ht

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.kino.app.R
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow
import kotlin.math.roundToInt

/** Колонка на связи. */
class Online(val id: String, var name: String, var kind: String, var addr: InetAddress, var seen: Long)

/**
 * Источник звука домашнего кинотеатра (обычно ТВ).
 * Снимает звук плеера (Android 10+, с разрешения «запись экрана/звука»), раскладывает по колонкам,
 * применяет громкость, задержку и эквалайзер из калибровки и рассылает по Wi‑Fi каждые 10 мс.
 * Без разрешения на запись работает «вхолостую»: колонки на связи, калибровка доступна.
 */
/** Домашний кинотеатр работает с Android 6 (вход в раздел закрыт на более старых). */
@android.annotation.TargetApi(23)
class HtSender : Service() {

    companion object {
        @Volatile var running = false; private set
        @Volatile var capturing = false; private set
        /** Найденные колонки: id → адрес. */
        val online = ConcurrentHashMap<String, Online>()
        @Volatile var onChange: (() -> Unit)? = null

        fun start(a: Activity, code: Int, data: Intent?) {
            val i = Intent(a, HtSender::class.java).putExtra("code", code)
            if (data != null) i.putExtra("data", data)
            if (Build.VERSION.SDK_INT >= 26) a.startForegroundService(i) else a.startService(i)
        }

        fun stop(c: Context) = c.stopService(Intent(c, HtSender::class.java))

        /** Тестовый свип на колонке «прямо сейчас» (кнопка «Проверить»). */
        @Volatile var inst: HtSender? = null
        fun test(id: String) = inst?.scheduleTest(id, 300_000)
    }

    private var sock: DatagramSocket? = null
    private var projection: MediaProjection? = null
    private var rec: AudioRecord? = null
    @Volatile private var alive = false

    // состояние колонок для микширования
    private class Chan(val cfg: Ht.Spk, dialog: Boolean, val night: Boolean, hasCenter: Boolean) {
        // «Чёткие диалоги»: подъём разборчивости (2–4 кГц) там, где голос — в центре или во фронте без центра
        private val voice = cfg.role == "C" || (!hasCenter && cfg.role in setOf("FL", "FR", "M"))
        val eq = Dsp.eqChain(cfg.eq) + if (dialog && voice) listOf(Dsp.Biquad.peak(2800.0, 1.0, 4.0), Dsp.Biquad.highpass(90.0)) else emptyList()
        val comp = Dsp.Compressor()
        val sub = if (cfg.role == "SUB") Dsp.Biquad.lowpass(110.0) else null
        val sub2 = if (cfg.role == "SUB") Dsp.Biquad.lowpass(110.0) else null
        val gain = 10.0.pow((cfg.gainDb + cfg.calGainDb + (if (dialog) (if (voice) 2.0 else -3.0) else 0.0)) / 20.0) *
            if (cfg.role in setOf("SL", "SR", "SB")) 0.71 else 1.0
        var seq = 0
        @Volatile var testAt = 0L
    }

    private val chans = ConcurrentHashMap<String, Chan>()
    private var cfgVer = -1L
    private var cfgOnline = -1
    @Volatile private var calibUntil = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (alive) return START_NOT_STICKY
        // сначала уведомление (Android 14 требует его до получения разрешения на запись)
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("ht", "Домашний кинотеатр", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, HtSender::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        val n: Notification = NotificationCompat.Builder(this, "ht").setSmallIcon(R.drawable.ic_tv)
            .setContentTitle("Домашний кинотеатр").setContentText("Звук идёт на колонки по Wi‑Fi")
            .addAction(0, "Выключить", stop).setOngoing(true).build()
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra("data")
        val type = if (Build.VERSION.SDK_INT >= 29 && data != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, 77, n, type)

        if (Build.VERSION.SDK_INT >= 29 && data != null && code == Activity.RESULT_OK) runCatching {
            projection = (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data)
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { capturing = false; runCatching { rec?.stop() } }
            }, null)
            val cfg = AudioPlaybackCaptureConfiguration.Builder(projection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Dsp.FS)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
            val min = AudioRecord.getMinBufferSize(Dsp.FS, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            rec = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min * 2, Dsp.FS * 4 / 5))
                .setAudioPlaybackCaptureConfig(cfg).build()
            rec!!.startRecording()
            capturing = rec!!.recordingState == AudioRecord.RECORDSTATE_RECORDING
        }.onFailure { capturing = false }


        sock = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(Ht.SRC_PORT)) }
        alive = true; running = true; inst = this
        Thread(::control, "ht-ctl").start()
        Thread(::discover, "ht-disc").start()
        Thread(::mixer, "ht-mix").apply { priority = Thread.MAX_PRIORITY }.start()
        onChange?.invoke()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        alive = false; running = false; capturing = false; inst = null
        runCatching { rec?.stop(); rec?.release() }
        runCatching { projection?.stop() }
        runCatching { sock?.close() }
        online.clear()
        onChange?.invoke()
        super.onDestroy()
    }

    // ---------------- поиск колонок ----------------

    private fun discover() {
        val ping = "HTD?".toByteArray()
        while (alive) {
            sock?.let { Ht.broadcast(it, Ht.SPK_PORT, ping) }
            val old = Ht.now() - 15_000_000
            if (online.values.removeIf { it.seen < old }) onChange?.invoke()
            try { Thread.sleep(3000) } catch (e: InterruptedException) { break }
        }
    }

    // ---------------- управление ----------------

    private fun control() {
        val buf = ByteArray(4096)
        val pkt = DatagramPacket(buf, buf.size)
        while (alive) {
            try { sock!!.receive(pkt) } catch (e: Throwable) { if (!alive) break else continue }
            val len = pkt.length; val from = pkt.address; val port = pkt.port
            when (Ht.tag(buf, len)) {
                "HTP?" -> if (len >= 12) {
                    val t1 = Ht.wrap(buf, len).getLong(4)
                    Ht.send(sock!!, from, port, Ht.le(20).put("HTP!".toByteArray()).putLong(t1).putLong(Ht.now()).array())
                }
                "HTD!" -> Ht.json(buf, len)?.let { o ->
                    val id = o.optString("id"); if (id.isBlank()) return@let
                    val known = online[id]
                    if (known == null) {
                        online[id] = Online(id, o.optString("name", id), o.optString("kind"), from, Ht.now())
                        if (Ht.load(this, id) == null) Ht.save(this, Ht.Spk(id, o.optString("name", id), guessRole()))
                        onChange?.invoke()
                    } else { known.addr = from; known.seen = Ht.now(); known.name = o.optString("name", known.name) }
                }
                "HTS?" -> {
                    val arr = JSONArray()
                    for (s in Ht.all(this)) if (online.containsKey(s.id)) arr.put(JSONObject().put("id", s.id).put("name", s.name).put("role", s.role))
                    Ht.send(sock!!, from, port, Ht.msg("HTS!", JSONObject().put("name", Build.MODEL).put("speakers", arr)))
                }
                "HTC!" -> if (len >= 5) calibUntil = if (buf[4].toInt() == 1) Ht.now() + 600_000_000L else 0L  // до 10 минут
                "HTT?" -> {
                    val id = String(buf, 4, len - 4, Charsets.UTF_8)
                    calibUntil = maxOf(calibUntil, Ht.now() + 60_000_000L)
                    val at = scheduleTest(id, 450_000)
                    if (at > 0) {
                        val idb = id.toByteArray()
                        Ht.send(sock!!, from, port, Ht.le(12 + idb.size).put("HTT!".toByteArray()).putLong(at).put(idb).array())
                    }
                }
                "HTK!" -> Ht.json(buf, len)?.let { o -> applyCalibration(o); Ht.send(sock!!, from, port, "HTK+".toByteArray()) }
            }
        }
    }

    /** Колонке без роли — первая свободная из фронта и тыла. */
    private fun guessRole(): String {
        val used = Ht.all(this).map { it.role }.toSet()
        return listOf("FL", "FR", "C", "SL", "SR", "SUB").firstOrNull { it !in used } ?: "M"
    }

    /** Свип на колонке через delayUs от «сейчас»; возвращает момент (часы источника) или 0. */
    fun scheduleTest(id: String, delayUs: Long): Long {
        reloadCfg()
        val ch = chans[id] ?: return 0
        val at = Ht.now() + Ht.latencyMs(this) * 1000L + delayUs
        ch.testAt = at
        return at
    }

    private fun applyCalibration(o: JSONObject) {
        val res = o.optJSONObject("spk") ?: return
        res.keys().forEach { id ->
            val r = res.getJSONObject(id)
            val s = Ht.load(this, id) ?: return@forEach
            s.calDelayMs = r.optDouble("cd", 0.0).toFloat()
            s.calGainDb = r.optDouble("cg", 0.0).toFloat()
            r.optJSONArray("eq")?.let { a -> s.eq = FloatArray(Dsp.BANDS.size) { a.optDouble(it, 0.0).toFloat() } }
            if (r.has("x")) { s.x = r.getDouble("x"); s.y = r.getDouble("y") }
            Ht.save(this, s)
        }
        if (o.has("rt60")) Ht.setRt60(this, o.getDouble("rt60").toFloat())
        if (o.optBoolean("final", true)) calibUntil = 0
        onChange?.invoke()
    }

    @Synchronized
    private fun reloadCfg() {
        val v = Ht.version(this)
        if (v == cfgVer && online.size == cfgOnline) return
        cfgVer = v; cfgOnline = online.size
        val keep = HashMap(chans)
        chans.clear()
        val all = Ht.all(this)
        val hasC = all.any { it.role == "C" && !it.muted && online.containsKey(it.id) }
        for (s in all) {
            val ch = Chan(s, Ht.dialog(this), Ht.night(this), hasC)
            keep[s.id]?.let { ch.seq = it.seq; ch.testAt = it.testAt }
            chans[s.id] = ch
        }
    }

    // ---------------- микшер ----------------

    private fun mixer() {
        val n = Ht.FRAME
        val inBuf = ShortArray(n * 2)
        val fifo = ShortArray(Dsp.FS * 2)  // до 0,5 с стерео
        var fifoLen = 0
        val L = DoubleArray(n); val R = DoubleArray(n)
        val pcm = Ht.le(18 + n * 2)
        var tick = Ht.now()
        var lastCfg = 0L
        while (alive) {
            // 1) забрать снятый звук (не ждём — если звука нет, будет тишина)
            val r = rec
            if (capturing && r != null) {
                while (true) {
                    val got = r.read(inBuf, 0, inBuf.size, AudioRecord.READ_NON_BLOCKING)
                    if (got <= 0) break
                    if (fifoLen + got > fifo.size) fifoLen = 0  // переполнение — сбрасываем, чтобы не копить задержку
                    System.arraycopy(inBuf, 0, fifo, fifoLen, got); fifoLen += got
                }
            }
            // не держим больше 60 мс звука в очереди
            if (fifoLen > n * 2 * 6) { val drop = fifoLen - n * 2 * 2; System.arraycopy(fifo, drop, fifo, 0, fifoLen - drop); fifoLen -= drop }
            val calib = Ht.now() < calibUntil
            if (fifoLen >= n * 2 && !calib) {
                for (i in 0 until n) { L[i] = fifo[i * 2] / 32768.0; R[i] = fifo[i * 2 + 1] / 32768.0 }
                System.arraycopy(fifo, n * 2, fifo, 0, fifoLen - n * 2); fifoLen -= n * 2
            } else {
                L.fill(0.0); R.fill(0.0)
                if (calib && fifoLen >= n * 2) { System.arraycopy(fifo, n * 2, fifo, 0, fifoLen - n * 2); fifoLen -= n * 2 }
            }

            if (tick - lastCfg > 500_000) { reloadCfg(); lastCfg = tick }
            val base = tick + Ht.latencyMs(this) * 1000L

            // 2) каждой колонке — свой канал
            for ((id, ch) in chans) {
                val dest = online[id] ?: continue
                val cfg = ch.cfg
                val testing = ch.testAt > 0
                val at = if (calib || testing) base else base + ((cfg.delayMs + cfg.calDelayMs) * 1000).toLong()
                pcm.clear()
                pcm.put("HTA1".toByteArray()).putInt(ch.seq++).putLong(at).putShort(n.toShort())
                if (testing) {
                    val sw = Dsp.sweep
                    val off = ((base - ch.testAt) * Dsp.FS / 1_000_000L).toInt()
                    if (off >= sw.size) ch.testAt = 0
                    for (i in 0 until n) {
                        val k = off + i
                        pcm.putShort(if (k in sw.indices) (sw[k] * 32767).roundToInt().toShort() else 0.toShort())
                    }
                } else {
                    for (i in 0 until n) {
                        val c = (L[i] + R[i]) * 0.5; val s = (L[i] - R[i]) * 0.5
                        var v = when (cfg.role) {
                            "FL" -> L[i]; "FR" -> R[i]; "C" -> c; "SL", "SR", "SB" -> s
                            "SUB" -> ch.sub2!!.run(ch.sub!!.run(c)); else -> c
                        }
                        for (f in ch.eq) v = f.run(v)
                        v *= if (cfg.muted || calib) 0.0 else ch.gain
                        if (ch.night) v = ch.comp.run(v)
                        pcm.putShort((v.coerceIn(-1.0, 1.0) * 32767).roundToInt().toShort())
                    }
                }
                Ht.send(sock ?: break, dest.addr, Ht.SPK_PORT, pcm.array())
            }

            // 3) ровно каждые 10 мс
            tick += 10_000
            val wait = tick - Ht.now()
            if (wait > 0) try { Thread.sleep(wait / 1000, ((wait % 1000) * 1000).toInt()) } catch (e: InterruptedException) { break }
            else if (wait < -100_000) tick = Ht.now()  // отстали больше чем на 100 мс — догоняем
        }
    }
}
