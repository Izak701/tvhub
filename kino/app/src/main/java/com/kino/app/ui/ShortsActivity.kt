package com.kino.app.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.IBinder
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.kino.app.R
import com.kino.app.data.YtStore
import com.kino.app.player.PlaybackService
import com.kino.app.player.YouTube
import com.kino.app.player.StreamProxy
import com.kino.app.player.YtAccount
import com.kino.app.player.YtEmbed
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource

/**
 * Shorts — отдельный экран, как в YouTube (не обычный плеер):
 * видео во весь экран по вертикали, справа 👍 👎 💬 ↗ ⋮ и канал, снизу канал, «Подписаться», название,
 * тонкая красная полоса. Телефон: смахнуть вверх/вниз — следующий/предыдущий, нажатие — пауза,
 * двойное нажатие — «нравится». ТВ: видео по центру, пульт вверх/вниз — листать, «ОК» — пауза, вправо — кнопки.
 */
@OptIn(UnstableApi::class)
class ShortsActivity : AppCompatActivity() {

    companion object {
        private val QUERIES = listOf("shorts", "#shorts", "смешные shorts", "shorts приколы", "shorts тренды", "shorts игры", "shorts музыка",
            "shorts факты", "shorts животные", "shorts спорт", "shorts кино", "shorts лайфхаки", "shorts еда", "shorts танцы", "shorts майнкрафт")

        /** Каждый раз новая лента: аккаунт + случайные темы, без уже просмотренных, вперемешку. */
        fun freshFeed(seen: Set<String>): List<YouTube.Vid> {
            val out = LinkedHashMap<String, YouTube.Vid>()
            for (q in QUERIES.shuffled().take(2)) runCatching { YtAccount.shortsPage(null, q).items }.getOrDefault(emptyList())
                .forEach { v -> YouTube.videoId(v.url)?.let { out.putIfAbsent(it, v) } }
            val fresh = out.filterKeys { it !in seen }.values.shuffled()
            return if (fresh.size >= 8) fresh else (fresh + out.filterKeys { it in seen }.values.shuffled())
        }

        private const val SEEN = "shorts_seen"
        fun seen(c: Context): Set<String> = c.getSharedPreferences("yt_shorts", Context.MODE_PRIVATE).getString(SEEN, "").orEmpty()
            .split(',').filter { it.isNotBlank() }.toHashSet()
        fun markSeen(c: Context, uri: String) {
            val id = YouTube.videoId(uri) ?: return
            val sp = c.getSharedPreferences("yt_shorts", Context.MODE_PRIVATE)
            val l = sp.getString(SEEN, "").orEmpty().split(',').filter { it.isNotBlank() && it != id } + id
            sp.edit().putString(SEEN, l.takeLast(600).joinToString(",")).apply()
        }

        fun open(ctx: Context, uris: List<String>, names: List<String>, index: Int) {
            // мини-плеер не закрываем: видео встаёт на паузу и продолжится, когда выйдете из Shorts
            ctx.startActivity(Intent(ctx, ShortsActivity::class.java)
                .putStringArrayListExtra("uris", ArrayList(uris))
                .putStringArrayListExtra("names", ArrayList(names))
                .putExtra("index", index)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    private val tv by lazy { isTv(this) }
    private lateinit var title: TextView
    private lateinit var channel: TextView
    private lateinit var avatar: ImageView
    private lateinit var sub: TextView
    private lateinit var likeV: TextView
    private lateinit var progress: SeekBar
    private lateinit var clock: TextView      // время над шкалой, пока её двигают
    private lateinit var trouble: LinearLayout // ролик не открылся: причина и «Повторить»
    private lateinit var troubleText: TextView
    private lateinit var qualityV: TextView
    private var sliding = false
    private lateinit var pauseIcon: ImageView
    private lateinit var column: LinearLayout
    private var channelUrl: String? = null
    private var loadingMore = false
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()

    // ---------- свой плеер Shorts: два «слота», следующий ролик заранее загружен на паузе ----------
    data class Item(val uri: String, val name: String)
    private val items = ArrayList<Item>()
    private var idx = 0
    private lateinit var cur: Slot      // на экране
    private lateinit var spare: Slot    // соседний (обычно следующий) — грузится заранее
    private var userPaused = false

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    /** Качество Shorts, выбранное руками (короткая сторона кадра); 0 — авто. */
    private var wantH: Int get() = prefs.getInt("shorts_h", 0); set(v) { prefs.edit().putInt("shorts_h", v).apply() }

    private fun autoH(): Int {
        prefs.getInt("yt_max_h", 0).let { if (it > 0) return it }
        val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        return if (cm.isActiveNetworkMetered) 720 else 1080
    }

    /** Лучшее не выше выбранного; всё выше — самое лёгкое из того, что есть. */
    private fun pick(l: List<PlaybackService.Quality>): PlaybackService.Quality {
        val cap = wantH.takeIf { it > 0 } ?: autoH()
        val real = l.filter { it.height > 0 }
        return real.filter { it.height <= cap }.maxByOrNull { it.height } ?: real.minByOrNull { it.height } ?: l.first()
    }

    // сведения о следующих роликах — заранее: они грузятся дольше самого видео
    private val ahead = java.util.concurrent.Executors.newFixedThreadPool(2)

    /**
     * Ролик и его плеер. Играет ExoPlayer: видео и звук он держит вместе, запасной слот стоит на паузе, а не играет с громкостью 0, —
     * поэтому звук при листании и на втором круге не теряется. Не пошло — свежие ссылки, затем поток HLS, затем плеер самого YouTube.
     */
    private inner class Slot {
        private val texture = TextureView(this@ShortsActivity)
        private var ratio = 9f / 16f
        /** Вертикальное видео заполняет экран, широкое и квадратное видно целиком. */
        private val video = object : FrameLayout(this@ShortsActivity) {
            override fun onMeasure(wSpec: Int, hSpec: Int) {
                val w = MeasureSpec.getSize(wSpec); val h = MeasureSpec.getSize(hSpec)
                if (w > 0 && h > 0) {
                    val fill = !tv && ratio < 0.66f
                    val lp = texture.layoutParams
                    if ((w > h * ratio) != fill) { lp.height = h; lp.width = (h * ratio).toInt() } else { lp.width = w; lp.height = (w / ratio).toInt() }
                }
                super.onMeasure(wSpec, hSpec)
            }
        }.apply { addView(texture, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)) }
        val box = FrameLayout(this@ShortsActivity).apply { setBackgroundColor(Color.BLACK) }
        // обложка поверх видео, пока не пошёл первый кадр (без чёрного экрана)
        val cover = ImageView(this@ShortsActivity).apply { scaleType = if (tv) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.BLACK) }
        var uri: String? = null
        var ready = false       // первый кадр показан
        var active = false      // этот слот сейчас на экране (играет со звуком)
        var failed: String? = null
        var streams: List<PlaybackService.Quality> = emptyList(); private set
        var height = 0; private set
        private var stage = 0   // 0 — обычные ссылки, 1 — свежие, 2 — HLS, 3 — плеер YouTube
        private var netTries = 0
        private var token = 0
        private var embed: YtEmbed? = null

        private val exo = ExoPlayer.Builder(this@ShortsActivity, DefaultRenderersFactory(this@ShortsActivity).setEnableDecoderFallback(true))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 40_000, 300, 1200).setPrioritizeTimeOverSizeThresholds(true).build())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true).build()

        init {
            box.addView(video, FrameLayout.LayoutParams(-1, -1)); box.addView(cover, FrameLayout.LayoutParams(-1, -1))
            exo.repeatMode = Player.REPEAT_MODE_ONE   // Shorts крутятся по кругу
            exo.setVideoTextureView(texture)
            exo.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() = shown()
                override fun onVideoSizeChanged(v: VideoSize) { if (v.width > 0 && v.height > 0) { ratio = v.width * v.pixelWidthHeightRatio / v.height; video.requestLayout() } }
                override fun onPlaybackStateChanged(s: Int) { if (s == Player.STATE_READY) { netTries = 0; if (active) { trouble.visibility = View.GONE; preloadNext() } } }
                override fun onPlayWhenReadyChanged(on: Boolean, why: Int) {
                    // звук забрало другое приложение или вынули наушники
                    if (active && !on && why != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) { userPaused = true; pauseIcon.visibility = View.VISIBLE }
                }
                override fun onPlayerError(e: PlaybackException) {
                    android.util.Log.w("KinoShorts", "stage $stage ${e.errorCodeName} $uri")
                    val net = e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                    if (net && netTries++ < 2) { val t = token; ui.postDelayed({ if (t == token && !isFinishing) exo.prepare() }, 1200); return }
                    next(e.errorCodeName)
                }
            })
        }

        val playing get() = embed?.playing ?: exo.playWhenReady
        val timeMs get() = embed?.timeMs ?: exo.currentPosition.coerceAtLeast(0)
        val lenMs get() = embed?.lenMs ?: exo.duration.let { if (it == C.TIME_UNSET || it < 0) 0L else it }
        val loaded get() = embed != null || exo.mediaItemCount > 0

        private fun shown() { if (ready) return; ready = true; cover.animate().alpha(0f).setDuration(160).withEndAction { cover.visibility = View.GONE }.start() }

        /** Загрузить ролик: на экране — сразу играть, запасной — до первого кадра и на паузу. */
        fun load(u: String, at: Long = 0, again: Boolean = false) {
            if (u == uri && failed == null && !again) return
            clear()
            uri = u; stage = 0; netTries = 0
            if (at == 0L) { cover.animate().cancel(); cover.alpha = 1f; cover.visibility = View.VISIBLE; thumbInto(cover, u) }
            open(at)
        }

        private fun open(at: Long) {
            val u = uri ?: return
            val t = ++token
            Thread {
                val q = runCatching { if (YouTube.isYoutube(u)) YouTube.shortStreams(u) else listOf(PlaybackService.Quality("", u, 1)) }
                ui.post {
                    if (t != token || isFinishing || isDestroyed) return@post
                    val l = q.getOrNull()
                    if (l == null) {
                        val e = q.exceptionOrNull()!!
                        // нет связи — ждём её на этом же ролике, а не листаем дальше
                        if (e is java.io.IOException && netTries++ < 4) { if (active) say("Нет связи, пробую снова…"); ui.postDelayed({ if (t == token) open(at) }, 1500L * netTries); return@post }
                        stage = 2; next(YouTube.explain(e), at); return@post
                    }
                    streams = l
                    start(if (stage == 2) l.firstOrNull { it.height == 0 } ?: pick(l) else pick(l), at)
                }
            }.start()
        }

        private fun wrap(u: String) = if (u.contains("googlevideo.com/videoplayback") && prefs.getBoolean("yt_chunks", true)) StreamProxy.wrapYoutube(u) else u

        private fun start(q: PlaybackService.Quality, at: Long) {
            val http = DefaultHttpDataSource.Factory().setUserAgent(Play.currentUa).setConnectTimeoutMs(12_000).setReadTimeoutMs(20_000)
            val src = if (q.height == 0) DefaultMediaSourceFactory(http).createMediaSource(MediaItem.Builder().setUri(q.url).setMimeType(MimeTypes.APPLICATION_M3U8).build()) else {
                val f = ProgressiveMediaSource.Factory(http)
                val v = f.createMediaSource(MediaItem.fromUri(wrap(q.url.orEmpty())))
                q.audio?.let { MergingMediaSource(true, true, v, f.createMediaSource(MediaItem.fromUri(wrap(it)))) } ?: v
            }
            height = q.height
            exo.setMediaSource(src, at)
            exo.playWhenReady = active && !userPaused
            exo.prepare()
            if (active) paintQuality()
        }

        /** Не пошло: следующий способ открыть этот же ролик. */
        private fun next(why: String, at: Long = timeMs) {
            val u = uri ?: return
            stage++
            when {
                stage == 1 -> { YouTube.forget(u); open(at) }
                stage == 2 && streams.any { it.height == 0 } -> open(at)
                // плеер YouTube начинает играть сам: запасному слоту он понадобится, только когда выйдет на экран
                !active -> failed = why
                stage <= 3 && YouTube.videoId(u) != null -> { stage = 3; site(YouTube.videoId(u)!!, at) }
                else -> { failed = why; say("Не удалось открыть ролик.\n$why", true) }
            }
        }

        private fun site(id: String, at: Long) {
            exo.stop(); exo.clearMediaItems()
            val e = YtEmbed(this@ShortsActivity); embed = e
            val t = token
            e.cb = object : YtEmbed.Callback {
                override fun onTick() { if (t == token && e.playing) { shown(); if (active) trouble.visibility = View.GONE } }
                override fun onEnded() { if (t == token) { e.seekTo(0); e.play() } }
                override fun onFailed(code: Int) { if (t != token) return; drop(); val r = YouTube.refusal(id); failed = r.ifEmpty { "YouTube ответил ошибкой $code" }; if (active) say("Не удалось открыть ролик.\n$failed", true) }
            }
            box.addView(e.view, 1, FrameLayout.LayoutParams(-1, -1))
            e.load(id, at / 1000)
            height = 0; if (active) paintQuality()
        }

        private fun drop() { embed?.release(); embed = null }

        fun play() { embed?.play() ?: run { exo.playWhenReady = true } }
        fun pause() { embed?.pause() ?: run { exo.playWhenReady = false } }
        fun seekTo(ms: Long) { val to = ms.coerceIn(0, if (lenMs > 0) lenMs - 100 else Long.MAX_VALUE); embed?.seekTo(to) ?: exo.seekTo(to) }

        /** То же место в другом качестве. */
        fun reload() { uri?.let { load(it, timeMs, true) } }

        /** Слот выходит на экран. */
        fun activate() {
            active = true
            if (failed != null) uri?.let { load(it, 0, true) } else if (!userPaused) play()
            paintQuality()
        }

        /** Слот уходит с экрана — сразу на паузу (никакого звука предыдущего ролика). */
        fun deactivate() {
            active = false
            // плеер сайта в фоне не держим: он тяжёлый и грузится заново быстро
            if (embed != null) { drop(); failed = "embed" } else exo.playWhenReady = false
        }

        private fun clear() { token++; drop(); exo.stop(); exo.clearMediaItems(); uri = null; ready = false; failed = null; streams = emptyList(); height = 0 }
        fun release() { clear(); exo.release() }
    }

    /** Надпись посреди экрана; [stop] — дальше само не пойдёт, показываем «Повторить» и «Дальше». */
    private fun say(s: String, stop: Boolean = false) {
        troubleText.text = s
        for (i in 1 until trouble.childCount) trouble.getChildAt(i).visibility = if (stop) View.VISIBLE else View.GONE
        trouble.visibility = View.VISIBLE
        if (stop && tv) trouble.getChildAt(1).requestFocus()
    }

    private fun paintQuality() { qualityV.text = if (cur.height > 0) "${cur.height}p" else "Качество" }

    private fun qualityMenu() {
        val l = cur.streams.map { it.height }.filter { it > 0 }.distinct().sortedDescending()
        if (l.isEmpty()) { toast(if (cur.loaded) "У этого ролика только одно качество" else "Ролик ещё загружается"); return }
        YtSheet.choice(this, "Качество Shorts", listOf("Авто (до ${autoH()}p)") + l.map { "${it}p" }, if (wantH == 0) 0 else l.indexOf(cur.height) + 1) { w ->
            wantH = if (w == 0) 0 else l[w - 1]
            if (pick(cur.streams).height != cur.height) cur.reload()
            // заранее загруженный следующий — тоже в новом качестве
            if (spare.streams.isNotEmpty() && pick(spare.streams).height != spare.height) spare.reload()
        }
    }

    /** Остановить то, что играло до Shorts (обычный плеер, мини-плеер). */
    private val stopOther = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            val s = (b as PlaybackService.LocalBinder).service
            // пауза, а не закрытие: после Shorts видео продолжится само
            if (s.isPlayingNow()) { s.pause(); pausedOther = true }
            runCatching { unbindService(this) }
        }
        override fun onServiceDisconnected(n: ComponentName?) {}
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        // сразу нужная ориентация — без мелькания обычного плеера
        requestedOrientation = if (tv) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val uris = intent.getStringArrayListExtra("uris").orEmpty()
        val names = intent.getStringArrayListExtra("names").orEmpty()
        uris.forEachIndexed { i, u -> items += Item(u, names.getOrNull(i)?.ifBlank { "Shorts" } ?: "Shorts") }
        idx = intent.getIntExtra("index", 0).coerceIn(0, (items.size - 1).coerceAtLeast(0))
        runCatching { bindService(Intent(this, PlaybackService::class.java), stopOther, 0) }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val h = resources.displayMetrics.heightPixels
        cur = Slot(); spare = Slot()
        for (sl in listOf(spare, cur)) root.addView(sl.box, if (tv) FrameLayout.LayoutParams(h * 9 / 16, -1, Gravity.CENTER_HORIZONTAL) else FrameLayout.LayoutParams(-1, -1))
        spare.box.visibility = View.INVISIBLE
        // всё поверх видео (подписи, кнопки) едет вместе с текущим роликом
        page = FrameLayout(this)
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        // затемнение снизу, чтобы читались подписи
        page.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(-1, px(260f), Gravity.BOTTOM))
        pauseIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_play); setColorFilter(Color.WHITE); visibility = View.GONE
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
            setPadding(px(18f), px(18f), px(18f), px(18f))
        }
        page.addView(pauseIcon, FrameLayout.LayoutParams(px(76f), px(76f), Gravity.CENTER))
        burst = ImageView(this).apply { setImageResource(R.drawable.ic_yt_heart_on); setColorFilter(Color.WHITE); alpha = 0f }
        page.addView(burst, FrameLayout.LayoutParams(px(110f), px(110f), Gravity.CENTER))

        // справа — как в Shorts: значок и подпись под ним
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        // как в новом YouTube: ♡ число, комментарии, «Поделиться», «Сохранить»
        likeV = side(R.drawable.ic_yt_heart, "Нравится") { setLike(YtStore.rating(this, curItem()?.uri ?: "") != 1) }
        column.addView(likeV)
        column.addView(side(R.drawable.ic_yt_comment, "Коммент.") { comments() })
        column.addView(side(R.drawable.ic_yt_share, "Поделиться") { share() })
        saveV = side(R.drawable.ic_yt_save, "Сохранить") { saveCur() }
        saveV.setOnLongClickListener { curVidS()?.let { YtSave.show(this, it) }; true }
        column.addView(saveV)
        qualityV = side(R.drawable.ic_layers, "Качество") { qualityMenu() }
        column.addView(qualityV)
        page.addView(column, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply {
            setMargins(0, 0, if (tv) (resources.displayMetrics.widthPixels - h * 9 / 16) / 2 - px(80f) else px(2f), px(70f)) })

        // снизу слева — канал, «Подписаться», название
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        avatar = ImageView(this).apply { clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
        chRow.addView(avatar, LinearLayout.LayoutParams(px(40f), px(40f)).apply { marginEnd = px(10f) })
        channel = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15.5f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1; shadow() }
        chRow.addView(channel, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        // аватар и имя автора — на его канал, как в YouTube
        for (v in listOf<View>(avatar, channel)) v.setOnClickListener { channelUrl?.let { YtChannelActivity.openAny(this, it) } }
        sub = YtSheet.subscribeButton(this, false) { b -> channelUrl?.let { subscribe(it, channel.text.toString(), b.tag as Boolean) } }
            .apply { textSize = 14f; setPadding(px(16f), px(8f), px(16f), px(8f)) }
        chRow.addView(sub)
        info.addView(chRow)
        title = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15.5f; maxLines = 2; setPadding(0, px(12f), 0, 0); shadow()
            ellipsize = android.text.TextUtils.TruncateAt.END }
        info.addView(title)
        val side = if (tv) (resources.displayMetrics.widthPixels - h * 9 / 16) / 2 else 0
        page.addView(info, FrameLayout.LayoutParams(if (tv) h * 9 / 16 - px(90f) else -1, -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(side + px(14f), 0, if (tv) 0 else px(76f), px(46f)) })

        // шкала: видно, где сейчас ролик, и можно потянуть в любое место
        progress = SeekBar(this).apply {
            max = 1000; isFocusable = false; splitTrack = false
            progressTintList = ColorStateList.valueOf(0xFFFF0033.toInt()); progressBackgroundTintList = ColorStateList.valueOf(0x66FFFFFF)
            thumbTintList = ColorStateList.valueOf(0xFFFF0033.toInt())
            setPadding(px(14f), 0, px(14f), 0); contentDescription = "Место в ролике"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(b: SeekBar) { sliding = true; showClock(b.progress) }
                override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { if (user) showClock(p) }
                override fun onStopTrackingTouch(b: SeekBar) { sliding = false; clock.visibility = View.GONE; if (cur.lenMs > 0) cur.seekTo(cur.lenMs * b.progress / 1000) }
            })
        }
        page.addView(progress, FrameLayout.LayoutParams(if (tv) h * 9 / 16 else -1, px(34f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(if (tv) 4f else 8f) })
        clock = TextView(this).apply { setTextColor(Color.WHITE); textSize = 22f; typeface = Typeface.DEFAULT_BOLD; shadow(); visibility = View.GONE
            setPadding(px(16f), px(8f), px(16f), px(8f)); background = GradientDrawable().apply { cornerRadius = px(20f).toFloat(); setColor(0x99000000.toInt()) } }
        page.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(140f) })
        trouble = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE; setPadding(px(20f), px(18f), px(20f), px(18f))
            background = GradientDrawable().apply { cornerRadius = px(20f).toFloat(); setColor(0xCC000000.toInt()) } }
        troubleText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; maxLines = 6 }
        trouble.addView(troubleText)
        for ((t, go) in listOf<Pair<String, () -> Unit>>("Повторить" to { trouble.visibility = View.GONE; curItem()?.let { YouTube.forget(it.uri); cur.load(it.uri, 0, true) } }, "Следующий ролик" to { trouble.visibility = View.GONE; go(1) }))
            trouble.addView(TextView(this).apply { text = t; setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; isFocusable = true; isClickable = true
                setPadding(px(20f), px(10f), px(20f), px(10f)); setBackgroundResource(R.drawable.bg_chip_btn); setOnClickListener { go() } }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(12f) })
        page.addView(trouble, FrameLayout.LayoutParams(px(300f), -2, Gravity.CENTER))

        // сверху: назад слева (как стрелка в Shorts)
        root.addView(ImageButton(this).apply {
            topViews += this
            setImageResource(R.drawable.ic_back); setColorFilter(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); contentDescription = "Назад"
            setPadding(px(12f), px(12f), px(12f), px(12f)); setOnClickListener { finish() }; isFocusable = !tv
        }, FrameLayout.LayoutParams(px(48f), px(48f), Gravity.TOP or Gravity.START).apply { setMargins(px(4f), px(24f), 0, 0) })
        // сверху справа — 🔍 и ⋯, как в Shorts
        if (!tv) root.addView(LinearLayout(this).apply {
            topViews += this
            fun top(ic: Int, d: String, click: () -> Unit) = ImageButton(this@ShortsActivity).apply {
                setImageResource(ic); setColorFilter(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); contentDescription = d
                setPadding(px(11f), px(11f), px(11f), px(11f)); scaleType = ImageView.ScaleType.FIT_CENTER; setOnClickListener { click() } }
            addView(top(R.drawable.ic_search, "Поиск") {
                startActivity(Intent(this@ShortsActivity, YouTubeActivity::class.java).putExtra("search", true)); finish() }, LinearLayout.LayoutParams(px(48f), px(48f)))
            addView(top(R.drawable.ic_yt_more_h, "Ещё") { menu() }, LinearLayout.LayoutParams(px(48f), px(48f)))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, px(24f), px(4f), 0) })

        // жесты: нажатие — пауза, двойное — 👍, тянуть вверх/вниз — лента едет за пальцем
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (!dragging) togglePause(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { likeBurst(); if (YtStore.rating(this@ShortsActivity, curItem()?.uri ?: "") != 1) setLike(true); return true }
        })
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        var downY = 0f
        var vt: android.view.VelocityTracker? = null
        root.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY; dragging = false
                    vt?.recycle(); vt = android.view.VelocityTracker.obtain()
                    if (anim?.isRunning == true) anim?.end()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (!dragging && kotlin.math.abs(dy) > slop) dragging = true
                    if (dragging) {
                        val dir = if (dy < 0) 1 else -1
                        if (dir != peekDir) preparePeek(dir)
                        setOffset(if (canGo(dir)) dy else dy * 0.25f)
                    }
                }
            }
            vt?.addMovement(e)
            if ((e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) && dragging) {
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                val dy = page.translationY
                val dir = if (dy < 0) 1 else -1
                val fast = kotlin.math.abs(vy) > 900 && (vy < 0) == (dy < 0)
                if (e.actionMasked == MotionEvent.ACTION_UP && canGo(dir) && (kotlin.math.abs(dy) > page.height * 0.18f || fast)) slideTo(dir)
                else {
                    if (dir > 0 && !canGo(1) && kotlin.math.abs(dy) > page.height * 0.08f) more()
                    settle()
                }
                page.postDelayed({ dragging = false }, 50)
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { vt?.recycle(); vt = null }
            gd.onTouchEvent(e); true
        }
        setContentView(root)
        if (items.isNotEmpty()) { cur.active = true; cur.load(items[idx].uri); lookAhead(); updateInfo()
            com.kino.app.data.Repo.touchRecent(items[idx].uri, items[idx].name); markSeen(this, items[idx].uri) }
    }

    private fun showClock(p: Int) { val len = cur.lenMs; clock.text = "${PlayerActivity.fmt(len * p / 1000)} / ${PlayerActivity.fmt(len)}"; clock.visibility = View.VISIBLE }

    private val tick = object : Runnable {
        override fun run() {
            val len = cur.lenMs
            if (!sliding && len > 0) progress.progress = (cur.timeMs * 1000 / len).toInt()
            ui.postDelayed(this, 200)
        }
    }

    /** Сведения о трёх следующих роликах: когда до них долистают, останется взять само видео. */
    private fun lookAhead() {
        for (k in 1..3) items.getOrNull(idx + k)?.uri?.let { u -> runCatching { ahead.execute { if (!isDestroyed) runCatching { YouTube.info(u) } } } }
        if (idx >= items.size - 3) more()
    }

    /** Следующий ролик — заранее в запасной слот, на паузе. Зовём, когда текущий уже играет: сеть сначала ему. */
    private fun preloadNext() {
        if (peekDir < 0) return
        items.getOrNull(idx + 1)?.let { if (spare.uri != it.uri) spare.load(it.uri) }
        if (idx >= items.size - 3) more()
    }

    private fun TextView.shadow() = setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt())

    private fun side(icon: Int, label: String, click: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Color.WHITE); gravity = Gravity.CENTER; shadow()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setCompoundDrawablesWithIntrinsicBounds(null, ContextCompat.getDrawable(context, icon)?.mutate()?.apply { setTint(Color.WHITE); setBounds(0, 0, px(32f), px(32f)) }, null, null)
        compoundDrawablePadding = px(4f); isFocusable = true; isClickable = true
        setPadding(px(4f), px(8f), px(4f), px(8f))
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(0x55FFFFFF); cornerRadius = px(14f).toFloat() })
        }
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(px(80f), -2).apply { bottomMargin = px(10f) }
    }

    private lateinit var saveV: TextView

    private fun sideIcon(t: TextView, res: Int, on: Boolean) =
        t.setCompoundDrawablesWithIntrinsicBounds(null, ContextCompat.getDrawable(this, res)?.mutate()?.apply {
            setTint(if (on) 0xFFFF0033.toInt() else Color.WHITE); setBounds(0, 0, px(32f), px(32f)) }, null, null)

    /** ♡ и 🔖 — красные и залитые, если отмечены. */
    private fun paintSide() {
        val u = curItem()?.uri ?: return
        sideIcon(likeV, if (YtStore.rating(this, u) == 1) R.drawable.ic_yt_heart_on else R.drawable.ic_yt_heart, YtStore.rating(this, u) == 1)
        sideIcon(saveV, if (YtStore.saved(this, u)) R.drawable.ic_bookmark else R.drawable.ic_yt_save, YtStore.saved(this, u))
    }

    private fun setLike(on: Boolean) {
        val u = curItem()?.uri ?: return
        YtStore.setRating(this, u, if (on) 1 else 0)
        paintSide()
        if (on) YtSheet.pop(likeV, true)
        if (YtAccount.signedIn()) YouTube.videoId(u)?.let { id -> Thread { runCatching { YtAccount.rate(id, if (on) "like" else "removelike") }.onFailure { e -> ui.post { toast("Отметка не сохранилась в YouTube: ${e.message}") } } }.start() }
    }

    private fun curVidS(): YouTube.Vid? {
        val u = curItem()?.uri ?: return null
        return YouTube.Vid(u, curItem()?.name ?: "Shorts", channel.text.toString(), channelUrl.orEmpty(),
            "https://i.ytimg.com/vi/${YouTube.videoId(u)}/oardefault.jpg", -1, -1, 0, "")
    }

    /** 🔖: «Смотреть позже», долгое нажатие — «Сохранить в…». */
    private fun saveCur() {
        val v = curVidS() ?: return
        val now = YtStore.toggleLater(this, v)
        paintSide()
        if (now) YtSheet.pop(saveV, true)
        toast(if (now) "Сохранено в «Смотреть позже»" else "Удалено из «Смотреть позже»")
    }

    private fun togglePause() {
        if (!cur.loaded) return
        if (cur.playing) { cur.pause(); userPaused = true } else { cur.play(); userPaused = false }
        pauseIcon.visibility = if (userPaused) View.VISIBLE else View.GONE
    }

    private fun curItem(): Item? = items.getOrNull(idx)

    /** Подписи под текущий шортс. */
    private fun updateInfo() {
        val c = curItem() ?: return
        title.text = c.name; channel.text = ""; avatar.setImageDrawable(null); likeV.text = "Нравится"; channelUrl = null
        paintSide()
        progress.progress = 0; pauseIcon.visibility = View.GONE; trouble.visibility = View.GONE
        val u = c.uri
        Thread {
            val i = runCatching { YouTube.info(u) }.getOrNull() ?: return@Thread
            ui.post {
                if (curItem()?.uri != u || isFinishing) return@post
                title.text = i.name
                channel.text = i.uploaderName.orEmpty().let { if (it.startsWith("@")) it else "@" + it.replace(" ", "") }
                channelUrl = i.uploaderUrl
                i.uploaderAvatars?.maxByOrNull { it.height }?.url?.let { ImageLoader.load(avatar, it) }
                if (i.likeCount >= 0) likeV.text = Num.short(i.likeCount)
                YtSheet.paintSub(sub, i.uploaderUrl?.let { YtStore.subscribed(this, it) } == true)
            }
        }.start()
    }

    // ---------- листание, как в ленте Shorts ----------
    private lateinit var page: FrameLayout
    private lateinit var burst: ImageView
    private var peekDir = 0
    private var dragging = false
    private var anim: android.animation.ValueAnimator? = null

    private fun canGo(dir: Int): Boolean { val to = idx + dir; return to >= 0 && to <= items.lastIndex }

    /** Обложка шортса (вертикальная, если есть). */
    private fun thumbInto(iv: ImageView, u: String?) {
        iv.setImageDrawable(null)
        val id = YouTube.videoId(u ?: return) ?: return
        iv.tag = id
        ImageLoader.loadBitmap("https://i.ytimg.com/vi/$id/oardefault.jpg") { b ->
            if (iv.tag != id) return@loadBitmap
            if (b != null) iv.setImageBitmap(b)
            else ImageLoader.loadBitmap("https://i.ytimg.com/vi/$id/hqdefault.jpg") { b2 -> if (iv.tag == id && b2 != null) iv.setImageBitmap(b2) }
        }
    }

    /** Подготовить соседний ролик снизу (dir=1) или сверху (dir=−1). */
    private fun preparePeek(dir: Int) {
        peekDir = dir
        val target = items.getOrNull(idx + dir)
        if (target != null) { spare.load(target.uri); spare.box.visibility = View.VISIBLE } else spare.box.visibility = View.INVISIBLE
    }

    private fun setOffset(dy: Float) {
        val hgt = page.height.toFloat().coerceAtLeast(1f)
        page.translationY = dy
        cur.box.translationY = dy
        spare.box.translationY = dy + if (peekDir > 0) hgt else -hgt
    }

    /** Отпустили, не дотянув, — вернуть на место. */
    private fun settle() {
        anim?.cancel()
        anim = android.animation.ValueAnimator.ofFloat(page.translationY, 0f).apply {
            duration = 220; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { setOffset(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (page.translationY != 0f) return; spare.box.visibility = View.INVISIBLE; peekDir = 0; if (cur.ready) preloadNext() }
            })
            start()
        }
    }

    /** Доехать до соседнего шортса и включить его. */
    private fun slideTo(dir: Int) {
        if (!canGo(dir)) return
        if (peekDir != dir || spare.box.visibility != View.VISIBLE) { preparePeek(dir); setOffset(page.translationY) }
        val hgt = page.height.toFloat().coerceAtLeast(1f)
        val end = -dir * hgt
        anim?.cancel()
        anim = android.animation.ValueAnimator.ofFloat(page.translationY, end).apply {
            val left = kotlin.math.abs(end - page.translationY) / hgt
            duration = (140 + 220 * left).toLong(); interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { setOffset(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                var done = false
                override fun onAnimationEnd(a: android.animation.Animator) { if (!done) { done = true; switchTo(dir) } }
            })
            start()
        }
    }

    private fun switchTo(dir: Int) {
        val to = idx + dir
        if (to < 0 || to > items.lastIndex) { setOffset(0f); return }
        // старый — сразу без звука; новый уже загружен (или грузится с обложкой) и стартует мгновенно
        cur.deactivate()
        val old = cur; cur = spare; spare = old
        idx = to
        page.translationY = 0f; cur.box.translationY = 0f
        spare.box.translationY = 0f; spare.box.visibility = View.INVISIBLE
        cur.box.bringToFront(); page.bringToFront(); bringTopToFront()
        peekDir = 0; pauseIcon.visibility = View.GONE; userPaused = false; progress.progress = 0
        updateInfo()
        cur.activate()
        com.kino.app.data.Repo.touchRecent(items[idx].uri, items[idx].name)
        markSeen(this, items[idx].uri)
        lookAhead()
        // назад — в запасном уже лежит следующий (тот, что смотрели); вперёд — грузим следующий
        if (cur.ready && (dir > 0 || spare.uri != items.getOrNull(idx + 1)?.uri)) preloadNext()
    }

    /** Кнопки сверху (назад, поиск, ⋯) — всегда поверх роликов. */
    private val topViews = ArrayList<View>()
    private fun bringTopToFront() = topViews.forEach { it.bringToFront() }

    /** Двойное нажатие — большой 👍 посередине, как в YouTube. */
    private fun likeBurst() {
        burst.animate().cancel()
        burst.alpha = 1f; burst.scaleX = 0.3f; burst.scaleY = 0.3f; burst.rotation = -15f
        burst.animate().scaleX(1.1f).scaleY(1.1f).rotation(0f).setStartDelay(0).setDuration(200)
            .setInterpolator(android.view.animation.OvershootInterpolator())
            .withEndAction { burst.animate().alpha(0f).scaleX(1.4f).scaleY(1.4f).setStartDelay(250).setDuration(250).start() }
            .start()
    }

    /** +1 — следующий, −1 — предыдущий (пульт). */
    private fun go(dir: Int) {
        if (anim?.isRunning == true) return
        if (canGo(dir)) { slideTo(dir); return }
        if (dir < 0) { toast("Это первый шортс"); return }
        more { if (canGo(1)) slideTo(1) }
    }

    /** Подгрузить ещё Shorts в конец ленты — заранее, пока смотрите. */
    private fun more(then: (() -> Unit)? = null) {
        if (loadingMore) return
        loadingMore = true
        if (then != null) toast("Загружаю ещё…")
        Thread {
            val have = items.mapNotNull { YouTube.videoId(it.uri) }.toHashSet()
            val seen = seen(this@ShortsActivity)
            val got = freshFeed(seen).filter { YouTube.videoId(it.url) !in have }
            ui.post {
                loadingMore = false
                if (got.isEmpty()) { if (then != null) toast("Больше Shorts не нашлось"); return@post }
                got.forEach { v -> items += Item(v.url, v.title.ifBlank { "Shorts" }) }
                if (spare.uri == null && cur.ready && idx + 1 <= items.lastIndex) spare.load(items[idx + 1].uri)
                then?.invoke()
            }
        }.start()
    }

    private fun subscribe(ch: String, name: String, on: Boolean) {
        if (on) YtStore.subscribe(this, YouTube.Chan(ch, name, null)) else YtStore.unsubscribe(this, ch)
        toast(if (on) "Вы подписались" else "Подписка отменена")
        if (YtAccount.signedIn()) Thread { runCatching {
            val id = YtAccount.channelId(ch) ?: return@runCatching
            if (on) YtAccount.subscribe(id) else YtAccount.unsubscribe(id)
        } }.start()
    }

    private fun comments() {
        val u = curItem()?.uri ?: return
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val wait = TextView(this).apply { text = "Загружаю…"; setTextColor(0xFFAAAAAA.toInt()); textSize = 15f; setPadding(px(16f), px(16f), 0, 0) }
        body.addView(wait)
        val d = YtSheet.show(this, "Комментарии", body)
        Thread {
            val r = runCatching { YouTube.comments(u) }
            ui.post {
                if (!d.isShowing) return@post
                val l = r.getOrNull()
                if (l.isNullOrEmpty()) { wait.text = if (r.isFailure) "Не удалось загрузить комментарии" else "Комментариев нет"; return@post }
                body.removeAllViews()
                l.forEach { c -> body.addView(YtSheet.comment(this, c.author, c.date, c.text, c.likes, c.avatar)) }
            }
        }.start()
    }

    private fun share() {
        val u = curItem()?.uri ?: return
        runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), "Поделиться")) }
    }

    /** ⋮ — описание, канал, обычный плеер. */
    private fun menu() {
        val u = curItem()?.uri ?: return
        val vid = YouTube.Vid(u, curItem()?.name ?: "Shorts", channel.text.toString(), channelUrl.orEmpty(),
            "https://i.ytimg.com/vi/${YouTube.videoId(u)}/oardefault.jpg", -1, -1, 0, "")
        val items = arrayListOf(
            YtSheet.Item(R.drawable.ic_layers, "Качество: " + if (wantH == 0) "авто" else "${wantH}p") { qualityMenu() },
            YtSheet.Item(R.drawable.ic_info, "Описание") { description(u) },
            Favs.ytItem(this, vid),
            YtSheet.Item(R.drawable.ic_list, "Сохранить в плейлист") { YtSave.show(this, vid) },
            YtSheet.Item(R.drawable.ic_bookmark, if (YtStore.isLater(this, u)) "Убрать из «Смотреть позже»" else "Смотреть позже") {
                toast(if (YtStore.toggleLater(this, vid)) "Добавлено в «Смотреть позже»" else "Убрано") },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { share() })
        channelUrl?.let { ch -> items += YtSheet.Item(R.drawable.ic_people, "Канал ${channel.text}") {
            YtChannelActivity.openAny(this, ch) } }
        items += YtSheet.Item(R.drawable.ic_movie, "Открыть в обычном плеере") {
            PlayerActivity.open(this, listOf(u), listOf(curItem()?.name ?: "Shorts"), 0); finish() }
        YtSheet.menu(this, items)
    }

    private fun description(u: String) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(8f), px(16f), px(24f)) }
        val t = TextView(this).apply { text = "Загружаю…"; setTextColor(Color.WHITE); textSize = 14f; setTextIsSelectable(!tv) }
        body.addView(t)
        YtSheet.show(this, "Описание", body)
        Thread {
            val i = runCatching { YouTube.info(u) }.getOrNull()
            ui.post {
                if (i == null) { t.text = "Не удалось загрузить описание"; return@post }
                val desc = i.description?.content.orEmpty()
                val txt: CharSequence = if (i.description?.type?.name == "HTML") androidx.core.text.HtmlCompat.fromHtml(desc, 0) else desc
                t.text = android.text.SpannableStringBuilder().append(i.name).append("\n\n")
                    .append(listOfNotNull(i.likeCount.takeIf { it >= 0 }?.let { "👍 " + Num.short(it) }, i.viewCount.takeIf { it >= 0 }?.let { Num.short(it) + " просмотров" }, Ago.text(i.textualUploadDate)).joinToString(" · "))
                    .append("\n\n").append(txt)
            }
        }.start()
    }

    private val hideClock = Runnable { clock.visibility = View.GONE }
    private fun seekBy(ms: Long) {
        val len = cur.lenMs; if (len <= 0) return
        val to = (cur.timeMs + ms).coerceIn(0, len - 100)
        cur.seekTo(to); showClock((to * 1000 / len).toInt()); ui.removeCallbacks(hideClock); ui.postDelayed(hideClock, 900)
    }

    // гарнитура: 1 нажатие — пауза, 2 — следующий ролик, 3 — предыдущий
    private fun playing(on: Boolean) { if (cur.playing != on) togglePause() }
    private val keys = com.kino.app.player.MediaKeys({ togglePause() }, { playing(true) }, { playing(false) }, { go(1) }, { go(-1) }, { ms -> seekBy(ms) })
    private val session by lazy {
        android.support.v4.media.session.MediaSessionCompat(this, "KinoShorts").apply {
            setCallback(object : android.support.v4.media.session.MediaSessionCompat.Callback() {
                override fun onMediaButtonEvent(i: Intent): Boolean =
                    androidx.core.content.IntentCompat.getParcelableExtra(i, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)?.let(keys::handle) == true || super.onMediaButtonEvent(i)
                override fun onPlay() = playing(true)
                override fun onPause() = playing(false)
                override fun onSkipToNext() = go(1)
                override fun onSkipToPrevious() = go(-1)
            })
            setPlaybackState(android.support.v4.media.session.PlaybackStateCompat.Builder().setActions(
                android.support.v4.media.session.PlaybackStateCompat.ACTION_PLAY_PAUSE or android.support.v4.media.session.PlaybackStateCompat.ACTION_PLAY or android.support.v4.media.session.PlaybackStateCompat.ACTION_PAUSE or
                    android.support.v4.media.session.PlaybackStateCompat.ACTION_SKIP_TO_NEXT or android.support.v4.media.session.PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS)
                .setState(android.support.v4.media.session.PlaybackStateCompat.STATE_PLAYING, -1, 1f).build())
        }
    }

    // ТВ: вверх/вниз — листать, «ОК» — пауза, вправо — к кнопкам, влево — обратно к видео; на паузе влево/вправо — перемотка
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (com.kino.app.player.MediaKeys.isMedia(e.keyCode)) return keys.handle(e)
        if (e.action == KeyEvent.ACTION_DOWN) {
            val onButtons = currentFocus?.parent === column || currentFocus?.parent === trouble
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> if (!onButtons) { go(1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> if (!onButtons) { go(-1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (!onButtons) { togglePause(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (!onButtons && userPaused) { seekBy(5000); return true } else if (!onButtons) { column.getChildAt(0)?.requestFocus(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> if (onButtons) { currentFocus?.clearFocus(); return true } else { seekBy(-5000); return true }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private var wasPlaying = false
    private var pausedOther = false

    override fun onStop() {
        super.onStop()
        wasPlaying = cur.playing
        cur.pause()
        ui.removeCallbacks(tick)
        session.isActive = false
    }

    override fun onStart() {
        super.onStart()
        session.isActive = true
        ui.removeCallbacks(tick); ui.post(tick)
        if (wasPlaying && !userPaused) cur.play()
    }

    override fun onDestroy() {
        session.release()
        ui.removeCallbacksAndMessages(null)
        ahead.shutdownNow()
        if (::cur.isInitialized) { cur.release(); spare.release() }
        // вернулись из Shorts — продолжить видео, которое играло до них
        if (pausedOther) { pausedOther = false; ui.postDelayed({ runCatching { PlaybackService.instance?.let { if (it.current() != null && !it.isPlayingNow()) it.play() } } }, 350) }
        super.onDestroy()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
