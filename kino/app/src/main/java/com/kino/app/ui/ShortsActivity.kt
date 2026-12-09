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
            } else if (s.current() != null && !s.mp.isPlaying) s.play()   // вернулись в приложение — продолжаем
            s.loopOne = true
            applyScale()
            updateInfo()
        }
        override fun onServiceDisconnected(n: ComponentName?) { svc = null }
    }

    private val listener = object : PlaybackService.Listener {
        override fun onVlcEvent(ev: MediaPlayer.Event) {
            when (ev.type) {
                MediaPlayer.Event.TimeChanged -> svc?.let { s -> val len = s.mp.length; if (len > 0) progress.progress = (s.mp.time * 1000 / len).toInt() }
                MediaPlayer.Event.Playing -> { errors = 0; pauseIcon.visibility = View.GONE; applyScale() }
                MediaPlayer.Event.Vout -> applyScale()
            }
        }
        override fun onStateChanged() { svc?.loopOne = true; updateInfo() }
        override fun onError(msg: String) {
            // не открылся — следующий, но не больше 3 подряд (иначе пролистали бы всю ленту)
            if (++errors <= 3) go(1) else toast(msg)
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
        videoBox = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = VLCVideoLayout(this)
        videoBox.addView(video, FrameLayout.LayoutParams(-1, -1))
        val h = resources.displayMetrics.heightPixels
        root.addView(videoBox, if (tv) FrameLayout.LayoutParams(h * 9 / 16, -1, Gravity.CENTER_HORIZONTAL) else FrameLayout.LayoutParams(-1, -1))
        // затемнение снизу, чтобы читались подписи
        root.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(-1, px(260f), Gravity.BOTTOM))
        pauseIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_play); setColorFilter(Color.WHITE); visibility = View.GONE
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
            setPadding(px(18f), px(18f), px(18f), px(18f))
        }
        root.addView(pauseIcon, FrameLayout.LayoutParams(px(76f), px(76f), Gravity.CENTER))

        // справа — как в Shorts: значок и подпись под ним
        column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        likeV = side(R.drawable.ic_thumb_up, "Нравится") { rate("like", "Отмечено: нравится") }
        column.addView(likeV)
        column.addView(side(R.drawable.ic_thumb_down, "Не\nнравится") { rate("dislike", "Отмечено: не нравится") })
        column.addView(side(R.drawable.ic_comment, "Коммент.") { comments() })
        column.addView(side(R.drawable.ic_share, "Поделиться") { share() })
        column.addView(side(R.drawable.ic_more_vert, "") { more() })
        root.addView(column, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply {
            setMargins(0, 0, if (tv) (resources.displayMetrics.widthPixels - h * 9 / 16) / 2 - px(80f) else px(2f), px(70f)) })

        // снизу слева — канал, «Подписаться», название
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        avatar = ImageView(this).apply { clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
        chRow.addView(avatar, LinearLayout.LayoutParams(px(32f), px(32f)).apply { marginEnd = px(8f) })
        channel = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1; shadow() }
        chRow.addView(channel, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        sub = YtSheet.subscribeButton(this, false) { b -> channelUrl?.let { subscribe(it, channel.text.toString(), b.tag as Boolean) } }
            .apply { textSize = 12.5f; setPadding(px(12f), px(5f), px(12f), px(5f)) }
        chRow.addView(sub)
        info.addView(chRow)
        title = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f; maxLines = 2; setPadding(0, px(10f), 0, 0); shadow()
            ellipsize = android.text.TextUtils.TruncateAt.END }
        info.addView(title)
        val side = if (tv) (resources.displayMetrics.widthPixels - h * 9 / 16) / 2 else 0
        root.addView(info, FrameLayout.LayoutParams(if (tv) h * 9 / 16 - px(90f) else -1, -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(side + px(14f), 0, if (tv) 0 else px(76f), px(22f)) })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = ColorStateList.valueOf(0xFFFF0033.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0x44FFFFFF)
        }
        root.addView(progress, FrameLayout.LayoutParams(if (tv) h * 9 / 16 else -1, px(3f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

        // сверху: назад слева (как стрелка в Shorts)
        root.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_back); setColorFilter(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); contentDescription = "Назад"
            setPadding(px(12f), px(12f), px(12f), px(12f)); setOnClickListener { finish() }; isFocusable = !tv
        }, FrameLayout.LayoutParams(px(48f), px(48f), Gravity.TOP or Gravity.START).apply { setMargins(px(4f), px(24f), 0, 0) })

        // жесты: нажатие — пауза, двойное — 👍, смахнуть вверх/вниз — листать
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { togglePause(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { rate("like", "❤ Нравится"); return true }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (kotlin.math.abs(vy) > 900 && kotlin.math.abs(vy) > 1.3f * kotlin.math.abs(vx)) { go(if (vy < 0) 1 else -1); return true }
                return false
            }
        })
        var downY = 0f
        root.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = e.rawY
                MotionEvent.ACTION_MOVE -> videoBox.translationY = (e.rawY - downY) * 0.35f
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> videoBox.animate().translationY(0f).setDuration(150).start()
            }
            gd.onTouchEvent(e); true
        }
        setContentView(root)
    }

    private fun TextView.shadow() = setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt())

    private fun side(icon: Int, label: String, click: () -> Unit) = TextView(this).apply {
        text = label; textSize = 12f; maxLines = 2; setTextColor(Color.WHITE); gravity = Gravity.CENTER; shadow()
        setCompoundDrawablesWithIntrinsicBounds(null, ContextCompat.getDrawable(context, icon)?.mutate()?.apply { setBounds(0, 0, px(30f), px(30f)) }, null, null)
        compoundDrawablePadding = px(4f); isFocusable = true; isClickable = true
        setPadding(px(4f), px(8f), px(4f), px(8f))
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { setColor(0x55FFFFFF); cornerRadius = px(14f).toFloat() })
        }
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(px(80f), -2).apply { bottomMargin = px(10f) }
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

    /** +1 — следующий, −1 — предыдущий; в конце ленты подгружаем ещё. */
    private fun go(dir: Int) {
        val s = svc ?: return
        val to = s.index + dir
        if (to < 0) { toast("Это первый шортс"); return }
        if (to <= s.items.lastIndex) { slide(dir); s.playIndex(to); s.loopOne = true; return }
        if (loadingMore) return
        loadingMore = true
        toast("Загружаю ещё…")
        Thread {
            val have = s.items.mapNotNull { YouTube.videoId(it.uri) }.toHashSet()
            val more = runCatching { YtAccount.shortsPage(null, listOf("shorts", "смешные shorts", "shorts игры", "shorts музыка", "shorts факты", "shorts животные").random()).items }
                .getOrDefault(emptyList()).filter { YouTube.videoId(it.url) !in have }
            ui.post {
                loadingMore = false
                if (more.isEmpty()) { toast("Больше Shorts не нашлось"); return@post }
                more.forEach { v -> s.items += PlaybackService.Item(v.url, v.title.ifBlank { "Shorts" }) }
                slide(dir); s.playIndex(to); s.loopOne = true
            }
        }.start()
    }

    /** Короткая анимация листания — как в ленте Shorts. */
    private fun slide(dir: Int) {
        val hgt = videoBox.height.toFloat().coerceAtLeast(1f)
        videoBox.translationY = hgt * 0.25f * dir
        videoBox.alpha = 0.3f
        videoBox.animate().translationY(0f).alpha(1f).setDuration(220).start()
    }

    private fun rate(kind: String, ok: String) {
        val id = YouTube.videoId(cur()?.uri ?: return) ?: return
        Thread {
            val r = runCatching { YtAccount.rate(id, kind) }
            ui.post { toast(if (r.isSuccess) ok else "Войдите в YouTube, чтобы ставить оценки") }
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
    private fun more() {
        val u = cur()?.uri ?: return
        val items = arrayListOf("Описание", "Канал", "Открыть в обычном плеере", "Сохранить в плейлист")
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setItems(items.toTypedArray()) { _, w ->
            when (w) {
                0 -> description(u)
                1 -> channelUrl?.let { runCatching { startActivity(Intent(this, YouTubeActivity::class.java).putExtra("channel", it)) } }
                2 -> { svc?.let { PlayerActivity.open(this, listOf(u), listOf(cur()?.name ?: "Shorts"), 0) }; finish() }
                3 -> YtSave.show(this, YouTube.Vid(u, cur()?.name ?: "Shorts", channel.text.toString(), channelUrl.orEmpty(),
                    "https://i.ytimg.com/vi/${YouTube.videoId(u)}/oardefault.jpg", -1, -1, 0, ""))
            }
        }.show()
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
