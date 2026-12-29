package com.kino.app.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.kino.app.Trail

/** Плеер поверх нашего экрана для роликов YouTube, которые VLC не играет: сайт YouTube ([YtEmbed]) или поток HLS ([YtHls]). */
interface YtPlayer : PlaybackService.Ext {
    var cb: YtEmbed.Callback?
    val view: View
    /** 1 играет, 2 пауза, 3 буферизация, 0 конец, -1 ещё не началось */
    val state: Int
    val captions: Boolean
    val videoId: String?
    /** качества, которые можно выбрать руками (высота кадра, лучшие первыми); пусто — выбора нет */
    val heights: List<Int> get() = emptyList()
    /** какое качество идёт сейчас (0 — неизвестно) */
    val height: Int get() = 0
    fun pickHeight(h: Int) {}
    fun setCaptions(on: Boolean)
    fun release()
    fun toggle() = if (playing) pause() else play()
    fun seekBy(ms: Long) = seekTo((timeMs + ms).coerceIn(0, if (lenMs > 0) lenMs else Long.MAX_VALUE))
}

/**
 * Ролик YouTube, у которого есть только поток HLS (часть детских). VLC на таких потоках падает вместе с Kino:
 * внутри его разбора HLS срабатывает аварийная проверка времени кадров (FakeESOut), перехватить её нельзя.
 * Поэтому HLS играет ExoPlayer. Качество — одно на весь ролик: сам плеер его не меняет.
 */
@SuppressLint("ViewConstructor")
@OptIn(UnstableApi::class)
class YtHls(ctx: Context) : YtPlayer {
    companion object {
        /** поток не пошёл — экран пробует плеер сайта YouTube */
        const val FAILED = -102
        private const val START_MS = 45_000L

        /** Готовый ролик YouTube потоком HLS. Прямые эфиры не трогаем — они как раньше. */
        fun handles(url: String) = url.contains("googlevideo.com/api/manifest/hls") && !url.contains("yt_live_broadcast")
    }

    private val app = ctx.applicationContext
    private val ui = Handler(Looper.getMainLooper())
    private var released = false
    override var cb: YtEmbed.Callback? = null
    override var videoId: String? = null; private set
    override var captions = false; private set
    override var heights: List<Int> = emptyList(); private set
    override val height: Int get() = exo.videoFormat?.height ?: 0
    private var retries = 0
    private var started = false

