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
            video?.let { v -> runCatching { s.mp.setVideoTrackEnabled(false); s.mp.detachViews(); s.mp.attachViews(v, null, false, false); s.mp.setVideoTrackEnabled(true) } }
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
                if (active && eligible(x)) show(x)
            }
            override fun onActivityPaused(x: Activity) { if (host === x) hide() }
            override fun onActivityCreated(x: Activity, b: Bundle?) {}
            override fun onActivityStarted(x: Activity) {}
            override fun onActivityStopped(x: Activity) {}
            override fun onActivitySaveInstanceState(x: Activity, b: Bundle) {}
            override fun onActivityDestroyed(x: Activity) {}
        })
    }

    private fun eligible(a: Activity) = a !is PlayerActivity && a !is OpenLinkActivity && a !is WebPlayerActivity &&
        !isTv(a)

    /** Свернуть: вызывает плеер при «Назад»/свайпе вниз. */
    private var wasPlaying = true
    fun minimize(playing: Boolean = true) { active = true; wasPlaying = playing }

    /** Ушли из Kino, когда открыт мини-плеер, — продолжить в «картинке в картинке» (вызывается из onUserLeaveHint экранов). */
    fun onLeave(a: Activity) {
        if (!active || !eligible(a) || android.os.Build.VERSION.SDK_INT < 26) return
        if (!a.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("pip", true)) return
        if (svc?.mp?.isPlaying != true) return
        active = false; hide()
        runCatching { a.startActivity(Intent(a, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_FROM_SERVICE, true)
            .putExtra(PlayerActivity.EXTRA_PIP, true).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
    }

    private fun show(a: Activity) {
        if (host === a && view != null) return
        hide()
        host = a
        val d = a.resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        val w = minOf(px(240f), (a.resources.displayMetrics.widthPixels * 0.55f).toInt())
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(0xF0202024.toInt()); cornerRadius = px(12f).toFloat() }
            elevation = px(12f).toFloat(); clipToOutline = true
        }
        val box = FrameLayout(a)
        val v = VLCVideoLayout(a)
        box.addView(v, FrameLayout.LayoutParams(-1, -1))
        card.addView(box, LinearLayout.LayoutParams(w, w * 9 / 16))
        val bar = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(10f), 0, px(2f), 0) }
        val t = TextView(a).apply { setTextColor(Color.WHITE); textSize = 12.5f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        bar.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        fun btn(icon: Int, desc: String, click: () -> Unit) = ImageButton(a).apply {
            setImageResource(icon); contentDescription = desc; setBackgroundColor(Color.TRANSPARENT)
            setColorFilter(Color.WHITE); scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(px(8f), px(8f), px(8f), px(8f)); setOnClickListener { click() }
        }
        val play = btn(R.drawable.ic_pause, "Пауза") { svc?.let { s -> s.toggle(); playV?.setImageResource(if (s.mp.isPlaying) R.drawable.ic_pause else R.drawable.ic_play) } }
        bar.addView(play, LinearLayout.LayoutParams(px(40f), px(40f)))
        bar.addView(btn(R.drawable.ic_close_x, "Закрыть") { close() }, LinearLayout.LayoutParams(px(40f), px(40f)))
        card.addView(bar, LinearLayout.LayoutParams(w, px(42f)))
        // нажатие — во весь экран; смахнуть в сторону — закрыть
        var downX = 0f; var moved = false
        box.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; moved = false }
                MotionEvent.ACTION_MOVE -> { val dx = e.rawX - downX; if (kotlin.math.abs(dx) > px(12f)) moved = true; card.translationX = dx; card.alpha = 1f - minOf(0.8f, kotlin.math.abs(dx) / w) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (kotlin.math.abs(card.translationX) > w / 2.5f) close()
                    else { card.animate().translationX(0f).alpha(1f).start(); if (!moved && e.actionMasked == MotionEvent.ACTION_UP) expand(a) }
                }
            }
            true
        }
        val root = a.findViewById<ViewGroup>(android.R.id.content)
        val lp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, px(12f), px(72f)) }
        root.addView(card, lp)
        view = card; video = v; titleV = t; playV = play
        bound = a.applicationContext.bindService(Intent(a, PlaybackService::class.java), conn, Context.BIND_AUTO_CREATE)
    }

    private fun hide() {
        svc?.let { s -> runCatching { s.mp.setVideoTrackEnabled(false); s.mp.detachViews() } } // звук продолжается
        if (bound) { runCatching { host?.applicationContext?.unbindService(conn) }; bound = false }
        (view?.parent as? ViewGroup)?.removeView(view)
        view = null; video = null; titleV = null; playV = null; host = null; svc = null
    }

    private fun expand(a: Activity) {
        active = false
        hide()
        a.startActivity(Intent(a, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_FROM_SERVICE, true))
    }

    fun close() {
        active = false
        svc?.close()
        hide()
    }
}
