package com.example.pult

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import kotlin.concurrent.thread

/**
 * Захват экрана этого устройства и кодирование в H.264 (аппаратно, с низкой задержкой).
 * Разрешение на запись экрана выдаётся один раз; кодировщик можно пересоздавать с другими параметрами.
 */
class Capture(private val ctx: Context, private val proj: MediaProjection) {
    /** Нужна для захвата звука игры. */
    val projection: MediaProjection get() = proj

    @Volatile
    var ready = true

    @Volatile
    var lastError = ""

    @Volatile
    var frames = 0
    private var persistent: Surface? = null
    private var vd: VirtualDisplay? = null
    private var codec: MediaCodec? = null

    @Volatile
    private var encoding = false
    private var config: ByteArray? = null
    private val main = Handler(Looper.getMainLooper())

    private val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

    /** Экран телефона сейчас горизонтальный? Смотрим сам экран: HyperOS не всегда сообщает службе о повороте. */
    fun isLand(): Boolean {
        val d = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return false
        val p = android.graphics.Point()
        @Suppress("DEPRECATION")
        d.getRealSize(p)
        return p.x > p.y
    }

    /** Повернули телефон (игра стала горизонтальной) — кадр поворачивается следом, без полос по краям. */
    private val rotation = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (id == android.view.Display.DEFAULT_DISPLAY) try { followRotation(isLand()) } catch (e: Throwable) {}
        }
    }

    init {
        dm.registerDisplayListener(rotation, main)
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                try { dm.unregisterDisplayListener(rotation) } catch (e: Throwable) {}
                ready = false
                stopEncode()
                try {
                    vd?.release()
                } catch (e: Throwable) {
                }
                vd = null
                if (Session.capture === this@Capture) Session.capture = null
            }
        }, main)
        persistent = MediaCodec.createPersistentInputSurface()
    }

    /** sink получает готовые кадры (с SPS/PPS перед ключевыми). */
    private var lastFps = 30
    private var lastKbps = 4000
    private var lastW = 0
    private var lastH = 0
    private var lastSink: ((ByteArray, Boolean) -> Unit)? = null
    private var lastRefresh = false

    /** Сколько мс кадр проводит в кодировщике (от снимка экрана до готового кадра), сглаженно. */
    @Volatile
    var encMs = 0f

    /** Кто-то должен сообщить второй стороне, что размер картинки изменился (поворот экрана). */
    @Volatile
    var onResize: ((Int, Int) -> Unit)? = null

    /** Телефон повернули: пересоздаём кодирование с повёрнутым размером, иначе горизонтальная картинка — маленькая полоска в вертикальном кадре. */
    fun followRotation(land: Boolean) {
        val sink = lastSink ?: return
        if (!encoding || lastW <= 0 || lastH <= 0) return
        if ((lastW > lastH) == land) return
        val nw = lastH
        val nh = lastW
        if (startEncode(nw, nh, lastFps, lastKbps, sink, lastRefresh)) onResize?.invoke(nw, nh)
    }

    /** refresh — игра: обновлять кадр по частям вместо большого ключевого кадра раз в секунду (если кодировщик умеет). */
    fun startEncode(w: Int, h: Int, fps: Int, kbps: Int, sink: (ByteArray, Boolean) -> Unit, refresh: Boolean = false): Boolean {
        stopEncode()
        lastW = w; lastH = h; lastFps = fps; lastKbps = kbps; lastSink = sink; lastRefresh = refresh
        val surf = persistent ?: return false
        try {
            var cTmp: MediaCodec? = null
            var err = ""
            for (level in 0..2) {
                try {
                    val cc = MediaCodec.createEncoderByType("video/avc")
                    val parts = level == 0 && refresh && try {
                        cc.codecInfo.getCapabilitiesForType("video/avc").isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_IntraRefresh)
                    } catch (e: Throwable) { false }
                    val f = MediaFormat.createVideoFormat("video/avc", w, h)
                    f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    f.setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000)
                    f.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    // по частям: весь кадр обновляется за 1 с маленькими кусками, большой ключевой кадр — лишь раз в 10 с (и по запросу)
                    f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (parts) 10 else 1)
                    if (parts) f.setInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD, fps)
                    if (level < 2) f.setInteger(MediaFormat.KEY_BITRATE_MODE, if (level == 0) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 150_000L)
                    if (level == 0) {
                        if (Build.VERSION.SDK_INT >= 29) f.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LATENCY, 0)
                        f.setInteger(MediaFormat.KEY_PRIORITY, 0)
                    }
                    try {
                        cc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        cc.setInputSurface(surf)
                    } catch (e: Throwable) {
                        try { cc.release() } catch (x: Throwable) {}
                        throw e
                    }
                    cTmp = cc
                    Dbg.log("кодировщик: ${cc.name}, настройка уровня ${level} принята (${w}x${h}, ${fps} fps, ${kbps} кбит/с)" + if (parts) ", обновление по частям" else "")
                    break
                } catch (e: Throwable) {
                    err = e.toString()
                    Dbg.log("кодировщик: уровень ${level} не подошёл: ${err}")
                }
            }
            if (cTmp == null) {
                lastError = L.f("Кодировщик не принял настройки: {}", err)
                return false
            }
            val c: MediaCodec = cTmp
            frames = 0
            val dm = ctx.resources.displayMetrics
            c.start()
            val dens = dm.densityDpi.coerceAtLeast(160)
            if (vd == null) {
                vd = proj.createVirtualDisplay(
                    "pult", w, h, dens,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surf, null, main
                )
            } else {
                vd?.resize(w, h, dens)
            }
            Dbg.log("кодировщик запущен ${w}x${h}")
            for (delay in longArrayOf(400, 1200)) {
                main.postDelayed({
                    if (encoding && codec === c && frames == 0) {
                        Dbg.log("кадров нет через ${delay} мс — перерисовываю экран")
                        try { vd?.resize(w, h, dens) } catch (e: Throwable) {}
                    }
                }, delay)
            }
            codec = c
            config = null
            encoding = true
            thread(isDaemon = true) {
                val info = MediaCodec.BufferInfo()
                while (encoding && codec === c) {
                    try {
                        val i = c.dequeueOutputBuffer(info, 20_000)
                        if (i < 0) continue
                        val b = c.getOutputBuffer(i)
                        if (b != null && info.size > 0) {
                            b.position(info.offset)
                            b.limit(info.offset + info.size)
                            val bytes = ByteArray(info.size)
                            b.get(bytes)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                config = bytes
                            } else {
                                if (frames++ == 0) Dbg.log("кодировщик: первый кадр получен")
                                // время снимка экрана — в тех же часах, что System.nanoTime
                                val ms = (System.nanoTime() / 1000 - info.presentationTimeUs) / 1000f
                                if (ms in 0f..1000f) encMs = if (encMs == 0f) ms else encMs * 0.9f + ms * 0.1f
                                val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                                val cfg = config
                                if (key && cfg != null) {
                                    val all = ByteArray(cfg.size + bytes.size)
                                    System.arraycopy(cfg, 0, all, 0, cfg.size)
                                    System.arraycopy(bytes, 0, all, cfg.size, bytes.size)
                                    sink(all, true)
                                } else {
                                    sink(bytes, key)
                                }
                            }
                        }
                        c.releaseOutputBuffer(i, false)
                    } catch (e: Throwable) {
                        break
                    }
                }
            }
            return true
        } catch (e: Throwable) {
            Dbg.log("ошибка кодировщика: ${e}")
            lastError = e.toString()
            encoding = false
            try {
                codec?.release()
            } catch (x: Throwable) {
            }
            codec = null
            return false
        }
    }

    fun requestKey() {
        try {
            val b = Bundle()
            b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            codec?.setParameters(b)
        } catch (e: Throwable) {
        }
    }

    fun stopEncode() {
        encoding = false
        val c = codec
        codec = null
        if (c != null) {
            try {
                c.stop()
            } catch (e: Throwable) {
            }
            try {
                c.release()
            } catch (e: Throwable) {
            }
        }
    }

    fun release() {
        try { dm.unregisterDisplayListener(rotation) } catch (e: Throwable) {}
        stopEncode()
        ready = false
        try {
            vd?.release()
        } catch (e: Throwable) {
        }
        vd = null
        try {
            proj.stop()
        } catch (e: Throwable) {
        }
    }
}

