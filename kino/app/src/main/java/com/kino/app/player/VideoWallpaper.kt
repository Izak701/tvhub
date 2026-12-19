package com.kino.app.player

import android.app.Activity
import android.app.AlertDialog
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Живые обои из видео (телефон, планшет): ролик играет один раз каждый раз, когда видно рабочий стол
 * или экран блокировки, и замирает на последнем кадре. Тап по пустому месту во время ролика — сразу в конец.
 */
class VideoWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = VEngine()

    private inner class VEngine : Engine() {
        private var mp: MediaPlayer? = null
        private var ready = false
        private var ended = false
        private var loaded = 0L

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            open(holder)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            release()
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            release()
            super.onDestroy()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            if (visible) {
                val f = VideoWallpaper.file(this@VideoWallpaperService)
                if (f.exists() && f.lastModified() != loaded) { release(); open(surfaceHolder); return }
                replay()
            } else runCatching { mp?.pause() }
        }

        override fun onCommand(action: String?, x: Int, y: Int, z: Int, extras: Bundle?, resultRequested: Boolean): Bundle? {
            if (action == WallpaperManager.COMMAND_TAP) skip()
            return null
        }

        private fun open(holder: SurfaceHolder) {
            val f = VideoWallpaper.file(this@VideoWallpaperService)
            if (!f.exists()) return
            loaded = f.lastModified()
            ready = false; ended = false
            mp = runCatching {
                MediaPlayer().apply {
                    setSurface(holder.surface)
                    setDataSource(f.absolutePath)
                    isLooping = false
                    setVolume(0f, 0f)
                    setOnPreparedListener {
                        ready = true
                        runCatching { setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING) }
                        if (isVisible) start()
                    }
                    setOnCompletionListener { ended = true }
                    setOnErrorListener { _, _, _ -> true }
                    prepareAsync()
                }
            }.getOrNull()
        }

        private fun replay() {
            val m = mp ?: return
            if (!ready) return
            runCatching { ended = false; m.seekTo(0); m.start() }
        }

        private fun skip() {
            val m = mp ?: return
            if (!ready || ended) return
            runCatching { m.seekTo(maxOf(0, m.duration - 80)) }
        }

        private fun release() {
            runCatching { mp?.release() }
            mp = null; ready = false
        }
    }
}

/** «Сделать обоями»: на телефоне — живые обои, на ТВ — видеофон лаунчера. */
object VideoWallpaper {
    private const val LAUNCHER = "com.example.tvlauncher"
    private const val MAX = 400L shl 20

    fun file(c: Context) = File(File(c.filesDir, "wall").apply { mkdirs() }, "wallpaper.mp4")

    /** uri — адрес видео (http) или файл/контент; referer — для сайтов, которые его требуют. */
    fun set(act: Activity, uri: String, referer: String, tv: Boolean) {
        Toast.makeText(act, if (tv) "Готовлю видеофон…" else "Готовлю обои…", Toast.LENGTH_SHORT).show()
        val app = act.applicationContext
        Thread {
            val r = runCatching { copy(app, uri, referer) }
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                val e = r.exceptionOrNull()
                if (e != null) {
                    Toast.makeText(act, "Не удалось: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                } else if (tv) toLauncher(act) else toSystem(act)
            }
        }.start()
    }

    private fun copy(c: Context, uri: String, referer: String) {
        val dst = file(c)
        val tmp = File(dst.parentFile, "in.tmp")
        val input = if (uri.startsWith("http")) {
            var u = URL(uri); var conn: HttpURLConnection
            var hops = 0
            while (true) {
                conn = u.openConnection() as HttpURLConnection
                conn.connectTimeout = 15000; conn.readTimeout = 30000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) Kino")
                if (referer.startsWith("http")) conn.setRequestProperty("Referer", referer)
                val code = conn.responseCode
                if (code in 300..399 && hops++ < 6) { u = URL(u, conn.getHeaderField("Location")); conn.disconnect(); continue }
                if (code !in 200..299) error("сервер ответил $code")
                break
            }
            if ((conn.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L) > MAX) error("видео больше 400 МБ")
            conn.inputStream
        } else {
            c.contentResolver.openInputStream(Uri.parse(uri)) ?: error("файл недоступен")
        }
        input.use { i ->
            tmp.outputStream().use { o ->
                val buf = ByteArray(1 shl 16); var total = 0L
                while (true) {
                    val n = i.read(buf); if (n < 0) break
                    total += n; if (total > MAX) error("видео больше 400 МБ")
                    o.write(buf, 0, n)
                }
            }
        }
        if (tmp.length() < 1024) { tmp.delete(); error("пустой файл") }
        dst.delete()
        if (!tmp.renameTo(dst)) error("не удалось сохранить")
    }

    private fun toSystem(act: Activity) {
        val mine = runCatching { WallpaperManager.getInstance(act).wallpaperInfo?.packageName == act.packageName }.getOrDefault(false)
        if (mine) { Toast.makeText(act, "Обои обновлены", Toast.LENGTH_SHORT).show(); return }
        val cn = ComponentName(act, VideoWallpaperService::class.java)
        try {
            act.startActivity(Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, cn))
        } catch (e: Throwable) {
            try {
                act.startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
                Toast.makeText(act, "Выберите «Kino — видеообои»", Toast.LENGTH_LONG).show()
            } catch (e2: Throwable) {
                Toast.makeText(act, "На этом устройстве нет живых обоев", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun toLauncher(act: Activity) {
        val u = androidx.core.content.FileProvider.getUriForFile(act, "${act.packageName}.files", file(act))
        val i = Intent("com.example.tvlauncher.SET_VIDEO_BG").setPackage(LAUNCHER)
            .setDataAndType(u, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            act.startActivity(i)
        } catch (e: ActivityNotFoundException) {
            AlertDialog.Builder(act).setTitle("Нужен свежий лаунчер")
                .setMessage("Видеофон ставится в лаунчер tvhub. Обновите его до последней версии и попробуйте снова.")
                .setPositiveButton("ОК", null).show()
        }
    }
}
