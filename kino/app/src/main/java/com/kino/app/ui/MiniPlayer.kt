package com.kino.app.ui

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.kino.app.R
import com.kino.app.player.PlaybackService
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Мини-плеер внутри Kino (только телефон), как в YouTube: «Назад» или свайп вниз в плеере — видео
 * продолжает играть в маленьком окне поверх любых экранов Kino. Нажатие — снова во весь экран,
 * ✕ или смахивание в сторону — закрыть. Ушли из Kino с мини-плеером — видео уходит в «картинку в картинке».
 */
object MiniPlayer {
    /** Мини-плеер включён (плеер свёрнут, видео играет в службе). */
    @Volatile var active = false

    private var view: View? = null
    private var host: Activity? = null
    private var svc: PlaybackService? = null
    private var bound = false
    private var video: VLCVideoLayout? = null
    private var titleV: TextView? = null
    private var playV: ImageButton? = null

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) {
            val s = (b as PlaybackService.LocalBinder).service
            svc = s
            android.util.Log.i("KinoMini", "connected cur=${s.current()?.name} playing=${s.mp.isPlaying}")
            if (s.current() == null) { hide(); active = false; return }
            titleV?.text = s.current()?.name
            coverV?.let { cv ->
                val id = s.current()?.uri?.let { com.kino.app.player.YouTube.videoId(it) }
                if (id != null) ImageLoader.load(cv, "https://i.ytimg.com/vi/$id/hqdefault.jpg")
                // обложку убираем, когда картинка реально появилась (checkPicture), а не по таймеру — иначе было чёрное окно
            }
            handler.removeCallbacks(bgOff)
            // только переставить картинку: выключение/включение видеодорожки при каждом переходе давало рывок и перезапуск
            video?.let { v -> runCatching { if (s.mp.vlcVout.areViewsAttached()) s.dropPicture(); s.mp.attachViews(v, null, false, false)
                s.showPicture()
                // размер картинки — по мини-окну (иначе VLC мог оставить размер прошлого экрана)
                s.mp.setVideoScale(org.videolan.libvlc.MediaPlayer.ScaleType.SURFACE_BEST_FIT)
                v.post { runCatching { s.mp.updateVideoSurfaces() } } }
                healTries = 0; checkPicture(v, s) }
            if (wasPlaying && !s.mp.isPlaying && s.current() != null) runCatching { s.play() } // продолжить, если встало при переходе
            wasPlaying = false
            playV?.setImageResource(if (s.mp.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        }
        override fun onServiceDisconnected(n: ComponentName?) { svc = null }
    }

    fun init(a: Application) {
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(x: Activity) {
                android.util.Log.i("KinoMini", "resumed ${x.javaClass.simpleName} active=$active eligible=${eligible(x)}")
                top = x
                handler.removeCallbacks(settle)
                // видео в маленьком окне Android (или как раз туда уходит): две картинки сразу отбирают её друг у друга, и она
                // застывает. Ждём, останется ли этот экран открытым, и тогда забираем видео в мини-плеер
                if (leaving() && x is PlayerActivity) sawPlayer = true
                if (eligible(x) && (leaving() || PlayerActivity.inWindow() != null)) {
                    if (leaving() && !sawPlayer) returned = true   // вернулись в Kino раньше, чем окно успело открыться
                    topAt = android.os.SystemClock.uptimeMillis()
                    handler.postDelayed(settle, 200); return
                }
                appear(x)
            }
            private fun appear(x: Activity) {
                // видео играет, а мини-плеера нет (флаг потерялся) — всё равно показать, чтобы к видео можно было вернуться
                if (!active && eligible(x) && PlaybackService.instance?.let { s -> s.current() != null && s.mp.isPlaying } == true) active = true
                if (active && eligible(x)) show(x)
            }
            private val settle: Runnable = object : Runnable {
                override fun run() {
                    val x = top ?: return
                    val w = PlayerActivity.inWindow()
                    if (w == null && leaving() && !(sawPlayer && android.os.SystemClock.uptimeMillis() - topAt > 1500)) { handler.postDelayed(this, 200); return }
                    // нажали «Домой»: окно открылось, а Android вернул на экран и сам Kino — убираем его обратно
                    val home = w != null && leaving() && sawPlayer && !returned && x.javaClass == leaveFrom
                    leaveFrom = null
                    if (home) { x.moveTaskToBack(true); return }
                    w?.yieldToMini()
                    appear(x)
                }
            }
            override fun onActivityPaused(x: Activity) { if (top === x) { top = null; handler.removeCallbacks(settle) }; if (host === x) hide() }
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityStarted(x: Activity) {}
            override fun onActivityStopped(x: Activity) {}
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
            override fun onActivityDestroyed(x: Activity) {}
        })
    }

    private fun eligible(a: Activity) = a !is PlayerActivity && a !is ShortsActivity && a !is YtWatchActivity && a !is OpenLinkActivity && a !is WebPlayerActivity &&
        !isTv(a)

    /** Свернуть: вызывает плеер при «Назад»/свайпе вниз. */
    private var wasPlaying = true
    fun minimize(playing: Boolean = true) { active = true; wasPlaying = playing }

    /** экран Kino, открытый сейчас */
    private var top: Activity? = null
    private var topAt = 0L
    /** экран, с которого ушли в маленькое окно (класс: при повороте Android пересоздаёт сам экран); оно ещё открывается (после «Домой» Android держит запуск до 5 с) */
    private var leaveFrom: Class<*>? = null
    private var leaveAt = 0L
    private var sawPlayer = false
    private var returned = false
    private fun leaving() = leaveFrom != null && android.os.SystemClock.uptimeMillis() - leaveAt < 8000

    private var internalAt = 0L
    fun noteInternalNav() { internalAt = android.os.SystemClock.uptimeMillis() }

    /** Ушли из Kino, когда открыт мини-плеер, — продолжить в «картинке в картинке» (вызывается из onUserLeaveHint экранов). */
    fun onLeave(a: Activity) {
        if (!active || !eligible(a) || android.os.Build.VERSION.SDK_INT < 26) return
        if (android.os.SystemClock.uptimeMillis() - internalAt < 1500) return  // открыли другой экран Kino — это не уход
        if (!a.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("pip", true)) return
        if (svc?.mp?.isPlaying != true) return
        active = false; hide(); leaveAt = android.os.SystemClock.uptimeMillis(); leaveFrom = a.javaClass; sawPlayer = false; returned = false
        runCatching { a.startActivity(Intent(a, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_FROM_SERVICE, true)
            .putExtra(PlayerActivity.EXTRA_PIP, true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
    }

    private fun show(a: Activity) {
        if (host === a && view?.parent != null) return
        hide()
        host = a
        val d = a.resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        // как в YouTube: полоса на всю ширину над нижним меню — видео слева, название, ⏯ и ✕ справа
        val h = px(62f)
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF212121.toInt()); elevation = px(10f).toFloat()
        }
        val bar = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        val box = FrameLayout(a).apply { setBackgroundColor(Color.BLACK) }
        val v = VideoLayout(a)
        box.addView(v, FrameLayout.LayoutParams(-1, -1))
        // обложка, пока картинка переезжает в мини-окно (без чёрного кадра)
        val cv = android.widget.ImageView(a).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.BLACK) }
        box.addView(cv, FrameLayout.LayoutParams(-1, -1))
        coverV = cv
        bar.addView(box, LinearLayout.LayoutParams((h * ((svc?.shape ?: 0f).takeIf { it > 0 } ?: 1.78f).coerceIn(0.56f, 2.4f)).toInt(), h))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12f), 0, px(4f), 0) }
        val t = TextView(a).apply { setTextColor(Color.WHITE); textSize = 13.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        val sub = TextView(a).apply { setTextColor(0xFFAAAAAA.toInt()); textSize = 12f; maxLines = 1; text = "Kino" }
        col.addView(t); col.addView(sub)
        bar.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        fun btn(icon: Int, desc: String, click: () -> Unit) = ImageButton(a).apply {
            setImageResource(icon); contentDescription = desc; setBackgroundColor(Color.TRANSPARENT)
            setColorFilter(Color.WHITE); scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(px(10f), px(10f), px(10f), px(10f)); setOnClickListener { click() }
        }
        val play = btn(R.drawable.ic_pause, "Пауза") { svc?.let { s -> s.toggle(); playV?.setImageResource(if (s.mp.isPlaying) R.drawable.ic_pause else R.drawable.ic_play) } }
        bar.addView(play, LinearLayout.LayoutParams(px(48f), px(48f)))
        bar.addView(btn(R.drawable.ic_close_x, "Закрыть") { close() }, LinearLayout.LayoutParams(px(48f), px(48f)))
        card.addView(bar, LinearLayout.LayoutParams(-1, h))
        // тонкая красная полоса просмотра
        val prog = android.widget.ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x33FFFFFF)
        }
        card.addView(prog, LinearLayout.LayoutParams(-1, px(2f)))
        progV = prog
        // нажатие или смахнуть вверх — во весь экран; смахнуть вниз или вбок — закрыть
        var downX = 0f; var downY = 0f; var moved = false; var done = false
        val touch = View.OnTouchListener { _, e ->
            // окно убирается прямо во время касания — Android присылает ACTION_CANCEL тому же слушателю;
            // без этой защиты «развернуть» вызывалось снова и снова (переполнение стека, вылет)
            if (done && e.actionMasked != MotionEvent.ACTION_DOWN) return@OnTouchListener true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; moved = false; done = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (kotlin.math.abs(dx) > px(10f) || kotlin.math.abs(dy) > px(10f)) moved = true
                    if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) { card.translationX = dx; card.alpha = 1f - minOf(0.8f, kotlin.math.abs(dx) / card.width.coerceAtLeast(1)) }
                    else if (dy > 0) { card.translationY = dy; card.alpha = 1f - minOf(0.8f, dy / (h * 2f)) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = e.rawY - downY
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    done = true
                    when {
                        up && (kotlin.math.abs(card.translationX) > card.width / 3f || card.translationY > h * 0.8f) -> card.post { close() }
                        up && dy < -px(40f) -> card.post { expand(a) }
                        else -> { card.animate().translationX(0f).translationY(0f).alpha(1f).start(); if (!moved && up) card.post { expand(a) } }
                    }
                }
            }
            true
        }
        box.setOnTouchListener(touch); col.setOnTouchListener(touch)
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        val lp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(0, 0, 0, px(64f)) }
        root.addView(card, lp)
        view = card; video = v; titleV = t; playV = play
        bound = a.applicationContext.bindService(Intent(a, PlaybackService::class.java), conn, Context.BIND_AUTO_CREATE)
        handler.removeCallbacks(tick); tick.run()
    }

    // ---- картинка пропала (чёрное окно при переходе между экранами, возврате в Kino, на паузе) ----
    // После переезда на новое окно VLC рисует только со следующего ключевого кадра, а на паузе — вообще ничего.
    // Проверяем само окно (PixelCopy): чёрное — перематываем на текущее место (кадр рисуется сразу), до 2 раз.
    private var healTries = 0

    private fun findSurface(v: View): android.view.SurfaceView? {
        if (v is android.view.SurfaceView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findSurface(v.getChildAt(i))?.let { return it }
        return null
    }

    fun isBlack(b: android.graphics.Bitmap): Boolean {
        for (y in 0 until b.height step 3) for (x in 0 until b.width step 3) {
            val c = b.getPixel(x, y)
            if (Color.red(c) > 18 || Color.green(c) > 18 || Color.blue(c) > 18) return false
        }
        return true
    }

    private fun coverOff() { coverV?.animate()?.alpha(0f)?.setDuration(200)?.start() }

    @android.annotation.TargetApi(24)   // PixelCopy — только с Android 7, ниже — проверка в начале функции
    private fun checkPicture(v: VLCVideoLayout, s: PlaybackService) {
        if (android.os.Build.VERSION.SDK_INT < 24) { handler.postDelayed({ if (video === v) coverOff() }, 450); return }
        handler.postDelayed({
            if (video !== v || svc !== s) return@postDelayed
            // VLC меняет поток: вопрос к нему подвесил бы экран — проверим чуть позже
            if (s.vlcIsBusy) { if (PlaybackService.instance === s) checkPicture(v, s); return@postDelayed }
            val sv = findSurface(v)
            if (sv == null || sv.width == 0 || !sv.holder.surface.isValid || runCatching { s.mp.videoTracksCount }.getOrDefault(0) <= 0) { coverOff(); return@postDelayed }
            val bmp = android.graphics.Bitmap.createBitmap(32, 18, android.graphics.Bitmap.Config.ARGB_8888)
            runCatching {
                android.view.PixelCopy.request(sv, bmp, { r ->
                    if (video !== v || svc !== s) return@request
                    val black = r != android.view.PixelCopy.SUCCESS || isBlack(bmp)
                    if (!black) { coverOff(); return@request }
                    if (healTries >= 2) return@request   // не вышло — оставляем обложку (лучше, чем чёрное окно)
                    healTries++
                    android.util.Log.i("KinoMini", "picture black — refresh ($healTries) playing=${s.mp.isPlaying}")
                    runCatching {
                        if (!s.mp.vlcVout.areViewsAttached()) s.mp.attachViews(v, null, false, false)
                        s.showPicture()
                        s.seekTo(s.vlcTime())   // кадр с текущего места — сразу, и на паузе тоже
                    }
                    checkPicture(v, s)
                }, handler)
            }.onFailure { coverOff() }
        }, if (healTries == 0) 900L else 1200L)
    }

    private var progV: android.widget.ProgressBar? = null
    private var coverV: android.widget.ImageView? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val s = svc
            if (s != null) runCatching {
                val len = s.vlcLen(); if (len > 0) progV?.progress = (s.vlcTime() * 1000 / len).toInt()
                playV?.setImageResource(if (s.mp.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            }
            // окно мини-плеера пропало (экран перестроил содержимое) — вернуть
            val h = host
            // (parent, а не isAttachedToWindow: только что добавленное окно ещё «не прикреплено» — было бесконечное пересоздание и зависание)
            if (active && h != null && view != null && view?.parent == null && !h.isFinishing) {
                if (bound) { runCatching { h.applicationContext.unbindService(conn) }; bound = false }
                view = null; handler.post { show(h) }; return
            }
            if (view != null) handler.postDelayed(this, 1000)
        }
    }

    /** Ушли из приложения (мини-плеер нигде не показан 2 с) — видео не декодируем, звук продолжается. */
    private val bgOff = Runnable {
        if (host == null) PlaybackService.instance?.let { s -> s.videoOff() }
    }

    private fun hide() {
        svc?.let { s -> runCatching { if (s.mp.vlcVout.areViewsAttached()) s.dropPicture() } } // звук продолжается
        handler.removeCallbacks(bgOff); handler.postDelayed(bgOff, 2000)
        if (bound) { runCatching { host?.applicationContext?.unbindService(conn) }; bound = false }
        handler.removeCallbacks(tick)
        (view?.parent as? ViewGroup)?.removeView(view)
        progV = null; coverV = null
        view = null; video = null; titleV = null; playV = null; host = null; svc = null
    }

    /** Сейчас в мини-плеере ролик YouTube для экрана просмотра (телефон). */
    fun ytWatch(a: Activity): Boolean = active && svc?.current()?.uri?.let { YtWatchActivity.wants(a, listOf(it), 0) } == true

    /** Развернуть и сразу «Продолжить на…». */
    fun castFrom(a: Activity) {
        active = false
        hide()
        a.startActivity(Intent(a, YtWatchActivity::class.java).putExtra("cast", true))
    }

    private fun expand(a: Activity) {
        active = false
        val u = svc?.current()?.uri   // до hide(): он обнуляет svc
        hide()
        // ролик YouTube на телефоне — обратно в экран просмотра
        if (u != null && YtWatchActivity.wants(a, listOf(u), 0)) a.startActivity(Intent(a, YtWatchActivity::class.java))
        else a.startActivity(Intent(a, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_FROM_SERVICE, true))
    }

    fun close() {
        active = false
        svc?.close()
        hide()
    }
}
