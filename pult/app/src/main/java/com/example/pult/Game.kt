package com.example.pult

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import kotlin.concurrent.thread

/**
 * «Игра на устройстве»: прямое Wi‑Fi между телефоном и устройством без роутера.
 * Телефон создаёт свою группу Wi‑Fi Direct и передаёт имя и пароль по уже открытому соединению,
 * устройство входит в группу без всяких окон подтверждения (Android 10+).
 */
object Direct {
    private var ch: WifiP2pManager.Channel? = null

    private fun mgr(ctx: Context) = ctx.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    private fun channel(ctx: Context, m: WifiP2pManager): WifiP2pManager.Channel? {
        ch?.let { return it }
        return try { m.initialize(ctx.applicationContext, Looper.getMainLooper(), null).also { ch = it } } catch (e: Throwable) { null }
    }

    /** Какое разрешение нужно для Wi‑Fi Direct на этой версии Android. */
    fun permission(): String =
        if (Build.VERSION.SDK_INT >= 33) "android.permission.NEARBY_WIFI_DEVICES" else android.Manifest.permission.ACCESS_FINE_LOCATION

    /** Что спрашивать у пользователя (на Android 12 точное местоположение дают только вместе с приблизительным). */
    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(permission())
        else arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)

    fun allowed(ctx: Context) = Build.VERSION.SDK_INT >= 29 && ctx.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED

    private fun rnd(n: Int): String {
        val a = "abcdefghijkmnpqrstuvwxyzACDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = java.security.SecureRandom()
        return (1..n).map { a[r.nextInt(a.length)] }.joinToString("")
    }

    private fun listener(ok: () -> Unit, fail: (Int) -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = ok()
        override fun onFailure(reason: Int) = fail(reason)
    }

    /** Телефон: своя группа. cb(имя, пароль) или (null, null). */
    @SuppressLint("MissingPermission")
    @android.annotation.TargetApi(29)
    fun host(ctx: Context, cb: (String?, String?) -> Unit) {
        val m = mgr(ctx)
        val c = m?.let { channel(ctx, it) }
        if (Build.VERSION.SDK_INT < 29 || m == null || c == null || !allowed(ctx)) { cb(null, null); return }
        val ssid = "DIRECT-pu-Pult" + rnd(4)
        val pass = rnd(12)
        val cfg = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).build()
        val create = {
            try {
                m.createGroup(c, cfg, listener({ Dbg.log("Wi‑Fi Direct: группа $ssid создана"); cb(ssid, pass) },
                    { Dbg.log("Wi‑Fi Direct: группу создать не удалось ($it)"); cb(null, null) }))
            } catch (e: Throwable) { Dbg.log("Wi‑Fi Direct: $e"); cb(null, null) }
        }
        // старая группа (например, после вылета) мешает создать новую
        try { m.removeGroup(c, listener({ create() }, { create() })) } catch (e: Throwable) { create() }
    }

    /** Устройство: войти в группу телефона. cb(свой ip в группе) или null. */
    @SuppressLint("MissingPermission")
    @android.annotation.TargetApi(29)
    fun join(ctx: Context, ssid: String, pass: String, cb: (String?) -> Unit) {
        val m = mgr(ctx)
        val c = m?.let { channel(ctx, it) }
        if (Build.VERSION.SDK_INT < 29 || m == null || c == null || ssid.isEmpty() || !allowed(ctx)) { cb(null); return }
        val cfg = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).build()
        try {
            m.connect(c, cfg, listener({
                thread(isDaemon = true) {
                    var ip: String? = null
                    for (i in 0 until 50) {
                        ip = ip()
                        if (ip != null) break
                        Thread.sleep(300)
                    }
                    Dbg.log("Wi‑Fi Direct: вошли в группу, адрес ${ip ?: "не получен"}")
                    cb(ip)
                }
            }, { Dbg.log("Wi‑Fi Direct: войти не удалось ($it)"); cb(null) }))
        } catch (e: Throwable) {
            Dbg.log("Wi‑Fi Direct: $e")
            cb(null)
        }
    }

    /** Свой адрес на интерфейсе Wi‑Fi Direct (p2p-wlan0-0, p2p0…). */
    fun ip(): String? {
        try {
            for (ni in java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || !ni.name.startsWith("p2p")) continue
                for (a in ni.inetAddresses) if (a is java.net.Inet4Address) return a.hostAddress
            }
        } catch (e: Throwable) {
        }
        return null
    }

    /** Разорвать: телефон удаляет свою группу, устройство из неё выходит. */
    fun leave(ctx: Context) {
        val m = mgr(ctx) ?: return
        val c = channel(ctx, m) ?: return
        try { m.removeGroup(c, null) } catch (e: Throwable) {}
    }
}

/** Звук игры: телефон записывает то, что играет (не микрофон), устройство сразу проигрывает. */
object GameAudio {
    const val RATE = 48000
    private const val CHUNK = 1920 // 10 мс стерео 16 бит

    @Volatile
    private var rec: AudioRecord? = null
    private var track: AudioTrack? = null

    /** Телефон: false — игра не даёт записать звук или нет разрешения; тогда звук остаётся на телефоне. */
    @android.annotation.TargetApi(29)
    @SuppressLint("MissingPermission")
    fun capture(ctx: Context, proj: MediaProjection, link: Link): Boolean {
        stopCapture()
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val r = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, CHUNK * 4))
                .setAudioPlaybackCaptureConfig(cfg).build()
            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) { r.release(); return false }
            rec = r
            thread(isDaemon = true, priority = Thread.MAX_PRIORITY) {
                val buf = ByteArray(CHUNK)
                while (rec === r && link.alive) {
                    val n = try { r.read(buf, 0, buf.size) } catch (e: Throwable) { -1 }
                    if (n < 0) break
                    if (n > 0) link.sendLossy(P.AUDIO, buf.copyOf(n), 8)
                }
            }
            Dbg.log("звук игры: захват запущен")
            true
        } catch (e: Throwable) {
            Dbg.log("звук игры: захват не удался: $e")
            false
        }
    }

    fun stopCapture() {
        val r = rec
        rec = null
        try { r?.stop() } catch (e: Throwable) {}
        try { r?.release() } catch (e: Throwable) {}
    }

    /** Устройство: проиграть кусок. Не успеваем — выбрасываем, чтобы звук не отставал от картинки. */
    @Synchronized
    fun play(data: ByteArray) {
        val t = track ?: open() ?: return
        try { t.write(data, 0, data.size, AudioTrack.WRITE_NON_BLOCKING) } catch (e: Throwable) {}
    }

    private fun open(): AudioTrack? = try {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val b = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, CHUNK * 4)) // ~40 мс — больше не копим
        if (Build.VERSION.SDK_INT >= 26) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        b.build().also { it.play(); track = it }
    } catch (e: Throwable) {
        Dbg.log("звук игры: не удалось открыть вывод: $e")
        null
    }

    @Synchronized
    fun stopPlay() {
        val t = track
        track = null
        try { t?.stop() } catch (e: Throwable) {}
        try { t?.release() } catch (e: Throwable) {}
    }
}