    private val exo: ExoPlayer = ExoPlayer.Builder(app)
        .setMediaSourceFactory(DefaultMediaSourceFactory(app).setDataSourceFactory(
            androidx.media3.datasource.DefaultDataSource.Factory(app, DefaultHttpDataSource.Factory()
                .setUserAgent(com.kino.app.ui.Play.currentUa).setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000))))
        // аудиофокус держит служба — как и для VLC
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
        .build()

    private val texture = TextureView(ctx)
    private val cue = TextView(ctx).apply {
        setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
        setShadowLayer(6f, 0f, 0f, Color.BLACK); visibility = View.GONE
    }
    private var ratio = 16f / 9f
    /** касания не забирает: жесты и кнопки — у экрана Kino поверх */
    override val view: View = object : FrameLayout(ctx) {
        override fun dispatchTouchEvent(e: android.view.MotionEvent) = false
        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
            if (w > 0 && h > 0) {
                val lp = texture.layoutParams
                if (w > h * ratio) { lp.height = h; lp.width = (h * ratio).toInt() } else { lp.width = w; lp.height = (w / ratio).toInt() }
            }
            super.onMeasure(wSpec, hSpec)
        }
    }.apply {
        setBackgroundColor(Color.BLACK); isFocusable = false
        addView(texture, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val m = (24 * resources.displayMetrics.density).toInt()
        addView(cue, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(m, 0, m, m) })
    }

    override val state: Int get() = when (exo.playbackState) {
        Player.STATE_ENDED -> 0
        Player.STATE_BUFFERING -> 3
        Player.STATE_READY -> if (exo.playWhenReady) 1 else 2
        else -> -1
    }
    override val playing get() = exo.playWhenReady && (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING)
    override val timeMs: Long get() = exo.currentPosition.coerceAtLeast(0)
    override val shape: Float get() = ratio
    override val lenMs: Long get() = exo.duration.let { if (it == C.TIME_UNSET || it < 0) 0L else it }

    private val poll = object : Runnable {
        override fun run() {
            if (released) return
            if (!started && playing && exo.playbackState == Player.STATE_READY) {
                started = true
                Trail.add("плеер", "HLS играет, ${height}p")
                android.util.Log.i("KinoYT", "playing ok (hls) t=$timeMs ${height}p of $heights")
            }
            if (playing) Awake.ping(app)
            cb?.onTick()
            ui.postDelayed(this, 500)
        }
    }
    private val silent = Runnable { if (!released && !started && exo.playWhenReady) fail("не начал играть за ${START_MS / 1000} с") }

    init {
        exo.setVideoTextureView(texture)
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                if (s == Player.STATE_READY && timeMs > 0) svc()?.extChanged()
                if (s != Player.STATE_ENDED) return
                if (svc()?.loopOne == true) { exo.seekTo(0); exo.play(); return }
                cb?.onTick(); svc()?.extChanged(); cb?.onEnded()
            }
            override fun onPlayWhenReadyChanged(on: Boolean, why: Int) { cb?.onTick(); svc()?.extChanged() }
            override fun onVideoSizeChanged(v: VideoSize) {
                if (v.width > 0 && v.height > 0) { ratio = v.width * v.pixelWidthHeightRatio / v.height; view.requestLayout() }
            }
            override fun onTracksChanged(t: Tracks) {
                heights = t.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                    .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { g.getTrackFormat(it).height } }
                    .filter { it > 0 }.distinct().sortedDescending()
            }
            override fun onCues(c: CueGroup) {
                val s = c.cues.mapNotNull { it.text }.joinToString("\n")
                cue.text = s; cue.visibility = if (captions && s.isNotBlank()) View.VISIBLE else View.GONE
            }
            override fun onPlayerError(e: PlaybackException) {
                android.util.Log.w("KinoYT", "hls error ${e.errorCodeName}", e)
                Trail.add("плеер", "HLS: ${e.errorCodeName}")
                // сеть моргнула — продолжаем с того же места; остальное и после двух попыток — запасной плеер
                if (e.errorCode in 2000..2999 && e.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && retries++ < 2)
                    ui.postDelayed({ if (!released) exo.prepare() }, 1500)
                else fail(e.errorCodeName)
            }
        })
    }

    private fun fail(why: String) {
        Trail.add("плеер", "HLS не пошёл ($why) — плеер YouTube")
        ui.removeCallbacks(silent)
        cb?.onFailed(FAILED)
    }

    /** @param maxH потолок качества: берём лучшее не выше него и держим весь ролик */
    fun load(id: String, hls: String, startMs: Long, maxH: Int, rate: Float, subs: List<Pair<String, String>>) {
        videoId = id; heights = emptyList(); retries = 0; started = false
        limit(maxH)
        val item = MediaItem.Builder().setUri(hls).setMimeType(MimeTypes.APPLICATION_M3U8)
            .setSubtitleConfigurations(subs.map { (name, u) ->
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(u)).setMimeType(MimeTypes.TEXT_VTT).setLabel(name)
                    .setLanguage(Uri.parse(u).getQueryParameter("lang")).build()
            }).build()
        exo.setMediaItem(item, startMs.coerceAtLeast(0))
        setRate(rate)
        exo.prepare(); exo.play()
        ui.removeCallbacks(poll); ui.post(poll)
        ui.removeCallbacks(silent); ui.postDelayed(silent, START_MS)
    }

    private fun limit(h: Int) {
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(Int.MAX_VALUE, h).setForceHighestSupportedBitrate(true)
            .setPreferredTextLanguage("ru").setSelectUndeterminedTextLanguage(true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !captions).build()
    }
    override fun pickHeight(h: Int) = limit(h)

    override fun play() { if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0); exo.play() }
    override fun pause() = exo.pause()
    override fun seekTo(ms: Long) = exo.seekTo(ms.coerceAtLeast(0))
    override fun setRate(r: Float) = exo.setPlaybackSpeed(r.coerceIn(0.25f, 4f))
    override fun setCaptions(on: Boolean) {
        captions = on; if (!on) cue.visibility = View.GONE
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !on).build()
    }

    private fun svc() = PlaybackService.instance?.takeIf { it.ext === this }

    override fun release() {
        if (released) return
        released = true
        svc()?.let { it.savePos(); it.attachExt(null) }
        ui.removeCallbacksAndMessages(null)
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        exo.release()
    }
}
