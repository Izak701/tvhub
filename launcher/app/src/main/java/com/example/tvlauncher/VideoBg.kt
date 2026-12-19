package com.example.tvlauncher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

/**
 * Видеофон главного экрана (ставится из Kino: «Сделать фоном лаунчера»).
 * Каждый раз, когда открывается главный экран, ролик играет один раз (без звука) и замирает на последнем кадре.
 * Пока ролик идёт, значки спрятаны; любая кнопка пульта (в первую очередь ОК) сразу перематывает в конец.
 */
class VideoBg(private val act: Activity, private val root: FrameLayout, private val ui: View) {

    companion object {
        fun file(c: Context) = File(c.filesDir, "bg.mp4")

        /** Скопировать видео к себе и включить фон «Видео». Вызывать не в главном потоке. */
        fun importFrom(c: Context, uri: Uri): Boolean = runCatching {
            val dst = file(c)
            val tmp = File(c.filesDir, "bg.mp4.tmp")
            (c.contentResolver.openInputStream(uri) ?: error("no stream")).use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            if (tmp.length() < 1024) error("empty")
            dst.delete()
            if (!tmp.renameTo(dst)) error("rename")
            c.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit().putString("bg", "video").apply()
        }.isSuccess
    }

    private var tv: TextureView? = null
    private var player: ExoPlayer? = null
    private var vw = 0
    private var vh = 0
    private var loaded = 0L
    /** Сейчас идёт вступление (значки спрятаны). */
    var intro = false
        private set

    val active get() = tv != null

    fun attach(bright: Int) {
        val f = file(act)
        if (!f.exists()) { detach(); return }
        if (tv != null && loaded == f.lastModified()) { tv?.alpha = bright / 100f; return }
        detach()
        val t = TextureView(act)
        t.alpha = bright.coerceIn(10, 100) / 100f
        root.addView(t, 0, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        t.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fit() }
        tv = t
        val p = ExoPlayer.Builder(act).build()
        p.volume = 0f
        p.repeatMode = Player.REPEAT_MODE_OFF
        p.setVideoTextureView(t)
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(s: VideoSize) { vw = s.width; vh = s.height; fit() }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) showUi() }
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { showUi() }
        })
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(f)))
        p.prepare()
        player = p
        loaded = f.lastModified()
        root.setBackgroundColor(Color.BLACK)
    }

    fun detach() {
        runCatching { player?.release() }
        player = null
        tv?.let { root.removeView(it) }
        tv = null
        vw = 0; vh = 0; loaded = 0
        showUi(false)
    }

    /** Главный экран снова на виду — проиграть ролик с начала. */
    fun play() {
        val p = player ?: return
        intro = true
        ui.animate().cancel()
        ui.alpha = 0f
        p.seekTo(0)
        p.playWhenReady = true
    }

    fun pause() {
        player?.playWhenReady = false
    }

    /** Кнопка во время вступления: сразу последний кадр. true — кнопку съели. */
    fun skip(): Boolean {
        if (!intro) return false
        val p = player
        if (p != null) {
            val d = p.duration
            if (d > 0) p.seekTo(maxOf(0L, d - 60)) else p.playWhenReady = false
        }
        showUi()
        return true
    }

    private fun showUi(anim: Boolean = true) {
        if (!intro && ui.alpha == 1f) return
        intro = false
        ui.animate().cancel()
        if (anim) ui.animate().alpha(1f).setDuration(450).start() else ui.alpha = 1f
    }

    /** Кадр заполняет экран без полос (лишнее обрезается по краям). */
    private fun fit() {
        val t = tv ?: return
        val w = t.width.toFloat(); val h = t.height.toFloat()
        if (w <= 0 || h <= 0 || vw <= 0 || vh <= 0) return
        val s = maxOf(w / vw, h / vh)
        val m = Matrix()
        m.setScale(vw * s / w, vh * s / h, w / 2, h / 2)
        t.setTransform(m)
    }
}
