package com.kino.app.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kino.app.R
import com.kino.app.data.YtStore
import com.kino.app.player.PlaybackService
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Экран просмотра ролика YouTube на телефоне — как в приложении YouTube:
 * сверху видео 16:9, под ним лента — название, канал, кнопки, комментарии, похожие ролики.
 * Повернул телефон / ⛶ / свайп вверх — полный экран (обычный плеер Kino), свайп вниз — мини-плеер.
 * Фильмы и ТВ-режим сюда не попадают.
 */
class YtWatchActivity : AppCompatActivity() {

    companion object {
        /** Название плейлиста, из которого открыли ролики (null — обычная очередь из ленты: карточку «Плейлист» не показываем). */
        @JvmStatic var listTitle: String? = null
        /** Ролики плейлиста с каналом и длительностью (для панели «Плейлист», как в YouTube) и владелец плейлиста. */
        @JvmStatic var listVids: Map<String, YouTube.Vid> = emptyMap()
        @JvmStatic var listOwner: String? = null
        fun setList(vids: List<YouTube.Vid>, owner: String?) { listVids = vids.associateBy { it.url }; listOwner = owner?.takeIf { it.isNotBlank() } }

        fun open(ctx: Context, uris: List<String>, names: List<String>, index: Int, startAt: Long = -1L,
                 referer: String = "", titleId: String? = null, sourceId: String? = null, listTitle: String? = null) {
            MiniPlayer.active = false
            Companion.listTitle = listTitle
            ctx.startActivity(Intent(ctx, YtWatchActivity::class.java)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putStringArrayListExtra("uris", ArrayList(uris))
                .putStringArrayListExtra("names", ArrayList(names))
                .putExtra("index", index).putExtra("startAt", startAt)
                .putExtra("referer", referer).putExtra("titleId", titleId).putExtra("sourceId", sourceId))
        }

        /** Подходит ли ролик для этого экрана (телефон, YouTube, не Shorts). */
        fun wants(ctx: Context, uris: List<String>, index: Int): Boolean {
            if (isTv(ctx)) return false
            val u = uris.getOrNull(index) ?: return false
            return (YouTube.isYoutube(u) || com.kino.app.player.VkVideo.isVk(u)) && !u.contains("/shorts/") &&
                ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("yt_watch", true)
        }
    }

    private var svc: PlaybackService? = null
    private var bound = false
    private var pendingIntent: Intent? = null
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()
    private fun prefs() = getSharedPreferences("settings", MODE_PRIVATE)
    private fun autoplay() = prefs().getBoolean("yt_autoplay", true)

    // как уходим с экрана: в полный экран / мини-плеер / обычный плеер — тогда не останавливать
    private var leaving: String? = null

    private lateinit var videoBox: FrameLayout
    private lateinit var video: VLCVideoLayout
    private lateinit var controls: FrameLayout
    private lateinit var playBtn: ImageButton
    private lateinit var timeV: TextView
    private lateinit var seek: SeekBar
    private lateinit var line: ProgressBar
    private lateinit var spinner: ProgressBar
    private lateinit var seekHint: TextView
    private lateinit var endCard: FrameLayout
    private lateinit var list: RecyclerView
    private val adapter = FeedAdapter()
    // планшет: в горизонтали — как в YouTube: видео и описание слева, похожие справа
    private val tablet by lazy { resources.configuration.smallestScreenWidthDp >= 600 && !isTv(this) }
    private lateinit var leftCol: LinearLayout
    private lateinit var side: RecyclerView
    private val sideAdapter = SideAdapter()
    private var wide = false
    private var seeking = false