/** Направляет кадры в соединение; если сеть не успевает — пропускает кадры до следующего ключевого. */
class Streamer(private val link: Link, private val type: Int, private val cap: Capture, private val backlog: Int = 6) {
    @Volatile
    private var waitKey = false

    fun sink(data: ByteArray, key: Boolean) {
        if (waitKey && !key) return
        if (link.sendVideo(type, key, data, backlog)) {
            if (key) waitKey = false
        } else {
            waitKey = true
            cap.requestKey()
        }
    }
}

/** Служба нужна, чтобы Android разрешил запись экрана. Работает, пока выдано разрешение. */
class CaptureService : Service() {
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        try {
            Session.capture?.followRotation(newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        } catch (e: Throwable) {
        }
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "stop"
        const val ACTION_DARK = "dark"

        fun start(ctx: Context, code: Int, data: Intent) {
            val i = Intent(ctx, CaptureService::class.java)
            i.putExtra(EXTRA_CODE, code)
            i.putExtra(EXTRA_DATA, data)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            Session.capture?.release()
            Session.capture = null
            ctx.stopService(Intent(ctx, CaptureService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DARK) {
            if (!ScreenOff.show(this)) android.widget.Toast.makeText(this,
                L.t("Разрешите Пульту «Поверх других приложений» (Настройки → Приложения → Пульт)"), android.widget.Toast.LENGTH_LONG).show()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            ScreenOff.hide(this)
            Session.capture?.release()
            Session.capture = null
            stopForeground(true)
            stopSelf()
            return START_NOT_STICKY
        }
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("pult_cap2", L.t("Показ экрана"), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_SECRET })
        }
        val n = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "pult_cap2") else Notification.Builder(this)
        n.setContentTitle(L.t("Пульт: показ экрана разрешён")).setContentText(L.t("Экран можно передавать на подключённое устройство"))
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_lock_power_off, L.t("Погасить экран"),
                android.app.PendingIntent.getService(this, 22, Intent(this, CaptureService::class.java).setAction(ACTION_DARK),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_delete, L.t("Остановить"),
                android.app.PendingIntent.getService(this, 21, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)).build())
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(11, n.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(11, n.build())
            }
            if (data != null) {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val proj = mpm.getMediaProjection(code, data)
                Session.capture?.release()
                Session.capture = Capture(this, proj)
            }
        } catch (e: Throwable) {
            Session.capture = null
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ScreenOff.hide(this)
        Session.capture?.release()
        Session.capture = null
        super.onDestroy()
    }
}
