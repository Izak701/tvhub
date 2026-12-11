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
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import com.kino.app.player.YtAccount
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Shorts — отдельный экран, как в YouTube (не обычный плеер):
 * видео во весь экран по вертикали, справа 👍 👎 💬 ↗ ⋮ и канал, снизу канал, «Подписаться», название,
 * тонкая красная полоса. Телефон: смахнуть вверх/вниз — следующий/предыдущий, нажатие — пауза,
 * двойное нажатие — «нравится». ТВ: видео по центру, пульт вверх/вниз — листать, «ОК» — пауза, вправо — кнопки.
 */
class ShortsActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context, uris: List<String>, names: List<String>, index: Int) {
            MiniPlayer.active = false
            ctx.startActivity(Intent(ctx, ShortsActivity::class.java)
                .putStringArrayListExtra("uris", ArrayList(uris))
                .putStringArrayListExtra("names", ArrayList(names))
                .putExtra("index", index)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
    }

    private var svc: PlaybackService? = null
    private var bound = false
    private val tv by lazy { isTv(this) }
    private lateinit var video: VLCVideoLayout
    private lateinit var videoBox: FrameLayout
    private lateinit var title: TextView
    private lateinit var channel: TextView
    private lateinit var avatar: ImageView
    private lateinit var sub: TextView
    private lateinit var likeV: TextView
    private lateinit var progress: ProgressBar
    private lateinit var pauseIcon: ImageView
    private lateinit var column: LinearLayout
    private var channelUrl: String? = null
    private var loadingMore = false
    private var errors = 0
    private var uris = arrayListOf<String>()
    private var names = arrayListOf<String>()
    private var startIndex = 0
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    private fun px(v: Float) = (v * resources.displayMetrics.density).toInt()

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            val s = (b as PlaybackService.LocalBinder).service
            svc = s
            s.listener = listener
            runCatching { s.mp.setVideoTrackEnabled(false); s.mp.detachViews() }
            s.mp.attachViews(video, null, false, false)
            s.mp.setVideoTrackEnabled(true)
            if (uris.isNotEmpty()) {
                val items = uris.indices.map { PlaybackService.Item(uris[it], names.getOrNull(it)?.ifBlank { "Shorts" } ?: "Shorts") }
                s.setPlaylist(items, startIndex, "", null, null, 0L)
                uris = arrayListOf()  // при повороте/возврате не начинать заново
                thumbInto(cover, items.getOrNull(startIndex)?.uri); waitFrame = true
            } else {   // вернулись в приложение — продолжаем
                cover.visibility = View.GONE; waitFrame = false
                if (s.current() != null && !s.mp.isPlaying) s.play()
            }
            s.loopOne = true
            applyScale()
            updateInfo()
        }
        override fun onServiceDisconnected(n: ComponentName?) { svc = null }
    }

    private val listener = object : PlaybackService.Listener {
        override fun onVlcEvent(ev: MediaPlayer.Event) {
            when (ev.type) {
                MediaPlayer.Event.TimeChanged -> svc?.let { s -> if (s.mp.time > 0) frameShown(); val len = s.mp.length; if (len > 0) progress.progress = (s.mp.time * 1000 / len).toInt() }
                MediaPlayer.Event.Playing -> { errors = 0; pauseIcon.visibility = View.GONE; applyScale() }
                MediaPlayer.Event.Vout -> applyScale()
            }
        }
        override fun onStateChanged() { svc?.loopOne = true; updateInfo() }
        override fun onError(msg: String) {
            // не открылся — следующий, но не больше 3 подряд (иначе пролистали бы всю ленту)
            if (++errors <= 3) { if (canGo(1)) skip() else more { if (canGo(1)) skip() } } else toast(msg)
        }
        override fun onClosed() { finish() }
        override fun onYoutubeEnded() {}
        override fun onInfo(msg: String) {}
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
        intent.getStringArrayListExtra("uris")?.let { uris = it }
        intent.getStringArrayListExtra("names")?.let { names = it }
        startIndex = intent.getIntExtra("index", 0)
        if (savedInstanceState != null) uris = arrayListOf()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val h0 = resources.displayMetrics.heightPixels
        // соседний шортс (обложка) — выезжает снизу/сверху вслед за пальцем, как в YouTube
        peek = ImageView(this).apply { scaleType = if (tv) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.BLACK); visibility = View.GONE }
        root.addView(peek, if (tv) FrameLayout.LayoutParams(h0 * 9 / 16, -1, Gravity.CENTER_HORIZONTAL) else FrameLayout.LayoutParams(-1, -1))
        page = FrameLayout(this)
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        videoBox = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = VLCVideoLayout(this)
        videoBox.addView(video, FrameLayout.LayoutParams(-1, -1))
        // обложка поверх видео, пока новый ролик не начал играть (без чёрного экрана)
        cover = ImageView(this).apply { scaleType = if (tv) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.BLACK) }
        videoBox.addView(cover, FrameLayout.LayoutParams(-1, -1))
        val h = resources.displayMetrics.heightPixels
        page.addView(videoBox, if (tv) FrameLayout.LayoutParams(h * 9 / 16, -1, Gravity.CENTER_HORIZONTAL) else FrameLayout.LayoutParams(-1, -1))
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
        likeV = side(R.drawable.ic_yt_heart, "Нравится") { setLike(YtStore.rating(this, cur()?.uri ?: "") != 1) }
        column.addView(likeV)
        column.addView(side(R.drawable.ic_yt_comment, "Коммент.") { comments() })
        column.addView(side(R.drawable.ic_yt_share, "Поделиться") { share() })
        saveV = side(R.drawable.ic_yt_save, "Сохранить") { saveCur() }
        saveV.setOnLongClickListener { curVidS()?.let { YtSave.show(this, it) }; true }
        column.addView(saveV)
        page.addView(column, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply {
            setMargins(0, 0, if (tv) (resources.displayMetrics.widthPixels - h * 9 / 16) / 2 - px(80f) else px(2f), px(70f)) })

        // снизу слева — канал, «Подписаться», название
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        avatar = ImageView(this).apply { clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
        chRow.addView(avatar, LinearLayout.LayoutParams(px(40f), px(40f)).apply { marginEnd = px(10f) })
        channel = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15.5f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1; shadow() }
        chRow.addView(channel, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        sub = YtSheet.subscribeButton(this, false) { b -> channelUrl?.let { subscribe(it, channel.text.toString(), b.tag as Boolean) } }
            .apply { textSize = 14f; setPadding(px(16f), px(8f), px(16f), px(8f)) }
        chRow.addView(sub)
        info.addView(chRow)
        title = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15.5f; maxLines = 2; setPadding(0, px(12f), 0, 0); shadow()
            ellipsize = android.text.TextUtils.TruncateAt.END }
        info.addView(title)
        val side = if (tv) (resources.displayMetrics.widthPixels - h * 9 / 16) / 2 else 0
        page.addView(info, FrameLayout.LayoutParams(if (tv) h * 9 / 16 - px(90f) else -1, -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(side + px(14f), 0, if (tv) 0 else px(76f), px(22f)) })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = ColorStateList.valueOf(0xFFFF0033.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0x44FFFFFF)
        }
        page.addView(progress, FrameLayout.LayoutParams(if (tv) h * 9 / 16 else -1, px(3f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

        // сверху: назад слева (как стрелка в Shorts)
        root.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); contentDescription = "Назад"
            setPadding(px(12f), px(12f), px(12f), px(12f)); setOnClickListener { finish() }; isFocusable = !tv
        }, FrameLayout.LayoutParams(px(48f), px(48f), Gravity.TOP or Gravity.START).apply { setMargins(px(4f), px(24f), 0, 0) })
        // сверху справа — 🔍 и ⋯, как в Shorts
        if (!tv) root.addView(LinearLayout(this).apply {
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
            override fun onDoubleTap(e: MotionEvent): Boolean { likeBurst(); if (YtStore.rating(this@ShortsActivity, cur()?.uri ?: "") != 1) setLike(true); return true }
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
        val u = cur()?.uri ?: return
        sideIcon(likeV, if (YtStore.rating(this, u) == 1) R.drawable.ic_yt_heart_on else R.drawable.ic_yt_heart, YtStore.rating(this, u) == 1)
        sideIcon(saveV, if (YtStore.saved(this, u)) R.drawable.ic_bookmark else R.drawable.ic_yt_save, YtStore.saved(this, u))
    }

    private fun setLike(on: Boolean) {
        val u = cur()?.uri ?: return
        YtStore.setRating(this, u, if (on) 1 else 0)
        paintSide()
        if (on) YtSheet.pop(likeV, true)
        if (YtAccount.signedIn()) YouTube.videoId(u)?.let { id -> Thread { runCatching { YtAccount.rate(id, if (on) "like" else "removelike") } }.start() }
    }

    private fun curVidS(): YouTube.Vid? {
        val u = cur()?.uri ?: return null
        return YouTube.Vid(u, cur()?.name ?: "Shorts", channel.text.toString(), channelUrl.orEmpty(),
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

    /** Видео заполняет экран, как в Shorts (по краям обрезается). */
    private fun applyScale() {
        runCatching { svc?.mp?.setVideoScale(if (tv) MediaPlayer.ScaleType.SURFACE_BEST_FIT else MediaPlayer.ScaleType.SURFACE_FIT_SCREEN) }
    }

    private fun togglePause() {
        val s = svc ?: return
        s.toggle()
        pauseIcon.visibility = if (s.mp.isPlaying) View.GONE else View.VISIBLE
    }

    private fun cur() = svc?.current()

    /** Подписи под текущий шортс. */
    private fun updateInfo() {
        val c = cur() ?: return
        title.text = c.name; channel.text = ""; avatar.setImageDrawable(null); likeV.text = "Нравится"; channelUrl = null
        paintSide()
        progress.progress = 0; pauseIcon.visibility = View.GONE
        val u = c.uri
        Thread {
            val i = runCatching { YouTube.info(u) }.getOrNull() ?: return@Thread
            ui.post {
                if (cur()?.uri != u || isFinishing) return@post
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
    private lateinit var peek: ImageView
    private lateinit var cover: ImageView
    private lateinit var burst: ImageView
    private var peekDir = 0
    private var dragging = false
    private var anim: android.animation.ValueAnimator? = null
    private var waitFrame = false

    private fun canGo(dir: Int): Boolean {
        val s = svc ?: return false
        val to = s.index + dir
        return to >= 0 && to <= s.items.lastIndex
    }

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

    /** Показать обложку соседнего шортса снизу (dir=1) или сверху (dir=−1). */
    private fun preparePeek(dir: Int) {
        peekDir = dir
        val s = svc
        val target = s?.items?.getOrNull(s.index + dir)
        thumbInto(peek, target?.uri)
        peek.visibility = if (target != null) View.VISIBLE else View.GONE
    }

    private fun setOffset(dy: Float) {
        val hgt = page.height.toFloat().coerceAtLeast(1f)
        page.translationY = dy
        peek.translationY = dy + if (peekDir > 0) hgt else -hgt
    }

    /** Отпустили, не дотянув, — вернуть на место. */
    private fun settle() {
        anim?.cancel()
        anim = android.animation.ValueAnimator.ofFloat(page.translationY, 0f).apply {
            duration = 220; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { setOffset(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (page.translationY == 0f) peek.visibility = View.GONE }
            })
            start()
        }
    }

    /** Доехать до соседнего шортса и включить его. */
    private fun slideTo(dir: Int) {
        if (!canGo(dir)) return
        if (peekDir != dir || peek.visibility != View.VISIBLE) { preparePeek(dir); setOffset(page.translationY) }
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
        val s = svc ?: return
        val to = s.index + dir
        if (to < 0 || to > s.items.lastIndex) { setOffset(0f); return }
        // новая страница встаёт на место с обложкой; видео проявится под ней, как только пойдёт
        cover.setImageDrawable(peek.drawable); cover.animate().cancel(); cover.alpha = 1f; cover.visibility = View.VISIBLE
        waitFrame = true
        page.translationY = 0f; peek.visibility = View.GONE; peek.translationY = 0f; peekDir = 0
        pauseIcon.visibility = View.GONE
        s.playIndex(to); s.loopOne = true
        if (to >= s.items.size - 3) more()
    }

    /** Ролик не открылся — тихо к следующему (без анимации). */
    private fun skip() {
        val s = svc ?: return
        thumbInto(cover, s.items.getOrNull(s.index + 1)?.uri)
        cover.alpha = 1f; cover.visibility = View.VISIBLE; waitFrame = true
        s.playIndex(s.index + 1); s.loopOne = true
    }

    /** Кадр пошёл — убираем обложку. */
    private fun frameShown() {
        if (!waitFrame) return
        waitFrame = false
        cover.animate().alpha(0f).setDuration(160).withEndAction { cover.visibility = View.GONE }.start()
    }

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
        val s = svc ?: return
        if (loadingMore) return
        loadingMore = true
        if (then != null) toast("Загружаю ещё…")
        Thread {
            val have = s.items.mapNotNull { YouTube.videoId(it.uri) }.toHashSet()
            val got = runCatching { YtAccount.shortsPage(null, listOf("shorts", "смешные shorts", "shorts игры", "shorts музыка", "shorts факты", "shorts животные").random()).items }
                .getOrDefault(emptyList()).filter { YouTube.videoId(it.url) !in have }
            ui.post {
                loadingMore = false
                if (got.isEmpty()) { if (then != null) toast("Больше Shorts не нашлось"); return@post }
                got.forEach { v -> s.items += PlaybackService.Item(v.url, v.title.ifBlank { "Shorts" }) }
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
        val u = cur()?.uri ?: return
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
        val u = cur()?.uri ?: return
        runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), "Поделиться")) }
    }

    /** ⋮ — описание, канал, обычный плеер. */
    private fun menu() {
        val u = cur()?.uri ?: return
        val vid = YouTube.Vid(u, cur()?.name ?: "Shorts", channel.text.toString(), channelUrl.orEmpty(),
            "https://i.ytimg.com/vi/${YouTube.videoId(u)}/oardefault.jpg", -1, -1, 0, "")
        val items = arrayListOf(
            YtSheet.Item(R.drawable.ic_info, "Описание") { description(u) },
            YtSheet.Item(R.drawable.ic_list, "Сохранить в плейлист") { YtSave.show(this, vid) },
            YtSheet.Item(R.drawable.ic_bookmark, if (YtStore.isLater(this, u)) "Убрать из «Смотреть позже»" else "Смотреть позже") {
                toast(if (YtStore.toggleLater(this, vid)) "Добавлено в «Смотреть позже»" else "Убрано") },
            YtSheet.Item(R.drawable.ic_share, "Поделиться") { share() })
        channelUrl?.let { ch -> items += YtSheet.Item(R.drawable.ic_people, "Канал ${channel.text}") {
            runCatching { startActivity(Intent(this, YouTubeActivity::class.java).putExtra("channel", ch)) } } }
        items += YtSheet.Item(R.drawable.ic_movie, "Открыть в обычном плеере") {
            PlayerActivity.open(this, listOf(u), listOf(cur()?.name ?: "Shorts"), 0); finish() }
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
                    .append(listOfNotNull(i.likeCount.takeIf { it >= 0 }?.let { "👍 " + Num.short(it) }, i.viewCount.takeIf { it >= 0 }?.let { Num.short(it) + " просмотров" }, i.textualUploadDate).joinToString(" · "))
                    .append("\n\n").append(txt)
            }
        }.start()
    }

    // ТВ: вверх/вниз — листать, «ОК» — пауза, вправо — к кнопкам, влево — обратно к видео
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) {
            val onButtons = currentFocus?.parent === column
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> if (!onButtons) { go(1); return true }
                KeyEvent.KEYCODE_DPAD_UP -> if (!onButtons) { go(-1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (!onButtons) { togglePause(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (!onButtons) { column.getChildAt(0)?.requestFocus(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> if (onButtons) { currentFocus?.clearFocus(); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { go(1); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { go(-1); return true }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onStart() {
        super.onStart()
        val i = Intent(this, PlaybackService::class.java)
        runCatching { startService(i) }
        bound = bindService(i, conn, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        super.onStop()
        svc?.let { s ->
            s.listener = null
            if (isFinishing) s.close() else { s.pause(); runCatching { s.mp.setVideoTrackEnabled(false); s.mp.detachViews() } }
        }
        if (bound) { runCatching { unbindService(conn) }; bound = false }
        svc = null
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