    // ---------- масштаб (кнопка сверху) и «лупа» двумя пальцами ----------
    private val scales = listOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT to "Вписать",
        MediaPlayer.ScaleType.SURFACE_FIT_SCREEN to "По экрану",
        MediaPlayer.ScaleType.SURFACE_FILL to "Растянуть",
        MediaPlayer.ScaleType.SURFACE_16_9 to "16:9",
        MediaPlayer.ScaleType.SURFACE_4_3 to "4:3",
        MediaPlayer.ScaleType.SURFACE_ORIGINAL to "Оригинал")
    private var scaleIdx: Int
        get() = prefs().getInt("yt_scale", 0).coerceIn(0, 5)
        set(v) { prefs().edit().putInt("yt_scale", v).apply() }

    private fun applyScale() {
        svc?.let { s -> runCatching { s.mp.videoScale = scales[scaleIdx].first } }
        // плеер YouTube (встроенный сайт): «По экрану» — увеличиваем само окно, чтобы заполнить без полос
        embed?.view?.let { w ->
            val k = if (scaleIdx == 1 || scaleIdx == 2) coverFactor() else 1f
            w.scaleX = k; w.scaleY = k
        }
    }
    /** во сколько раз надо увеличить картинку 16:9, чтобы закрыть окно без полос */
    private fun coverFactor(): Float {
        val w = videoBox.width.toFloat(); val h = videoBox.height.toFloat()
        if (w <= 0 || h <= 0) return 1f
        val vw: Float; val vh: Float
        if (w / h > 16f / 9f) { vh = h; vw = h * 16f / 9f } else { vw = w; vh = w * 9f / 16f }
        return maxOf(w / vw, h / vh)
    }
    private fun nextScale() {
        scaleIdx = (scaleIdx + 1) % scales.size
        resetZoom(); applyScale()
        seekHint.text = scales[scaleIdx].second
        seekHint.translationX = 0f; seekHint.animate().cancel(); seekHint.alpha = 1f
        seekHint.animate().alpha(0f).setStartDelay(700).setDuration(250).start()
    }

    private var zoom = 1f
    private var lastZoomUri: String? = null
    private fun zoomTarget(): View? = embed?.view ?: if (::video.isInitialized) video else null
    private fun resetZoom() {
        zoom = 1f
        zoomTarget()?.let { it.animate().cancel(); it.scaleX = 1f; it.scaleY = 1f; it.translationX = 0f; it.translationY = 0f }
        if (embed != null) applyScale()
    }
    /** лупа: плавно до 4×, увеличенное двигается пальцем; края не уходят внутрь окна */
    private fun zoomBy(f: Float, fx: Float, fy: Float) {
        val t = zoomTarget() ?: return
        val base = if (embed != null && (scaleIdx == 1 || scaleIdx == 2)) coverFactor() else 1f
        val nz = (zoom * f).coerceIn(1f, 4f)
        val k = nz / zoom
        val cx = videoBox.width / 2f; val cy = videoBox.height / 2f
        t.translationX = (t.translationX - (fx - cx)) * k + (fx - cx)
        t.translationY = (t.translationY - (fy - cy)) * k + (fy - cy)
        zoom = nz
        t.scaleX = base * zoom; t.scaleY = base * zoom
        clampPan()
    }
    private fun panBy(dx: Float, dy: Float) {
        val t = zoomTarget() ?: return
        t.translationX += dx; t.translationY += dy; clampPan()
    }
    private fun clampPan() {
        val t = zoomTarget() ?: return
        val mx = videoBox.width * (t.scaleX - 1f) / 2f; val my = videoBox.height * (t.scaleY - 1f) / 2f
        t.translationX = t.translationX.coerceIn(-mx.coerceAtLeast(0f), mx.coerceAtLeast(0f))
        t.translationY = t.translationY.coerceIn(-my.coerceAtLeast(0f), my.coerceAtLeast(0f))
    }

    /**
     * Картинка снова на этом экране: VLC привязывается к окну заново (после мини-плеера она могла
     * остаться «ни у кого» — звук есть, изображения нет).
     */
    private fun reattach(s: PlaybackService) {
        if (!::video.isInitialized) return
        s.dropPicture()
        runCatching { s.mp.attachViews(video, null, false, false) }
        s.showPicture()
        applyScale()
        video.post { runCatching { s.mp.updateVideoSurfaces() } }
    }
    /** проверка после возврата: картинка не привязалась — привязать ещё раз */
    private fun healVideo(delay: Long) {
        ui.postDelayed({
            val s = svc ?: return@postDelayed
            if (isFinishing || leaving != null || embed != null) return@postDelayed
            val attached = runCatching { s.mp.vlcVout.areViewsAttached() }.getOrDefault(true)
            if (!attached) { android.util.Log.w("KinoYT", "video not attached — reattach"); reattach(s) }
        }, delay)
    }

    private val listener = object : PlaybackService.Listener {
        override fun onVlcEvent(ev: MediaPlayer.Event) {
            when (ev.type) {
                MediaPlayer.Event.Playing -> { spinner.visibility = View.GONE; hideEnd(); stopEmbed(); paintPlay() }
                MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> paintPlay()
                MediaPlayer.Event.Buffering -> spinner.visibility = if (ev.buffering < 100f) View.VISIBLE else View.GONE
                MediaPlayer.Event.TimeChanged -> { if (ev.timeChanged > 0) spinner.visibility = View.GONE; tick() }
                MediaPlayer.Event.Vout -> {
                    applyScale()
                    // вывод пропал, а видео идёт и экран на виду — привязать картинку заново
                    if (ev.voutCount == 0 && svc?.mp?.isPlaying == true && leaving == null && hasWindowFocus()) healVideo(300)
                }
            }
        }
        override fun onStateChanged() {
            hideError()
            // как YouTube: продолжаем с места, где остановились, без вопроса
            svc?.let { s -> if (s.resumeAsk > 0) { hint("с ${fmt(s.resumeAsk)}", "Продолжено с ${fmt(s.resumeAsk)}"); s.resumeAsk = 0 } }
            // переключили ролик — плеер YouTube (если был) ставим на паузу, пока наш плеер пробует новый
            embed?.let { e -> if (e.videoId != svc?.current()?.uri?.let { YouTube.videoId(it) }) e.pause() }
            if (zoom > 1.01f && lastZoomUri != svc?.current()?.uri) resetZoom()
            lastZoomUri = svc?.current()?.uri
            paintPlay(); refreshIfChanged()
        }
        override fun onError(msg: String) { spinner.visibility = View.GONE; showError(msg) }
        override fun onNeedWeb(url: String, stay: Boolean) {
            leaving = "web"; svc?.let { s -> if (s.listener === this) s.listener = null; s.close() }
            startActivity(Intent(this@YtWatchActivity, WebPlayerActivity::class.java).putExtra("url", url).putExtra("stay", stay))
            finish()
        }
        override fun onNeedYtSite(url: String, startMs: Long) { startEmbed(url, startMs / 1000) }
        override fun onYtHls(play: (com.kino.app.player.YtHls) -> Unit): Boolean { startHls(play); return true }
        override fun onClosed() { finish() }
        override fun onYoutubeEnded() { ended() }
        override fun onSegments() { ui.post { drawSegments() } }
        override fun onInfo(msg: String) { hint(msg.substringAfterLast(" — ").take(40), msg) }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            val s = (b as PlaybackService.LocalBinder).service
            svc = s
            s.listener = listener
            MiniPlayer.active = false
            reattach(s)   // картинка могла быть в мини-плеере
            healVideo(700); healVideo(2000)
            applyPending(s)
            if (s.items.isEmpty()) { finish(); return }
            s.siteAsked?.let { (u, at) -> if (embed == null && s.current()?.uri == u) startEmbed(u, at / 1000) }
            paintPlay(); tick(); refreshIfChanged()
            if (intent?.getBooleanExtra("cast", false) == true) { intent.removeExtra("cast"); cast() }
        }
        override fun onServiceDisconnected(n: ComponentName?) { svc = null }
    }

    /** Открыли ролик (или новый поверх) — поставить в плеер. */
    private fun applyPending(s: PlaybackService) {
            pendingIntent?.let { i ->
                pendingIntent = null
                val uris = i.getStringArrayListExtra("uris").orEmpty()
                val names = i.getStringArrayListExtra("names").orEmpty()
                // этот же ролик уже играет (открыли снова из истории, плейлиста, «Продолжить») — не перезапускаем
                val same = uris.getOrNull(i.getIntExtra("index", 0))?.let { YouTube.videoId(it) }?.let { it == s.current()?.uri?.let { c -> YouTube.videoId(c) } } == true
                if (same && i.getLongExtra("startAt", -1L) < 0) { paintPlay(); tick(); return@let }
                if (uris.isNotEmpty()) {
                    spinner.visibility = View.VISIBLE
                    s.loopOne = false
                    s.setPlaylist(uris.mapIndexed { k, u -> PlaybackService.Item(u, names.getOrNull(k)?.ifBlank { null } ?: "YouTube") },
                        i.getIntExtra("index", 0), i.getStringExtra("referer").orEmpty(), i.getStringExtra("titleId"),
                        i.getStringExtra("sourceId"), i.getLongExtra("startAt", -1L))
                }
            }
    }

    // ---------------- жизненный цикл ----------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        requestedOrientation = if (tablet) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        super.onCreate(savedInstanceState)
        intent?.getStringExtra("listTitle")?.let { listTitle = it }   // открыли извне (проверка, ярлык) с названием плейлиста
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = 0xFF0F0F0F.toInt()
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        if (savedInstanceState == null) pendingIntent = intent

        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF0F0F0F.toInt()) }
        leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(leftCol, LinearLayout.LayoutParams(-1, 0, 1f))
        videoBox = Ratio(this).apply { setBackgroundColor(Color.BLACK) }
        leftCol.addView(videoBox, LinearLayout.LayoutParams(-1, -2))
        video = VideoLayout(this)
        videoBox.addView(video, FrameLayout.LayoutParams(-1, -1))
        // после полного экрана окно поворачивается обратно — VLC должен узнать новый размер, иначе чёрный экран
        video.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) svc?.let { s -> runCatching { s.mp.updateVideoSurfaces() } } }
        spinner = ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE); visibility = View.GONE }
        videoBox.addView(spinner, FrameLayout.LayoutParams(px(44f), px(44f), Gravity.CENTER))
        seekHint = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; alpha = 0f
            setPadding(px(14f), px(8f), px(14f), px(8f))
            background = GradientDrawable().apply { setColor(0x88000000.toInt()); cornerRadius = px(20f).toFloat() } }
        videoBox.addView(seekHint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        // тонкая красная полоска внизу видео — видна, пока кнопки скрыты
        line = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x44FFFFFF) }
        videoBox.addView(line, FrameLayout.LayoutParams(-1, px(3f), Gravity.BOTTOM))
        buildControls()
        buildEndCard()

        list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@YtWatchActivity); adapter = this@YtWatchActivity.adapter
            itemAnimator = null; isVerticalScrollBarEnabled = false }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val lm = rv.layoutManager as LinearLayoutManager
                if (lm.findLastVisibleItemPosition() >= adapter.itemCount - 4) moreRelated()
            }
        })
        leftCol.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        side = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@YtWatchActivity); adapter = sideAdapter
            itemAnimator = null; isVerticalScrollBarEnabled = false; visibility = View.GONE; setPadding(0, px(12f), px(8f), px(12f)); clipToPadding = false }
        side.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if ((rv.layoutManager as LinearLayoutManager).findLastVisibleItemPosition() >= sideAdapter.itemCount - 4) moreRelated()
            }
        })
        root.addView(side, LinearLayout.LayoutParams(0, -1, 0f))
        setContentView(root)
        applyWide()
        WindowCompat.setDecorFitsSystemWindows(window, true)

        gestures()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when { morePanel?.visibility == View.VISIBLE -> hideMore(); full -> exitFull(); else -> minimize() }
            }
        })
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyWide()
    }

    /** Планшет в горизонтали — две колонки (видео + описание | похожие); иначе — одна лента, как на телефоне. */
    private fun applyWide() {
        val w = tablet && !full && resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val changed = w != wide
        wide = w
        root.orientation = if (w) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        leftCol.layoutParams = if (w) LinearLayout.LayoutParams(0, -1, 0.64f) else LinearLayout.LayoutParams(-1, 0, 1f)
        side.layoutParams = if (w) LinearLayout.LayoutParams(0, -1, 0.36f) else LinearLayout.LayoutParams(0, -1, 0f)
        side.visibility = if (w) View.VISIBLE else View.GONE
        if (changed) { adapter.notifyDataSetChanged(); sideAdapter.notifyDataSetChanged() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntent = intent
        svc?.let { applyPending(it) }
    }

    override fun onStart() {
        super.onStart()
        leaving = null
        val i = Intent(this, PlaybackService::class.java)
        runCatching { startService(i) }
        bound = bindService(i, conn, Context.BIND_AUTO_CREATE)
        orient.enable(); armedLand = false
    }

    override fun onResume() {
        super.onResume()
        loginFor?.let { u -> loginFor = null; YtAccountSheet.consume(); startEmbed(u, loginAt) }
    }

    override fun onDestroy() { stopEmbed(); super.onDestroy() }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) healVideo(300)   // вернулись (из мини-плеера, шторки, другого окна) — картинка на месте?
    }

    override fun onStop() {
        super.onStop()
        // в фоне звук идёт дальше (как у нашего плеера), если не выключено «Воспроизведение в фоне»
        embed?.let { if (isFinishing) stopEmbed() else if (!prefs().getBoolean("bg", true)) it.pause() }
        orient.disable()
        ui.removeCallbacksAndMessages(null)
        countdown = null
        svc?.let { s ->
            if (s.listener === listener) s.listener = null
            when {
                leaving != null -> {}   // картинку уже забрал полный экран / мини-плеер
                isFinishing -> s.close()
                !prefs().getBoolean("bg", true) -> { s.pause(); s.park(true); s.dropPicture() }
                else -> { s.park(); s.dropPicture() }   // в фоне — звук
            }
        }
        if (bound) { runCatching { unbindService(conn) }; bound = false }
        svc = null
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // ушли из Kino — продолжить в «картинке в картинке», как YouTube
        if (leaving != null || android.os.SystemClock.uptimeMillis() - internalAt < 1500) return
        if (android.os.Build.VERSION.SDK_INT < 26 || svc?.mp?.isPlaying != true || !prefs().getBoolean("pip", true)) return
        handOver("pip")
        runCatching { startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_FROM_SERVICE, true)
            .putExtra(PlayerActivity.EXTRA_PIP, true)) }
        finish()
    }

    private var internalAt = 0L
    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        internalAt = android.os.SystemClock.uptimeMillis()
        super.startActivityForResult(intent, requestCode, options)
    }

    // ---------------- переходы ----------------

    /** Отдать картинку другому экрану: видео отвязать, звук идёт дальше. */
    private fun handOver(why: String) {
        leaving = why
        svc?.let { s -> if (s.listener === listener) s.listener = null; s.dropPicture() }
    }

    // ---------------- полный экран — здесь же: видео не передаётся и не прерывается ----------------
    private lateinit var root: LinearLayout
    private var full = false

    private fun enterFull() {
        if (full || leaving != null || svc?.current() == null) return
        full = true; armedPortrait = false
        // планшет: полный экран в том положении, как держат (как в YouTube)
        if (!tablet) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        list.visibility = View.GONE
        applyWide()
        (videoBox as Ratio).fill = true
        videoBox.layoutParams = LinearLayout.LayoutParams(-1, -1)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        paintFull(); showControls(); resetZoom()
    }

    private fun exitFull() {
        if (!full) return
        full = false; armedLand = false
        hideMore()
        if (!tablet) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        (videoBox as Ratio).fill = false
        videoBox.layoutParams = LinearLayout.LayoutParams(-1, -2)
        list.visibility = View.VISIBLE
        applyWide()
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        root.post { androidx.core.view.ViewCompat.requestApplyInsets(window.decorView) }   // иначе видео остаётся под строкой состояния
        paintFull(); showControls(); resetZoom()
    }

    private fun paintFull() {
        fullTitles.visibility = if (full) View.VISIBLE else View.GONE
        fullActions.visibility = if (full) View.VISIBLE else View.GONE
        fullBtn.setImageResource(if (full) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        val c = cur()
        fullTitle.text = info?.name ?: c?.name.orEmpty()
        fullChan.text = info?.uploaderName?.let { "@$it" }.orEmpty()
        related.firstOrNull()?.let { ImageLoader.load(moreThumb, it.thumb) }
        if (full) curVid()?.let { v -> YtActions(this, v).bind(fLike, fDislike, fSave) }
    }

    /** Свайп вниз / «Назад» — мини-плеер внизу, можно листать Kino. */
    private fun minimize(animated: Boolean = true) {
        val s = svc
        if (s == null || s.current() == null || embed != null || !prefs().getBoolean("mini", true)) { finish(); return }
        val playing = s.mp.isPlaying
        handOver("mini")
        MiniPlayer.minimize(playing)
        finish()
        @Suppress("DEPRECATION") if (animated) overridePendingTransition(0, R.anim.yt_watch_out) else overridePendingTransition(0, 0)
    }


    // поворот телефона = полный экран (если в системе включён автоповорот)
    private var armedLand = false
    private var armedPortrait = false
    private val orient by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN || leaving != null || tablet) return   // планшет: поворот — две колонки, не полный экран
                val rot = runCatching { Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION) }.getOrDefault(0) == 1
                if (!rot) return
                val portrait = o < 25 || o > 335
                val land = o in 65..115 || o in 245..295
                if (!full) {
                    if (portrait) armedLand = true       // сначала держим вертикально, потом поворот считается
                    else if (land && armedLand) ui.post { enterFull() }
                } else {
                    if (land) armedPortrait = true
                    else if (portrait && armedPortrait) ui.post { exitFull() }
                }
            }
        }
    }

    // ---------------- видео и кнопки поверх него ----------------

    private fun icon(res: Int, sizeDp: Float, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(res); setColorFilter(Color.WHITE); scaleType = ImageView.ScaleType.FIT_CENTER
        background = null; setPadding(px(sizeDp / 4.5f), px(sizeDp / 4.5f), px(sizeDp / 4.5f), px(sizeDp / 4.5f))
        setOnClickListener { click(); showControls() }
    }

    /** Кнопка в полупрозрачном кружке, как в YouTube. */
    private fun round(v: View) = v.apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x4D000000) } }

    private lateinit var fullTitles: LinearLayout
    private lateinit var fullTitle: TextView
    private lateinit var fullChan: TextView
    private lateinit var fullActions: LinearLayout
    private lateinit var fullBtn: ImageButton
    private lateinit var moreThumb: ImageView
    private lateinit var fLike: ImageButton
    private lateinit var fDislike: ImageButton
    private lateinit var fSave: ImageButton

    private fun buildControls() {
        controls = FrameLayout(this).apply { setBackgroundColor(0x4D000000); visibility = View.GONE }
        videoBox.addView(controls, FrameLayout.LayoutParams(-1, -1))
        // сверху: ⌄ · (в полном экране — название и @канал) · трансляция · CC · ⚙
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(4f), px(4f), px(4f), 0) }
        top.addView(icon(R.drawable.ic_expand_more, 44f) { if (full) exitFull() else minimize() }, LinearLayout.LayoutParams(px(44f), px(44f)))
        fullTitles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(px(8f), 0, px(8f), 0) }
        fullTitle = tv("", 16f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        fullChan = tv("", 13f, 0xCCFFFFFF.toInt()).apply { maxLines = 1 }
        fullTitles.addView(fullTitle); fullTitles.addView(fullChan)
        top.addView(fullTitles, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(icon(R.drawable.ic_yt_cast, 44f) { cast() }, LinearLayout.LayoutParams(px(44f), px(44f)))
        top.addView(icon(R.drawable.ic_subtitles, 44f) { subs() }, LinearLayout.LayoutParams(px(44f), px(44f)))
        top.addView(icon(R.drawable.ic_aspect_ratio, 44f) { nextScale() }.apply { contentDescription = "Масштаб" }, LinearLayout.LayoutParams(px(44f), px(44f)))
        top.addView(icon(R.drawable.ic_settings, 44f) { settings() }, LinearLayout.LayoutParams(px(44f), px(44f)))
        controls.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        // в центре: ⏮ ⏯ ⏭ в кружках
        val mid = LinearLayout(this).apply { gravity = Gravity.CENTER }
        mid.addView(round(icon(R.drawable.ic_skip_prev, 48f) { svc?.let { s -> if (s.index > 0) s.playIndex(s.index - 1) else seekToMs(0) } }), LinearLayout.LayoutParams(px(48f), px(48f)))
        playBtn = round(icon(R.drawable.ic_pause, 64f) { togglePlay() }) as ImageButton
        mid.addView(playBtn, LinearLayout.LayoutParams(px(64f), px(64f)).apply { setMargins(px(32f), 0, px(32f), 0) })
        mid.addView(round(icon(R.drawable.ic_skip_next, 48f) { next() }), LinearLayout.LayoutParams(px(48f), px(48f)))
        controls.addView(mid, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        // снизу: время в «таблетке», ⛶ в кружке, шкала; в полном экране — ещё ряд действий
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row1 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), 0, px(8f), px(2f)) }
        timeV = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12.5f; setPadding(px(10f), px(3f), px(10f), px(3f))
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt(); setOnClickListener { if (chapters.isNotEmpty()) chaptersSheet() }
            background = GradientDrawable().apply { setColor(0x4D000000); cornerRadius = px(14f).toFloat() } }
        row1.addView(timeV)
        row1.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        fullBtn = round(icon(R.drawable.ic_fullscreen, 42f) { if (full) exitFull() else enterFull() }) as ImageButton
        row1.addView(fullBtn, LinearLayout.LayoutParams(px(42f), px(42f)))
        bottom.addView(row1)
        seek = SeekBar(this).apply {
            max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt())
            thumbTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x66FFFFFF)
            setPadding(0, 0, 0, 0)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) lenMs().let { l -> timeV.text = "${fmt(l * p / 1000)} / ${fmt(l)}" }
                }
                override fun onStartTrackingTouch(sb: SeekBar) { seeking = true; ui.removeCallbacks(hideCtl) }
                override fun onStopTrackingTouch(sb: SeekBar) {
                    seeking = false
                    lenMs().let { l -> if (l > 0) seekToMs(l * sb.progress / 1000) }
                    showControls()
                }
            })
        }
        bottom.addView(seek, LinearLayout.LayoutParams(-1, px(20f)))
        // полный экран: 👍 👎 💬 🔖 ↗ ⋯ одной «таблеткой» и «Другие видео [обложка]»
        fullActions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE; setPadding(px(12f), px(4f), px(12f), px(10f)) }
        val group = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(6f), 0, px(6f), 0)
            background = GradientDrawable().apply { setColor(0x4D000000); cornerRadius = px(24f).toFloat() } }
        fun act(ic: Int, d: String, flip: Boolean = false, click: () -> Unit) = icon(ic, 46f, click).apply { contentDescription = d; if (flip) { rotation = 180f; scaleX = -1f } }
        fLike = act(R.drawable.ic_yt_like, "Нравится") {}
        fDislike = act(R.drawable.ic_yt_like, "Не нравится", true) {}
        fSave = act(R.drawable.ic_yt_save, "Сохранить") {}
        group.addView(fLike, LinearLayout.LayoutParams(px(46f), px(46f)))
        group.addView(fDislike, LinearLayout.LayoutParams(px(46f), px(46f)))
        group.addView(act(R.drawable.ic_yt_comment, "Комментарии") { comments() }, LinearLayout.LayoutParams(px(46f), px(46f)))
        group.addView(fSave, LinearLayout.LayoutParams(px(46f), px(46f)))
        group.addView(act(R.drawable.ic_yt_share, "Поделиться") { share() }, LinearLayout.LayoutParams(px(46f), px(46f)))
        group.addView(act(R.drawable.ic_yt_more_h, "Ещё") { menu() }, LinearLayout.LayoutParams(px(46f), px(46f)))
        fullActions.addView(group)
        fullActions.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val other = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(4f), px(4f), px(4f)); isClickable = true
            background = GradientDrawable().apply { setColor(0x4D000000); cornerRadius = px(24f).toFloat() }
            setOnClickListener { showMore() } }
        other.addView(tv("Другие видео", 14.5f, bold = true).apply { setPadding(0, 0, px(10f), 0) })
        moreThumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, px(8f).toFloat()) } }
            setBackgroundColor(0x33FFFFFF) }
        other.addView(moreThumb, LinearLayout.LayoutParams(px(68f), px(38f)))
        fullActions.addView(other, LinearLayout.LayoutParams(-2, px(46f)))
        bottom.addView(fullActions)
        controls.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = -px(9f) })
        // в полном экране шкала не у самого края, а над рядом действий — отступ даёт fullActions
    }

    // ---------- ролик, который YouTube не отдаёт нашему плееру: играет плеер YouTube, кнопки — наши ----------
    private var embed: com.kino.app.player.YtPlayer? = null

    /** ролик, на котором плеер YouTube уже один раз закрылся сам */
    private var goneId: String? = null

    private fun embedEnded() {
        val s = svc ?: PlaybackService.instance   // в фоне экран отвязан — очередь у службы
        if (s != null && s.sleepAtEnd) { s.setSleep(null, false, null); s.sleptAtEnd = true; s.pause(); ended() }
        else if (s != null && s.index < s.items.lastIndex && (autoplay() || s.hasQueued())) s.playIndex(s.index + 1) else ended()
    }

    private fun startEmbed(url: String, startSec: Long = 0) {
        val id = YouTube.videoId(url) ?: run { listener.onNeedWeb(url, true); return }
        spinner.visibility = View.VISIBLE; hideError(); hideEnd()
        val e = embed as? com.kino.app.player.YtEmbed ?: com.kino.app.player.YtEmbed(this).also { showEmbed(it) }
        e.cb = object : com.kino.app.player.YtEmbed.Callback {
            override fun onTick() { spinner.visibility = if (e.state == 3 || e.state == -1) View.VISIBLE else View.GONE; paintPlay(); tick() }
            override fun onEnded() = embedEnded()
            override fun onFailed(code: Int) {
                if (code == com.kino.app.player.YtEmbed.GONE) {
                    // сайт YouTube ещё тяжелее плеера — туда не уходим: одна новая попытка с того же места, потом честная ошибка
                    val at = e.timeMs / 1000
                    stopEmbed()
                    if (isFinishing || isDestroyed) return
                    if (goneId != id) { goneId = id; startEmbed(url, at) } else showError(com.kino.app.player.YtEmbed.GONE_TEXT)
                    return
                }
                // не уходим с экрана сами: говорим причину, дальше решает зритель
                stopEmbed(); spinner.visibility = View.GONE
                YtRefused.show(this@YtWatchActivity, url, code, retry = { startEmbed(url, startSec) }, login = { loginFor = url; loginAt = startSec }) {
                    showError("YouTube не включил этот ролик") }
            }
        }
        e.load(id, startSec); svc?.rate?.let { if (it != 1f) e.setRate(it) }
        zoom = 1f; videoBox.post { applyScale() }
        svc?.attachExt(e)   // наушники, шторка, экран блокировки, история — через плеер YouTube
        showControls()
    }

    private fun showEmbed(e: com.kino.app.player.YtPlayer) { stopEmbed(); embed = e; videoBox.addView(e.view, 1, FrameLayout.LayoutParams(-1, -1)) }

    /** у ролика только поток HLS — играет ExoPlayer, не вышло — плеер YouTube */
    private fun startHls(play: (com.kino.app.player.YtHls) -> Unit) {
        hideError(); hideEnd(); spinner.visibility = View.VISIBLE
        val e = embed as? com.kino.app.player.YtHls ?: com.kino.app.player.YtHls(this).also { showEmbed(it) }
        e.cb = object : com.kino.app.player.YtEmbed.Callback {
            override fun onTick() { spinner.visibility = if (e.state == 3) View.VISIBLE else View.GONE; paintPlay(); tick() }
            override fun onEnded() = embedEnded()
            override fun onFailed(code: Int) {
                val at = e.timeMs / 1000; val url = svc?.current()?.uri
                stopEmbed()
                if (!isFinishing && !isDestroyed && url != null) startEmbed(url, at)
            }
        }
        play(e)
        zoom = 1f; videoBox.post { applyScale() }
        svc?.attachExt(e)
        showControls()
    }

    /** ушли входить в YouTube ради этого ролика */
    private var loginFor: String? = null
    private var loginAt = 0L

    private fun stopEmbed() { embed?.release(); embed = null }
    /** «Качество», когда играет не VLC: у HLS выбор есть, у плеера сайта YouTube — нет. */
    private fun embedQuality() {
        val e = embed ?: return; val s = svc ?: return; val hs = e.heights
        when {
            e is com.kino.app.player.YtHls && s.qualities.size > 1 -> YtSheet.choice(this, "Качество", s.qualities.map { it.label }, s.qualityIdx) { w -> s.setQuality(w) }
            hs.size > 1 -> YtSheet.choice(this, "Качество", hs.map { "${it}p" }, hs.indexOf(e.height)) { w -> s.pickHlsHeight(hs[w]) }
            e is com.kino.app.player.YtHls -> toast("У этого ролика только одно качество" + if (e.height > 0) " (${e.height}p)" else "")
            else -> toast(EMBED_QUALITY)
        }
    }
    private fun embedQualityLabel() = embed?.height?.takeIf { it > 0 }?.let { "${it}p" } ?: "Авто"
    private val EMBED_QUALITY = "Этот ролик идёт через плеер YouTube: качество он выбирает сам по скорости интернета — выбрать вручную YouTube не даёт"

    private fun isPlaying() = embed?.playing ?: (svc?.mp?.isPlaying == true)
    private fun posMs(): Long = embed?.timeMs ?: svc?.vlcTime() ?: 0L
    private fun lenMs(): Long = embed?.lenMs ?: svc?.let { s -> s.durationMs.takeIf { it > 0 } ?: s.vlcLen() } ?: 0L
    private fun seekToMs(ms: Long) { embed?.seekTo(ms) ?: svc?.seekTo(ms) }

    private fun paintPlay() {
        val p = isPlaying()
        playBtn.setImageResource(if (p) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private val hideCtl = Runnable { if (!seeking && isPlaying()) controls.animate().alpha(0f).setDuration(200).withEndAction { controls.visibility = View.GONE }.start() }
    private fun showControls() {
        controls.animate().cancel()
        controls.visibility = View.VISIBLE; controls.alpha = 1f; line.visibility = View.GONE
        ui.removeCallbacks(hideCtl); ui.postDelayed(hideCtl, 3000)
    }
    private fun toggleControls() {
        if (controls.visibility == View.VISIBLE) { ui.removeCallbacks(hideCtl); controls.visibility = View.GONE; line.visibility = View.VISIBLE }
        else showControls()
    }

    private fun togglePlay() {
        embed?.let { e -> e.toggle(); hideEnd(); paintPlay(); return }
        val s = svc ?: return
        if (s.mp.isPlaying) s.pause() else { hideEnd(); s.play() }
        paintPlay()
    }

    private fun next() {
        val s = svc ?: return
        if (s.index < s.items.lastIndex) s.playIndex(s.index + 1)
        else related.firstOrNull()?.let { playVid(it) }
    }

    private fun tick() {
        if (svc == null && embed == null) return
        val len = lenMs()
        val t = posMs()
        if (len > 0) { val p = (t * 1000 / len).toInt(); line.progress = p; if (!seeking) seek.progress = p }
        if (!seeking) timeV.text = "${fmt(t)} / ${if (len > 0) fmt(len) else "--:--"}" + (chapterAt(t)?.let { "  ·  $it ›" } ?: "")
        if (controls.visibility != View.VISIBLE) line.visibility = View.VISIBLE
        if (len > 0 && segLen != len) drawSegments()
    }

    // ---------------- главы и отрезки SponsorBlock на шкале, как в YouTube ----------------
    private var chapters: List<YouTube.Chapter> = emptyList()
    private var segOverlay: android.graphics.drawable.Drawable? = null
    private var segLen = -1L

    private fun chapterAt(t: Long): String? = chapters.lastOrNull { it.startMs <= t }?.title?.takeIf { it.isNotBlank() }

    private fun drawSegments() {
        if (!::seek.isInitialized) return
        val len = lenMs(); segLen = len
        segOverlay?.let { seek.overlay.remove(it) }; segOverlay = null
        val ctx = this
        val segs = (svc?.sponsor ?: emptyList()).filter { com.kino.app.player.Segments.mode(ctx, it.third) != com.kino.app.player.Segments.OFF }
        val ticks = chapters.drop(1).map { it.startMs }
        if ((segs.isEmpty() && ticks.isEmpty()) || len <= 0) return
        val d = resources.displayMetrics.density
        val dr = object : android.graphics.drawable.Drawable() {
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            override fun draw(c: android.graphics.Canvas) {
                val l = seek.paddingLeft.toFloat(); val r = (seek.width - seek.paddingRight).toFloat()
                val cy = seek.height / 2f; val hh = 2f * d
                for ((a, b, cat) in segs) {
                    p.color = com.kino.app.player.Segments.color(cat)
                    val x0 = l + (r - l) * a / len; val x1 = l + (r - l) * b.coerceAtMost(len) / len
                    c.drawRect(x0, cy - hh, maxOf(x1, x0 + 2 * d), cy + hh, p)
                }
                // главы — разрывы шкалы, как в YouTube
                p.color = 0xFF000000.toInt()
                for (t in ticks) { val x = l + (r - l) * t / len; c.drawRect(x - d, cy - hh - d, x + d, cy + hh + d, p) }
            }
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
            @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        dr.setBounds(0, 0, seek.width, seek.height)
        seek.overlay.add(dr); segOverlay = dr
    }

    /** Список глав: нажали — перемотать. */
    private fun chaptersSheet() {
        if (chapters.isEmpty()) return
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, px(16f)) }
        val d = YtSheet.show(this, "Главы", body)
        val now = posMs()
        chapters.forEachIndexed { k, c ->
            val on = now >= c.startMs && (k == chapters.lastIndex || now < chapters[k + 1].startMs)
            body.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; isClickable = true; isFocusable = true; setPadding(px(16f), px(12f), px(16f), px(12f))
                if (on) setBackgroundColor(0x1FFFFFFF)
                addView(tv(fmt(c.startMs), 13.5f, 0xFF3EA6FF.toInt(), bold = true), LinearLayout.LayoutParams(px(64f), -2))
                addView(tv(c.title, 14.5f, bold = on), LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { d.dismiss(); seekToMs(c.startMs) }
            })
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun gestures() {
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { toggleControls(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val left = e.x < videoBox.width / 2f
                embed?.seekBy(if (left) -10_000 else 10_000) ?: (svc ?: return true).seekBy(if (left) -10_000 else 10_000)
                seekHint.text = if (left) "« 10 с" else "10 с »"
                seekHint.translationX = videoBox.width * (if (left) -0.28f else 0.28f)
                seekHint.animate().cancel(); seekHint.alpha = 1f
                seekHint.animate().alpha(0f).setStartDelay(500).setDuration(250).start()
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (kotlin.math.abs(vy) < 900 || kotlin.math.abs(vy) < 1.5f * kotlin.math.abs(vx)) return false
                if (!full) { if (vy < 0) enterFull() else minimize() }
                else { if (vy > 0) exitFull() else showMore() }
                return true
            }
        })
        // лупа: два пальца — увеличить/уменьшить (до 4×)
        var pinching = false
        val sg = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: android.view.ScaleGestureDetector): Boolean { pinching = true; return true }
            override fun onScale(d: android.view.ScaleGestureDetector): Boolean { zoomBy(d.scaleFactor, d.focusX, d.focusY); return true }
        })
        var panX = 0f; var panY = 0f
        // как в YouTube: тянуть видео вниз — экран уменьшается за пальцем в мини-плеер (видео не прерывается)
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var drag = false
        var vt: android.view.VelocityTracker? = null
        videoBox.setOnTouchListener { _, e ->
            sg.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { pinching = false; panX = e.x; panY = e.y }
            // два пальца или увеличено — жесты лупы, остальное (сворачивание, нажатия) не трогаем
            if (pinching || e.pointerCount > 1) {
                if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) { panX = -1f }
                MotionEvent.obtain(e).let { c -> c.action = MotionEvent.ACTION_CANCEL; gd.onTouchEvent(c); c.recycle() }
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) pinching = false
                return@setOnTouchListener true
            }
            if (zoom > 1.01f && e.actionMasked == MotionEvent.ACTION_MOVE) {
                if (panX >= 0f) panBy(e.x - panX, e.y - panY)
                panX = e.x; panY = e.y
                if (kotlin.math.hypot((e.rawX - downX).toDouble(), (e.rawY - downY).toDouble()) > slop) {
                    MotionEvent.obtain(e).let { c -> c.action = MotionEvent.ACTION_CANCEL; gd.onTouchEvent(c); c.recycle() }
                    return@setOnTouchListener true
                }
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; drag = false; vt?.recycle(); vt = android.view.VelocityTracker.obtain() }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (!drag && zoom <= 1.01f && !full && leaving == null && dy > slop * 2 && dy > kotlin.math.abs(e.rawX - downX) * 1.5f &&
                        prefs().getBoolean("mini", true) && svc?.current() != null) {
                        drag = true; downY = e.rawY; dragStart()
                        MotionEvent.obtain(e).let { c -> c.action = MotionEvent.ACTION_CANCEL; gd.onTouchEvent(c); c.recycle() }   // не считать это нажатием
                    }
                    if (drag) dragTo(e.rawY - downY)
                }
            }
            vt?.addMovement(e)
            if (drag && (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)) {
                vt?.computeCurrentVelocity(1000)
                dragEnd(e.actionMasked == MotionEvent.ACTION_UP, vt?.yVelocity ?: 0f)
                drag = false
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { vt?.recycle(); vt = null }
            if (!drag) gd.onTouchEvent(e)
            true
        }
    }

    // ---------- сворачивание за пальцем ----------
    private var dragAnim: android.animation.ValueAnimator? = null
    private var dragP = 0f

    /** Куда уезжает видео: на место картинки мини-плеера (над нижним меню, слева). */
    private fun miniScale() = (px(62f) * 16f / 9f) / root.width.coerceAtLeast(1)
    private fun miniY() = (root.height - px(64f) - px(64f)).toFloat()

    private fun dragStart() {
        dragAnim?.cancel()
        ui.removeCallbacks(hideCtl); controls.visibility = View.GONE
        // за экраном видно то, что было под ним (Android 11+); раньше — просто тёмный фон
        if (android.os.Build.VERSION.SDK_INT >= 30) runCatching { setTranslucent(true) }
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        videoBox.pivotX = 0f; videoBox.pivotY = 0f
    }

    private fun applyDrag(p: Float) {
        dragP = p.coerceIn(0f, 1f)
        val sc = 1f + (miniScale() - 1f) * dragP
        videoBox.scaleX = sc; videoBox.scaleY = sc
        root.translationY = miniY() * dragP
        list.alpha = (1f - dragP * 1.8f).coerceAtLeast(0f); side.alpha = list.alpha
        root.background?.alpha = ((1f - dragP) * 255).toInt()
    }

    private fun dragTo(dy: Float) = applyDrag(dy / miniY().coerceAtLeast(1f))

    private fun dragEnd(up: Boolean, vy: Float) {
        val go = up && (dragP > 0.35f || vy > 1200f)
        dragAnim = android.animation.ValueAnimator.ofFloat(dragP, if (go) 1f else 0f).apply {
            duration = (220 * kotlin.math.abs((if (go) 1f else 0f) - dragP)).toLong().coerceAtLeast(90)
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { applyDrag(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (cancelled) return
                    if (go) minimize(animated = false)
                    else {
                        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
                        if (android.os.Build.VERSION.SDK_INT >= 30) runCatching { setTranslucent(false) }
                    }
                }
            })
            start()
        }
    }

    // ---------------- конец ролика ----------------

    private var countdown: Runnable? = null
    private lateinit var endTitle: TextView
    private lateinit var endThumb: ImageView
    private lateinit var endLabel: TextView
    private lateinit var endBox: LinearLayout
    private lateinit var replay: TextView

    private fun buildEndCard() {
        endCard = FrameLayout(this).apply { setBackgroundColor(0xCC000000.toInt()); visibility = View.GONE; isClickable = true }
        endBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        endLabel = TextView(this).apply { setTextColor(0xFFDDDDDD.toInt()); textSize = 13f }
        endBox.addView(endLabel)
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(8f), 0, px(10f)) }
        endThumb = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
            background = GradientDrawable().apply { setColor(0xFF222222.toInt()); cornerRadius = px(8f).toFloat() } }
        row.addView(endThumb, LinearLayout.LayoutParams(px(112f), px(63f)).apply { marginEnd = px(10f) })
        endTitle = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END }
        row.addView(endTitle, LinearLayout.LayoutParams(px(170f), -2))
        endBox.addView(row)
        val btns = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun pill(t: String, filled: Boolean, click: () -> Unit) = TextView(this).apply {
            text = t; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(if (filled) Color.BLACK else Color.WHITE)
            setPadding(px(18f), px(8f), px(18f), px(8f))
            background = GradientDrawable().apply { setColor(if (filled) Color.WHITE else 0x33FFFFFF); cornerRadius = px(18f).toFloat() }
            setOnClickListener { click() }
        }
        btns.addView(pill("Отмена", false) { cancelCountdown() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        btns.addView(pill("Смотреть", true) { related.firstOrNull()?.let { playVid(it) } })
        endBox.addView(btns)
        endCard.addView(endBox, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        replay = TextView(this).apply {
            text = "Повторить"; setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            compoundDrawablePadding = px(6f)
            setCompoundDrawablesWithIntrinsicBounds(null, ContextCompat.getDrawable(context, R.drawable.ic_refresh)?.mutate()?.apply {
                setTint(Color.WHITE); setBounds(0, 0, px(44f), px(44f)) }, null, null)
            setOnClickListener { hideEnd(); svc?.let { s -> s.playIndex(s.index) } }
        }
        endCard.addView(replay, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        videoBox.addView(endCard, FrameLayout.LayoutParams(-1, -1))
    }

    /** Досмотрели: автовоспроизведение — «Далее через 5…», иначе «Повторить». */
    private fun ended() {
        spinner.visibility = View.GONE; paintPlay()
        controls.visibility = View.GONE
        endCard.visibility = View.VISIBLE
        val nxt = related.firstOrNull()
        val slept = svc?.sleptAtEnd == true || PlaybackService.instance?.sleptAtEnd == true
        if (slept) { svc?.sleptAtEnd = false; PlaybackService.instance?.sleptAtEnd = false; toast("Таймер сна: видео закончилось") }
        if (!autoplay() || nxt == null || slept) { endBox.visibility = View.GONE; replay.visibility = View.VISIBLE; return }
        replay.visibility = View.GONE; endBox.visibility = View.VISIBLE
        endTitle.text = nxt.title
        ImageLoader.load(endThumb, nxt.thumb)
        var left = 5
        val r = object : Runnable {
            override fun run() {
                if (countdown !== this) return
                if (left <= 0) { countdown = null; playVid(nxt); return }
                endLabel.text = "Далее через $left"
                left--
                ui.postDelayed(this, 1000)
            }
        }
        countdown = r; r.run()
    }

    private fun cancelCountdown() {
        countdown = null
        endBox.visibility = View.GONE; replay.visibility = View.VISIBLE
    }

    private fun hideEnd() { countdown = null; endCard.visibility = View.GONE }

    // ---------------- лента под видео ----------------

    private var shownFor: String? = null
    private var info: org.schabi.newpipe.extractor.stream.StreamInfo? = null
    private var related = mutableListOf<YouTube.Vid>()
    private var relCont: String? = null
    private var relBusy = false
    private var shorts = listOf<YouTube.Vid>()
    private var topComment: YouTube.Comment? = null
    private var gen = 0

    private fun cur() = svc?.current()

    /** Сменился ролик (следующий, из «Дальше», из полного экрана) — перерисовать ленту. */
    private fun refreshIfChanged() {
        val c = cur() ?: return
        if (c.uri == shownFor) return
        shownFor = c.uri
        hideEnd()
        val my = ++gen
        info = null; related.clear(); relCont = null; topComment = null; authorVids = null; chapters = emptyList(); drawSegments()
        adapter.notifyDataSetChanged(); sideAdapter.notifyDataSetChanged(); list.scrollToPosition(0); side.scrollToPosition(0)
        val u = c.uri
        val vid = YouTube.videoId(u)
        Thread {
            val i = runCatching { YouTube.info(u) }.getOrNull()
            ui.post { if (my == gen) { info = i
                chapters = i?.streamSegments.orEmpty().map { YouTube.Chapter(it.startTimeSeconds * 1000L, it.title.orEmpty()) }.sortedBy { it.startMs }
                drawSegments(); adapter.notifyItemChanged(0); if (full) paintFull() } }
        }.start()
        Thread {
            var cont: String? = null
            var l = if (vid != null) runCatching { YtAccount.relatedPage(vid, null) }.getOrNull()?.also { cont = it.next }?.items.orEmpty() else emptyList()
            if (l.isEmpty()) l = runCatching { if (com.kino.app.player.VkVideo.isVk(u)) com.kino.app.player.Vk.related(u) else YouTube.related(u) }.getOrDefault(emptyList())
            val (sh, normal) = l.partition { it.url.contains("/shorts/") }
            ui.post {
                if (my != gen) return@post
                related.addAll(normal.filter { YouTube.videoId(it.url) != vid }); relCont = cont
                if (sh.isNotEmpty()) shorts = sh
                adapter.notifyDataSetChanged(); sideAdapter.notifyDataSetChanged()
            }
        }.start()
        Thread {
            val c0 = runCatching { YouTube.comments(u) }.getOrNull()?.firstOrNull()
            ui.post { if (my == gen) { topComment = c0; adapter.notifyItemChanged(0) } }
        }.start()
        if (shorts.isEmpty()) Thread {
            val sh = runCatching { YtAccount.shortsPage(null).items }.getOrDefault(emptyList())
            ui.post { if (shorts.isEmpty() && sh.isNotEmpty()) { shorts = sh; adapter.notifyDataSetChanged() } }
        }.start()
    }

    private fun moreRelated() {
        val cont = relCont ?: return
        val vid = YouTube.videoId(shownFor ?: return) ?: return
        if (relBusy) return
        relBusy = true
        val my = gen
        Thread {
            val p = runCatching { YtAccount.relatedPage(vid, cont) }.getOrNull()
            ui.post {
                relBusy = false
                if (my != gen || p == null) return@post
                val have = related.map { it.url }.toHashSet()
                val add = p.items.filter { it.url !in have && !it.url.contains("/shorts/") }
                val from = adapter.itemCount
                related.addAll(add); relCont = p.next.takeIf { add.isNotEmpty() }
                adapter.notifyItemRangeInserted(from, adapter.itemCount - from)
                sideAdapter.notifyDataSetChanged()
            }
        }.start()
    }

    private fun playVid(v: YouTube.Vid) {
        val s = svc ?: return
        hideEnd()
        if (v.url.contains("/shorts/")) { ShortsActivity.open(this, shorts.map { it.url }, shorts.map { it.title }, shorts.indexOf(v).coerceAtLeast(0)); return }
        spinner.visibility = View.VISIBLE
        s.playNextInserted(v.url, v.title.ifBlank { "YouTube" })
    }

    private inner class FeedAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        // 0 — шапка; дальше похожие; после 3-го — полка Shorts
        private fun shelfAt() = if (shorts.isNotEmpty() && related.size >= 3) 4 else -1
        // планшет в горизонтали: здесь только шапка, похожие — справа (SideAdapter)
        override fun getItemCount() = if (wide) 1 else 1 + related.size + (if (shelfAt() > 0) 1 else 0)
        override fun getItemViewType(p: Int) = when { p == 0 -> 0; p == shelfAt() -> 2; else -> 1 }
        private fun relAt(p: Int): YouTube.Vid { val sh = shelfAt(); return related[p - 1 - (if (sh in 1 until p) 1 else 0)] }
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder = object : RecyclerView.ViewHolder(
            when (type) { 0 -> FrameLayout(parent.context); 2 -> FrameLayout(parent.context); else -> videoCard() }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
            when (getItemViewType(p)) {
                0 -> { val f = h.itemView as FrameLayout; f.removeAllViews(); f.addView(header()) ; f.layoutParams = RecyclerView.LayoutParams(-1, -2) }
                2 -> { val f = h.itemView as FrameLayout; f.removeAllViews(); f.addView(shortsShelf()); f.layoutParams = RecyclerView.LayoutParams(-1, -2) }
                else -> bindCard(h.itemView, relAt(p))
            }
        }
    }

    /** Похожие справа от видео (планшет в горизонтали). */
    private inner class SideAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = if (wide) related.size else 0
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder = object : RecyclerView.ViewHolder(videoCard()) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) { bindCard(h.itemView, related[p]) }
    }

    // ---- шапка: название, канал, кнопки, комментарии ----
    private fun tv(t: CharSequence, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    // ---------- плейлист, как в YouTube: карточка «название · 3/48», нажатие — список роликов ----------
    private fun playlistCard(): View? {
        val s = svc ?: return null
        val title = listTitle ?: return null
        if (s.items.size < 2) return null
        val card = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(14f), px(10f), px(10f), px(10f))
            background = GradientDrawable().apply { setColor(0xFF272727.toInt()); cornerRadius = px(12f).toFloat() }
            isClickable = true; isFocusable = true; setOnClickListener { playlistSheet() } }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(title, 15f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        col.addView(tv("Плейлист · ${s.index + 1} / ${s.items.size}" + (s.items.getOrNull(s.index + 1)?.let { "  ·  Далее: ${it.name}" } ?: ""),
            12f, 0xFFAAAAAA.toInt()).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(ImageView(this).apply { setImageResource(R.drawable.ic_yt_chevron); rotation = 90f; setColorFilter(Color.WHITE) },
            LinearLayout.LayoutParams(px(24f), px(24f)))
        return card
    }

    /** Панель плейлиста, как в YouTube: шапка «название / владелец · 4/100», компактные строки с каналом и длительностью. */
    private fun playlistSheet() {
        val s = svc ?: return
        val items = s.items.toList()
        var dlg: android.app.Dialog? = null
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), 0, px(4f), px(10f)) }
        val hc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hc.addView(tv(listTitle ?: "Плейлист", 18f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        hc.addView(tv(listOfNotNull(listOwner, "${s.index + 1} / ${items.size}").joinToString(" · "), 13f, 0xFFAAAAAA.toInt()).apply { setPadding(0, px(2f), 0, 0) })
        head.addView(hc, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(android.widget.ImageButton(this).apply { setImageResource(R.drawable.ic_close_x); setColorFilter(Color.WHITE); background = null
            contentDescription = "Закрыть"; setOnClickListener { dlg?.dismiss() } }, LinearLayout.LayoutParams(px(48f), px(48f)))
        body.addView(head)
        body.addView(View(this).apply { setBackgroundColor(0x22FFFFFF) }, LinearLayout.LayoutParams(-1, 1))
        val rv = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@YtWatchActivity); setPadding(0, px(4f), 0, px(12f)); clipToPadding = false }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = items.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(this@YtWatchActivity).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(4f), px(6f), px(12f), px(6f))
                    isClickable = true; isFocusable = true; layoutParams = RecyclerView.LayoutParams(-1, -2) }
                row.addView(tv("", 12f, 0xFFAAAAAA.toInt()).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(px(28f), -2))
                val box = FrameLayout(this@YtWatchActivity)
                box.addView(ImageView(this@YtWatchActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; setBackgroundColor(0xFF333333.toInt())
                    outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, px(8f).toFloat()) } } },
                    FrameLayout.LayoutParams(-1, -1))
                box.addView(tv("", 11f, bold = true).apply { setPadding(px(4f), 0, px(4f), 0)
                    background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(4f).toFloat() } },
                    FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(4f), px(4f)) })
                row.addView(box, LinearLayout.LayoutParams(px(112f), px(63f)).apply { marginEnd = px(12f) })
                val col = LinearLayout(this@YtWatchActivity).apply { orientation = LinearLayout.VERTICAL }
                col.addView(tv("", 14f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                col.addView(tv("", 12f, 0xFFAAAAAA.toInt()).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, px(3f), 0, 0) })
                row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
                return object : RecyclerView.ViewHolder(row) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val it = items[i]; val cur = i == s.index
                val v = listVids[it.uri]
                val row = h.itemView as LinearLayout
                row.setBackgroundColor(if (cur) 0xFF3A2427.toInt() else Color.TRANSPARENT)
                (row.getChildAt(0) as TextView).text = if (cur) "▶" else "${i + 1}"
                val box = row.getChildAt(1) as FrameLayout
                val th = box.getChildAt(0) as ImageView
                th.setImageDrawable(null)
                (v?.thumb ?: YouTube.videoId(it.uri)?.let { id -> "https://i.ytimg.com/vi/$id/mqdefault.jpg" })?.let { u -> ImageLoader.load(th, u) }
                val d = (box.getChildAt(1) as TextView); val sec = v?.duration ?: 0L
                d.text = if (sec <= 0) "" else if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec % 3600 / 60, sec % 60) else "%d:%02d".format(sec / 60, sec % 60)
                d.visibility = if (sec > 0) View.VISIBLE else View.GONE
                val col = row.getChildAt(2) as LinearLayout
                (col.getChildAt(0) as TextView).apply { text = v?.title?.ifBlank { null } ?: it.name; typeface = if (cur) Typeface.DEFAULT_BOLD else Typeface.DEFAULT }
                (col.getChildAt(1) as TextView).apply { text = v?.channel.orEmpty(); visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE }
                row.setOnClickListener { dlg?.dismiss(); if (!cur) s.playIndex(i) }
            }
        }
        body.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        (rv.layoutManager as LinearLayoutManager).scrollToPositionWithOffset((s.index - 1).coerceAtLeast(0), 0)
        dlg = YtSheet.show(this, null, body, scroll = false)
    }

    // ---------- ролик не открылся: причина целиком + «Открыть на сайте YouTube» ----------
    private var errorView: View? = null

    private fun showError(msg: String) {
        hideError()
        val u = cur()?.uri
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(0xE6000000.toInt())
            setPadding(px(20f), px(12f), px(20f), px(12f)); isClickable = true }
        v.addView(tv(msg.replace("Got error UNPLAYABLE: ", "").replace("Got error ", ""), 13f).apply { gravity = Gravity.CENTER; maxLines = 5 })
        if (u != null) v.addView(tv("Открыть на сайте YouTube", 14f, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(px(16f), px(10f), px(16f), px(10f))
            background = GradientDrawable().apply { setColor(0xFF3F3F3F.toInt()); cornerRadius = px(18f).toFloat() }
            isClickable = true; isFocusable = true
            setOnClickListener { startActivity(Intent(this@YtWatchActivity, WebPlayerActivity::class.java).putExtra("url", u).putExtra("stay", true)) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(10f) })
        videoBox.addView(v, FrameLayout.LayoutParams(-1, -1))
        errorView = v
    }

    private fun hideError() { errorView?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }; errorView = null }

    private fun header(): View {
        val c = cur()
        val i = info
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(12f), 0, px(8f)) }
        // как в YouTube: название, ниже «@канал  N отметок "Нравится"  N просмотров  дата  ещё» — нажатие открывает описание
        val tbox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), 0, px(16f), px(14f))
            isClickable = true; setOnClickListener { description() } }
        tbox.addView(tv(i?.name ?: c?.name ?: "", 19f, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        val meta = listOfNotNull(i?.uploaderName?.let { "@$it" },
            i?.likeCount?.takeIf { it >= 0 }?.let { Num.short(it) + " отметок «Нравится»" },
            i?.viewCount?.takeIf { it >= 0 }?.let { Num.short(it) + " просмотров" }, Ago.text(i?.textualUploadDate)).joinToString("   ")
        val metaRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(6f), 0, 0) }
        metaRow.addView(tv(meta, 13f, 0xFFAAAAAA.toInt()).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        metaRow.addView(tv("  ещё", 13f, bold = true))
        tbox.addView(metaRow)
        box.addView(tbox)
        // канал, как в YouTube: аватар · название и подписчики … «Подписаться»
        val ch = i?.uploaderUrl.orEmpty()
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(4f), px(16f), px(10f))
            isClickable = true; setOnClickListener { if (ch.isNotBlank()) openChannel(ch) } }
        val av = ImageView(this).apply { clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
        i?.uploaderAvatars?.maxByOrNull { it.height }?.url?.let { ImageLoader.load(av, it) }
        row.addView(av, LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginEnd = px(12f) })
        val nameCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nameCol.addView(tv(i?.uploaderName.orEmpty(), 14.5f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        i?.uploaderSubscriberCount?.takeIf { it >= 0 }?.let { nameCol.addView(tv(Num.short(it) + " подписчиков", 12f, 0xFFAAAAAA.toInt())) }
        row.addView(nameCol, LinearLayout.LayoutParams(0, -2, 1f))
        if (ch.isNotBlank()) row.addView(subPill(ch, i?.uploaderName.orEmpty()), LinearLayout.LayoutParams(-2, px(36f)).apply { marginStart = px(8f) })
        box.addView(row)
        // ряд «таблеток», как в YouTube: [👍 N | 👎 N] [Поделиться] [Скачать] [Сохранить] [⋯]
        val pills = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), 0, px(12f), px(4f)) }
        fun pillBg() = GradientDrawable().apply { setColor(0x1FFFFFFF); cornerRadius = px(18f).toFloat() }
        fun icon(ic: Int, flip: Boolean = false) = ImageView(this).apply { setImageResource(ic); setColorFilter(Color.WHITE)
            if (flip) { rotation = 180f; scaleX = -1f } }
        fun pill(ic: Int, label: String?, click: () -> Unit): Pair<LinearLayout, ImageView> {
            val img = icon(ic)
            val p = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = pillBg(); isClickable = true; isFocusable = true
                setPadding(px(12f), 0, px(if (label == null) 12f else 14f), 0); setOnClickListener { click() }; contentDescription = label ?: "Ещё" }
            p.addView(img, LinearLayout.LayoutParams(px(20f), px(20f)))
            if (label != null) p.addView(tv(label, 13.5f, bold = true).apply { setPadding(px(6f), 0, 0, 0) })
            pills.addView(p, LinearLayout.LayoutParams(-2, px(36f)).apply { marginEnd = px(8f) })
            return p to img
        }
        // 👍 | 👎 — одна таблетка с чертой посередине; дизлайки — из Return YouTube Dislike
        val likeBox = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; background = pillBg() }
        val lk = icon(R.drawable.ic_yt_like).apply { contentDescription = "Нравится" }
        val likeTxt = tv(i?.likeCount?.takeIf { it >= 0 }?.let { Num.short(it) } ?: "", 13.5f, bold = true)
        val lkPart = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), 0, px(10f), 0)
            addView(lk, LinearLayout.LayoutParams(px(20f), px(20f))); addView(likeTxt.apply { setPadding(px(6f), 0, 0, 0) }) }
        val dl = icon(R.drawable.ic_yt_like, flip = true).apply { contentDescription = "Не нравится" }
        val dislikeTxt = tv("", 13.5f, bold = true)
        val dlPart = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(10f), 0, px(12f), 0)
            addView(dl, LinearLayout.LayoutParams(px(20f), px(20f))); addView(dislikeTxt.apply { setPadding(px(6f), 0, 0, 0) }) }
        likeBox.addView(lkPart, LinearLayout.LayoutParams(-2, -1))
        likeBox.addView(View(this).apply { setBackgroundColor(0x40FFFFFF) }, LinearLayout.LayoutParams(px(1f), px(22f)))
        likeBox.addView(dlPart, LinearLayout.LayoutParams(-2, -1))
        pills.addView(likeBox, LinearLayout.LayoutParams(-2, px(36f)).apply { marginEnd = px(8f) })
        pill(R.drawable.ic_yt_share, "Поделиться") { share() }
        pill(R.drawable.ic_download, "Скачать") { download() }
        val (_, sv) = pill(R.drawable.ic_yt_save, "Сохранить") {}
        pill(R.drawable.ic_yt_more_h, null) { menu() }
        curVid()?.let { v -> YtActions(this, v).bind(lk, dl, sv).also { lkPart.setOnClickListener { lk.performClick() }; dlPart.setOnClickListener { dl.performClick() }
            (sv.parent as View).setOnClickListener { sv.performClick() } } }   // нажатые — красные, с анимацией
        // дизлайки: только id видео уходит на returnyoutubedislikeapi.com
        YouTube.videoId(cur()?.uri.orEmpty())?.takeIf { prefs().getBoolean("ryd", true) }?.let { id ->
            Thread { val v = com.kino.app.player.Ryd.votes(id)
                ui.post { v?.let { if (it.dislikes >= 0) dislikeTxt.text = Num.short(it.dislikes)
                    if (likeTxt.text.isBlank() && it.likes >= 0) likeTxt.text = Num.short(it.likes) } } }.start()
        }
        box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(pills) }, LinearLayout.LayoutParams(-1, -2))
        playlistCard()?.let { box.addView(it, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12f), px(8f), px(12f), 0) }) }
        // карточка комментариев
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12f), px(10f), px(12f), px(12f))
            background = GradientDrawable().apply { setColor(0xFF272727.toInt()); cornerRadius = px(12f).toFloat() }
            isClickable = true; setOnClickListener { comments() } }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(tv("Комментарии", 15f, bold = true))
        card.addView(head)
        val tc = topComment
        val cl = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, px(8f), 0, 0) }
        if (tc != null) {
            val ca = ImageView(this).apply { clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
            tc.avatar?.let { ImageLoader.load(ca, it) }
            cl.addView(ca, LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginEnd = px(8f) })
            cl.addView(tv(tc.text, 13f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        } else cl.addView(tv("Нажмите, чтобы открыть", 13f, 0xFFAAAAAA.toInt()))
        card.addView(cl)
        box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16f), px(10f), px(16f), px(14f)) })
        return box
    }

    /** «Подписаться» (красная) / «Вы подписаны» (серая; нажатие — «Отписаться?»). Колокольчика нет. */
    private fun subPill(ch: String, name: String): TextView = TextView(this).apply {
        textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setPadding(px(16f), 0, px(16f), 0)
        fun paint() {
            val on = YtStore.subscribed(this@YtWatchActivity, ch)
            text = if (on) "Вы подписаны" else "Подписаться"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(if (on) 0xFF272727.toInt() else 0xFFFF0033.toInt()); cornerRadius = px(19f).toFloat() }
        }
        paint()
        setOnClickListener {
            if (!YtStore.subscribed(this@YtWatchActivity, ch)) { subscribe(ch, name, true); paint(); YtSheet.pop(this, true) }
            else com.google.android.material.dialog.MaterialAlertDialogBuilder(this@YtWatchActivity)
                .setMessage("Отписаться от «$name»?").setNegativeButton("Отмена", null)
                .setPositiveButton("Отписаться") { _, _ -> subscribe(ch, name, false); paint() }.show()
        }
    }

    // ---- карточка похожего ролика: обложка на всю ширину, ниже аватар, название, канал · просмотры ----
    private fun videoCard(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true
            layoutParams = RecyclerView.LayoutParams(-1, -2) }
        val frame = Ratio(this)
        frame.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF222222.toInt()); id = View.generateViewId(); tag = "thumb" }, FrameLayout.LayoutParams(-1, -1))
        frame.addView(TextView(this).apply { tag = "dur"; setTextColor(Color.WHITE); textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            setPadding(px(5f), px(1f), px(5f), px(1f))
            background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(4f).toFloat() } },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
        col.addView(frame, LinearLayout.LayoutParams(-1, -2))
        val row = LinearLayout(this).apply { setPadding(px(12f), px(10f), px(4f), px(18f)) }
        row.addView(ImageView(this).apply { tag = "av"; clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) },
            LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginEnd = px(12f) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(tv("", 14.5f).apply { tag = "title"; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
        texts.addView(tv("", 12.5f, 0xFFAAAAAA.toInt()).apply { tag = "sub"; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, px(3f), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ImageButton(this).apply { tag = "more"; setImageResource(R.drawable.ic_yt_more_h); setColorFilter(Color.WHITE); background = null },
            LinearLayout.LayoutParams(px(36f), px(36f)))
        col.addView(row)
        return col
    }

    private fun bindCard(v: View, it: YouTube.Vid) {
        // обложку и аватар ищем по позиции, не по tag: ImageLoader пишет в tag URL, и при переиспользовании карточки tag "thumb"/"av" уже не найти
        val col = v as ViewGroup
        ImageLoader.load((col.getChildAt(0) as ViewGroup).getChildAt(0) as ImageView, it.thumb)
        (v.findViewWithTag<TextView>("dur")).apply { text = if (it.duration > 0) fmt(it.duration * 1000) else ""; visibility = if (it.duration > 0) View.VISIBLE else View.GONE }
        val av = (col.getChildAt(1) as ViewGroup).getChildAt(0) as ImageView; av.setImageDrawable(null); if (it.avatar != null) ImageLoader.load(av, it.avatar)
        v.findViewWithTag<TextView>("title").text = it.title
        v.findViewWithTag<TextView>("sub").text = listOf(it.channel, if (it.views > 0) "▷" + Num.short(it.views) else "", it.dateText).filter { s -> s.isNotBlank() }.joinToString("    ")
        v.setOnClickListener { _ -> playVid(it) }
        v.setOnLongClickListener { _ -> vidMenu(it); true }
        v.findViewWithTag<View>("more").setOnClickListener { _ -> vidMenu(it) }
        // аватар и имя автора — на его канал
        val toCh = it.channelUrl.takeIf { u -> u.isNotBlank() }?.let { u -> View.OnClickListener { openChannel(u) } }
        av.setOnClickListener(toCh); av.isClickable = toCh != null
        v.findViewWithTag<TextView>("sub").apply { setOnClickListener(toCh); isClickable = toCh != null }
    }

    // ---- полка Shorts ----
    private fun shortsShelf(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(4f), 0, px(18f)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12f), 0, px(12f), px(10f)) }
        head.addView(ImageView(this).apply { setImageResource(R.drawable.ic_shorts) }, LinearLayout.LayoutParams(px(24f), px(24f)).apply { marginEnd = px(8f) })
        head.addView(tv("Shorts", 17f, bold = true))
        box.addView(head)
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@YtWatchActivity, LinearLayoutManager.HORIZONTAL, false)
            setPadding(px(8f), 0, px(8f), 0); clipToPadding = false
        }
        val cw = px(150f)
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = shorts.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                val f = FrameLayout(this@YtWatchActivity).apply { layoutParams = RecyclerView.LayoutParams(cw, cw * 16 / 9).apply { setMargins(px(4f), 0, px(4f), 0) }
                    clipToOutline = true; background = GradientDrawable().apply { setColor(0xFF222222.toInt()); cornerRadius = px(10f).toFloat() } }
                f.addView(ImageView(this@YtWatchActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(-1, -1))
                f.addView(View(this@YtWatchActivity).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0)) },
                    FrameLayout.LayoutParams(-1, px(90f), Gravity.BOTTOM))
                f.addView(tv("", 13f, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(px(8f), 0, px(8f), px(8f)) },
                    FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                return object : RecyclerView.ViewHolder(f) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, p: Int) {
                val f = h.itemView as FrameLayout
                val v = shorts[p]
                val id = YouTube.videoId(v.url)
                ImageLoader.load(f.getChildAt(0) as ImageView, if (id != null) "https://i.ytimg.com/vi/$id/oar2.jpg" else v.thumb)
                (f.getChildAt(2) as TextView).text = v.title
                f.setOnClickListener { _ -> ShortsActivity.open(this@YtWatchActivity, shorts.map { it.url }, shorts.map { it.title }, p) }
            }
        }
        box.addView(rv, LinearLayout.LayoutParams(-1, cw * 16 / 9))
        return box
    }

    // ---------------- действия ----------------

    private fun curVid(): YouTube.Vid? {
        val c = cur() ?: return null
        if (com.kino.app.player.VkVideo.isVk(c.uri)) return YouTube.Vid(c.uri, c.name, "", "", null, (svc?.durationMs ?: 0) / 1000, -1, 0, "")
        val id = YouTube.videoId(c.uri) ?: return null
        val i = info
        return YouTube.Vid("https://www.youtube.com/watch?v=$id", i?.name ?: c.name, i?.uploaderName.orEmpty(), i?.uploaderUrl.orEmpty(),
            "https://i.ytimg.com/vi/$id/hqdefault.jpg", (svc?.durationMs ?: 0) / 1000, i?.viewCount ?: -1, 0, Ago.text(i?.textualUploadDate).orEmpty())
    }

    private fun share() {
        val u = cur()?.uri ?: return
        runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), "Поделиться")) }
    }

    private fun save() { curVid()?.let { YtSave.show(this, it) } }

    private fun download() {
        val s = svc ?: return
        val c = s.current() ?: return
        val hq = s.qualities.getOrNull(s.qualityIdx)?.height?.takeIf { it > 0 } ?: 1080
        com.kino.app.player.DownloadService.start(this, c.uri, info?.name ?: c.name, "", ytHeight = minOf(hq, 1080))
        toast("Скачивание началось — смотрите в «Загрузках»")
    }

    private fun rate(kind: String, ok: String) {
        val id = YouTube.videoId(cur()?.uri ?: return) ?: return
        Thread {
            val r = runCatching { YtAccount.rate(id, kind) }
            ui.post { toast(if (r.isSuccess) ok else "Не получилось: войдите в YouTube в браузере Kino") }
        }.start()
    }

    private fun subscribe(ch: String, name: String, on: Boolean) {
        if (on) YtStore.subscribe(this, YouTube.Chan(ch, name, null)) else YtStore.unsubscribe(this, ch)
        toast(if (on) "Вы подписались на «$name»" else "Подписка отменена")
        if (YtAccount.signedIn()) Thread {
            runCatching {
                val id = YtAccount.channelId(ch) ?: return@runCatching
                if (on) YtAccount.subscribe(id) else YtAccount.unsubscribe(id)
            }
        }.start()
    }

    private fun openChannel(ch: String) {
        handOver("mini"); MiniPlayer.minimize(svc?.mp?.isPlaying ?: true)
        YtChannelActivity.openAny(this, ch)
        finish()
    }

    private fun description() {
        val i = info ?: run { toast("Загружаю…"); return }
        val a = this
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16f), px(8f), px(16f), px(24f)) }
        body.addView(tv(i.name, 18f, bold = true))
        val stats = LinearLayout(a).apply { setPadding(0, px(16f), 0, px(16f)) }
        fun stat(big: String, small: String) = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(tv(big, 18f, bold = true)); addView(tv(small, 12.5f, 0xFFAAAAAA.toInt()))
        }
        val date = runCatching { i.uploadDate?.offsetDateTime()?.toLocalDate() }.getOrNull()
        stats.addView(stat(if (i.likeCount >= 0) Num.short(i.likeCount) else "—", "Лайки"), LinearLayout.LayoutParams(0, -2, 1f))
        stats.addView(stat(if (i.viewCount >= 0) "%,d".format(i.viewCount).replace(',', ' ') else "—", "Просмотры"), LinearLayout.LayoutParams(0, -2, 1f))
        stats.addView(stat(date?.let { "${it.dayOfMonth} ${listOf("янв.", "февр.", "мар.", "апр.", "мая", "июн.", "июл.", "авг.", "сент.", "окт.", "нояб.", "дек.")[it.monthValue - 1]}" } ?: (i.textualUploadDate ?: "—"),
            date?.year?.toString() ?: ""), LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(stats)
        val desc = i.description?.content.orEmpty()
        val raw: CharSequence = if (i.description?.type?.name == "HTML")
            androidx.core.text.HtmlCompat.fromHtml(desc, androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT) else desc
        var sheet: android.app.Dialog? = null
        // метки времени «1:23» / «1:02:03» — нажимаются, как в YouTube: перемотка
        val text = android.text.SpannableStringBuilder(raw)
        Regex("""(?<![\d:])(\d{1,2}:)?\d{1,2}:\d{2}(?![\d:])""").findAll(raw).forEach { m ->
            val ms = m.value.split(':').map { it.toLong() }.fold(0L) { acc, p -> acc * 60 + p } * 1000
            if (text.getSpans(m.range.first, m.range.last + 1, android.text.style.URLSpan::class.java).isEmpty())
                text.setSpan(object : android.text.style.ClickableSpan() {
                    override fun onClick(w: View) { sheet?.dismiss(); seekToMs(ms) }
                    override fun updateDrawState(ds: android.text.TextPaint) { ds.color = 0xFF3EA6FF.toInt(); ds.isUnderlineText = false }
                }, m.range.first, m.range.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (text.isNotBlank()) body.addView(FrameLayout(a).apply {
            background = GradientDrawable().apply { setColor(0x1AFFFFFF); cornerRadius = px(12f).toFloat() }
            setPadding(px(12f), px(12f), px(12f), px(12f))
            addView(tv(text, 14f).apply { movementMethod = android.text.method.LinkMovementMethod.getInstance() })
        })
        // главы — лентой карточек, как в YouTube
        if (chapters.isNotEmpty()) {
            body.addView(tv("Главы", 16f, bold = true).apply { setPadding(0, px(18f), 0, px(8f)) })
            val strip = LinearLayout(a)
            chapters.forEach { c ->
                strip.addView(LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; isClickable = true; isFocusable = true; setPadding(px(10f), px(10f), px(10f), px(10f))
                    background = GradientDrawable().apply { setColor(0x1AFFFFFF); cornerRadius = px(10f).toFloat() }
                    addView(tv(c.title, 13.5f, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                    addView(tv(fmt(c.startMs), 12.5f, 0xFF3EA6FF.toInt()))
                    setOnClickListener { sheet?.dismiss(); seekToMs(c.startMs) }
                }, LinearLayout.LayoutParams(px(150f), -2).apply { marginEnd = px(8f) })
            }
            body.addView(android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
        }
        sheet = YtSheet.show(this, "Описание", body)
    }

    private fun comments() {
        val u = cur()?.uri ?: return
        val a = this
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val wait = tv("Загружаю…", 15f, 0xFFAAAAAA.toInt()).apply { setPadding(px(16f), px(16f), 0, 0) }
        body.addView(wait)
        val d = YtSheet.show(this, "Комментарии", body)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        Thread {
            val r = runCatching { YouTube.comments(u) }
            ui.post {
                if (!d.isShowing) return@post
                val l = r.getOrNull()
                body.removeAllViews()
                if (YtAccount.signedIn()) body.addView(addCommentRow(u, list))
                body.addView(list)
                if (l.isNullOrEmpty()) { list.addView(wait.apply { text = if (r.isFailure) "Не удалось загрузить комментарии" else "Комментариев пока нет" }); return@post }
                l.forEach { c -> list.addView(YtSheet.comment(a, c.author, c.date, c.text, c.likes, c.avatar)) }
            }
        }.start()
    }

    /** «Добавьте комментарий…» — как в YouTube; публикуется от вашего аккаунта, виден всем. */
    private fun addCommentRow(u: String, list: LinearLayout): View = TextView(this).apply {
        text = "Добавьте комментарий…"; textSize = 14f; setTextColor(0xFFAAAAAA.toInt()); isFocusable = true
        setPadding(px(16f), px(12f), px(16f), px(12f))
        background = GradientDrawable().apply { setColor(0x1FFFFFFF); cornerRadius = px(20f).toFloat() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(12f), px(8f), px(12f), px(8f)) }
        setOnClickListener {
            val id = YouTube.videoId(u) ?: return@setOnClickListener
            val et = android.widget.EditText(this@YtWatchActivity).apply { hint = "Комментарий"; minLines = 2; maxLines = 6 }
            val box = FrameLayout(this@YtWatchActivity).apply { setPadding(px(20f), px(8f), px(20f), 0); addView(et) }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this@YtWatchActivity).setTitle("Новый комментарий")
                .setMessage("Опубликуется от вашего аккаунта YouTube — его увидят все.").setView(box)
                .setNegativeButton("Отмена", null).setPositiveButton("Отправить") { _, _ ->
                    val txt = et.text.toString().trim().ifBlank { return@setPositiveButton }
                    Thread {
                        val r = runCatching {
                            val p = YtAccount.commentParams(id) ?: error("Комментарии к этому видео отключены")
                            YtAccount.postComment(p, txt)
                        }
                        ui.post {
                            if (r.isSuccess) { toast("Комментарий опубликован")
                                list.addView(YtSheet.comment(this@YtWatchActivity, "Вы", "только что", txt, 0, null), 0) }
                            else toast("Не получилось: ${r.exceptionOrNull()?.message}")
                        }
                    }.start()
                }.show()
        }
    }

    /** ⚙ — качество и скорость прямо здесь; остальное — в полном экране. */
    private fun settings() {
        val s = svc ?: return
        val items = ArrayList<YtSheet.Item>()
        val e = embed
        if (e != null) items += YtSheet.Item(R.drawable.ic_layers, "Качество", embedQualityLabel()) { embedQuality() }
        else if (s.qualities.isNotEmpty()) items += YtSheet.Item(R.drawable.ic_layers, "Качество", s.qualities.getOrNull(s.qualityIdx)?.label?.substringBefore(" ·") ?: "Авто") {
            YtSheet.choice(this, "Качество", s.qualities.map { it.label }, s.qualityIdx) { w -> s.setQuality(w) }
        }
        val speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        items += YtSheet.Item(R.drawable.ic_speed, "Скорость", if (s.rate == 1f) "Обычная" else "${s.rate}×") {
            YtSheet.choice(this, "Скорость", speeds.map { if (it == 1f) "Обычная" else "${it}×" }, speeds.indexOf(s.rate)) { w -> s.setSpeed(speeds[w]); embed?.setRate(speeds[w]) }
        }
        items += YtSheet.Item(R.drawable.ic_timer, "Таймер сна", s.sleepLabel ?: "Выкл.") { sleepMenu(s) }
        items += YtSheet.Item(R.drawable.ic_skip_next, "Автовоспроизведение", if (autoplay()) "Вкл." else "Выкл.") {
            prefs().edit().putBoolean("yt_autoplay", !autoplay()).apply() }
        if (e != null) items += YtSheet.Item(R.drawable.ic_subtitles, "Субтитры", if (e.captions) "Вкл." else "Выкл.") { e.setCaptions(!e.captions) }
        else items += YtSheet.Item(R.drawable.ic_subtitles, "Субтитры", if (s.tracks.spuId < 0) "Выкл." else "Вкл.") { subs() }
        if (e == null && s.tracks.audio.size > 1) items += YtSheet.Item(R.drawable.ic_audiotrack, "Аудиодорожка") { audio() }
        YtSheet.menu(this, items)
    }

    /** Таймер сна, как в YouTube: работает и в фоне, звук стихает плавно. */
    private fun sleepMenu(s: PlaybackService) {
        val opts = listOf("Выкл.", "10 минут", "15 минут", "20 минут", "30 минут", "45 минут", "1 час", "В конце видео")
        val mins = listOf(null, 10, 15, 20, 30, 45, 60, null)
        val cur = when { s.sleepAtEnd -> 7; s.sleepLabel != null -> opts.indexOf(s.sleepLabel).coerceAtLeast(0); else -> 0 }
        YtSheet.choice(this, "Таймер сна", opts, cur) { w ->
            s.setSleep(mins[w], w == 7, if (w == 0) null else opts[w])
            toast(when (w) { 0 -> "Таймер сна выключен"; 7 -> "Остановлю в конце видео"; else -> "Остановлю через ${opts[w]}" })
        }
    }

    /** CC — субтитры, которые YouTube отдал вместе с видео. */
    private fun subs() {
        val s = svc ?: return
        val tracks = s.tracks.spu
        if (tracks.isEmpty()) { toast("У этого видео нет субтитров"); return }
        val cur = if (s.tracks.spuId < 0) 0 else tracks.indexOfFirst { it.id == s.tracks.spuId } + 1
        YtSheet.choice(this, "Субтитры", listOf("Выключить") + tracks.map { it.name }, cur) { w ->
            s.pickSpu(if (w == 0) -1 else tracks[w - 1].id) }
    }

    private fun audio() {
        val s = svc ?: return
        val tracks = s.tracks.audio
        YtSheet.choice(this, "Аудиодорожка", tracks.map { it.name }, tracks.indexOfFirst { it.id == s.tracks.audioId }) { w -> s.pickAudio(tracks[w].id) }
    }

    /** Трансляция — продолжить на проекторе/ТВ с Kino («Продолжить на…» в плеере). */
    private fun cast() {
        val s = svc ?: return
        if (s.current() == null) return
        Handoff.pick(this, s) { paintPlay() }   // здесь же, без перехода в старый плеер
    }

    // ---------------- «Ещё видео» (полный экран): Все видео · Автор · Для вас ----------------
    private var morePanel: FrameLayout? = null
    private var moreTab = 0
    private var authorVids: List<YouTube.Vid>? = null
    private var forYouVids: List<YouTube.Vid>? = null

    private fun showMore() {
        val p = morePanel ?: buildMore().also { morePanel = it }
        ui.removeCallbacks(hideCtl); controls.visibility = View.GONE
        p.visibility = View.VISIBLE; p.alpha = 0f; p.animate().alpha(1f).setDuration(180).start()
        fillMore()
    }

    private fun hideMore() { morePanel?.visibility = View.GONE }

    private lateinit var moreChips: LinearLayout
    private lateinit var moreList: LinearLayout

    private fun buildMore(): FrameLayout {
        val p = FrameLayout(this).apply { isClickable = true
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xE6000000.toInt(), 0x99000000.toInt())) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(12f), 0, 0) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(48f), 0, px(24f), 0) }
        head.addView(tv("Ещё видео", 20f), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(icon(R.drawable.ic_close_x, 44f) { hideMore() }, LinearLayout.LayoutParams(px(44f), px(44f)))
        col.addView(head)
        moreChips = LinearLayout(this).apply { setPadding(px(48f), px(10f), px(24f), px(14f)) }
        col.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(moreChips) })
        moreList = LinearLayout(this).apply { setPadding(px(24f), 0, px(24f), 0) }
        col.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(moreList) })
        p.addView(col, FrameLayout.LayoutParams(-1, -1))
        videoBox.addView(p, FrameLayout.LayoutParams(-1, -1))
        return p
    }

    private fun fillMore() {
        val author = info?.uploaderName.orEmpty()
        val names = listOf("Все видео", if (author.isNotBlank()) "Автор: $author" else "Автор", "Для вас")
        moreChips.removeAllViews()
        names.forEachIndexed { k, n ->
            moreChips.addView(TextView(this).apply {
                text = n; textSize = 14.5f; gravity = Gravity.CENTER; setPadding(px(16f), 0, px(16f), 0)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (k == moreTab) Color.BLACK else Color.WHITE)
                background = GradientDrawable().apply { setColor(if (k == moreTab) Color.WHITE else 0x33FFFFFF); cornerRadius = px(10f).toFloat() }
                setOnClickListener { moreTab = k; fillMore() }
            }, LinearLayout.LayoutParams(-2, px(36f)).apply { marginEnd = px(8f) })
        }
        val l: List<YouTube.Vid>? = when (moreTab) { 0 -> related; 1 -> authorVids; else -> forYouVids }
        moreList.removeAllViews()
        if (l == null) {
            moreList.addView(tv("Загружаю…", 15f, 0xFFAAAAAA.toInt()).apply { setPadding(px(24f), px(30f), 0, 0) })
            val tab = moreTab
            val ch = info?.uploaderUrl
            Thread {
                val r = runCatching { if (tab == 1) YouTube.channel(ch ?: error("канал")).second
                    else (if (YtAccount.signedIn()) YtAccount.homePage(null).items else YouTube.trending()) }.getOrDefault(emptyList())
                    .filterNot { it.url.contains("/shorts/") }
                ui.post { if (tab == 1) authorVids = r else forYouVids = r; if (moreTab == tab && morePanel?.visibility == View.VISIBLE) fillMore() }
            }.start()
            return
        }
        if (l.isEmpty()) { moreList.addView(tv("Пусто", 15f, 0xFFAAAAAA.toInt()).apply { setPadding(px(24f), px(30f), 0, 0) }); return }
        val w = px(300f)
        for (v in l.take(40)) {
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true; clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(x: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, x.width, x.height, px(12f).toFloat()) } }
                setOnClickListener { hideMore(); playVid(v) }
                setOnLongClickListener { vidMenu(v); true } }
            val fr = FrameLayout(this)
            fr.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF222222.toInt()); ImageLoader.load(this, v.thumb) }, FrameLayout.LayoutParams(-1, -1))
            if (v.duration > 0) fr.addView(tv(fmt(v.duration * 1000), 12f, bold = true).apply { setPadding(px(6f), px(2f), px(6f), px(2f))
                background = GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(6f).toFloat() } },
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(8f), px(8f)) })
            card.addView(fr, LinearLayout.LayoutParams(w, w * 9 / 16))
            val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(10f), px(8f), px(4f), px(8f)); setBackgroundColor(0xE6101018.toInt()) }
            val av = ImageView(this).apply { clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
            if (v.avatar != null) ImageLoader.load(av, v.avatar)
            bar.addView(av, LinearLayout.LayoutParams(px(34f), px(34f)).apply { marginEnd = px(10f) })
            if (v.channelUrl.isNotBlank()) av.setOnClickListener { hideMore(); openChannel(v.channelUrl) }
            val tx = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            tx.addView(tv(v.title, 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            tx.addView(tv(listOf(v.channel, if (v.views > 0) Num.short(v.views) else "", v.dateText).filter { it.isNotBlank() }.joinToString("    "), 12.5f, 0xFFAAAAAA.toInt()).apply { maxLines = 1 })
            bar.addView(tx, LinearLayout.LayoutParams(0, -2, 1f))
            bar.addView(icon(R.drawable.ic_yt_more_h, 36f) { vidMenu(v) }, LinearLayout.LayoutParams(px(36f), px(36f)))
            card.addView(bar, LinearLayout.LayoutParams(w, -2))
            moreList.addView(card, LinearLayout.LayoutParams(w, -2).apply { marginEnd = px(14f) })
        }
    }

    /** ⋮ текущего ролика. */
    private fun menu() {
        val v = curVid() ?: return
        val items = arrayListOf(
            Favs.ytItem(this, v),
            YtSheet.Item(R.drawable.ic_add, "Сохранить в плейлист") { YtSave.show(this, v) },
            YtSheet.Item(R.drawable.ic_bookmark, if (YtStore.isLater(this, v.url)) "Убрать из «Смотреть позже»" else "Смотреть позже") {
                toast(if (YtStore.toggleLater(this, v)) "Добавлено в «Смотреть позже»" else "Убрано") },
            YtSheet.Item(R.drawable.ic_download, "Скачать") { download() },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { share() })
        YtSheet.menu(this, items)
    }

    /** ⋮ у похожего ролика. */
    private fun vidMenu(v: YouTube.Vid) {
        val s = svc
        val items = arrayListOf(
            YtSheet.Item(R.drawable.ic_play, "Смотреть") { playVid(v) },
            YtSheet.Item(R.drawable.ic_skip_next, "Воспроизвести следующим") {
                s?.let { it.items.add((it.index + 1).coerceAtMost(it.items.size), PlaybackService.Item(v.url, v.title)); toast("Будет следующим") } },
            YtSheet.Item(R.drawable.ic_queue, "Добавить в очередь") { if (s?.enqueue(v.url, v.title) == true) toast("Добавлено в очередь") else playVid(v) },
            YtSheet.Item(R.drawable.ic_bookmark, if (YtStore.isLater(this, v.url)) "Убрать из «Смотреть позже»" else "Смотреть позже") {
                toast(if (YtStore.toggleLater(this, v)) "Добавлено в «Смотреть позже»" else "Убрано") },
            Favs.ytItem(this, v),
            YtSheet.Item(R.drawable.ic_add, "Сохранить в плейлист") { YtSave.show(this, v) },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") {
                runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, v.url), "Поделиться")) } })
        if (v.channelUrl.isNotBlank()) items += YtSheet.Item(R.drawable.ic_people, "Перейти на канал") { openChannel(v.channelUrl) }
        YtSheet.menu(this, items, v.title)
    }

    private fun fmt(ms: Long): String {
        val t = (ms / 1000).coerceAtLeast(0)
        val h = t / 3600; val m = t % 3600 / 60; val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    /** Тихая подсказка: на телефоне — маленькой надписью в углу видео (без всплывающего окна), на ТВ — как раньше. */
    private var hintV: TextView? = null
    private fun hint(short: String, full: String) {
        if (isTv(this)) { toast(full); return }
        val v = hintV ?: TextView(this).apply {
            textSize = 11f; setTextColor(0xCCFFFFFF.toInt()); setPadding(px(8f), px(3f), px(8f), px(3f))
            background = GradientDrawable().apply { setColor(0x66000000); cornerRadius = px(10f).toFloat() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO   // не зачитывать вслух
            videoBox.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(px(8f), px(8f), 0, 0) })
        }.also { hintV = it }
        v.text = short; v.animate().cancel(); v.alpha = 1f; v.visibility = View.VISIBLE
        v.animate().alpha(0f).setStartDelay(2500).setDuration(400).withEndAction { v.visibility = View.GONE }.start()
    }
}

/** Рамка 16:9 по ширине (размер экрана в onCreate может быть ещё «до поворота»). */
private class Ratio(c: Context) : FrameLayout(c) {
    var fill = false   // полный экран — на весь экран, не 16:9
    override fun onMeasure(w: Int, h: Int) {
        if (fill) { super.onMeasure(w, h); return }
        val width = MeasureSpec.getSize(w)
        super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY))
    }
}
