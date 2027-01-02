package com.kino.app.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.R
import com.kino.app.data.Formats
import com.kino.app.player.PlaybackService
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import kotlin.math.abs

/**
 * Экран плеера. Само воспроизведение — в PlaybackService (работает в фоне и управляется из шторки).
 * Вход: intent.data (открыть с помощью) или extras uris/names/index, referer, titleId/sourceId.
 */
class PlayerActivity : AppCompatActivity(), PlaybackService.Listener {

    private var svc: PlaybackService? = null
    private var pending: Intent? = null
    private var bound = false

    private var scaleIdx = 0
    private var locked = false
    private var userSeeking = false
    private var controlsVisible = true

    private lateinit var videoLayout: VLCVideoLayout
    private lateinit var controls: View
    private lateinit var playBtn: ImageButton
    private lateinit var seek: SeekBar
    private lateinit var curTime: TextView
    private lateinit var totalTime: TextView
    private lateinit var centerInfo: TextView
    private lateinit var unlockBtn: ImageButton

    private val handler = Handler(Looper.getMainLooper())
    private val hideControls = Runnable { setControls(false) }
    private val hideInfo = Runnable { centerInfo.visibility = View.GONE }

    private val scales = listOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT to "Вписать",
        MediaPlayer.ScaleType.SURFACE_FIT_SCREEN to "По экрану",
        MediaPlayer.ScaleType.SURFACE_FILL to "Растянуть",
        MediaPlayer.ScaleType.SURFACE_16_9 to "16:9",
        MediaPlayer.ScaleType.SURFACE_4_3 to "4:3",
        MediaPlayer.ScaleType.SURFACE_ORIGINAL to "Оригинал"
    )

    private fun prefs() = getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val mp: MediaPlayer? get() = svc?.mp
    private val duration: Long get() = embed?.lenMs ?: svc?.durationMs ?: 0L
    private var keySeek = -1L
    private val doKeySeek = Runnable { if (keySeek >= 0) { noteSeek(keySeek); seekToMs(keySeek); keySeek = -1L } }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = (binder as PlaybackService.LocalBinder).service
            svc = s
            s.listener = this@PlayerActivity
            s.episodeNav = { fwd -> navEpisode(fwd) }
            pending?.let { applyIntent(s, it) }
            pending = null
            if (s.items.isEmpty()) { finish(); return }
            if (Build.VERSION.SDK_INT >= 26) handler.postDelayed({ syncShape() }, 1500)   // видео уже шло (из мини-плеера)
            if (inPip()) startPipWatch()   // экран гас и снова включился, а маленькое окно осталось
            // телефон, играет YouTube/ВК (уведомление, «Продолжить на…», передача с другого устройства…) — только экран просмотра
            if (intent?.getBooleanExtra(EXTRA_PIP, false) != true && toWatch(intent?.getBooleanExtra(EXTRA_HANDOFF, false) == true)) return
            MiniPlayer.active = false
            s.adoptHls()
            s.dropPicture() // картинка могла быть в мини-плеере
            // Ambilight: кадр нужен для снятия цветов — тогда вывод через TextureView
            s.mp.attachViews(videoLayout, null, true, com.kino.app.player.Ambilight.enabled(this@PlayerActivity))
            if (com.kino.app.player.Ambilight.enabled(this@PlayerActivity)) handler.post(ambiTick)
            if (s.isParked) { info("Пауза — нажмите «Играть»"); setControls(true) } else s.showPicture()
            s.mp.setVideoScale(scales[scaleIdx].first)
            onStateChanged()
            syncPlayState()
            prefetchFresh()
            if (intent?.getBooleanExtra(EXTRA_PIP, false) == true) { intent.removeExtra(EXTRA_PIP); videoLayout.post { enterPipNow() } }
            if (intent?.getBooleanExtra(EXTRA_HANDOFF, false) == true) { intent.removeExtra(EXTRA_HANDOFF); handoff() }
        }
        override fun onServiceDisconnected(name: ComponentName?) { svc = null }
    }

    private val subPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        runCatching {
            val name = displayName(uri).ifBlank { "sub.srt" }
            val f = File(cacheDir, "subs/$name").apply { parentFile?.mkdirs() }
            contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
            mp?.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(f), true)
            info("Субтитры: $name")
            handler.postDelayed({ svc?.refreshTracks(); updateTrackButtons() }, 800)
        }.onFailure { info("Не удалось загрузить субтитры") }
    }

    // ---------------- жизненный цикл ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, backToMini)
        setContentView(R.layout.activity_player)
        hideSystemUi()
        // «Алиса, включи пятый канал» (через Пульт) → 5-я серия
        intent.getStringExtra("wt_host")?.let { ip -> runCatching { startGuest(java.net.InetAddress.getByName(ip)) } }
        androidx.core.content.ContextCompat.registerReceiver(this, channelRx, android.content.IntentFilter("com.kino.app.CHANNEL"),
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        scaleIdx = prefs().getInt("scale", 0).coerceIn(0, scales.lastIndex)
        setupUi()
        if (savedInstanceState == null) takeIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // другое видео в том же плеере: список серий прежнего сериала к нему не относится
        if (intent.getStringArrayListExtra("uris") != null || intent.data != null) { epDriver?.release(); epDriver = null; epsAuto = false }
        takeIntent(intent)
        svc?.let { s -> pending?.let { applyIntent(s, it) }; pending = null }
    }

    private fun takeIntent(i: Intent) {
        if (i.hasExtra("shorts")) shortsMode = i.getBooleanExtra("shorts", false)
        fromWatch = i.getBooleanExtra(EXTRA_FROM_WATCH, false)
        if (fromWatch) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (i.getBooleanExtra(EXTRA_FROM_SERVICE, false)) return
        if (i.getStringArrayListExtra("uris") != null || i.data != null) pending = i
    }

    override fun onStart() {
        super.onStart()
        val i = Intent(this, PlaybackService::class.java)
        startService(i)
        bound = bindService(i, conn, Context.BIND_AUTO_CREATE)
    }

    /** Телефон: ушли на главный экран во время просмотра — видео в маленьком окне. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= 26 && !isTv(this) && svc?.mp?.isPlaying == true &&
            getSharedPreferences("settings", MODE_PRIVATE).getBoolean("pip", true)) {
            runCatching {
                enterPictureInPictureMode(pipParams())
            }
        }
    }

    /** Маленькое окно — той же формы, что видео. Android разрешает от 1:2,39 до 2,39:1. */
    @androidx.annotation.RequiresApi(26)
    private fun pipParams(): android.app.PictureInPictureParams {
        val r = (svc?.shape ?: 0f).takeIf { it > 0 } ?: (16f / 9)
        return android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational((r.coerceIn(0.4185f, 2.389f) * 10000).toInt(), 10000)).build()
    }

    /** Узнали форму видео — передаём её окну (и до сворачивания, и когда оно уже открыто). */
    private var shapeAsked = -5000L
    private fun syncShape() {
        if (Build.VERSION.SDK_INT < 26 || isTv()) return
        svc?.readShape { if (!isFinishing) runCatching { setPictureInPictureParams(pipParams()) } }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, cfg: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, cfg)
        pip = if (inPip) java.lang.ref.WeakReference(this) else null
        if (!inPip) stopPipWatch()
        if (inPip) { setControls(false); chipSeg = null; drawChip(); hideNextEp(); startPipWatch() }
        // вернулись из маленького окна — картинка оставалась маленькой в углу: заново привязываем к экрану
        else videoLayout.postDelayed({
            if (isFinishing) return@postDelayed   // видео уже забрал мини-плеер — не отнимаем
            // окно развернули (а не закрыли) и это YouTube на телефоне — в экран просмотра, а не в этот плеер
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) && !isFinishing && toWatch()) return@postDelayed
            reattachVideo()
        }, 250)
    }

    /** Телефон + ролик YouTube/ВК: этот плеер для них не показываем — уходим в экран просмотра, звук не прерывается. */
    private fun toWatch(cast: Boolean = false): Boolean {
        val s = svc ?: return false
        if (shortsMode || isFinishing || (Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode)) return false
        val u = s.current()?.uri ?: return false
        if (!YtWatchActivity.wants(this, listOf(u), 0)) return false
        toMini = true
        startActivity(Intent(this, YtWatchActivity::class.java).putExtra("cast", cast))
        finish(); @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        return true
    }

    // ---------- маленькое окно не должно быть чёрным ----------

    /** Открыли Kino, а видео в маленьком окне: дальше его показывает мини-плеер, окно закрываем (звук не прерывается). */
    fun yieldToMini() {
        if (isFinishing || embed != null) return
        toMini = true
        stopPipWatch()
        com.kino.app.player.PlaybackService.instance?.handedAt = android.os.SystemClock.uptimeMillis()
        svc?.let { s -> if (s.listener === this) s.listener = null; s.dropPicture() }
        finish()
    }

    private fun inPip() = Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode
    private var pipCover: android.widget.FrameLayout? = null
    private var pipFrame: android.graphics.Bitmap? = null   // последний показанный кадр
    private var pipUri: String? = null
    private var pipMiss = 0    // сколько проверок подряд картинки нет
    private var pipHeals = 0

    private fun startPipWatch() {
        if (Build.VERSION.SDK_INT < 26 || isTv()) return
        pipMiss = 0; pipHeals = 0
        handler.removeCallbacks(pipTick); handler.post(pipTick)
    }

    private fun stopPipWatch() {
        handler.removeCallbacks(pipTick)
        pipCover?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }; pipCover = null
        pipFrame = null; pipUri = null
    }

    /**
     * Раз в секунду смотрим, что на самом деле видно в окне. Есть картинка — запоминаем кадр. Нет (пауза, экран гас,
     * поток открывается заново) — показываем последний кадр или обложку; если видео при этом играет — возвращаем картинку.
     * Обычное восстановление здесь не годится: у маленького окна никогда нет фокуса.
     */
    private val pipTick: Runnable = object : Runnable {
        override fun run() {
            if (!inPip() || isFinishing) return
            handler.postDelayed(this, 1000)
            val s = svc ?: return
            val it = s.current() ?: run { finish(); return }
            // экран погашен: картинки и не должно быть. Раньше обе попытки вернуть её тратились здесь — и после включения экрана окно оставалось чёрным
            if (!(getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive) { pipMiss = 0; pipHeals = 0; return }
            if (it.uri != pipUri) { pipUri = it.uri; pipFrame = null; pipHeals = 0 }
            if (Formats.isAudio(it.name) || Formats.isAudio(it.uri)) return   // у музыки своя заставка
            grabFrame { bmp ->
                if (!inPip() || isFinishing) return@grabFrame
                android.util.Log.d("KinoPip", "кадр=${bmp?.let { b -> if (MiniPlayer.isBlack(b)) "чёрный" else "есть" } ?: "нет"} vout=$voutNow играет=${s.mp.isPlaying} стоянка=${s.isParked} пусто=$pipMiss")
                if (bmp != null && !MiniPlayer.isBlack(bmp)) { pipFrame = bmp; pipMiss = 0; pipCover?.visibility = View.GONE; return@grabFrame }
                pipMiss++
                val none = s.isParked || voutNow == 0 || !s.mp.vlcVout.areViewsAttached()
                // кадра нет совсем (bmp пуст) — поверхность ещё пустая: после включения экрана так бывает до 10 с.
                // На паузе новый кадр сам не придёт. В обоих случаях показываем последний виденный
                if ((bmp == null && pipFrame != null) || (pipMiss >= 2 && (none || (!s.mp.isPlaying && pipFrame != null)))) showPipCover(it.uri, it.name)
                // звук идёт, картинки нет. Тёмная сцена выглядит так же, поэтому не больше двух раз на ролик
                if (pipMiss == 3 && pipHeals < 2 && s.mp.isPlaying && !s.vlcIsBusy && s.mp.videoTracksCount > 0) {
                    pipHeals++; pipMiss = 0
                    android.util.Log.i("KinoPlay", "маленькое окно без картинки — возвращаю ($pipHeals)")
                    reattachVideo(); s.showPicture()
                    s.seekTo(s.vlcTime())   // кадр сразу: иначе VLC ждёт следующего ключевого (до 10 с чёрного окна)
                }
            }
        }
    }

    /** Поверхность, на которой рисуется видео. */
    private fun findView(v: View): View? = when (v) {
        is android.view.SurfaceView, is android.view.TextureView -> v.takeIf { it.visibility == View.VISIBLE && it.width > 0 }
        is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findView(v.getChildAt(it)) }
        else -> null
    }

    private fun grabFrame(done: (android.graphics.Bitmap?) -> Unit) {
        val v = findView(videoLayout)
        if (Build.VERSION.SDK_INT < 26 || v == null) { done(null); return }
        if (v is android.view.TextureView) { done(runCatching { v.getBitmap(480, 480 * v.height / v.width) }.getOrNull()); return }
        runCatching {
            val b = android.graphics.Bitmap.createBitmap(480, maxOf(1, 480 * v.height / v.width), android.graphics.Bitmap.Config.ARGB_8888)
            android.view.PixelCopy.request(v as android.view.SurfaceView, b, { r -> done(b.takeIf { r == android.view.PixelCopy.SUCCESS }) }, handler)
        }.onFailure { done(null) }
    }

    private fun showPipCover(uri: String, name: String) {
        val box = pipCover ?: android.widget.FrameLayout(this).also { f ->
            f.setBackgroundColor(0xFF16161A.toInt())
            f.addView(TextView(this).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 12f; maxLines = 3; gravity = android.view.Gravity.CENTER; setPadding(24, 8, 24, 8) },
                android.widget.FrameLayout.LayoutParams(-1, -1))
            f.addView(android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }, android.widget.FrameLayout.LayoutParams(-1, -1))
            findViewById<android.view.ViewGroup>(R.id.root).addView(f, android.widget.FrameLayout.LayoutParams(-1, -1))
            pipCover = f
        }
        (box.getChildAt(0) as TextView).text = name
        val img = box.getChildAt(1) as android.widget.ImageView
        val frame = pipFrame
        val tag = if (frame != null) "f" + frame.hashCode() else uri
        if (img.tag != tag) {
            img.setImageDrawable(null)
            if (frame != null) img.setImageBitmap(frame)
            else com.kino.app.player.YouTube.videoId(uri)?.let { id -> ImageLoader.load(img, "https://i.ytimg.com/vi/$id/hqdefault.jpg") }
            img.tag = tag
        }
        box.visibility = View.VISIBLE
    }

    private var voutNow = 0
    private var healUri: String? = null
    private var heals = 0
    /**
     * Картинка пропала, а звук идёт. Только если её нет 2 с подряд и не больше 2 раз на ролик:
     * само переподключение на миг тоже даёт «0 картинок», и раньше это зацикливалось — видео дёргалось каждые 3–5 с.
     */
    private fun healVideo() {
        handler.removeCallbacks(healRun)
        handler.postDelayed(healRun, 2000)
    }
    private val healRun = Runnable {
        val s = svc ?: return@Runnable
        val uri = s.current()?.uri
        if (uri != healUri) { healUri = uri; heals = 0 }
        if (isFinishing || toMini || voutNow > 0 || heals >= 2 || !s.mp.isPlaying || s.vlcIsBusy || s.mp.videoTracksCount <= 0) return@Runnable
        heals++
        // обычное восстановление (например, после разворота мини-плеера) — не ошибка: в журнал, но не на экран режима разработчика
        android.util.Log.i("KinoPlay", "видео пропало — возвращаю ($heals)")
        reattachVideo()
    }

    private fun reattachVideo() {
        val s = svc ?: return
        s.dropPicture()
        runCatching { s.mp.attachViews(videoLayout, null, true, com.kino.app.player.Ambilight.enabled(this)) }
        s.showPicture()
        runCatching { s.mp.setVideoScale(scales[scaleIdx].first) }
    }

    private fun enterPipNow() {
        if (Build.VERSION.SDK_INT < 26) return
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onResume() {
        super.onResume()
        findViewById<View>(R.id.root)?.post { placeBars() } // настройки регуляторов могли измениться
        if (fromWatch) { armedPortrait = false; watchOrient.enable() }
        loginFor?.let { u -> loginFor = null; YtAccountSheet.consume(); startEmbed(u, loginAt) }
    }

    override fun onDestroy() {
        stopEmbed()
        runCatching { contentResolver.unregisterContentObserver(brightObserver) }
        if (com.kino.app.player.Together.role.isNotEmpty()) com.kino.app.player.Together.stop()
        handler.removeCallbacks(guestWatch)
        runCatching { unregisterReceiver(channelRx) }
        handler.removeCallbacks(ambiTick)
        if (com.kino.app.player.Ambilight.enabled(this)) com.kino.app.player.Ambilight.off(this)
        epDriver?.release(); epDriver = null
        svc?.episodeNav = null
        super.onDestroy()
    }

    /** Свернуть в мини-плеер внутри Kino (телефон). false — нельзя (ТВ, выключено, нечего играть). */
    private var toMini = false
    private var fromWatch = false
    private fun goMini(): Boolean {
        if (fromWatch) {   // назад в экран просмотра: картинку он заберёт сам
            toMini = true
            svc?.let { s -> s.dropPicture() }
            finish(); overridePendingTransition(0, 0)
            return true
        }
        android.util.Log.i("KinoMini", "goMini svc=${svc != null} tv=${isTv()} locked=$locked shorts=$shortsMode cur=${svc?.current() != null} pref=${prefs().getBoolean("mini", true)}")
        val s = svc ?: return false
        if (isTv() || locked || shortsMode || s.current() == null || !prefs().getBoolean("mini", true)) return false
        toMini = true
        // картинку отдаём мини-окну правильно: выключить видео → отвязать экран (звук идёт дальше);
        // мини-плеер привяжет своё окно и включит видео. Иначе экран отвязывался уже ПОСЛЕ мини-окна — чёрный экран и зависание
        val playing = s.mp.isPlaying
        s.dropPicture()
        MiniPlayer.minimize(playing)
        finish()
        overridePendingTransition(0, android.R.anim.fade_out)
        return true
    }

    /** Системное «Назад» (кнопка, жест, предиктивный жест Android 13+) — тоже в мини-плеер. */
    private val backToMini = object : androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (goMini()) return
            isEnabled = false; onBackPressedDispatcher.onBackPressed()
        }
    }

    // из экрана просмотра: телефон снова вертикально — выйти из полного экрана (как YouTube)
    private var armedPortrait = false
    private val watchOrient by lazy {
        object : android.view.OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN || !fromWatch || isFinishing) return
                val rot = runCatching { android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION) }.getOrDefault(0) == 1
                if (!rot) return
                if (o in 65..115 || o in 245..295) armedPortrait = true
                else if ((o < 25 || o > 335) && armedPortrait) { armedPortrait = false; handler.post { goMini() } }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        watchOrient.disable()
    }

    override fun onStop() {
        super.onStop()
        embed?.let { if (isFinishing) stopEmbed() else if (!prefs().getBoolean("bg", true)) it.pause() }
        handler.removeCallbacksAndMessages(null)
        voutNow = 0   // дальше события о картинке не приходят: старое число не говорит, что она есть
        svc?.let { s ->
            if (s.listener === this) s.listener = null   // экран просмотра мог уже подключиться
            s.savePos()
            when {
                isFinishing && toMini -> { if (bound) { unbindService(conn); bound = false }; svc = null; return } // мини-плеер уже держит картинку — не трогаем
                isFinishing -> s.close() // «Назад» — остановить
                !prefs().getBoolean("bg", true) -> { s.pause(); s.park(true) }
                else -> s.park()   // на паузе: заставка отнимет декодер — потом откроем заново с этого места
            }
            s.dropPicture()   // в фоне — только звук
        }
        if (bound) { unbindService(conn); bound = false }
        svc = null
    }

    private fun applyIntent(s: PlaybackService, i: Intent) {
        val items = mutableListOf<PlaybackService.Item>()
        var index = 0
        val uris = i.getStringArrayListExtra("uris")
        if (uris != null) {
            val names = i.getStringArrayListExtra("names")
            uris.forEachIndexed { k, u -> items += PlaybackService.Item(u, names?.getOrNull(k) ?: nameOf(u)) }
            index = i.getIntExtra("index", 0)
        } else i.data?.let { u ->
            if (u.scheme == "content") runCatching {
                contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            items += PlaybackService.Item(u.toString(), displayName(u))
        }
        if (items.isEmpty()) return
        // фильм из облака: берём ссылку у облака этого устройства (и будим его)
        if (items.any { com.kino.app.data.HomeCloud.mine(it.uri) })
            com.kino.app.data.HomeCloud.local(this, items.map { it.uri })?.let { l -> l.forEachIndexed { k, u -> items[k] = PlaybackService.Item(u, items[k].name) } }
        else com.kino.app.data.HomeCloud.release()
        s.setPlaylist(items, index, i.getStringExtra("referer").orEmpty(), i.getStringExtra("titleId"), i.getStringExtra("sourceId"),
            i.getLongExtra("startAt", -1L))
    }

    // ---------------- события службы ----------------

    override fun onVlcEvent(ev: MediaPlayer.Event) {
        when (ev.type) {
            MediaPlayer.Event.Playing -> { stopEmbed(); playBtn.setImageResource(R.drawable.ic_pause); buffering(false); theaterSync(); if (controlsVisible) scheduleHide() }
            MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> playBtn.setImageResource(R.drawable.ic_play)
            MediaPlayer.Event.Buffering -> buffering(ev.buffering < 100f)
            MediaPlayer.Event.LengthChanged -> {
                totalTime.text = if (ev.lengthChanged > 0) fmt(ev.lengthChanged)
                    else if (svc?.current()?.uri?.let { com.kino.app.player.YouTube.isYoutube(it) } == true) "--:--" else "LIVE"
                seek.isEnabled = ev.lengthChanged > 0
                seek.post { drawSegments(); loadYtExtras() }
            }
            MediaPlayer.Event.TimeChanged -> if (ev.timeChanged > 0 && splash != null) hideSplash()
            else if (!userSeeking && keySeek < 0) {
                // пока поток догружается после перемотки, полоса показывает цель, а не старое время
                val t = svc?.pendingSeek()?.takeIf { it >= 0 && kotlin.math.abs(it - ev.timeChanged) > 3000 } ?: ev.timeChanged
                curTime.text = fmt(t)
                if (duration > 0) seek.progress = (t * 1000 / duration).toInt()
                if (duration > 0) shortsProgress?.progress = (t * 1000 / duration).toInt()
                checkIntro(t); checkNextEp(t)
                // другое видео в том же плеере: события о картинке может не быть, форму спрашиваем сами
                if (svc?.shape == 0f && t - shapeAsked !in 0..2000) { shapeAsked = t; syncShape() }
                // под конец серии заранее готовим следующую — переключение будет без паузы
                if (!prefetchAsked && duration > 0 && t > duration * 0.85) { prefetchAsked = true; epDriver?.prefetchNext() }
            }
            MediaPlayer.Event.Vout -> {
                voutNow = ev.voutCount
                if (ev.voutCount > 0) { handler.removeCallbacks(healRun); syncShape() }
                if (ev.voutCount > 0) findViewById<View>(R.id.audioArt).visibility = View.GONE
                // картинка пропала, а звук идёт (видео отняли/сбросили) — вернуть её
                else if (svc?.mp?.isPlaying == true && !isFinishing && !toMini && hasWindowFocus()) healVideo()
            }
        }
    }

    private var resumeDialog: androidx.appcompat.app.AlertDialog? = null

    /** «Продолжить с 27:10 или начать сначала?» — видео уже идёт с сохранённого места. */
    private fun askResume(s: com.kino.app.player.PlaybackService, at: Long) {
        s.resumeAsk = 0
        if (isFinishing) return
        resumeDialog?.dismiss()
        val d = MaterialAlertDialogBuilder(this)
            .setTitle("Продолжить просмотр?")
            .setMessage("Вы остановились на ${fmt(at)}")
            .setPositiveButton("Продолжить с ${fmt(at)}") { _, _ -> s.ensureResume(at) }
            .setNegativeButton("Сначала") { _, _ -> s.restartFromBeginning(); onStateChanged() }
            .show()
        d.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.requestFocus()
        resumeDialog = d
        handler.postDelayed({ if (resumeDialog === d && d.isShowing) d.dismiss() }, 10_000)
    }

    override fun onStateChanged() {
        val s = svc ?: return
        val it = s.current() ?: return
        findViewById<TextView>(R.id.title).text = it.name
        if (openChecked != it.uri) {   // до первой записи позиции: она снимет отметку «просмотрено»
            openChecked = it.uri; hideNextEp(); nextEpHidden = ""
            seenOnOpen = when {
                it.uri == pickedUri -> ""   // серию выбрали сами в списке — не переспрашиваем
                it.name == openName && seenOnOpen.isNotEmpty() -> it.uri   // то же видео, только ссылка обновилась
                com.kino.app.data.Repo.savedPosition(it.uri, epName(it), s.referer)?.watched == true -> it.uri
                else -> ""
            }
            openName = it.name
            if (seenOnOpen.isNotEmpty() && (s.items.size > 1)) handler.postDelayed({ offerAfterSeen() }, 3000)
        }
        // переключили ролик — плеер YouTube (если был) на паузу, пока наш плеер пробует новый
        embed?.let { e -> if (e.videoId != com.kino.app.player.YouTube.videoId(it.uri)) e.pause() }
        if (toWatch()) return   // следующий ролик в списке — YouTube: дальше в экране просмотра
        if (s.resumeAsk > 0) askResume(s, s.resumeAsk)
        if (!epsAuto && s.referer.startsWith("http")) handler.postDelayed({ autoLoadEpisodes() }, 800)
        if (shortsMode) { applyShortsLayout(); svc?.loopOne = true }
        else if (com.kino.app.player.YouTube.isYoutube(it.uri) || com.kino.app.player.VkVideo.isVk(it.uri)) { applyYtLayout(); bindTvActions(); if (isTv()) showSplash(it.uri, it.name) }
        findViewById<TextView>(R.id.subtitle).text = s.subtitleText().let { t ->
            if (s.startedAt > 0) (if (t.isEmpty()) "" else "$t · ") + "продолжение с ${fmt(s.startedAt)}" else t
        }
        val audio = Formats.isAudio(it.name) || Formats.isAudio(it.uri)
        findViewById<View>(R.id.audioArt).visibility = if (audio) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.audioName).text = it.name
        updateNavButtons()
        updateTrackButtons()
        findViewById<TextView>(R.id.speedBtn).text = "${s.rate}×"
        findViewById<TextView>(R.id.qualityBtn).apply {
            // качество можно выбрать всегда: одно — покажем, откуда взять другие (у видео с сайта — со страницы)
            visibility = if (audio) View.GONE else View.VISIBLE
            text = s.qualities.getOrNull(s.qualityIdx)?.label?.substringBefore(" ·") ?: "Авто"
        }
        if (duration > 0) totalTime.text = fmt(duration)
        setControls(true)
    }

    override fun onError(msg: String) { hideSplash(); showError(msg) }

    private var netDialog: androidx.appcompat.app.AlertDialog? = null

    /** Связь пропала: остаёмся в плеере. Сайт — только если зритель сам его выберет. */
    override fun onNetError(msg: String, at: Long) {
        hideSplash(); buffering(false)
        val s = svc ?: return
        if (isFinishing || netDialog?.isShowing == true) return
        val again = { q: Int? -> freshTried.clear(); freshUrl = null; buffering(true); s.retry(at, q) }
        val low = s.lowerQuality()
        val page = s.referer.takeIf { it.startsWith("http") }
        val b = MaterialAlertDialogBuilder(this).setTitle("Видео не загружается").setMessage(msg)
            .setPositiveButton("Повторить") { _, _ -> again(null) }
            .setNegativeButton("Закрыть") { _, _ -> finish() }
        if (low != null) b.setNeutralButton("Качество ${s.qualities[low].height}p") { _, _ -> again(low) }
        else if (page != null) b.setNeutralButton("Открыть на сайте") { _, _ -> onNeedWeb(page, true) }
        netDialog = b.show().also { it.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.requestFocus() }
    }

    override fun onInfo(msg: String) = info(msg)

    override fun onTracks() = updateTrackButtons()

    override fun onClosed() {
        if (sleepAtEnd) { sleepAtEnd = false; info("Спокойной ночи 🌙"); finish(); return }
        // серия закончилась, а на странице сайта есть следующая — включаем её
        val nx = epDriver?.next()
        if (nx != null) playEpisode(nx) else finish()
    }

    // ---------------- серии со страницы сайта ----------------

    private var epDriver: EpisodeDriver? = null

    /** Серия и озвучка на сайте — в историю (для «Продолжить просмотр»); активная серия на странице обновляется не сразу. */
    private fun noteSiteMeta(url: String) {
        fun put() { epDriver?.nowLabels()?.let { (e, v) -> if (e.isNotBlank() || v.isNotBlank()) com.kino.app.data.Repo.recentMeta(url, e, v) } }
        put(); window?.decorView?.postDelayed({ put() }, 4000)
    }

    /** Название с номером серии: если в самом названии его нет, берём запомненный в истории. */
    private fun epName(it: PlaybackService.Item?): String {
        val n = it?.name ?: return ""
        if (com.kino.app.data.Repo.epTag(n) != null) return n
        val e = com.kino.app.data.Repo.recent.firstOrNull { r -> r.uri == it.uri }?.ep.orEmpty()
        return if (com.kino.app.data.Repo.epTag(e) != null) "$n · $e" else n
    }

    private fun driver(): EpisodeDriver? {
        val ref = svc?.referer?.takeIf { it.startsWith("http") } ?: return null
        return epDriver ?: EpisodeDriver(this, ref).also {
            epDriver = it
            it.onExtras = { runOnUiThread { updateTrackButtons() } }
            it.alignActive(epName(svc?.current()))
            it.onPrefetched = { e, u -> soundAhead(it, e, u) }
            updateTrackButtons()
        }
    }

    private fun episodesMenu(force: Boolean = false) {
        val d = driver() ?: run {
            info(if (svc?.current()?.uri?.let { com.kino.app.player.YouTube.isYoutube(it) } == true) "У роликов YouTube серий нет"
                 else "Серии есть только у видео, открытого со страницы сайта")
            return
        }
        // список пуст (автопоиск не успел или не нашёл) — нажатие сразу ищет заново
        val again = force || d.episodes.isEmpty()
        if (again || !d.ready) info("Ищу серии на странице…")
        d.load(force = again) { eps ->
            if (isFinishing) return@load
            val nx = d.next()
            if (eps.isEmpty() && nx != null) {
                // списка нет, но есть кнопка «Следующая серия»
                MaterialAlertDialogBuilder(this).setTitle("Серии")
                    .setItems(arrayOf("Следующая серия ▶")) { _, _ -> playEpisode(nx) }.show()
                return@load
            }
            if (eps.isEmpty()) {
                MaterialAlertDialogBuilder(this).setTitle("Серии не найдены")
                    .setMessage("На странице не нашлось списка серий (возможно, он внутри встроенного плеера другого сайта). Откройте источник и выберите серию там.")
                    .setPositiveButton("Открыть источник") { _, _ ->
                        startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", svc?.referer)); finish()
                    }
                    .setNeutralButton("Искать ещё раз") { _, _ -> episodesMenu(force = true) }
                    .setNegativeButton("Закрыть", null).show()
                return@load
            }
            d.alignActive(epName(svc?.current()))
            updateEpButton()
            val cur = d.seasons.firstOrNull { it.active }?.index ?: eps.firstOrNull { it.active }?.season ?: d.seasons.firstOrNull()?.index ?: -1
            showSeason(d, cur)
        }
    }

    /** Серии одного сезона; первой строкой — переход к списку сезонов. */
    private fun showSeason(d: EpisodeDriver, season: Int) {
        val hasSeasons = d.seasons.size > 1
        val eps = if (hasSeasons) d.episodes.filter { it.season == season } else d.episodes
        val list = if (eps.isEmpty()) d.episodes else eps
        val labels = mutableListOf<String>()
        if (hasSeasons) labels += "▤  Сезоны…"
        labels += "⬇  Скачать серии…"
        val extra = labels.size
        list.forEach { labels += (if (it.active) "▶  " else if (epSeen(d, it)) "✓  " else "     ") + it.label + dlMark(d, it) }
        val title = if (hasSeasons) d.seasons.firstOrNull { it.index == season }?.label ?: "Серии" else "Серии"
        val dlg = MaterialAlertDialogBuilder(this).setTitle(title)
            .setItems(labels.toTypedArray()) { _, w ->
                if (hasSeasons && w == 0) {
                    val names = d.seasons.map { (if (it.active) "▶  " else "     ") + it.label }.toTypedArray()
                    MaterialAlertDialogBuilder(this).setTitle("Сезоны")
                        .setItems(names) { _, k -> showSeason(d, d.seasons[k].index) }.show()
                } else if (w == extra - 1) downloadSeason(d, list)
                else playEpisode(list[w - extra])
            }.show()
        // удержание (на пульте — долгое ОК): отметить серию просмотренной или снять отметку
        dlg.listView?.setOnItemLongClickListener { _, _, w, _ ->
            val ep = list.getOrNull(w - extra) ?: return@setOnItemLongClickListener false
            val on = !epSeen(d, ep)
            com.kino.app.data.Repo.setEpWatched(epFullName(d, ep), ep.href.ifBlank { d.page }, on)
            info(if (on) "${ep.label}: просмотрена" else "${ep.label}: отметка снята")
            dlg.dismiss(); showSeason(d, season); true
        }
        // открываем список сразу на той серии, что играет
        list.indexOfFirst { it.active }.takeIf { it > 3 }?.let { i -> dlg.listView?.setSelection(i + extra - 2) }
    }

    /** Название серии, под которым Kino её запоминает. */
    private fun epFullName(d: EpisodeDriver, ep: EpisodeDriver.Ep) = EpisodeDriver.fullName(svc?.current()?.name.orEmpty(), d.seasonLabel(ep), ep.label)
    private fun epSeen(d: EpisodeDriver, ep: EpisodeDriver.Ep) : Boolean {
        val page = ep.href.ifBlank { d.page }
        if (com.kino.app.data.Repo.epWatched(epFullName(d, ep), page)) return true
        // сезон на странице подписан просто цифрой, а видео открыли с сайта с названием «1 сезон 2 серия»
        val n = d.seasonLabel(ep).trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return false
        return com.kino.app.data.Repo.epWatched("$n сезон, ${ep.label}", page)
    }

    // ---------------- плашка «Следующая серия» ----------------

    private var nextEpCard: android.widget.LinearLayout? = null
    private var nextEpHidden = ""      // для этого видео плашку закрыли
    private var seenOnOpen = ""        // открыли уже просмотренную серию
    private var openChecked = ""
    private var openName = ""
    private var pickedUri = ""

    /** Что включить дальше: серия с сайта или следующее видео списка (папка, скачанные серии). */
    private fun nextUp(): Pair<String, () -> Unit>? {
        val s = svc ?: return null
        val uri = s.current()?.uri ?: return null
        if (embed != null || shortsMode || com.kino.app.player.YouTube.isYoutube(uri) || Formats.isAudio(uri) || Formats.isAudio(s.current()?.name.orEmpty())) return null
        s.items.getOrNull(s.index + 1)?.let { n -> return n.name to { s.next() } }
        val d = epDriver ?: return null
        return d.next()?.let { e -> listOf(d.seasonLabel(e).takeIf { d.seasons.size > 1 }.orEmpty(), e.label).filter { it.isNotBlank() }.joinToString(" · ") to { playEpisode(e) } }
    }

    /**
     * Где кончилась сама серия: титры (или анонс), которые идут до конца файла, — их находит нейросеть.
     * После титров есть ещё сцена, или их не нашли — null: плашка появится за полминуты до конца.
     */
    private fun creditsStart(l: List<com.kino.app.player.Segments.Seg>): Long? {
        var at = duration - 3000; var from: Long? = null
        for (g in l.filter { it.cat == "outro" || it.cat == com.kino.app.player.Segments.ENDING || it.cat == com.kino.app.player.Segments.TEASER }.sortedByDescending { it.end })
            if (g.end >= at) { at = g.start - 15_000; from = g.start } else break
        return from
    }

    /** Титры пошли — предлагаем следующую; отмотали назад — убираем. */
    private fun checkNextEp(t: Long) {
        val uri = svc?.current()?.uri ?: return
        if (markFrom >= 0) { hideNextEp(); return }   // записывают титры: карточка забирала бы ОК у «Стоп»
        val tail = duration > 0 && t < duration && t >= minOf(creditsStart(soundSegs) ?: Long.MAX_VALUE, duration - 30_000)
        if (tail && nextEpHidden != uri && !sleepAtEnd && !inPip()) showNextEp((if ((svc?.index ?: 0) < (svc?.items?.lastIndex ?: 0)) "Следующее видео через " else "Следующая серия через ") + fmt(duration - t))
        else if (seenOnOpen != uri) hideNextEp()
    }

    /** Открыли серию, которую уже досмотрели, — предлагаем следующую. */
    private fun offerAfterSeen() {
        val uri = svc?.current()?.uri ?: return
        if (seenOnOpen != uri || nextEpHidden == uri || inPip() || markFrom >= 0) return
        showNextEp("Эту серию вы уже посмотрели. Дальше:")
        handler.postDelayed({ if (seenOnOpen == uri) { seenOnOpen = ""; hideNextEp() } }, 20_000)
    }

    private fun showNextEp(head: String) {
        val nx = nextUp() ?: run { hideNextEp(); return }
        val card = nextEpCard ?: buildNextEp().also { nextEpCard = it }
        (card.getChildAt(0) as TextView).text = head
        (card.getChildAt(1) as TextView).text = nx.first
        if (card.visibility != View.VISIBLE) { nextEpSince = android.os.SystemClock.uptimeMillis(); pickNextEp(0) }
        card.visibility = View.VISIBLE
        chipSeg = null; drawChip()
    }

    /** ТВ: какая кнопка плашки выбрана пультом (0 — «Смотреть», 1 — «Скрыть»). */
    private var nextEpSel = 0
    private var nextEpSince = 0L
    private fun pickNextEp(i: Int) {
        nextEpSel = i
        if (!isTv()) return
        val row = nextEpCard?.getChildAt(2) as? android.view.ViewGroup ?: return
        for (k in 0 until row.childCount) (row.getChildAt(k) as TextView).let { b ->
            (b.background as android.graphics.drawable.GradientDrawable).setColor(if (k == i) android.graphics.Color.WHITE else 0x33FFFFFF)
            b.setTextColor(if (k == i) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            b.isSelected = k == i
        }
    }

    /** ТВ: плашка на экране — ◀/▶ выбирают кнопку, ОК нажимает её; видео не перематывается. */
    private fun nextEpKey(e: KeyEvent): Boolean {
        if (!isTv() || !nextEpShown() || controlsVisible || locked) return false
        // «Уже посмотрели» висит посреди серии: стрелка туда, где кнопок больше нет, — это перемотка, плашка уходит.
        // У плашки под конец серии стрелки по-прежнему только выбирают
        val edge = if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) 0 else 1
        if (seenOnOpen.isNotEmpty() && seenOnOpen == svc?.current()?.uri && e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 &&
            (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) && nextEpSel == edge) {
            seenOnOpen = ""; hideNextEp()   // не closeNextEp(): под конец серии плашка ещё нужна
            android.util.Log.i("KinoNext", "плашка убрана — перемотка")
            return false
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) { pickNextEp(if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) 0 else 1); android.util.Log.i("KinoNext", "выбрано $nextEpSel, место ${svc?.vlcTime()}") }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                // плашка выскочила прямо под палец, когда нажимали паузу, — серию не переключаем
                if (android.os.SystemClock.uptimeMillis() - nextEpSince < 1000) return e.repeatCount > 0
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) { android.util.Log.i("KinoNext", "ОК на $nextEpSel"); if (nextEpSel == 0) goNextEp() else closeNextEp() }
            }
            else -> return false
        }
        return true
    }

    private fun hideNextEp() { nextEpCard?.visibility = View.GONE }

    private fun buildNextEp(): android.widget.LinearLayout {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun btn(t: String, main: Boolean, click: () -> Unit) = TextView(this).apply {
            text = t; textSize = 15f; setPadding(px(16), px(9), px(16), px(9)); isFocusable = true; isClickable = true
            setTextColor(if (main) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 20 * dp; setColor(if (main) android.graphics.Color.WHITE else 0x33FFFFFF) }
            setOnClickListener { click() }
            setOnFocusChangeListener { _, on -> if (on) pickNextEp(if (main) 0 else 1) }
        }
        val c = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; isClickable = true; visibility = View.GONE
            setPadding(px(18), px(14), px(18), px(14)); elevation = px(8).toFloat()
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 18 * dp; setColor(0xF21C1C22.toInt()) }
            addView(TextView(context).apply { textSize = 13f; setTextColor(0xFFB8B8C0.toInt()) })
            addView(TextView(context).apply { textSize = 17f; maxLines = 2; maxWidth = px(280); ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(android.graphics.Color.WHITE); setPadding(0, px(3), 0, px(10)) })
            addView(android.widget.LinearLayout(context).apply {
                addView(btn("▶  Смотреть", true) { goNextEp() })
                addView(btn("Скрыть", false) { closeNextEp() }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
            })
        }
        findViewById<FrameLayout>(R.id.root).addView(c, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.END or android.view.Gravity.BOTTOM).apply { rightMargin = px(24); bottomMargin = px(110) })
        return c
    }

    private fun nextEpShown() = nextEpCard?.visibility == View.VISIBLE

    private fun goNextEp(): Boolean {
        if (!nextEpShown()) return false
        val nx = nextUp()
        closeNextEp()
        nx?.second?.invoke()
        return true
    }

    private fun closeNextEp(): Boolean {
        if (!nextEpShown()) return false
        nextEpHidden = svc?.current()?.uri.orEmpty(); seenOnOpen = ""
        hideNextEp()
        return true
    }

    /** Кнопка меню «Открыть страницу на сайте»: видео закрывается, место запоминается. */
    private fun openSitePage() {
        val s = svc ?: return
        val page = (epDriver?.page ?: s.referer).takeIf { it.startsWith("http") } ?: s.referer
        s.savePos()
        onNeedWeb(page, true)
    }

    private fun playEpisode(ep: EpisodeDriver.Ep) {
        val s = svc ?: return
        val d = driver() ?: return
        s.savePos()
        info("Включаю «${ep.label}»…")
        d.play(ep) { url, page ->
            if (isFinishing) return@play
            if (url == null) {
                MaterialAlertDialogBuilder(this).setTitle("Не удалось включить «${ep.label}»")
                    .setMessage("Сайт не отдал видео этой серии (пробовали дважды). Можно повторить или открыть её на сайте.")
                    .setNeutralButton("Повторить") { _, _ -> playEpisode(ep) }
                    .setPositiveButton("Открыть источник") { _, _ ->
                        startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", ep.href.ifBlank { page })); finish()
                    }.setNegativeButton("Закрыть", null).show()
                return@play
            }
            val seasonLabel = epDriver?.seasons?.firstOrNull { it.index == ep.season }?.label
            val name = EpisodeDriver.fullName(s.current()?.name.orEmpty(), seasonLabel.orEmpty(), ep.label)
            com.kino.app.data.Repo.touchRecent(url, name, page); noteSiteMeta(url)
            siteFresh += url; pickedUri = url
            prefetchAsked = false
            s.setPlaylist(listOf(PlaybackService.Item(url, name)), 0, page, s.titleId, s.sourceId)
            updateEpButton()
        }
    }

    private var prefetchAsked = false

    /** Подсветка ESP32 по цветам кадра. */
    private val ambiTick = object : Runnable {
        override fun run() {
            if (isFinishing) return
            val s = svc
            if (s != null && s.mp.isPlaying) com.kino.app.player.Ambilight.findTexture(videoLayout)?.let {
                runCatching { com.kino.app.player.Ambilight.send(this@PlayerActivity, it) }
            }
            handler.postDelayed(this, 80)
        }
    }

    // ---------------- скачать сезон ----------------

    /** Под каким именем серия лежит в «Загрузках». */
    private fun dlName(d: EpisodeDriver, ep: EpisodeDriver.Ep) = epFullName(d, ep)

    private fun dlMark(d: EpisodeDriver, ep: EpisodeDriver.Ep): String {
        val n = dlName(d, ep)
        val i = com.kino.app.player.Downloads.items.firstOrNull { it.name == n } ?: return ""
        return when (i.state) {
            com.kino.app.player.Downloads.St.DONE -> "   ⬇ скачана"
            com.kino.app.player.Downloads.St.ERROR, com.kino.app.player.Downloads.St.PAUSED -> "   ⬇ не докачана"
            else -> "   ⬇ качается"
        }
    }

    /** Выбор серий галочками; выбранные сразу появляются в «Загрузках», ссылки для них получает [SeasonPrep]. */
    private fun downloadSeason(d: EpisodeDriver, eps: List<EpisodeDriver.Ep>) {
        val marks = eps.map { dlMark(d, it) }
        // сразу отмечены те, что ещё не смотрели и не качали
        val on = BooleanArray(eps.size) { !epSeen(d, eps[it]) && marks[it].isEmpty() }
        val names = eps.mapIndexed { i, e -> e.label + (if (epSeen(d, e)) "   ✓ просмотрена" else "") + marks[i] }.toTypedArray()
        val page = d.page
        val dlg = MaterialAlertDialogBuilder(this).setTitle("Какие серии скачать")
            .setMultiChoiceItems(names, on) { _, _, _ -> }   // подменяется ниже: нужен счётчик на кнопке
            .setNegativeButton("Отмена", null).setNeutralButton("Все", null)
            .setPositiveButton("Скачать") { _, _ -> queueEpisodes(d, page, eps.filterIndexed { i, _ -> on[i] }) }.create()
        fun buttons() {
            val n = on.count { it }
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.apply { text = "Скачать ($n)"; isEnabled = n > 0 }
            dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)?.text = if (n == on.size) "Снять все" else "Все"
        }
        dlg.show()
        dlg.listView.setOnItemClickListener { _, _, i, _ -> on[i] = dlg.listView.isItemChecked(i); buttons() }
        dlg.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val all = on.any { !it }
            on.indices.forEach { i -> on[i] = all; dlg.listView.setItemChecked(i, all) }
            buttons()
        }
        buttons()
    }

    private fun queueEpisodes(d: EpisodeDriver, page: String, eps: List<EpisodeDriver.Ep>) {
        if (eps.isEmpty() || !com.kino.app.player.DownloadService.allowed(this)) return
        val list = eps.map { e ->
            dlName(d, e) to org.json.JSONObject().put("page", page).put("label", e.label).put("season", d.seasonLabel(e)).put("href", if (e.frame.isEmpty()) e.href else "")
        }
        com.kino.app.data.CloudStore.ask(this) { to ->
            val n = com.kino.app.player.Downloads.addSeason(list, { it.optString("href").ifBlank { page } }, Play.currentUa, to)
            info(if (n == 0) "Эти серии уже качаются" else "Серий в загрузках: $n. Ход виден в «Файлы» → «Загрузки», из плеера можно выйти")
        }
    }

    // ---------------- таймер сна ----------------

    private var sleepLabel: String? = null
    private var sleepAtEnd = false
    private val sleepFade = object : Runnable {
        var vol = 100
        override fun run() {
            val s = svc ?: return
            vol -= 5
            if (vol <= 0) { s.pause(); s.mp.setVolume(100); sleepLabel = null; info("Спокойной ночи 🌙"); finish(); return }
            s.mp.setVolume(vol)
            handler.postDelayed(this, 1000)
        }
    }
    private val sleepStart = Runnable { sleepFade.vol = 100; handler.post(sleepFade) }

    private fun sleepMenu() {
        val opts = arrayOf("15 минут", "30 минут", "45 минут", "1 час", "1,5 часа", "В конце серии", "Выключить таймер")
        val mins = intArrayOf(15, 30, 45, 60, 90)
        val curOpt = when { sleepAtEnd -> 5; sleepLabel != null -> opts.indexOf(sleepLabel); else -> 6 }
        YtSheet.choice(this, "Таймер сна", opts.toList(), curOpt) { w ->
            handler.removeCallbacks(sleepStart); handler.removeCallbacks(sleepFade); svc?.mp?.setVolume(100)
            sleepAtEnd = false; sleepLabel = null
            when {
                w < 5 -> { handler.postDelayed(sleepStart, mins[w] * 60_000L - 20_000L); sleepLabel = opts[w]; info("Выключу через ${opts[w]} (звук плавно стихнет)") }
                w == 5 -> { sleepAtEnd = true; sleepLabel = "в конце серии"; info("Выключу в конце серии") }
                else -> info("Таймер выключен")
            }
        }
    }

    // ---------------- субтитры: сдвиг ----------------

    private fun subDelayMenu() {
        val s = svc ?: return
        var cur = if (s.vlcIsBusy) 0L else s.mp.spuDelay / 1000 // мс
        val opts = arrayOf("−1 с", "−0,25 с", "+0,25 с", "+1 с", "Сбросить")
        fun show() {
            MaterialAlertDialogBuilder(this).setTitle("Сдвиг субтитров: ${"%+.2f".format(cur / 1000.0)} с")
                .setItems(opts) { _, w ->
                    cur = when (w) { 0 -> cur - 1000; 1 -> cur - 250; 2 -> cur + 250; 3 -> cur + 1000; else -> 0 }
                    s.setSubDelay(cur)
                    show()
                }.setPositiveButton("Готово", null).show()
        }
        show()
    }

    // ---------------- пропуск заставки ----------------

    private fun introKey(): String? {
        val s = svc ?: return null
        val base = EpisodeDriver.baseName(s.current()?.name.orEmpty())
        if (base.isBlank()) return null
        val host = android.net.Uri.parse(s.referer).host.orEmpty()
        return "$host|$base"
    }

    private fun introPrefs() = getSharedPreferences("intro", MODE_PRIVATE)

    private var skipChip: android.widget.TextView? = null
    private var introChecked = ""
    /** отрезки из глав самого видео (Opening, Intro, Заставка, Титры…) */
    private var chapterSegs: List<com.kino.app.player.Segments.Seg> = emptyList()
    private var chaptersFor = ""
    private val skippedAsk = HashSet<Long>()
    private var autoTries = 0
    private var autoAt = 0L

    /** Заставка сериала (отмеченная или выученная): начало..конец. */
    private fun introSeg(): com.kino.app.player.Segments.Seg? {
        val k = introKey() ?: return null
        val end = introPrefs().getLong(k, 0).takeIf { it > 0 } ?: return null
        return com.kino.app.player.Segments.Seg(introPrefs().getLong("$k#s", 0), end, "intro")
    }

    /** Все отрезки текущего видео для шкалы и кнопки: SponsorBlock + главы + заставка сериала. */
    private fun allSegs(): List<com.kino.app.player.Segments.Seg> {
        val s = svc ?: return emptyList()
        val sb = s.sponsor.map { com.kino.app.player.Segments.Seg(it.first, it.second, it.third) }
        if (sb.isNotEmpty()) return sb
        // реклама и отмеченное зрителем показываются при любых настройках заставок
        val mine = soundSegs.filter { it.cat == com.kino.app.player.Segments.AD || it.mark.isNotEmpty() }
        if (com.kino.app.player.Segments.introMode(this) == com.kino.app.player.Segments.OFF) return mine.filter { it.cat == com.kino.app.player.Segments.AD }
        if (chapterSegs.isNotEmpty()) return chapterSegs + mine.filter { m -> chapterSegs.none { it.start < m.end && m.start < it.end } }
        val own = if (introPrefsAi()) soundSegs else mine
        // найденное по звуку точнее ручной отметки: заставка в каждой серии начинается в своё время
        return if (own.any { it.cat == "intro" && it.sure }) own else own.filter { introSeg() == null || it.cat != "intro" } + listOfNotNull(introSeg())
    }

    private fun introPrefsAi() = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("ai_intro", true)

    private fun segMode(seg: com.kino.app.player.Segments.Seg): String =
        if (svc?.sponsor?.isNotEmpty() == true) com.kino.app.player.Segments.mode(this, seg.cat)
        else if (seg.cat == com.kino.app.player.Segments.AD) com.kino.app.player.Segments.adMode(this).let { if (it == com.kino.app.player.Segments.AUTO && !seg.sure) com.kino.app.player.Segments.ASK else it }
        else com.kino.app.player.Segments.introMode(this).let {
            // догадку и анонс не перематываем сами; титры последней серии — тоже
            if (it == com.kino.app.player.Segments.AUTO && (!seg.sure || seg.cat == com.kino.app.player.Segments.TEASER || ((seg.cat == "outro" || seg.cat == com.kino.app.player.Segments.ENDING) && nextUp() == null))) com.kino.app.player.Segments.ASK else it
        }

    /** Кнопка «Пропустить …»: показываем, пока идёт отрезок; «Пропускать сразу» — без вопроса (один раз). */
    private fun checkIntro(t: Long) {
        soundAt = t
        checkChapters(); askSound(t)
        if (markFrom >= 0) { chipSeg = null; markTick(t); return }   // идёт запись: ничего не пропускаем
        val seg = allSegs().firstOrNull { t >= it.start - 500 && t < it.end - 1500 && segMode(it) in setOf(com.kino.app.player.Segments.ASK, com.kino.app.player.Segments.AUTO) }
        if (seg != null && segMode(seg) == com.kino.app.player.Segments.AUTO && svc?.sponsor.isNullOrEmpty()) {
            val key = svc?.current()?.uri.orEmpty() + "@" + seg.start
            val now = System.currentTimeMillis()
            if (introChecked != key) { introChecked = key; autoTries = 0 }
            // сразу после старта VLC иногда теряет перемотку: место не сменилось — повторяем (но не когда сами вернулись в заставку)
            if (autoTries == 0 || (autoTries in 1..3 && now - autoAt > 2500 && svc?.isPlayingNow() == true)) {
                autoTries++; autoAt = now; svc?.seekTo(seg.end); android.util.Log.i("KinoChip", "пропущено само: ${seg.cat} с ${t / 1000} на ${seg.end / 1000}"); info(com.kino.app.player.Segments.skipped(seg.cat))
            }
            chipSeg = null; drawChip(); return
        }
        if (seg == null && autoTries > 0) autoTries = 9   // вышли из отрезка: дальше решает зритель
        val show = seg != null && !nextEpShown() && segMode(seg) == com.kino.app.player.Segments.ASK && seg.start !in skippedAsk
        val now = if (show) seg else null; val old = chipSeg
        // новый отрезок (а не уточнённые границы прежнего) — плашка снова на 10 секунд
        if (now != null && (old == null || now.start >= old.end || old.start >= now.end)) {
            chipUntil = android.os.SystemClock.uptimeMillis() + CHIP_MS; chipFill.run(CHIP_MS)
        }
        if (now != old) { chipSeg = now; drawChip() }
    }

    /** Отрезок, который сейчас можно пропустить. Сама плашка видна первые 10 секунд, дальше — только вместе с меню плеера. */
    private var chipSeg: com.kino.app.player.Segments.Seg? = null
    private var chipUntil = 0L
    private var chipShown = false
    private val chipFill by lazy { ChipFill(resources.displayMetrics.density) }
    private val chipTick = Runnable { drawChip() }

    private fun drawChip() {
        val chip = skipChip ?: return
        handler.removeCallbacks(chipTick)
        val seg = chipSeg; val left = chipUntil - android.os.SystemClock.uptimeMillis()
        val menu = controlsVisible && controls.visibility == View.VISIBLE
        // идёт запись отметки: «Стоп» видна всё время, даже без меню
        val marking = markFrom >= 0
        val show = !locked && (marking || seg != null && (left > 0 || menu))
        if (seg != null && left > 0) handler.postDelayed(chipTick, left + 20)
        chipFill.rec = marking; chip.setTextColor(if (marking) android.graphics.Color.WHITE else android.graphics.Color.BLACK)
        if (marking) { val text = "■  Стоп  ${fmt(abs((svc?.vlcTime() ?: markFrom) - markFrom))}"; if (chip.text.toString() != text) chip.text = text }
        else if (seg != null) {
            val text = "⏭  Пропустить: " + (if (seg.sure) "" else "похоже, ") + com.kino.app.player.Segments.name(seg.cat).lowercase() + if (isTv(this) && !menu) "  (ОК)" else ""
            if (chip.text.toString() != text) chip.text = text
        }
        // пульт: из меню на плашку — кнопкой ▲ со строки перемотки
        seek.nextFocusUpId = if (show) chip.id else View.NO_ID
        if (show == chipShown) return
        chipShown = show
        if (!show && chip.isFocused) seek.requestFocus()
        chip.animate().cancel()
        if (show) { chip.visibility = View.VISIBLE; chip.animate().alpha(1f).setDuration(200).withEndAction(null).start() }
        else chip.animate().alpha(0f).setDuration(250).withEndAction { if (!chipShown) chip.visibility = View.GONE }.start()
        chip.post { val p = IntArray(2); chip.getLocationOnScreen(p)
            android.util.Log.i("KinoChip", (if (show) (if (menu && left <= 0) "с меню" else "показана") else "скрыта") + " место=${svc?.vlcTime()} центр=${p[0] + chip.width / 2},${p[1] + chip.height / 2}") }
    }

    // --- заставки и титры по звуку (нейросеть и сравнение серий)
    private var soundSegs: List<com.kino.app.player.Segments.Seg> = emptyList()
    private var soundFor = ""
    private var soundNote = ""
    private var soundSince = -1L
    private var soundTryUri = ""
    private var soundTries = 0

    /** Сериал и серия, под которыми хранится отпечаток звука. null — это не серия (фильм, YouTube, музыка). */
    private fun soundKey(name: String, uri: String): Pair<String, String>? {
        if (uri.isBlank() || embed != null || shortsMode || svc?.ext != null || com.kino.app.player.YouTube.isYoutube(uri) || com.kino.app.player.VkVideo.isVk(uri) ||
            Formats.isAudio(name) || Formats.isAudio(uri)) return null
        val tag = com.kino.app.data.Repo.epTag(name)
        if (tag != null) {
            val base = EpisodeDriver.baseName(name).replace(Regex("(?i)[\\s._-]*\\bs\\d{1,2}[\\s._]*e\\d{1,3}\\b.*"), "").trim()
            if (base.isNotBlank()) return base to tag
        }
        // папка с сериями: «01.mkv», «Название - 05 [1080p].mkv»
        if (uri.startsWith("/")) File(uri).let { f -> if ((svc?.items?.size ?: 0) > 1) return "folder:" + f.parent to f.name }
        val d = epDriver
        if (d != null && d.ready && d.episodes.size > 1) return EpisodeDriver.baseName(name).ifBlank { d.page } to name
        // номера серии в названии нет, но по длине это серия, а не фильм: слушаем, сравним с недавно просмотренным
        if (uri.startsWith("http") && duration in 8 * 60_000L..80 * 60_000L) return EpisodeDriver.baseName(name).ifBlank { Uri.parse(uri).host.orEmpty() } to name + "|" + duration / 1000
        return null
    }

    /** Фильм или ролик с сайта, свой файл: заставок там не ищем, но реклама и отмеченное бывают. YouTube не трогаем — у него есть SponsorBlock. */
    private fun filmKey(name: String, uri: String): Pair<String, String>? {
        if (uri.isBlank() || embed != null || shortsMode || svc?.ext != null || com.kino.app.player.YouTube.isYoutube(uri) || Formats.isAudio(name) || Formats.isAudio(uri) || duration < 120_000) return null
        return "film:" + EpisodeDriver.baseName(name).ifBlank { Uri.parse(uri).host.orEmpty() } to name + "|" + duration / 1000
    }

    /** Под каким именем это видео знает поиск по звуку; null — слушать нельзя. */
    private fun soundReq(): com.kino.app.player.IntroFinder.Req? {
        val s = svc ?: return null; val it = s.current() ?: return null; val name = epName(it) ?: it.name
        val key = soundKey(name, it.uri); val (series, ep) = key ?: filmKey(name, it.uri) ?: return null
        // самое лёгкое качество: звук тот же, трафика меньше
        val q = s.qualities.filter { q -> q.url != null }.minByOrNull { q -> if (q.height > 0) q.height else 9999 }
        val url = q?.audio ?: q?.url ?: it.uri
        return com.kino.app.player.IntroFinder.Req(series, ep, url, com.kino.app.player.StreamHeaders.referer(url, s.referer), duration, film = key == null)
    }
    @Volatile private var soundAt = 0L
    private var soundRestFor = ""

    /** Начало и конец разобраны — слушаем остальное: рекламу вставляют где угодно. */
    private fun soundRest(r: com.kino.app.player.IntroFinder.Req, uri: String) {
        if (isDestroyed || soundRestFor == uri || svc?.current()?.uri != uri) return
        soundRestFor = uri
        com.kino.app.player.IntroFinder.rest(this, r, { soundAt.takeIf { !isDestroyed && soundRestFor == uri } }) { f ->
            if (isDestroyed || svc?.current()?.uri != uri) return@rest
            soundSegs = f.segs; soundNote = f.note; drawSegments()
        }
    }

    /** Серия идёт уже несколько секунд — слушаем её в фоне. */
    private fun askSound(t: Long) {
        val s = svc ?: return
        val it = s.current() ?: return
        if (soundFor == it.uri) return
        if (soundSince < 0 || soundSince > t) soundSince = t
        if (duration <= 0 || t - soundSince < 2500 || s.vlcIsBusy) return
        if (soundTryUri != it.uri) { soundTryUri = it.uri; soundTries = 0; soundSegs = emptyList(); soundRestFor = "" }
        soundFor = it.uri; soundSince = -1; soundNote = ""
        if (!com.kino.app.player.IntroFinder.on(this)) { soundNote = "Выключено в настройках"; return }
        val r = soundReq() ?: run { soundNote = "Для этого видео не работает"; return }
        soundNote = "Слушаю серию…"
        com.kino.app.player.IntroFinder.want(this, r) { f ->
            if (isDestroyed || soundFor != it.uri || svc?.current()?.uri != it.uri) return@want
            // границы уточнились, пока кнопка на экране: уже нажатое «пропустить» остаётся в силе
            if (skippedAsk.isNotEmpty()) f.segs.filter { n -> soundSegs.any { o -> o.start in skippedAsk && n.start < o.end && o.start < n.end } }.forEach { n -> skippedAsk += n.start }
            soundSegs = f.segs; soundNote = f.note
            // связь подвела — ещё две попытки по ходу серии
            if (f.failed && soundTries++ < 2) handler.postDelayed({ if (soundFor == it.uri) soundFor = "" }, 30_000L * soundTries)
            svc?.creditsAt = creditsStart(f.segs.filter { g -> g.sure }) ?: 0
            drawSegments()
            if (!f.failed && !f.note.startsWith("Слушаю")) {
                if (!r.film) soundNeighbour(it.uri, 0)
                // соседняя серия нужнее: пропускаем её вперёд
                handler.postDelayed({ soundRest(r, it.uri) }, if (r.film) 3_000 else 20_000)
            }
        }
    }

    /** Для какого видео слушаем соседние серии и сколько уже взяли (не больше двух). */
    private var soundNear = ""
    private var soundNearN = 0

    /**
     * Заставка не подтверждена другой серией — сразу слушаем соседнюю, не дожидаясь конца этой: одинаковый звук есть
     * только у заставки, а музыка из сцены (клуб, концерт) в другой серии не повторится.
     */
    private fun soundNeighbour(uri: String, tries: Int) {
        val s = svc ?: return
        if (!com.kino.app.player.IntroFinder.intros(this)) return
        if (isDestroyed || s.current()?.uri != uri || soundSegs.any { it.cat == "intro" && it.sure }) return
        if (soundNear != uri) { soundNear = uri; soundNearN = 0 }
        if (soundNearN >= 2) return
        // папка, скачанные серии: сосед лежит рядом в списке
        val mine = soundKey(epName(s.current()), uri) ?: return
        val near = listOf(s.index + 1, s.index - 1, s.index - 2).mapNotNull { s.items.getOrNull(it) }.filter { n -> soundKey(epName(n), n.uri)?.let { it.first == mine.first && it.second != mine.second } == true }
        val mobile = "Соседнюю серию для сравнения послушаю через Wi‑Fi"
        // мобильный интернет: поток слушаем в лёгком качестве, а целый файл ради сравнения не качаем
        fun ok(u: String) = !u.startsWith("http") || u.contains(".m3u8") || com.kino.app.player.IntroFinder.freeNet(this)
        if (near.isNotEmpty()) { val n = near.getOrNull(soundNearN) ?: return; if (!ok(n.uri)) { soundNote += "\n" + mobile; return }; soundNearN++; soundOther(epName(n), n.uri, s.referer); return }
        val d = epDriver
        // список серий на сайте ещё читается — подождём; занятый браузер сам поставит задание в очередь
        if (d == null || !d.ready) { if (tries < 12 && s.referer.startsWith("http")) handler.postDelayed({ soundNeighbour(uri, tries + 1) }, 10_000); return }
        val i = d.episodes.indexOfFirst { it.active }; if (i < 0) return
        val e = listOf(i + 1, i - 1, i - 2).mapNotNull { d.episodes.getOrNull(it) }.getOrNull(soundNearN) ?: return
        soundNearN++
        d.peek(e) { url ->
            if (isDestroyed || svc?.current()?.uri != uri) return@peek
            if (url == null) soundNeighbour(uri, tries)   // эта серия не открылась — возьмём другую
            else if (ok(url)) soundAhead(d, e, url) else soundNote += "\n" + mobile
        }
    }

    /** Следующая серия уже известна: слушаем её заранее, чтобы кнопка была готова к началу заставки. */
    private fun soundAhead(d: EpisodeDriver, e: EpisodeDriver.Ep, url: String) {
        if (!com.kino.app.player.IntroFinder.intros(this)) return
        soundOther(epFullName(d, e), url, e.href.ifBlank { d.page })
    }

    private fun soundOther(name: String, url: String, page: String) {
        val (series, ep) = soundKey(name, url) ?: return
        com.kino.app.player.IntroFinder.want(this, com.kino.app.player.IntroFinder.Req(series, ep, url, com.kino.app.player.StreamHeaders.referer(url, page), 0, duration)) {
            // теперь есть с чем сравнить и текущую серию: заставка точнее, лишняя догадка пропадёт, виден анонс
            if (!isDestroyed && !it.failed) soundFor = ""
        }
    }

    private fun soundMenu() {
        val it = svc?.current() ?: return
        val b = MaterialAlertDialogBuilder(this).setTitle("Заставка, титры, реклама")
            .setMessage((soundNote.ifBlank { "Начну слушать через несколько секунд после старта" }) + "\n\nKino сам слушает начало и конец серии. Потом сравнивает её с соседней: одинаковый звук — это заставка, а музыка из сцены в другой серии не повторится. Пока соседней нет, решает нейросеть, она может ошибиться. Пересказ прошлых серий и анонс следующей ищутся отдельно.\n\nРекламу нейросеть ищет во всём видео. Отметьте вставку сами: нажмите красную кнопку под шкалой в начале и ещё раз в конце. Kino узнает её по звуку в других сериях и сериалах, на всех ваших устройствах.\n\n" + com.kino.app.player.IntroFinder.progress())
            .setPositiveButton("Понятно", null)
        val t = svc?.vlcTime() ?: 0
        // ошиблась: та, что идёт сейчас, иначе последняя прошедшая
        soundSegs.filter { g -> (g.cat == "intro" || g.cat == com.kino.app.player.Segments.AD || g.mark.isNotEmpty()) && g.start <= t + 1000 }.maxByOrNull { g -> g.start }?.let { g ->
            b.setNegativeButton(if (g.mark.isNotEmpty()) "Удалить отметку (${fmt(g.start)})" else if (g.cat == com.kino.app.player.Segments.AD) "Это не реклама (${fmt(g.start)})" else "Это не заставка (${fmt(g.start)})") { _, _ ->
                soundSegs = if (g.mark.isNotEmpty()) soundSegs.filter { x -> x.mark != g.mark } else soundSegs - g; chipSeg = null; drawChip(); drawSegments()
                if (g.mark.isNotEmpty()) { com.kino.app.player.Marks.remove(this, g.mark); info("Отметка удалена") } else { tellSound(g, false); info("Запомнил") } }
        }
        soundReq()?.let { r -> val a = r.series; val e = r.ep
            if (com.kino.app.player.IntroFinder.on(this)) b.setNeutralButton("Послушать заново") { _, _ -> com.kino.app.player.IntroFinder.forget(this, a, e); soundFor = ""; soundNear = ""; soundRestFor = ""; soundSince = -1; soundNote = "Слушаю серию…" }
        }
        b.show()
    }

    /** Нажали «Пропустить» (или ОК на пульте, пока кнопка видна). */
    private fun skipNow(): Boolean {
        if (markFrom >= 0 && chipShown) { markPart(); return true }
        val seg = chipSeg?.takeIf { chipShown } ?: return false
        skippedAsk += seg.start
        svc?.seekTo(seg.end)
        chipSeg = null; drawChip()
        // догадка оказалась верной — нейросеть это запомнит
        if (!seg.sure && seg in soundSegs) tellSound(seg, true)
        return true
    }

    private fun tellSound(seg: com.kino.app.player.Segments.Seg, yes: Boolean) {
        val r = soundReq() ?: return
        com.kino.app.player.IntroFinder.told(this, r.series, r.ep, seg, yes)
    }

    // --- отметка: нажали — запись пошла, нажали ещё раз — закончилась, выбрали, что это
    private var markFrom = -1L
    private var markUri = ""
    private var recBtn: ImageButton? = null

    private fun setMark(from: Long) {
        markFrom = from; markUri = if (from >= 0) svc?.current()?.uri.orEmpty() else ""
        drawRec(); drawChip()
    }

    /** Кнопка записи в нижнем ряду: есть только там, где отметки работают. */
    private fun drawRec() {
        val b = recBtn ?: return; val on = markFrom >= 0
        b.visibility = if (on || soundReq() != null) View.VISIBLE else View.GONE
        // пульт: ▼ со строки перемотки — сразу на запись
        if (!ytLayout) seek.nextFocusDownId = if (b.visibility == View.VISIBLE) b.id else View.NO_ID
        b.setImageResource(if (on) R.drawable.ic_rec_stop else R.drawable.ic_rec)
        b.contentDescription = if (on) "Остановить запись отметки" else "Начать запись отметки"
    }

    private fun markPart() {
        val from = markFrom
        if (from < 0) {
            val t = svc?.vlcTime() ?: return
            if (duration <= 0 || t <= 0 || svc?.vlcIsBusy == true) { info("Видео ещё загружается"); return }
            if (soundReq() == null) { info("Для этого видео отметки не работают"); return }
            if (nextEpShown()) hideNextEp()
            setMark(t); info("Запись пошла"); return
        }
        val t = svc?.vlcTime()?.takeIf { it > 0 } ?: soundAt
        // видео запоминаем сейчас: пока выбирают, может начаться следующая серия
        val r = soundReq(); val uri = markUri
        setMark(-1)
        val a = minOf(from, t); val b = maxOf(from, t)
        if (r == null || uri != svc?.current()?.uri) { info("Отметка не сохранена"); return }
        if (b - a < 3_000) { info("Слишком коротко, нужно хотя бы 3 секунды"); return }
        if (b - a > 900_000) { info("Слишком длинно, можно до 15 минут"); return }
        val kinds = com.kino.app.player.Segments.KINDS
        var picked = false
        YtSheet.choice(this, "Что это? ${fmt(a)}–${fmt(b)}", kinds.map { it.second }, -1) { w ->
            picked = true
            info("Сохранено: ${kinds[w].second.lowercase()}")
            com.kino.app.player.IntroFinder.mark(this, r, a, b, kinds[w].first) { ok ->
                if (isDestroyed) return@mark
                if (!ok) info("Звук получить не удалось: отметка будет только в этом видео")
                android.util.Log.i("KinoChip", "отметка сохранена")
                if (svc?.current()?.uri == uri) soundFor = ""   // перечитать найденное вместе с новой отметкой
            }
        }.setOnDismissListener { if (!picked && !isDestroyed) info("Отметка не сохранена") }
    }

    /** Идёт запись: счётчик на кнопке; видео кончается — запись заканчивается сама. */
    private fun markTick(t: Long) {
        if (markUri != svc?.current()?.uri) { setMark(-1); info("Отметка не сохранена: видео сменилось"); return }
        if (duration > 0 && t >= duration - 1500) markPart() else drawChip()
    }

    /** Главы внутри видео («Opening», «Intro», «Заставка», «Ending», «Титры») — та же кнопка, без ручной отметки. */
    private fun checkChapters() {
        val s = svc ?: return
        val uri = s.current()?.uri ?: return
        if (chaptersFor == uri || duration <= 0 || s.vlcIsBusy) return
        chaptersFor = uri; skippedAsk.clear(); chapterSegs = emptyList()
        chapterSegs = runCatching {
            val ch = s.mp.getChapters(-1) ?: return@runCatching emptyList()
            ch.indices.mapNotNull { i ->
                val c = ch[i]; val name = c.name.orEmpty()
                val end = if (i + 1 < ch.size) ch[i + 1].timeOffset else duration
                val cat = when {
                    Regex("(?i)\\b(op|opening|intro)\\b|заставк|вступлен|начальн|опенинг").containsMatchIn(name) -> "intro"
                    Regex("(?i)\\b(ed|ending|outro|credits)\\b|титры|эндинг|концовк").containsMatchIn(name) -> "outro"
                    Regex("(?i)preview|превью|анонс|next episode|следующ").containsMatchIn(name) -> "preview"
                    else -> null
                } ?: return@mapNotNull null
                com.kino.app.player.Segments.Seg(c.timeOffset, end, cat).takeIf { it.end - it.start in 5_000..600_000 }
            }
        }.getOrDefault(emptyList())
        if (chapterSegs.isNotEmpty()) drawSegments()
    }

    // --- «сам анализирует»: учится по вашим перемоткам. Перемотали в начале серии вперёд на 40 с – 3 мин
    // в двух сериях одного сериала примерно с того же места на то же — это заставка: запоминаем и дальше предлагаем пропустить.
    private var seekFrom = -1L
    private var seekTo = -1L
    private val seekDone = Runnable { learnFromSeek() }

    private fun noteSeek(to: Long) {
        val s = svc ?: return
        if (seekFrom < 0) seekFrom = s.vlcTime()
        seekTo = to
        handler.removeCallbacks(seekDone); handler.postDelayed(seekDone, 3000)
    }

    private fun learnFromSeek() {
        val from = seekFrom; val to = seekTo
        seekFrom = -1L; seekTo = -1L
        if (svc?.sponsor?.isNotEmpty() == true || from < 0) return
        val k = introKey() ?: return
        if (introPrefs().getLong(k, 0) > 0) return
        val jump = to - from
        if (from > 6 * 60_000 || jump !in 40_000..180_000) return
        val ep = svc?.current()?.uri.orEmpty()
        val cand = introPrefs().getString("$k#cand", null)?.split('|')
        if (cand != null && cand.size == 3 && cand[2] != ep) {
            val cf = cand[0].toLong(); val ct = cand[1].toLong()
            if (abs(cf - from) < 25_000 && abs(ct - to) < 25_000) {
                val st = minOf(cf, from); val en = maxOf(ct, to)
                introPrefs().edit().putLong(k, en).putLong("$k#s", st).remove("$k#cand").apply()
                info("Похоже, это заставка (${fmt(st)}–${fmt(en)}). В следующих сериях предложу её пропустить")
                drawSegments()
                return
            }
        }
        introPrefs().edit().putString("$k#cand", "$from|$to|$ep").apply()
    }

    // --- YouTube: главы, комментарии, оценка
    private var ytChapters: List<com.kino.app.player.YouTube.Chapter> = emptyList()
    private var ytChaptersFor = ""
    @Volatile private var ytSigned = false

    /** Главы и вход в аккаунт — один раз на ролик, в фоне. */
    private fun loadYtExtras() {
        val uri = svc?.current()?.uri ?: return
        if (!com.kino.app.player.YouTube.isYoutube(uri) || ytChaptersFor == uri) return
        ytChaptersFor = uri; ytChapters = emptyList()
        Thread {
            val ch = com.kino.app.player.YouTube.chapters(uri)
            ytSigned = runCatching { com.kino.app.player.YtAccount.signedIn() }.getOrDefault(false)
            runOnUiThread { if (svc?.current()?.uri == uri) { ytChapters = ch; drawSegments() } }
        }.start()
    }

    private fun chaptersMenu() {
        val ch = ytChapters; if (ch.isEmpty()) return
        val t = svc?.vlcTime() ?: 0
        val cur = ch.indexOfLast { it.startMs <= t }.coerceAtLeast(0)
        YtSheet.choice(this, "Главы", ch.map { fmt(it.startMs) + "   " + it.title }, cur) { w -> svc?.seekTo(ch[w].startMs) }
    }

    private fun commentsMenu(uri: String) {
        val a = this
        val body = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val wait = TextView(this).apply { text = "Загружаю…"; setTextColor(0xFFAAAAAA.toInt()); textSize = 15f; setPadding(YtSheet.dp(a, 16f), YtSheet.dp(a, 16f), 0, 0) }
        body.addView(wait)
        val d = YtSheet.show(this, "Комментарии", body)
        Thread {
            val r = runCatching { com.kino.app.player.YouTube.comments(uri) }
            runOnUiThread {
                if (!d.isShowing) return@runOnUiThread
                val list = r.getOrNull()
                if (list.isNullOrEmpty()) { wait.text = if (r.isFailure) "Не удалось загрузить комментарии" else "Комментариев нет"; return@runOnUiThread }
                body.removeAllViews()
                list.forEach { c -> body.addView(YtSheet.comment(a, c.author, c.date, c.text, c.likes, c.avatar)) }
                body.getChildAt(0)?.requestFocus()
            }
        }.start()
    }

    private fun rate(uri: String, kind: String, ok: String) {
        val id = com.kino.app.player.YouTube.videoId(uri) ?: return
        Thread {
            val r = runCatching { com.kino.app.player.YtAccount.rate(id, kind) }
            runOnUiThread { info(if (r.isSuccess) ok else "Не получилось: войдите в YouTube в браузере Kino") }
        }.start()
    }

    // --- цветные отметки на шкале (как в SmartTube)
    private var segOverlay: android.graphics.drawable.Drawable? = null

    private fun drawSegments() {
        if (!::seek.isInitialized) return
        drawRec()
        segOverlay?.let { seek.overlay.remove(it) }; segOverlay = null
        val segs = allSegs().filter { segMode(it) != com.kino.app.player.Segments.OFF }
        val ticks = ytChapters.drop(1).map { it.startMs }
        if ((segs.isEmpty() && ticks.isEmpty()) || duration <= 0) return
        val dur = duration
        val d = resources.displayMetrics.density
        val dr = object : android.graphics.drawable.Drawable() {
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            override fun draw(c: android.graphics.Canvas) {
                val l = seek.paddingLeft.toFloat(); val r = (seek.width - seek.paddingRight).toFloat()
                val cy = seek.height / 2f; val hh = 2.5f * d
                for (sg in segs) {
                    p.color = com.kino.app.player.Segments.color(sg.cat)
                    val x0 = l + (r - l) * sg.start / dur; val x1 = l + (r - l) * sg.end.coerceAtMost(dur) / dur
                    c.drawRect(x0, cy - hh, maxOf(x1, x0 + 2 * d), cy + hh, p)
                }
                // главы YouTube — короткие тёмные засечки
                p.color = 0xCC000000.toInt()
                for (t in ticks) { val x = l + (r - l) * t / dur; c.drawRect(x - d, cy - hh, x + d, cy + hh, p) }
            }
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
            @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        dr.setBounds(0, 0, seek.width, seek.height)
        seek.overlay.add(dr); segOverlay = dr
        seek.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> segOverlay?.setBounds(0, 0, v.width, v.height) }
    }

    override fun onSegments() { runOnUiThread { drawSegments() } }

    // ---------------- смотреть вместе ----------------

    private val T = com.kino.app.player.Together
    private var hostState: org.json.JSONObject? = null
    private var appliedAt = 0L
    private var expectPlaying = false

    private fun togetherMenu() {
        if (T.role.isNotEmpty()) { T.stop(); handler.removeCallbacks(guestWatch); info("Совместный просмотр выключен"); return }
        // ведущий: включаем раздачу и сами зовём устройства рядом — у них появится «Присоединиться?»
        startHost()
        info("👥 Ищу устройства рядом…")
        Thread {
            val devs = runCatching { com.kino.app.data.Sync.discover() }.getOrDefault(emptyList())
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                when {
                    devs.isEmpty() -> MaterialAlertDialogBuilder(this).setTitle("👥 Смотреть вместе")
                        .setMessage("Рядом не нашлось других устройств с Kino в этой сети Wi‑Fi (или они не добавлены: Ещё → Синхронизация → «Добавить устройство»).\n\nМожно присоединиться вручную: на другом устройстве ⋮ в плеере → «Смотреть вместе».")
                        .setPositiveButton("ОК", null).show()
                    devs.size == 1 -> invite(devs)
                    else -> {
                        val names = devs.map { it.name } + "Все устройства"
                        MaterialAlertDialogBuilder(this).setTitle("Кого пригласить?")
                            .setItems(names.toTypedArray()) { _, w -> invite(if (w == devs.size) devs else listOf(devs[w])) }.show()
                    }
                }
            }
        }.start()
    }

    private fun invite(devs: List<com.kino.app.data.Sync.Device>) {
        val s = svc ?: return
        val cur = s.current() ?: return
        val uri = s.streamUrl()?.takeIf { !com.kino.app.player.YouTube.isYoutube(cur.uri) && !cur.uri.startsWith("http") } ?: cur.uri
        val page = s.referer; val pos = s.vlcTime()
        Thread {
            val ok = devs.filter { d ->
                runCatching {
                    com.kino.app.data.Sync.inviteTogether(d, uri, cur.name, page, pos)
                    T.addPeer(java.net.InetAddress.getByName(d.host))
                }.isSuccess
            }
            runOnUiThread {
                info(if (ok.isNotEmpty()) "👥 Приглашение отправлено: " + ok.joinToString { it.name } + ". Ждём ответа…"
                     else "Не удалось отправить приглашение")
            }
        }.start()
    }

    private fun startHost() {
        T.host({
            val s = svc ?: return@host null
            val cur = s.current() ?: return@host null
            org.json.JSONObject().put("title", cur.name).put("uri", cur.uri).put("page", s.referer)
                .put("pos", s.vlcTime()).put("playing", s.mp.isPlaying)
        }) { cmd, pos ->
            val s = svc ?: return@host
            when (cmd) {
                "play" -> { if (pos >= 0 && Math.abs(s.vlcTime() - pos) > 1500) s.seekTo(pos); s.play() }
                "pause" -> { s.pause(); if (pos >= 0) s.seekTo(pos) }
                "seek" -> if (pos >= 0) s.seekTo(pos)
            }
        }
    }

    private fun startGuest(ip: java.net.InetAddress) {
        T.guest(ip) { o -> applyHost(o) }
        handler.postDelayed(guestWatch, 1500)
        info("👥 Смотрим вместе")
    }

    private var hostAt = 0L
    /** где сейчас ведущий: его позиция + сколько прошло с пакета (если играет) */
    private fun hostPos(): Long {
        val o = hostState ?: return -1
        return o.optLong("pos") + if (o.optBoolean("playing")) (System.currentTimeMillis() - hostAt) else 0
    }

    private fun applyHost(o: org.json.JSONObject) {
        val s = svc ?: return
        hostState = o; hostAt = System.currentTimeMillis()
        val uri = o.optString("uri"); val pos = o.optLong("pos"); val playing = o.optBoolean("playing")
        if (uri.isNotBlank() && uri != s.current()?.uri) {
            s.setPlaylist(listOf(PlaybackService.Item(uri, o.optString("title"))), 0, o.optString("page"), null, null, pos)
            appliedAt = System.currentTimeMillis(); expectPlaying = playing
            return
        }
        // подтягиваемся, только если разошлись заметно и давно не перематывали (иначе — дёрганье на буферизации)
        if (s.mp.isPlaying == playing && Math.abs(s.vlcTime() - pos) > 2500 && System.currentTimeMillis() - appliedAt > 4000) {
            s.seekTo(pos + 300); appliedAt = System.currentTimeMillis()
        }
        if (playing != s.mp.isPlaying) { if (playing) s.play() else s.pause(); appliedAt = System.currentTimeMillis() }
        expectPlaying = playing
    }

    /** Гость сам нажал паузу или перемотал — просим ведущего (он разошлёт всем). */
    private val guestWatch = object : Runnable {
        override fun run() {
            val s = svc; val o = hostState
            if (T.role == "guest" && s != null && o != null && System.currentTimeMillis() - appliedAt > 1500) {
                val pos = s.vlcTime()
                if (s.mp.isPlaying != expectPlaying) { T.send(if (s.mp.isPlaying) "play" else "pause", pos); expectPlaying = s.mp.isPlaying; appliedAt = System.currentTimeMillis() }
                else if (hostPos() >= 0 && Math.abs(pos - hostPos()) > 8000) { T.send("seek", pos); appliedAt = System.currentTimeMillis() }
            }
            if (T.role == "guest") handler.postDelayed(this, 700)
        }
    }

    private var theaterFor = ""
    /** Домашний кинотеатр: звук на колонках идёт с задержкой Wi‑Fi — выдаём его раньше, чтобы совпал с картинкой. */
    private fun theaterSync() {
        val p = mp ?: return
        val uri = svc?.current()?.uri.orEmpty()
        if (!com.kino.app.ht.HtSender.capturing || uri == theaterFor) return
        theaterFor = uri
        p.setAudioDelay(p.audioDelay - com.kino.app.ht.Ht.lipSyncUs(this))
        info("🔊 Домашний кинотеатр")
    }

    private val channelRx = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: Intent?) {
            val n = i?.getIntExtra("n", 0) ?: 0
            if (n > 0) runOnUiThread { jumpTo(n) }
        }
    }

    /** Серия по номеру: из списка воспроизведения или со страницы сайта. */
    private fun jumpTo(n: Int) {
        val s = svc ?: return
        val eps = epDriver?.episodes.orEmpty()
        if (eps.isNotEmpty()) {
            // по номеру, как он написан на сайте (бывает и «0 серия»); по порядку — только если номеров на сайте нет
            val numbered = eps.any { Regex("\\d+").containsMatchIn(it.label) }
            val ep = eps.firstOrNull { Regex("\\d+").find(it.label)?.value?.toIntOrNull() == n } ?: if (numbered) null else eps.getOrNull(n - 1)
            if (ep != null) { info("Серия $n"); playEpisode(ep); return }
        }
        if (n - 1 in s.items.indices) { info("Серия $n"); s.playIndex(n - 1) } else info("Нет серии $n")
    }

    /** ⏮/⏭: по списку воспроизведения, а у видео с сайта — по сериям со страницы. */
    /** Сейчас играет YouTube — работает лента «следующее / предыдущее». */
    private fun ytFeed() = svc?.current()?.uri?.let { com.kino.app.player.YouTube.isYoutube(it) } == true

    // ---------------- YouTube: панель «Дальше» ----------------

    private var nextPanel: android.view.View? = null
    private var nextBtns: android.view.ViewGroup? = null
    private var nextRv: androidx.recyclerview.widget.RecyclerView? = null

    /** Фокус на карточку панели «Дальше» (◀ ▶ ОК выбирают ролик, а не перематывают видео). */
    private fun focusPanel(): Boolean {
        val rv = nextRv ?: return false
        val lm = rv.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
        val first = lm?.findFirstVisibleItemPosition()?.takeIf { it >= 0 } ?: 0
        return rv.findViewHolderForAdapterPosition(first)?.itemView?.requestFocus() ?: rv.getChildAt(0)?.requestFocus()
            ?: nextBtns?.getChildAt(0)?.requestFocus() ?: false
    }

    private fun inBtns(v: android.view.View?): Boolean { var x = v; while (x != null) { if (x === nextBtns) return true; x = x.parent as? android.view.View }; return false }

    private fun inPanel(v: android.view.View?): Boolean {
        var x: android.view.View? = v
        while (x != null) { if (x === nextPanel) return true; x = x.parent as? android.view.View }
        return false
    }

    override fun onYoutubeEnded() { buffering(false); if (inPip()) { finish(); return }; showNextPanel("Видео закончилось — что смотрим дальше?") }

    /** Очередь и похожие ролики карточками — вы выбираете, ничего не включается само. */
    private fun showNextPanel(title: String?) {
        val s = svc ?: return
        if (nextPanel != null) return
        setControls(false)
        val c = this
        val dp = resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()
        val accent = androidx.core.content.ContextCompat.getColor(c, R.color.accent)
        data class Card(val uri: String, val name: String, val sub: String, val thumb: String?, val queueIdx: Int,
                        val channel: String = "", val channelUrl: String = "", val dur: Long = 0)
        val cards = ArrayList<Card>()
        for (i in s.index + 1 until s.items.size) {
            val it = s.items[i]
            cards += Card(it.uri, it.name, "в очереди", thumbOf(it.uri), i)
        }
        val box = android.widget.LinearLayout(c).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(px(24f), px(14f), px(24f), px(18f))
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xF5000000.toInt(), 0xE6000000.toInt(), 0x00000000))
            isClickable = true
        }
        val head = android.widget.TextView(c).apply {
            text = "Дальше"; setTextColor(android.graphics.Color.WHITE); textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(px(4f), px(28f), 0, px(10f))
        }
        box.addView(head)
        val hint = android.widget.TextView(c).apply {
            text = "◀ ▶ — выбрать · ОК — смотреть · долгое ОК — меню · Назад — закрыть"
            setTextColor(0x88FFFFFF.toInt()); textSize = 12f; setPadding(px(4f), 0, 0, px(8f))
            visibility = if (isTv()) android.view.View.VISIBLE else android.view.View.GONE
        }
        box.addView(hint)
        val rv = androidx.recyclerview.widget.RecyclerView(c).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(c, androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL, false)
            clipToPadding = false; clipChildren = false; itemAnimator = null
        }
        val cardW = px(if (isTv()) 250f else 210f)
        val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            override fun getItemCount() = cards.size
            override fun onCreateViewHolder(p: android.view.ViewGroup, t: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
                val col = android.widget.LinearLayout(c).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(cardW + px(12f), -2)
                    setPadding(px(6f), px(6f), px(6f), px(6f)); isFocusable = true; isClickable = true
                }
                val img = android.widget.ImageView(c).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x22FFFFFF)
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: android.view.View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, px(10f).toFloat())
                    }
                }
                val frame = android.widget.FrameLayout(c)
                frame.addView(img, android.widget.FrameLayout.LayoutParams(-1, -1))
                val badge = android.widget.TextView(c).apply {
                    setTextColor(android.graphics.Color.WHITE); textSize = 11f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setPadding(px(5f), px(1f), px(5f), px(1f))
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(0xCC000000.toInt()); cornerRadius = px(4f).toFloat() }
                }
                frame.addView(badge, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.END).apply { setMargins(0, 0, px(6f), px(6f)) })
                col.addView(frame, android.widget.LinearLayout.LayoutParams(cardW, cardW * 9 / 16))
                val trow = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
                val texts = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.VERTICAL }
                texts.addView(android.widget.TextView(c).apply {
                    setTextColor(android.graphics.Color.WHITE); textSize = 13.5f; maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(px(2f), px(8f), px(2f), 0)
                })
                texts.addView(android.widget.TextView(c).apply {
                    setTextColor(0xFFAAAAAA.toInt()); textSize = 12f; maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(px(2f), px(3f), px(2f), 0)
                })
                trow.addView(texts, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                val dots = android.widget.ImageView(c).apply {
                    setImageResource(R.drawable.ic_more_vert); setColorFilter(android.graphics.Color.WHITE)
                    setPadding(px(4f), px(8f), 0, px(4f)); isFocusable = false
                    visibility = if (isTv()) android.view.View.GONE else android.view.View.VISIBLE
                }
                trow.addView(dots, android.widget.LinearLayout.LayoutParams(px(28f), px(40f)))
                col.addView(trow)
                col.tag = Triple(badge, dots, Unit)
                val ring = android.graphics.drawable.GradientDrawable().apply { cornerRadius = px(12f).toFloat(); setColor(0x1AFFFFFF); setStroke(px(3f), accent) }
                col.setOnFocusChangeListener { v, f ->
                    v.background = if (f) ring else null
                    v.animate().scaleX(if (f) 1.05f else 1f).scaleY(if (f) 1.05f else 1f).setDuration(110).start()
                }
                return CardHolder(col, img, texts.getChildAt(0) as android.widget.TextView, texts.getChildAt(1) as android.widget.TextView)
            }
            override fun onBindViewHolder(h: androidx.recyclerview.widget.RecyclerView.ViewHolder, pos: Int) {
                val card = cards[pos]
                val ch = h as CardHolder
                val v = h.itemView
                ImageLoader.load(ch.img, card.thumb)
                ch.title.text = card.name
                ch.sub.text = card.sub
                @Suppress("UNCHECKED_CAST") val tg = v.tag as Triple<android.widget.TextView, android.widget.ImageView, Unit>
                tg.first.text = if (card.dur > 0) fmt(card.dur * 1000) else ""
                tg.first.visibility = if (card.dur > 0) android.view.View.VISIBLE else android.view.View.GONE
                fun play() { hideNextPanel(); if (card.queueIdx >= 0) s.playIndex(card.queueIdx) else s.playNextInserted(card.uri, card.name) }
                v.setOnClickListener { play() }
                // ⋮ / долгое нажатие — меню ролика, как в YouTube
                val menu = { cardMenu(card.uri, card.name, card.channel, card.channelUrl, card.thumb, card.dur, card.queueIdx >= 0) { play() } }
                tg.second.setOnClickListener { menu() }
                v.setOnLongClickListener { menu(); true }
            }
        }
        rv.adapter = adapter
        box.addView(rv, android.widget.LinearLayout.LayoutParams(-1, -2))
        val empty = android.widget.TextView(c).apply {
            text = "Подбираю похожие…"; setTextColor(0xAAFFFFFF.toInt()); textSize = 14f; setPadding(px(4f), px(8f), 0, px(8f))
            visibility = if (cards.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        }
        box.addView(empty)
        // кнопки — чтобы из панели всегда был выход, даже если похожих нет
        val btns = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, px(10f), 0, 0) }
        fun btn(t: String, icon: Int, act: () -> Unit) = android.widget.TextView(c).apply {
            text = t; setTextColor(android.graphics.Color.WHITE); textSize = 14.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER_VERTICAL
            setCompoundDrawablesWithIntrinsicBounds(androidx.core.content.ContextCompat.getDrawable(c, icon)?.mutate()?.apply {
                setTint(android.graphics.Color.WHITE); setBounds(0, 0, px(20f), px(20f)) }, null, null, null)
            compoundDrawablePadding = px(8f)
            setPadding(px(16f), px(9f), px(18f), px(9f))
            isFocusable = true; isClickable = true
            val bg = android.graphics.drawable.GradientDrawable().apply { cornerRadius = px(20f).toFloat(); setColor(0x33FFFFFF) }
            background = bg
            setOnFocusChangeListener { _, f -> bg.setColor(if (f) accent else 0x33FFFFFF) }
            setOnClickListener { act() }
            btns.addView(this, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        }
        btn("Повторить", R.drawable.ic_refresh) { hideNextPanel(); s.playIndex(s.index) }
        btn("Закрыть", R.drawable.ic_close_x) { hideNextPanel() }
        btn("Выйти", R.drawable.ic_back) { finish() }
        fun apLabel() = "Автовоспроизведение: " + if (prefs().getBoolean("yt_autoplay", true)) "вкл." else "выкл."
        lateinit var apBtn: android.widget.TextView
        apBtn = btn(apLabel(), R.drawable.ic_skip_next) {
            prefs().edit().putBoolean("yt_autoplay", !prefs().getBoolean("yt_autoplay", true)).apply()
            apBtn.text = apLabel()
        }
        box.addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(btns) })
        // смахнуть вниз — закрыть
        var y0 = 0f
        box.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> y0 = e.rawY
                android.view.MotionEvent.ACTION_UP -> if (e.rawY - y0 > px(60f)) hideNextPanel()
            }
            true
        }
        val root = findViewById<android.view.ViewGroup>(android.R.id.content)
        // подложка на весь экран: касание мимо панели закрывает её (видео под ней не реагирует)
        val scrim = android.widget.FrameLayout(c).apply { isClickable = true; setOnClickListener { hideNextPanel() } }
        scrim.addView(box, android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM))
        root.addView(scrim, android.widget.FrameLayout.LayoutParams(-1, -1))
        box.translationY = px(80f).toFloat(); scrim.alpha = 0f
        box.animate().translationY(0f).setDuration(180).start()
        scrim.animate().alpha(1f).setDuration(180).start()
        nextPanel = scrim; nextRv = rv; nextBtns = btns
        rv.isFocusable = false; rv.descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (cards.isNotEmpty()) rv.post { focusPanel() } else btns.post { btns.getChildAt(0)?.requestFocus() }
        // похожие ролики
        val cur = s.current()?.uri ?: return
        // похожие — порциями: долистали до конца ряда — подгружаем ещё (как бесконечная лента YouTube)
        val have = java.util.Collections.synchronizedSet(s.items.map { com.kino.app.data.Repo.bare(it.uri) }.toHashSet())
        val vid = com.kino.app.player.YouTube.videoId(cur)
        var cont: String? = null
        var seedIdx = 0
        var busy = false
        var first = true
        fun loadMore() {
            if (busy) return
            busy = true
            val isFirst = first; first = false
            val c0 = cont
            val seeds = cards.filter { it.queueIdx < 0 }.map { it.uri }
            Thread {
                var nextCont: String? = null
                var list: List<com.kino.app.player.YouTube.Vid> = emptyList()
                if (vid != null && (isFirst || c0 != null)) runCatching { com.kino.app.player.YtAccount.relatedPage(vid, c0) }.getOrNull()?.let { list = it.items; nextCont = it.next }
                if (isFirst && list.isEmpty()) list = com.kino.app.player.YouTube.related(cur)
                // продолжения нет — берём похожие на уже показанные ролики
                var tries = 0
                while (list.none { com.kino.app.data.Repo.bare(it.url) !in have } && seedIdx < seeds.size && tries++ < 3)
                    list = com.kino.app.player.YouTube.related(seeds[seedIdx++])
                val rel = list.filter { have.add(com.kino.app.data.Repo.bare(it.url)) }
                runOnUiThread {
                    busy = false
                    if (nextPanel !== scrim) return@runOnUiThread
                    cont = nextCont
                    val start = cards.size
                    rel.forEach { v -> cards += Card(v.url, v.title, listOf(v.channel, if (v.views > 0) Num.short(v.views) + " просмотров" else "", v.dateText).filter { it.isNotBlank() }.joinToString(" · "),
                        v.thumb, -1, v.channel, v.channelUrl, v.duration) }
                    adapter.notifyItemRangeInserted(start, rel.size)
                    empty.text = "Похожих не нашлось"
                    empty.visibility = if (cards.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                    if (start == 0 && cards.isNotEmpty()) rv.post { focusPanel() }
                }
            }.start()
        }
        rv.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(r: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                val lm = r.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
                if (lm.findLastVisibleItemPosition() >= cards.size - 4) loadMore()
            }
        })
        loadMore()
    }

    /** ⋮ у ролика в «Дальше»: как меню ролика в YouTube. */
    private fun cardMenu(uri: String, name: String, channel: String, channelUrl: String, thumb: String?, dur: Long, queued: Boolean, play: () -> Unit) {
        val s = svc ?: return
        val v = com.kino.app.player.YouTube.Vid(uri, name, channel, channelUrl, thumb, dur, -1, 0, "")
        val items = ArrayList<YtSheet.Item>()
        items += YtSheet.Item(R.drawable.ic_play, "Смотреть") { play() }
        if (!queued) {
            items += YtSheet.Item(R.drawable.ic_skip_next, "Воспроизвести следующим") {
                s.items.add((s.index + 1).coerceAtMost(s.items.size), PlaybackService.Item(uri, name)); info("Будет следующим")
                hideNextPanel(); showNextPanel(null) }
            items += YtSheet.Item(R.drawable.ic_list, "Добавить в очередь") {
                s.items.add(PlaybackService.Item(uri, name)); info("Добавлено в очередь"); hideNextPanel(); showNextPanel(null) }
        }
        val later = com.kino.app.data.YtStore.isLater(this, uri)
        items += YtSheet.Item(R.drawable.ic_bookmark, if (later) "Убрать из «Смотреть позже»" else "Смотреть позже") {
            info(if (com.kino.app.data.YtStore.toggleLater(this, v)) "Добавлено в «Смотреть позже»" else "Убрано") }
        items += Favs.ytItem(this, v)
        items += YtSheet.Item(R.drawable.ic_add, "Сохранить в плейлист") { YtSave.show(this, v) }
        items += YtSheet.Item(R.drawable.ic_share, "Поделиться") {
            runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, uri), "Поделиться")) } }
        if (channelUrl.isNotBlank()) items += YtSheet.Item(R.drawable.ic_people, "Перейти на канал") {
            runCatching { startActivity(Intent(this, YouTubeActivity::class.java).putExtra("channel", channelUrl)) } }
        YtSheet.menu(this, items, name)
    }

    private class CardHolder(v: android.view.View, val img: android.widget.ImageView,
                             val title: android.widget.TextView, val sub: android.widget.TextView) :
        androidx.recyclerview.widget.RecyclerView.ViewHolder(v)

    private fun hideNextPanel() {
        val p = nextPanel ?: return
        nextPanel = null; nextRv = null; nextBtns = null
        p.animate().translationY(p.height.toFloat() / 3).alpha(0f).setDuration(150).withEndAction { (p.parent as? android.view.ViewGroup)?.removeView(p) }.start()
    }

    private fun thumbOf(uri: String): String? = com.kino.app.data.Repo.bare(uri).takeIf { it.startsWith("youtube:") }
        ?.let { "https://i.ytimg.com/vi/${it.removePrefix("youtube:")}/mqdefault.jpg" }

    private fun navNext() {
        val s = svc ?: return
        // YouTube без очереди (например, открыли из истории) — ⏭ открывает «Дальше»: похожие ролики на выбор
        if (s.index >= s.items.lastIndex && ytFeed()) { showNextPanel(null); return }
        if (s.index < s.items.lastIndex) s.next() else if (!navEpisode(true)) info("Это последняя серия")
    }

    private fun navPrev() {
        val s = svc ?: return
        if (s.index > 0) s.prev() else if (!navEpisode(false)) s.seekTo(0)
    }

    /** true — серия со страницы сайта переключается. */
    private fun navEpisode(forward: Boolean): Boolean {
        val d = epDriver ?: run { android.util.Log.i("KinoEp", "nav: браузера серий нет"); return false }
        val ep = (if (forward) d.next() else d.prev()) ?: run { android.util.Log.i("KinoEp", "nav: нет ${if (forward) "следующей" else "предыдущей"} (серий ${d.episodes.size})"); return false }
        runOnUiThread { playEpisode(ep) }
        return true
    }

    private fun updateNavButtons() {
        val s = svc ?: return
        val d = epDriver
        findViewById<View>(R.id.prevBtn)?.alpha = if (s.index > 0 || d?.prev() != null) 1f else 0.3f
        findViewById<View>(R.id.nextBtn)?.alpha = if (s.index < s.items.lastIndex || d?.next() != null || ytFeed()) 1f else 0.3f
        // YouTube: заметная кнопка «Дальше ▸» внизу — откуда бы ни открыли ролик (из истории, ссылкой…)
        findViewById<View>(R.id.nextChip)?.visibility = if (ytFeed() && !shortsMode) View.VISIBLE else View.GONE
    }

    /** Кнопка «Серии» в верхней панели — когда на странице нашлись серии. */
    private fun updateEpButton() {
        val btn = epButton ?: return
        val d = epDriver
        // кнопка видна всегда: нажатие ищет серии сразу (автопоиск мог не успеть)
        btn.visibility = View.VISIBLE
        btn.alpha = if (d != null && (d.episodes.isNotEmpty() || d.next() != null)) 1f else 0.6f
        updateNavButtons()
    }

    private var epButton: ImageButton? = null

    /** Тихо прочитать серии со страницы при запуске видео с сайта. */
    /** Список серий уже ищется/найден сам (свежая ссылка могла создать браузер раньше — это не повод не искать). */
    private var epsAuto = false

    private fun autoLoadEpisodes() {
        val s = svc ?: return
        if (!s.referer.startsWith("http") || epsAuto || isFinishing) return
        epsAuto = true
        val d = driver() ?: return
        d.load { eps ->
            if (isFinishing) return@load
            // слабое устройство и серий нет — браузер не держим в памяти (кнопка «Серии» поищет заново)
            if (eps.isEmpty() && d.next() == null && !d.busy && !com.kino.app.data.DeviceTier.strong(this) && epDriver === d) {
                d.release(); epDriver = null; updateEpButton(); return@load
            }
            d.alignActive(epName(s.current()))
            d.nowPlaying(s.current()?.uri)
            updateEpButton()
            offerAfterSeen()
            // запомнить сериал для уведомлений о новых сериях
            val maxNum = eps.mapNotNull { Regex("\\d+").find(it.label)?.value?.toIntOrNull() }.maxOrNull() ?: eps.size
            val base = EpisodeDriver.baseName(s.current()?.name.orEmpty())
            if (eps.size >= 2) com.kino.app.data.NewEpisodes.follow(this, d.page, base, maxNum)
        }
    }

    override fun onAskQuality() = qualityMenu()

    /** Скачать то, что играет (в выбранном качестве). */
    private fun download() {
        val s = svc ?: return
        val it = s.current() ?: return
        // YouTube: качаем со страницы ролика — видео+звук кусками и склейка в один mp4 (до выбранного качества)
        if (com.kino.app.player.YouTube.isYoutube(it.uri)) {
            val hq = s.qualities.getOrNull(s.qualityIdx)?.height?.takeIf { h -> h > 0 } ?: 1080
            com.kino.app.player.DownloadService.start(this, it.uri, it.name, "", ytHeight = minOf(hq, 1080))
            return
        }
        val url = s.streamUrl() ?: return
        val q = s.qualities.getOrNull(s.qualityIdx)?.takeIf { s.qualities.size > 1 }?.label?.substringBefore(" ·")
        com.kino.app.player.DownloadService.start(this, url, it.name + (q?.let { l -> " [$l]" } ?: ""), s.referer)
    }

    /** Передать видео с текущей позиции на другое устройство с Kino (в той же Wi‑Fi сети). */
    private fun handoff() {
        val s = svc ?: return
        info("Ищу устройства с Kino…")
        Thread {
            val list = com.kino.app.data.Sync.discover()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (list.isEmpty()) {
                    MaterialAlertDialogBuilder(this).setTitle("Устройства не найдены")
                        .setMessage("Откройте Kino на втором устройстве (телефон, ТВ, проектор) в той же Wi‑Fi сети и попробуйте снова.")
                        .setPositiveButton("ОК", null).show()
                    return@runOnUiThread
                }
                MaterialAlertDialogBuilder(this).setTitle("Продолжить на…")
                    .setItems(list.map { it.name }.toTypedArray()) { _, w -> sendTo(s, list[w]) }
                    .setNegativeButton("Отмена", null).show()
            }
        }.start()
    }

    private fun sendTo(s: PlaybackService, d: com.kino.app.data.Sync.Device) {
        val pos = s.vlcTime()
        val uris = s.items.map { it.uri }
        val names = s.items.map { it.name }
        val idx = s.index; val ref = s.referer; val tid = s.titleId; val sid = s.sourceId
        val stream = s.streamUrl()
        s.savePos()
        Thread {
            val r = runCatching { com.kino.app.data.Sync.handoff(d, uris, names, idx, ref, tid, sid, pos, stream) }
            runOnUiThread {
                if (r.isSuccess) { s.pause(); info("Продолжается на «${d.name}» с ${fmt(pos)}") }
                else info("Не удалось передать: ${r.exceptionOrNull()?.message ?: "нет связи"}")
            }
        }.start()
    }

    // ---------------- тихое обновление ссылки со страницы сайта ----------------
    // Ссылки на видео у сайтов живут недолго: открыли из «Истории» через час — старая уже не работает.
    // Kino невидимо открывает страницу сайта (под плеером), «нажимает» её плеер, ловит свежую ссылку
    // и продолжает с того же места. Пользователь видит только «Загрузка…».

    private val freshTried = HashSet<String>()
    private var freshUrl: Pair<String, String>? = null   // страница → свежая ссылка (заранее, на мощных)
    private var freshWaiting: ((String?) -> Unit)? = null
    private var freshBusy = false

    /** Достать свежую ссылку со страницы; done(null) — не вышло. */
    private fun fetchFresh(page: String, name: String, done: (String?) -> Unit) {
        freshUrl?.takeIf { it.first == "$page|$name" }?.let { done(it.second); return }
        if (freshBusy) { freshWaiting = done; return }
        freshBusy = true; freshWaiting = done
        val d = driver() ?: run { freshBusy = false; done(null); return }
        // серию по названию driver подберёт сам, когда список серий найдётся (см. EpisodeDriver.start)
        val ep = d.byName(name) ?: EpisodeDriver.Ep(-1, name, true, page)
        d.fetch(ep) { url ->
            freshBusy = false
            if (url != null) freshUrl = "$page|$name" to url
            // страница больше не нужна: останавливаем (иначе её видео играет вторым звуком);
            // слабое устройство — браузер совсем убираем из памяти
            // (если на странице нашлись серии — браузер оставляем, список нужен для переключения)
            if (!com.kino.app.data.DeviceTier.strong(this) && !d.scanning && !epsAuto && d.episodes.isEmpty() && d.next() == null) { d.release(); epDriver = null } else d.stopPage()
            val cb = freshWaiting; freshWaiting = null
            cb?.invoke(url)
        }
    }

    /** Мощное устройство: сразу при открытии видео с сайта готовим свежую ссылку про запас. */
    /** Ссылки, только что полученные со страницы сайта в этом окне. */
    private val siteFresh = HashSet<String>()

    private fun prefetchFresh() {
        val s = svc ?: return
        val page = s.referer.takeIf { it.startsWith("http") } ?: return
        val it = s.current() ?: return
        if (com.kino.app.player.YouTube.isYoutube(it.uri) || !it.uri.startsWith("http")) return
        if (!com.kino.app.data.DeviceTier.strong(this)) return
        if (it.uri in siteFresh) return   // ссылку только что взяли с сайта — она свежая
        handler.postDelayed({ if (!isFinishing && svc?.current()?.uri == it.uri && (svc?.vlcTime() ?: 0) < 3000) fetchFresh(page, epName(it)) {} }, 1500)
    }

    override fun onNeedFreshLink(): Boolean {
        val s = svc ?: return false
        val page = s.referer.takeIf { it.startsWith("http") } ?: return false
        val cur = s.current() ?: return false
        if (!freshTried.add(cur.uri)) return false   // эту ссылку уже обновляли — дальше честная ошибка/сайт
        val pos = com.kino.app.data.Repo.savedPosition(cur.uri, cur.name, page)
            ?.takeIf { p -> !p.watched && p.position > 5000 }?.position ?: 0L
        buffering(true)
        fetchFresh(page, epName(cur)) { url ->
            if (isFinishing) return@fetchFresh
            if (svc?.current()?.uri != cur.uri) { buffering(false); return@fetchFresh } // уже включили другую серию
            if (url == null || url == cur.uri) {
                // раньше тут сам открывался сайт — при медленном интернете это выкидывало из фильма
                com.kino.app.Trail.add("плеер", "сайт не дал свежую ссылку")
                onNetError("Сайт не ответил: интернет медленный или видео сейчас недоступно. Место просмотра сохранено.", pos)
                return@fetchFresh
            }
            freshTried.add(url); siteFresh += url
            com.kino.app.data.Repo.touchRecent(url, cur.name, page); noteSiteMeta(url)
            s.setPlaylist(listOf(PlaybackService.Item(url, cur.name)), 0, page, s.titleId, s.sourceId, startAtMs = pos)
        }
        return true
    }

    // ---------- ролик, который YouTube не отдаёт нашему плееру: играет плеер YouTube, кнопки и пульт — наши ----------
    private var embed: com.kino.app.player.YtPlayer? = null

    /** ролик, на котором плеер YouTube уже один раз закрылся сам */
    private var goneId: String? = null

    override fun onNeedYtSite(url: String, startMs: Long) { if (!isFinishing) startEmbed(url, startMs / 1000) }

    private fun showEmbed(e: com.kino.app.player.YtPlayer) {
        stopEmbed(); embed = e
        val parent = videoLayout.parent as android.view.ViewGroup
        parent.addView(e.view, parent.indexOfChild(videoLayout) + 1, android.view.ViewGroup.LayoutParams(-1, -1))
    }

    private fun embedTick(e: com.kino.app.player.YtPlayer) {
        syncPlayState()
        buffering(e.state == 3 || e.state == -1)
        if (e.lenMs > 0) { totalTime.text = fmt(e.lenMs); seek.isEnabled = true }
        if (!userSeeking && keySeek < 0) {
            curTime.text = fmt(e.timeMs)
            if (e.lenMs > 0) seek.progress = (e.timeMs * 1000 / e.lenMs).toInt()
        }
    }

    private fun embedEnded() {
        val s = svc ?: com.kino.app.player.PlaybackService.instance   // в фоне экран отвязан — очередь у службы
        if (s != null && s.index < s.items.lastIndex) s.playIndex(s.index + 1) else onYoutubeEnded()
    }

    /** у ролика только поток HLS — играет ExoPlayer, не вышло — плеер YouTube */
    override fun onYtHls(play: (com.kino.app.player.YtHls) -> Unit): Boolean {
        hideSplash()
        val e = embed as? com.kino.app.player.YtHls ?: com.kino.app.player.YtHls(this).also { showEmbed(it) }
        e.cb = object : com.kino.app.player.YtEmbed.Callback {
            override fun onTick() = embedTick(e)
            override fun onEnded() = embedEnded()
            override fun onFailed(code: Int) {
                val at = e.timeMs / 1000; val url = svc?.current()?.uri
                stopEmbed()
                if (!isFinishing && !isDestroyed && url != null) startEmbed(url, at)
            }
        }
        play(e)
        svc?.attachExt(e)
        setControls(true)
        return true
    }

    private fun startEmbed(url: String, startSec: Long) {
        val id = com.kino.app.player.YouTube.videoId(url) ?: run { onNeedWeb(url, true); return }
        buffering(true); hideSplash()
        val e = embed as? com.kino.app.player.YtEmbed ?: com.kino.app.player.YtEmbed(this).also { showEmbed(it) }
        e.cb = object : com.kino.app.player.YtEmbed.Callback {
            override fun onTick() = embedTick(e)
            override fun onEnded() = embedEnded()
            override fun onFailed(code: Int) {
                if (code == com.kino.app.player.YtEmbed.GONE) {
                    // сайт YouTube ещё тяжелее плеера — туда не уходим: одна новая попытка с того же места, потом честная ошибка
                    val at = e.timeMs / 1000
                    stopEmbed()
                    if (isFinishing || isDestroyed) return
                    if (goneId != id) { goneId = id; startEmbed(url, at) }
                    else { buffering(false); onError(com.kino.app.player.YtEmbed.GONE_TEXT) }
                    return
                }
                // не уходим с экрана сами: говорим причину, дальше решает зритель
                stopEmbed(); buffering(false)
                YtRefused.show(this@PlayerActivity, url, code, retry = { startEmbed(url, startSec) }, login = { loginFor = url; loginAt = startSec }) { finish() }
            }
        }
        e.load(id, startSec); svc?.rate?.let { if (it != 1f) e.setRate(it) }
        svc?.attachExt(e)   // наушники, шторка, экран блокировки, история — через плеер YouTube
        setControls(true)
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
            e is com.kino.app.player.YtHls -> info("У этого ролика только одно качество" + if (e.height > 0) " (${e.height}p)" else "")
            else -> info(EMBED_QUALITY)
        }
    }
    private fun embedQualityLabel() = embed?.height?.takeIf { it > 0 }?.let { "${it}p" } ?: "Авто"
    private val EMBED_QUALITY = "Этот ролик идёт через плеер YouTube: качество он выбирает сам по скорости интернета — выбрать вручную YouTube не даёт"
    private fun seekToMs(ms: Long) { embed?.seekTo(ms) ?: svc?.seekTo(ms) }

    override fun onNeedWeb(url: String, stay: Boolean) {
        val ref = svc?.referer.orEmpty()
        // уходим на сайт: сначала отвязаться — иначе close() позовёт onClosed, и плеер начнёт следующую серию (ANR на ТВ)
        svc?.let { s -> if (s.listener === this) s.listener = null; s.close() }
        startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", url).putExtra("referer", ref).putExtra("stay", stay))
        finish()
    }

    private fun syncPlayState() {
        playBtn.setImageResource(if ((embed?.playing ?: mp?.isPlaying) == true) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun buffering(on: Boolean) {
        findViewById<View>(R.id.buffering).visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun togglePlay() { embed?.let { it.toggle(); syncPlayState() } ?: svc?.toggle(); setControls(true) }

    private fun seekBy(ms: Long) {
        val s = svc ?: return
        if (duration <= 0) return
        val t = ((embed?.timeMs ?: s.vlcTime()) + ms).coerceIn(0, duration - 1000)
        noteSeek(t)
        seekToMs(t)
        info((if (ms > 0) "+" else "−") + "${abs(ms) / 1000} с  (${fmt(t)})")
    }

    // ---------------- интерфейс ----------------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupUi() {
        videoLayout = findViewById(R.id.videoLayout)
        controls = findViewById(R.id.controls)
        playBtn = findViewById(R.id.playBtn)
        seek = findViewById(R.id.seek)
        curTime = findViewById(R.id.curTime)
        totalTime = findViewById(R.id.totalTime)
        centerInfo = findViewById(R.id.centerInfo)
        findViewById<View>(R.id.root).post { placeBars() }
        // «Пропустить заставку»
        skipChip = android.widget.TextView(this).apply {
            text = "⏭  Пропустить заставку"; setTextColor(android.graphics.Color.BLACK); textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            val d = resources.displayMetrics.density
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            background = chipFill; id = View.generateViewId(); nextFocusDownId = R.id.seek; alpha = 0f
            isFocusable = true; isClickable = true; visibility = View.GONE
            setOnFocusChangeListener { _, on -> chipFill.focused = on; scaleX = if (on) 1.06f else 1f; scaleY = scaleX }
            setOnClickListener { skipNow() }
        }
        findViewById<FrameLayout>(R.id.root).addView(skipChip, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.END or android.view.Gravity.BOTTOM).apply {
            val d = resources.displayMetrics.density; rightMargin = (24 * d).toInt(); bottomMargin = (110 * d).toInt()
        })
        unlockBtn = findViewById(R.id.unlockBtn)

        findViewById<View>(R.id.backBtn).setOnClickListener { if (!goMini()) finish() }
        playBtn.setOnClickListener { togglePlay() }
        findViewById<View>(R.id.prevBtn).setOnClickListener { navPrev() }
        findViewById<View>(R.id.nextBtn).setOnClickListener { navNext() }
        findViewById<View>(R.id.nextChip).setOnClickListener { showNextPanel(null) }
        findViewById<View>(R.id.audioBtn).apply { setOnClickListener { audioMenu() }; visibility = View.GONE }
        findViewById<View>(R.id.subsBtn).apply { setOnClickListener { subsMenu() }; visibility = View.GONE }
        findViewById<View>(R.id.moreBtn).setOnClickListener { moreMenu(it) }
        // кнопка «Серии» (появляется, если на странице сайта нашлись серии)
        findViewById<View>(R.id.moreBtn).let { more ->
            val bar = more.parent as android.view.ViewGroup
            epButton = ImageButton(this, null, 0, R.style.CtrlBtn).apply {
                setImageResource(R.drawable.ic_list); contentDescription = "Серии"; visibility = View.VISIBLE; alpha = 0.6f
                setOnClickListener { episodesMenu() }
            }
            bar.addView(epButton, bar.indexOfChild(more), android.widget.LinearLayout.LayoutParams(more.layoutParams as android.widget.LinearLayout.LayoutParams))
        }
        // запись отметки: рядом с поворотом, в одно нажатие и с пульта
        findViewById<View>(R.id.rotateBtn).let { rot ->
            val bar = rot.parent as android.view.ViewGroup
            recBtn = ImageButton(this, null, 0, R.style.CtrlBtn).apply {
                id = View.generateViewId(); nextFocusUpId = R.id.seek; imageTintList = null; visibility = View.GONE
                setOnClickListener { markPart(); scheduleHide() }
            }
            bar.addView(recBtn, bar.indexOfChild(rot) + 1, android.widget.LinearLayout.LayoutParams(rot.layoutParams as android.widget.LinearLayout.LayoutParams))
        }
        findViewById<View>(R.id.downloadBtn).setOnClickListener { download() }
        findViewById<TextView>(R.id.speedBtn).setOnClickListener { speedMenu() }
        findViewById<TextView>(R.id.qualityBtn).setOnClickListener { qualityMenu() }
        findViewById<TextView>(R.id.aspectBtn).apply {
            text = scales[scaleIdx].second
            setOnClickListener {
                scaleIdx = (scaleIdx + 1) % scales.size
                mp?.setVideoScale(scales[scaleIdx].first)
                text = scales[scaleIdx].second; info(scales[scaleIdx].second)
                prefs().edit().putInt("scale", scaleIdx).apply()
                scheduleHide()
            }
        }
        findViewById<View>(R.id.rotateBtn).setOnClickListener {
            if (fromWatch) { goMini(); return@setOnClickListener }
            requestedOrientation = if (requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT)
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        findViewById<View>(R.id.lockBtn).setOnClickListener { setLocked(true) }
        unlockBtn.setOnClickListener { setLocked(false) }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser && duration > 0) {
                    curTime.text = fmt(p * duration / 1000)
                    // пульт/клавиатура: нажатия копим и перематываем один раз, когда перестали жать
                    if (!userSeeking) { keySeek = p * duration / 1000; handler.removeCallbacks(doKeySeek); handler.postDelayed(doKeySeek, 450) }
                    scheduleHide()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true; handler.removeCallbacks(hideControls) }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                if (duration > 0) { noteSeek(sb.progress * duration / 1000); seekToMs(sb.progress * duration / 1000) }
                scheduleHide()
            }
        })
        setupGestures()
    }

    private fun setControls(show: Boolean) {
        if (shortsMode && show) { setControls(false); return } // в Shorts своя раскладка поверх видео
        if (show && inPip()) { setControls(false); return } // в маленьком окне кнопки рисует сам Android
        if (locked) { controls.visibility = View.GONE; return }
        val wasHidden = !controlsVisible || controls.visibility != View.VISIBLE
        controlsVisible = show
        controls.visibility = if (show) View.VISIBLE else View.GONE
        drawChip()
        if (show) {
            drawRec(); scheduleHide()
            // ТВ: при появлении панели фокус всегда на строке перемотки — «ОК» не нажмёт случайно «Назад»
            if (isTv()) { if (wasHidden || currentFocus == null || currentFocus === videoLayout) seek.requestFocus() }
            else if (currentFocus == null || currentFocus === videoLayout) playBtn.requestFocus()
        }
        else hideSystemUi()
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideControls)
        // после заставки картинки нет, пока не нажмут «Играть»: без кнопок был бы просто чёрный экран
        if (svc?.isParked == true) return
        handler.postDelayed(hideControls, 4000)
    }

    private fun setLocked(l: Boolean) {
        locked = l
        if (l) {
            controls.visibility = View.GONE; controlsVisible = false; drawChip()
            unlockBtn.visibility = View.VISIBLE
            handler.postDelayed({ unlockBtn.visibility = View.GONE }, 2500)
            info("Экран заблокирован")
        } else { unlockBtn.visibility = View.GONE; setControls(true) }
    }

    private fun info(text: String) {
        centerInfo.text = text
        centerInfo.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, 1200)
    }

    // ---------------- жесты ----------------

    private enum class Drag { NONE, SEEK, VOLUME, BRIGHTNESS }

    // регуляторы на экране: толщина, высота, отступ и положение — в настройках
    private val briBar by lazy { SideBar(this, "☀", 0xFFFFE082.toInt(), 0xFFFF8F00.toInt()) }
    private val volBar by lazy { SideBar(this, "🔊", 0xFF80D8FF.toInt(), 0xFF7C4DFF.toInt()) }

    private fun placeBars() {
        val root = findViewById<FrameLayout>(R.id.root) ?: return
        val swap = GestureCfg.swap(this)
        briBar.place(root, left = !swap)
        volBar.place(root, left = swap)
    }

    /** Яркость изменили в шторке/настройках — снимаем свою, экран снова следует общей яркости. */
    private val brightObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (window.attributes.screenBrightness >= 0) window.attributes = window.attributes.apply { screenBrightness = -1f }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        runCatching {
            contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, brightObserver)
            contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE), false, brightObserver)
        }
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        var drag = Drag.NONE
        var startX = 0f; var startY = 0f
        var startVol = 0; var startBright = 0.5f; var startTime = 0L; var target = 0L

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (shortsMode && !locked) { togglePlay(); return true } // Shorts: нажатие — пауза, как в YouTube
                if (locked) { unlockBtn.visibility = View.VISIBLE; handler.postDelayed({ unlockBtn.visibility = View.GONE }, 2500) }
                else setControls(!controlsVisible)
                return true
            }
            // смахнуть вниз по середине — свернуть в мини-плеер (как в YouTube)
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val x = e1?.x ?: return false
                val w = videoLayout.width
                if (shortsMode && !locked && kotlin.math.abs(vy) > 1200 && kotlin.math.abs(vy) > 1.5f * kotlin.math.abs(vx)) { shortsGo(if (vy < 0) 1 else -1); return true }
                if (!locked && vy > 2200 && kotlin.math.abs(vy) > 2 * kotlin.math.abs(vx) && x > w / 3f && x < w * 2 / 3f) return goMini()
                return false
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val w = videoLayout.width
                when {
                    e.x < w / 3f -> seekBy(-10_000)
                    e.x > w * 2 / 3f -> seekBy(10_000)
                    else -> togglePlay()
                }
                return true
            }
        })

        findViewById<View>(R.id.gestures).setOnTouchListener { v, e ->
            detector.onTouchEvent(e)
            if (locked) return@setOnTouchListener true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    drag = Drag.NONE; startX = e.x; startY = e.y
                    startVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    startBright = window.attributes.screenBrightness.takeIf { it >= 0 }
                        ?: (runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f))
                    startTime = embed?.timeMs ?: svc?.vlcTime() ?: 0   // не mp.time: при смене потока он вешал экран
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - startX; val dy = startY - e.y
                    if (drag == Drag.NONE && (abs(dx) > 40 || abs(dy) > 40)) {
                        drag = when {
                            abs(dx) > abs(dy) -> if (duration > 0) Drag.SEEK else Drag.NONE
                            !GestureCfg.on(this@PlayerActivity) -> Drag.NONE
                            // яркость и громкость жестом — только когда видна панель (кнопки и шторка — всегда)
                            !controlsVisible -> Drag.NONE
                            // зона у каждого края — из настроек; середина экрана для яркости/громкости не реагирует
                            startX < v.width * GestureCfg.zone(this@PlayerActivity) / 100f ->
                                if (GestureCfg.swap(this@PlayerActivity)) Drag.VOLUME else Drag.BRIGHTNESS
                            startX > v.width * (1 - GestureCfg.zone(this@PlayerActivity) / 100f) ->
                                if (GestureCfg.swap(this@PlayerActivity)) Drag.BRIGHTNESS else Drag.VOLUME
                            else -> Drag.NONE
                        }
                    }
                    when (drag) {
                        Drag.SEEK -> {
                            val delta = (dx / v.width * 120_000).toLong()
                            target = (startTime + delta).coerceIn(0, duration)
                            info((if (delta >= 0) "+" else "−") + fmt(abs(delta)) + "\n" + fmt(target))
                        }
                        Drag.VOLUME -> {
                            val vol = (startVol + dy / v.height * maxVol * 1.5f).toInt().coerceIn(0, maxVol)
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)   // общая громкость телефона
                            volBar.level = vol.toFloat() / maxVol; volBar.flash(); scheduleHide()
                        }
                        Drag.BRIGHTNESS -> {
                            val b = (startBright + dy / v.height * 1.5f).coerceIn(0.01f, 1f)
                            window.attributes = window.attributes.apply { screenBrightness = b }
                            briBar.level = b; briBar.flash(); scheduleHide()
                        }
                        Drag.NONE -> {}
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // YouTube: свайп вверх по середине экрана — следующее видео, вниз — предыдущее
                    if (drag == Drag.NONE && e.actionMasked == MotionEvent.ACTION_UP && ytFeed()) {
                        val dx = e.x - startX; val dy = startY - e.y
                        if (dy > v.height * 0.18f && abs(dy) > abs(dx) * 1.5f) showNextPanel(null)
                    }
                    if (drag == Drag.SEEK) { noteSeek(target); svc?.seekTo(target) }
                    drag = Drag.NONE
                }
            }
            true
        }
    }

    // ---------------- пульт / клавиатура ----------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // открыта панель настроек: «Назад» закрывает её, стрелки и ОК — для пунктов, а не для видео
        if (sheet != null) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_UP) hideSheet(); return true
            }
            super.dispatchKeyEvent(event); return true
        }
        // панель «Дальше» открыта: стрелки и ОК — для карточек; фокуса там нет — ставим его, видео не трогаем
        if (nextPanel != null && event.keyCode in intArrayOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_DOWN) && !inPanel(currentFocus)) {
            if (event.action == KeyEvent.ACTION_DOWN) focusPanel()
            return true
        }
        // со строки кнопок вверх — к карточкам (если они есть), а не закрытие
        if (nextPanel != null && event.keyCode == KeyEvent.KEYCODE_DPAD_UP && inBtns(currentFocus) && (nextRv?.childCount ?: 0) > 0)
            return super.dispatchKeyEvent(event)
        if (nextPanel != null && event.action == KeyEvent.ACTION_UP &&
            (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_DPAD_UP)) { hideNextPanel(); return true }
        if (nextPanel != null && (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_DPAD_UP)) return true
        if (nextPanel == null && nextEpKey(event)) return true
        // кнопки наушников/колонки — та же логика, что и в фоне (1/2/3 нажатия)
        if (com.kino.app.player.MediaKeys.isMedia(event.keyCode)) {
            svc?.keys?.handle(event)?.let { if (it) return true }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // громкость кнопками — всегда, даже с замочком (это обычная громкость телефона)
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)
            return super.onKeyDown(keyCode, event)
        if (nextPanel != null) return super.onKeyDown(keyCode, event) // не перематывать, пока выбираем ролик
        if (sheet != null) return true // открыта панель настроек
        // Shorts на ТВ: «вверх/вниз» — листать ленту (как в YouTube для ТВ)
        if (shortsMode && !locked && !controlsVisible && (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_UP)) {
            shortsGo(if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1); return true
        }
        if (locked && keyCode != KeyEvent.KEYCODE_BACK) {
            unlockBtn.visibility = View.VISIBLE; unlockBtn.requestFocus(); return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> { togglePlay(); return true }
            // удержание ◀/▶ на пульте — перемотка ускоряется: 10 с → 30 с → 60 с
            KeyEvent.KEYCODE_DPAD_LEFT -> if (!controlsVisible) { seekBy(-holdStep(event)); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (!controlsVisible) { seekBy(holdStep(event)); return true }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { navNext(); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { navPrev(); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                // панель скрыта — пауза/продолжить и показать панель; на строке перемотки «ОК» — тоже пауза
                if (!controlsVisible && skipNow()) return true
                else if (!controlsVisible) { togglePlay(); setControls(true); return true }
                else if (currentFocus === seek) { togglePlay(); scheduleHide(); return true }
            // YouTube: ▼ — следующее видео, ▲ — предыдущее (как лента в приложении YouTube)
            // YouTube: ▼ — панель «Дальше» (очередь и похожие), выбираете сами
            // как YouTube на ТВ: ▼ — сначала панель с кнопками; ▼ с нижнего ряда кнопок — «Дальше» (очередь и похожие)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (!controlsVisible) { setControls(true); return true }
                else if (ytFeed() && currentFocus.let { f -> f == null || f.focusSearch(View.FOCUS_DOWN).let { n -> n == null || n === f || !n.isShown } }) { showNextPanel(null); return true }
            KeyEvent.KEYCODE_DPAD_UP -> if (!controlsVisible) { setControls(true); return true }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO ->
                if (!controlsVisible) { setControls(true); return true }
            KeyEvent.KEYCODE_BACK -> if (isTv() && !controlsVisible && closeNextEp()) return true
                else if (controlsVisible && isTv()) { setControls(false); return true }
        }
        if (controlsVisible) scheduleHide()
        return super.onKeyDown(keyCode, event)
    }

    private fun isTv() = com.kino.app.ui.isTv(this)

    private fun holdStep(e: KeyEvent): Long = when {
        e.repeatCount < 6 -> 10_000L
        e.repeatCount < 20 -> 30_000L
        else -> 60_000L
    }

    // ---------------- меню ----------------

    private fun qualityMenu() {
        val s = svc ?: return
        if (embed != null) { embedQuality(); return }
        if (s.qualities.size < 2) {
            val page = s.referer.takeIf { it.startsWith("http") }
            val cur = s.current()
            if (page != null && cur != null && !com.kino.app.player.YouTube.isYoutube(cur.uri)) {
                // по ссылке из истории часто сохранён один вариант — со страницы сайта приходит полный список качеств
                info("Ищу другие качества на сайте…")
                val pos = s.vlcTime()
                freshUrl = null
                fetchFresh(page, epName(cur)) { url ->
                    if (isFinishing) return@fetchFresh
                    if (url == null || url == cur.uri) { info("Сайт отдаёт только это качество"); return@fetchFresh }
                    freshTried.add(url)
                    com.kino.app.data.Repo.touchRecent(url, cur.name, page); noteSiteMeta(url)
                    s.setPlaylist(listOf(PlaybackService.Item(url, cur.name)), 0, page, s.titleId, s.sourceId, startAtMs = pos)
                    handler.postDelayed({ if ((svc?.qualities?.size ?: 0) > 1) qualityMenu() else info("Сайт отдаёт только это качество") }, 4000)
                }
            } else MaterialAlertDialogBuilder(this).setTitle("Качество")
                .setMessage("Источник отдаёт это видео в одном качестве" +
                    (s.qualities.firstOrNull()?.label?.let { " ($it)" } ?: "") + ". Выбрать другое нельзя.")
                .setPositiveButton("ОК", null).show()
            return
        }
        YtSheet.choice(this, "Качество", s.qualities.map { it.label }, s.qualityIdx) { w ->
            s.setQuality(w); info(s.qualities[w].label.substringBefore(" ·"))
        }
    }

    // ---------------- озвучка и субтитры ----------------

    private fun realAudio() = svc?.tracks?.audio.orEmpty()
    private fun realSpu() = svc?.tracks?.spu.orEmpty()
    /** Субтитры сайта, которые уже подключены к видео (дальше они — обычная дорожка). */
    private val addedSubs = HashSet<String>()
    private fun siteSubs() = epDriver?.subs?.filterKeys { it !in addedSubs }.orEmpty()

    /** Кнопки появляются, только если есть из чего выбирать: дорожки в видео или варианты на сайте. */
    private fun updateTrackButtons() {
        val voices = epDriver?.voices.orEmpty()
        findViewById<View>(R.id.audioBtn)?.visibility = if (realAudio().size > 1 || voices.size > 1) View.VISIBLE else View.GONE
        findViewById<View>(R.id.subsBtn)?.visibility = if (realSpu().isNotEmpty() || siteSubs().isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun audioMenu() {
        val s = svc ?: return
        val tracks = realAudio().takeIf { it.size > 1 }.orEmpty()
        val voices = epDriver?.voices.orEmpty().takeIf { it.size > 1 }.orEmpty()
        if (tracks.isEmpty() && voices.isEmpty()) { info("Выбрать нечего"); return }
        val names = tracks.map { "🔊 " + it.name } + voices.map { "🎙 " + it.label }
        val cur = tracks.indexOfFirst { it.id == s.tracks.audioId }.takeIf { it >= 0 }
            ?: voices.indexOfFirst { it.active }.takeIf { it >= 0 }?.plus(tracks.size) ?: -1
        YtSheet.choice(this, if (voices.isNotEmpty()) "Озвучка" else "Аудиодорожка", names, cur,
            YtSheet.Item(R.drawable.ic_history, "Задержка звука") { delayDialog(audio = true) }) { w ->
            if (w < tracks.size) s.pickAudio(tracks[w].id) else pickVoice(voices[w - tracks.size])
        }
    }

    /** Озвучка на сайте: переключаем её на странице и продолжаем с той же секунды. */
    private fun pickVoice(v: EpisodeDriver.Voice) {
        val s = svc ?: return
        val d = epDriver ?: return
        if (d.busy) { info("Подождите, сайт ещё отвечает…"); return }
        val pos = s.vlcTime().coerceAtLeast(0)
        val name = s.current()?.name.orEmpty()
        info("Озвучка «${v.label}»…")
        d.pickVoice(v) { url ->
            if (isFinishing) return@pickVoice
            if (url == null) { info("Сайт не отдал видео с этой озвучкой"); updateTrackButtons(); return@pickVoice }
            com.kino.app.data.Repo.touchRecent(url, name, d.page); noteSiteMeta(url)
            addedSubs.clear()
            s.setPlaylist(listOf(PlaybackService.Item(url, name)), 0, d.page, s.titleId, s.sourceId, pos)
            info("🎙 ${v.label}")
            updateTrackButtons()
        }
    }

    private fun subsMenu() {
        val s = svc ?: return
        val tracks = realSpu()
        val site = siteSubs().entries.toList()
        val names = mutableListOf("Выключить") + tracks.map { it.name } + site.map { "🌐 " + it.value }
        val cur = if (s.tracks.spuId < 0) 0 else tracks.indexOfFirst { it.id == s.tracks.spuId } + 1
        YtSheet.choice(this, "Субтитры", names, cur,
            YtSheet.Item(R.drawable.ic_history, "Задержка субтитров") { delayDialog(audio = false) }) { w ->
                when {
                    w == 0 -> s.pickSpu(-1)
                    w <= tracks.size -> s.pickSpu(tracks[w - 1].id)
                    else -> loadSiteSub(site[w - 1 - tracks.size].key, site[w - 1 - tracks.size].value)
                }
            }
    }

    /** Субтитры из интернета: фильм → язык и файл. */
    private fun findSubs(q: com.kino.app.data.SubSearch.Query) {
        info("Ищу «${q.title}»…")
        Thread {
            val r = runCatching { com.kino.app.data.SubSearch.films(q.title, q.episode > 0) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val l = r.getOrNull() ?: run { info("Нет связи с базой субтитров"); return@runOnUiThread }
                if (l.isEmpty()) { askSubTitle(q, "Фильм не нашёлся"); return@runOnUiThread }
                YtSheet.choice(this, "Какой это фильм?", l.map { f -> (if (f.series) "📺 " else "🎬 ") + f.name + if (f.year.isBlank()) "" else " (${f.year})" }, -1,
                    YtSheet.Item(R.drawable.ic_globe, "Другое название…") { askSubTitle(q, "Название фильма") }) { w ->
                    if (l[w].series && q.episode == 0) askSubTitle(q, "Допишите сезон и серию, например: ${q.title} s1e3") else listSubs(l[w], q)
                }
            }
        }.start()
    }

    private fun askSubTitle(q: com.kino.app.data.SubSearch.Query, title: String) {
        val e = android.widget.EditText(this).apply { setSingleLine(); setText(q.title + if (q.episode > 0) " s${q.season}e${q.episode}" else ""); setSelection(text.length) }
        MaterialAlertDialogBuilder(this).setTitle(title).setView(e)
            .setPositiveButton("Найти") { _, _ -> e.text.toString().trim().takeIf { t -> t.isNotEmpty() }?.let { t -> findSubs(com.kino.app.data.SubSearch.query(t)) } }
            .setNegativeButton("Отмена", null).show()
    }

    private fun listSubs(f: com.kino.app.data.SubSearch.Film, q: com.kino.app.data.SubSearch.Query) {
        info("Ищу субтитры…")
        Thread {
            val r = runCatching { com.kino.app.data.SubSearch.subs(f, q.season, q.episode) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val l = r.getOrNull()?.take(60) ?: run { info("Нет связи с базой субтитров"); return@runOnUiThread }
                if (l.isEmpty()) { info("Субтитров к «${f.name}» нет"); return@runOnUiThread }
                YtSheet.choice(this, f.name + if (f.series) " · сезон ${q.season}, серия ${q.episode}" else "", l.map { x -> com.kino.app.data.SubSearch.langName(x.lang) + " · " + x.file.take(70) }, -1) { w ->
                    loadSiteSub(l[w].url, com.kino.app.data.SubSearch.langName(l[w].lang), web = true)
                }
            }
        }.start()
    }

    /** Скачать субтитры с сайта (с его адресом и браузером, как просит сайт) и подключить к видео. */
    private fun loadSiteSub(url: String, label: String, web: Boolean = false) {
        val ref = if (web) "" else svc?.referer.orEmpty()
        info("Загружаю субтитры…")
        Thread {
            val r = runCatching {
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", Play.currentUa)
                if (ref.startsWith("http")) {
                    c.setRequestProperty("Referer", ref)
                    c.setRequestProperty("Origin", Uri.parse(ref).let { "${it.scheme}://${it.host}" })
                }
                android.webkit.CookieManager.getInstance().getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
                val bytes = c.inputStream.use { it.readBytes() }
                if (bytes.isEmpty()) error("пусто")
                val ext = com.kino.app.data.Formats.ext(Uri.parse(url).lastPathSegment ?: "").ifBlank { if (web) "srt" else "vtt" }
                File(cacheDir, "subs/site_${url.hashCode().toUInt()}.$ext").apply { parentFile?.mkdirs(); writeBytes(bytes) }
            }
            runOnUiThread {
                val f = r.getOrNull()
                if (f == null) { info("Не удалось загрузить субтитры"); return@runOnUiThread }
                if (mp?.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(f), true) == true) {
                    addedSubs += url
                    info("Субтитры: ${label.substringBefore(" · ")}")
                } else info("Плеер не принял субтитры")
                handler.postDelayed({ svc?.refreshTracks(); updateTrackButtons() }, 800)
            }
        }.start()
    }

    private fun delayDialog(audio: Boolean) {
        val p = mp ?: return
        val steps = listOf(-2000, -1000, -500, -250, -100, 0, 100, 250, 500, 1000, 2000)
        val cur = ((if (audio) p.audioDelay else p.spuDelay) / 1000).toInt()
        YtSheet.choice(this, (if (audio) "Задержка звука" else "Задержка субтитров") + ": $cur мс",
            steps.map { if (it == 0) "Сбросить" else (if (it > 0) "+$it мс" else "$it мс") }, -1) { w ->
            val v = if (steps[w] == 0) 0L else (cur + steps[w]) * 1000L
            if (audio) p.setAudioDelay(v) else p.setSpuDelay(v)
            info("${v / 1000} мс")
        }
    }

    private fun speedMenu() {
        val s = svc ?: return
        val speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)
        YtSheet.choice(this, "Скорость", speeds.map { if (it == 1f) "Обычная" else "${it}×" }, speeds.indexOf(s.rate)) { w ->
            s.setSpeed(speeds[w]); embed?.setRate(speeds[w]); findViewById<TextView>(R.id.speedBtn).text = "${speeds[w]}×"
        }
    }

    // ---------------- меню «⋮»: красивая панель справа ----------------

    private var sheet: android.view.View? = null

    private class MItem(val icon: Int, val title: String, val value: String? = null, val toggle: Boolean? = null, val act: () -> Unit)

    // ---------------- ТВ: заставка ролика YouTube, пока грузится (как YouTube на ТВ) ----------------
    private var splash: FrameLayout? = null
    private var splashUri: String? = null

    private fun showSplash(uri: String, name: String) {
        if (uri == splashUri) return
        splashUri = uri
        val s = svc ?: return
        if (s.mp.isPlaying && s.vlcTime() > 0) return   // уже играет (вернулись в плеер)
        val d = resources.displayMetrics.density
        val root = findViewById<FrameLayout>(android.R.id.content)
        splash?.let { root.removeView(it) }
        val f = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK); isClickable = true }
        val img = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
        f.addView(img, FrameLayout.LayoutParams(-1, -1))
        com.kino.app.player.YouTube.videoId(uri)?.let { id ->
            ImageLoader.loadBitmap("https://i.ytimg.com/vi/$id/maxresdefault.jpg") { b ->
                if (b != null && b.width > 200) img.setImageBitmap(b)
                else ImageLoader.load(img, "https://i.ytimg.com/vi/$id/hqdefault.jpg")
            }
        }
        f.addView(View(this).apply { background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xEE000000.toInt(), 0x55000000, 0x33000000)) },
            FrameLayout.LayoutParams(-1, -1))
        f.addView(android.widget.ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt()) },
            FrameLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt(), android.view.Gravity.CENTER))
        f.addView(TextView(this).apply {
            text = name; setTextColor(android.graphics.Color.WHITE); textSize = 26f; maxLines = 2
            typeface = android.graphics.Typeface.DEFAULT_BOLD; ellipsize = android.text.TextUtils.TruncateAt.END
            setShadowLayer(8f, 0f, 2f, 0xCC000000.toInt())
        }, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM).apply { setMargins((48 * d).toInt(), 0, (48 * d).toInt(), (48 * d).toInt()) })
        f.alpha = 0f
        root.addView(f, FrameLayout.LayoutParams(-1, -1))
        f.animate().alpha(1f).setDuration(150).start()
        splash = f
    }

    private fun hideSplash() {
        val f = splash ?: return
        splash = null
        f.animate().alpha(0f).setDuration(350).withEndAction { (f.parent as? android.view.ViewGroup)?.removeView(f) }.start()
    }

    // ---------------- YouTube: кнопки как в приложении YouTube ----------------
    // Телефон — как YouTube на телефоне (вверху: свернуть, название, субтитры, ⚙, ⋮; по центру ⏮ ⏯ ⏭;
    // внизу: «0:05 / 21:36» и полноэкранный режим, шкала, ряд «Нравится · Не нравится · Комментарии · Скачать · Поделиться»).
    // Android TV — как YouTube для ТВ (название вверху слева; внизу шкала со временем и один ряд круглых кнопок:
    // ⏮ ⏯ ⏭ слева, субтитры · 👍 · 👎 · комментарии · ⚙ · ⋮ справа).
    private var ytLayout = false

    private fun ytBtn(icon: Int, desc: String, size: Int = 48, click: (View) -> Unit) =
        ImageButton(this, null, 0, R.style.CtrlBtn).apply {
            setImageResource(icon); contentDescription = desc
            val px = (size * resources.displayMetrics.density).toInt()
            layoutParams = android.widget.LinearLayout.LayoutParams(px, px).apply { marginStart = (4 * resources.displayMetrics.density).toInt() }
            setOnClickListener { YtSheet.press(it); click(it); scheduleHide() }
        }

    // ТВ: 👍 👎 🔖 — с состоянием и анимацией, как на телефоне (YtActions)
    private var tvLike: ImageButton? = null
    private var tvDislike: ImageButton? = null
    private var tvSave: ImageButton? = null
    private var tvActsUri: String? = null

    private fun bindTvActions() {
        val c = svc?.current() ?: return
        if (tvLike == null || c.uri == tvActsUri || !(com.kino.app.player.YouTube.isYoutube(c.uri) || com.kino.app.player.VkVideo.isVk(c.uri))) return
        tvActsUri = c.uri
        val v = com.kino.app.player.YouTube.Vid(c.uri, c.name, "", "", null, 0, 0, 0, "")
        YtActions(this, v).bind(tvLike, tvDislike, tvSave)
        // YtActions ставит свои обработчики — оставляем и автоскрытие панели
        listOf(tvLike, tvDislike, tvSave).forEach { b -> b?.setOnFocusChangeListener { _, f -> if (f) scheduleHide() } }
    }

    private fun ytPill(icon: Int, text: String, click: () -> Unit) = TextView(this, null, 0, R.style.CtrlChip).apply {
        this.text = text
        val d = resources.displayMetrics.density
        setCompoundDrawablesRelativeWithIntrinsicBounds(androidx.core.content.ContextCompat.getDrawable(context, icon)?.mutate()?.apply {
            setBounds(0, 0, (18 * d).toInt(), (18 * d).toInt()) }, null, null, null)
        compoundDrawablePadding = (6 * d).toInt()
        layoutParams = android.widget.LinearLayout.LayoutParams(-2, (36 * d).toInt()).apply { marginEnd = (8 * d).toInt() }
        setOnClickListener { click(); scheduleHide() }
    }

    private fun detach(v: View) { (v.parent as? android.view.ViewGroup)?.removeView(v) }

    /** Настройки ⚙ — как в YouTube: качество, скорость, субтитры, дорожка, масштаб, блокировка, таймер, автопереход. */
    private fun ytSettings() {
        val s = svc ?: return
        // как ⚙ в YouTube: значки, справа серым — текущее значение
        val items = ArrayList<YtSheet.Item>()
        if (embed != null) items += YtSheet.Item(R.drawable.ic_layers, "Качество", embedQualityLabel()) { embedQuality() }
        if (embed == null && s.qualities.isNotEmpty()) items += YtSheet.Item(R.drawable.ic_layers, "Качество",
            s.qualities.getOrNull(s.qualityIdx)?.label?.substringBefore(" ·") ?: "Авто") { qualityMenu() }
        items += YtSheet.Item(R.drawable.ic_speed, "Скорость", if (s.rate == 1f) "Обычная" else "${s.rate}×") { speedMenu() }
        embed?.let { e -> items += YtSheet.Item(R.drawable.ic_subtitles, "Субтитры", if (e.captions) "Вкл." else "Выкл.") { e.setCaptions(!e.captions) } }
        if (embed == null && (realSpu().isNotEmpty() || siteSubs().isNotEmpty())) items += YtSheet.Item(R.drawable.ic_subtitles, "Субтитры",
            if (s.tracks.spuId < 0) "Выкл." else "Вкл.") { subsMenu() }
        if (realAudio().size > 1) items += YtSheet.Item(R.drawable.ic_audiotrack, "Аудиодорожка") { audioMenu() }
        items += YtSheet.Item(R.drawable.ic_rotate, "Повтор видео", if (s.loopOne) "Вкл." else "Выкл.") {
            s.loopOne = !s.loopOne; info(if (s.loopOne) "Видео будет повторяться" else "Повтор выключен") }
        items += YtSheet.Item(R.drawable.ic_history, "Таймер сна", sleepLabel ?: "Выкл.") { sleepMenu() }
        val ap = prefs().getBoolean("yt_autoplay", true)
        items += YtSheet.Item(R.drawable.ic_skip_next, "Автовоспроизведение", if (ap) "Вкл." else "Выкл.") {
            prefs().edit().putBoolean("yt_autoplay", !ap).apply()
            info(if (!ap) "Следующий ролик включится сам" else "Автовоспроизведение выключено")
        }
        if (!isTv()) items += YtSheet.Item(R.drawable.ic_lock, "Заблокировать экран") { setLocked(true) }
        items += YtSheet.Item(R.drawable.ic_settings, "Дополнительные настройки") { moreMenu(window.decorView) }
        YtSheet.menu(this, items)
    }

    /** «Описание» — как в YouTube: название, три цифры (лайки · просмотры · дата), канал с «Подписаться», текст. */
    private fun ytDescription() {
        val u = svc?.current()?.uri ?: return
        val a = this
        val body = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(YtSheet.dp(a, 16f), YtSheet.dp(a, 8f), YtSheet.dp(a, 16f), YtSheet.dp(a, 24f)) }
        val wait = TextView(this).apply { text = "Загружаю…"; setTextColor(0xFFAAAAAA.toInt()); textSize = 15f }
        body.addView(wait)
        val d = YtSheet.show(this, "Описание", body)
        Thread {
            val i = runCatching { com.kino.app.player.YouTube.info(u) }.getOrNull()
            runOnUiThread {
                if (!d.isShowing) return@runOnUiThread
                if (i == null) { wait.text = "Не удалось загрузить описание"; return@runOnUiThread }
                body.removeAllViews()
                fun tv(t: CharSequence, size: Float, color: Int = android.graphics.Color.WHITE, bold: Boolean = false) = TextView(a).apply {
                    text = t; textSize = size; setTextColor(color); if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
                body.addView(tv(i.name, 18f, bold = true))
                // три цифры, как в YouTube
                val stats = android.widget.LinearLayout(a).apply { setPadding(0, YtSheet.dp(a, 16f), 0, YtSheet.dp(a, 16f)) }
                fun stat(big: String, small: String) = android.widget.LinearLayout(a).apply {
                    orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                    addView(tv(big, 18f, bold = true)); addView(tv(small, 12.5f, 0xFFAAAAAA.toInt()))
                }
                val date = i.uploadDate?.offsetDateTime()?.toLocalDate()
                stats.addView(stat(if (i.likeCount >= 0) Num.short(i.likeCount) else "—", "Лайки"), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                stats.addView(stat(if (i.viewCount >= 0) "%,d".format(i.viewCount).replace(',', ' ') else "—", "Просмотры"), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                stats.addView(stat(date?.let { "${it.dayOfMonth} ${listOf("янв.", "февр.", "мар.", "апр.", "мая", "июн.", "июл.", "авг.", "сент.", "окт.", "нояб.", "дек.")[it.monthValue - 1]}" } ?: (i.textualUploadDate ?: "—"),
                    date?.year?.toString() ?: ""), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                body.addView(stats)
                // канал
                val ch = i.uploaderUrl.orEmpty()
                val row = android.widget.LinearLayout(a).apply { gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, YtSheet.dp(a, 16f)) }
                val av = android.widget.ImageView(a).apply { clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
                i.uploaderAvatars?.maxByOrNull { it.height }?.url?.let { ImageLoader.load(av, it) }
                row.addView(av, android.widget.LinearLayout.LayoutParams(YtSheet.dp(a, 40f), YtSheet.dp(a, 40f)).apply { marginEnd = YtSheet.dp(a, 12f) })
                val nameCol = android.widget.LinearLayout(a).apply { orientation = android.widget.LinearLayout.VERTICAL; isFocusable = true
                    setOnClickListener { if (ch.isNotBlank()) runCatching { startActivity(Intent(a, YouTubeActivity::class.java).putExtra("channel", ch)) } } }
                nameCol.addView(tv(i.uploaderName.orEmpty(), 15f, bold = true))
                if (i.uploaderSubscriberCount >= 0) nameCol.addView(tv(Num.short(i.uploaderSubscriberCount) + " подписчиков", 12.5f, 0xFFAAAAAA.toInt()))
                row.addView(nameCol, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                if (ch.isNotBlank()) row.addView(YtSheet.subscribeButton(a, com.kino.app.data.YtStore.subscribed(a, ch)) { b ->
                    ytSubscribe(ch, i.uploaderName.orEmpty(), b.tag as Boolean) })
                body.addView(row)
                val desc = i.description?.content.orEmpty()
                val text: CharSequence = if (i.description?.type?.name == "HTML")
                    androidx.core.text.HtmlCompat.fromHtml(desc, androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT) else desc
                if (text.isNotBlank()) body.addView(android.widget.FrameLayout(a).apply {
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(0x1AFFFFFF); cornerRadius = YtSheet.dp(a, 12f).toFloat() }
                    setPadding(YtSheet.dp(a, 12f), YtSheet.dp(a, 12f), YtSheet.dp(a, 12f), YtSheet.dp(a, 12f))
                    addView(tv(text, 14f).apply { setTextIsSelectable(!isTv()); isFocusable = true })
                })
            }
        }.start()
    }

    /** Подписка: в Kino и, если вошли, в аккаунте YouTube. */
    private fun ytSubscribe(ch: String, name: String, on: Boolean) {
        if (on) com.kino.app.data.YtStore.subscribe(this, com.kino.app.player.YouTube.Chan(ch, name, null))
        else com.kino.app.data.YtStore.unsubscribe(this, ch)
        info(if (on) "Вы подписались на «$name»" else "Подписка отменена")
        if (com.kino.app.player.YtAccount.signedIn()) Thread {
            runCatching {
                val id = com.kino.app.player.YtAccount.channelId(ch) ?: return@runCatching
                if (on) com.kino.app.player.YtAccount.subscribe(id) else com.kino.app.player.YtAccount.unsubscribe(id)
            }
        }.start()
    }

    /** «Сохранить» — как в YouTube: «Смотреть позже», свои плейлисты, плейлисты аккаунта, «+ Новый плейлист». */
    private fun ytSave() {
        val s = svc ?: return
        val cur = s.current() ?: return
        val vid = com.kino.app.player.YouTube.videoId(cur.uri) ?: return
        YtSave.show(this, com.kino.app.player.YouTube.Vid("https://www.youtube.com/watch?v=$vid", cur.name, "", "",
            "https://i.ytimg.com/vi/$vid/hqdefault.jpg", s.durationMs, -1, 0, ""))
    }

    // ---------------- Shorts: вертикальная лента, как в YouTube ----------------
    // Телефон: вертикально, смахнуть вверх — следующий, вниз — предыдущий; справа 👍 👎 💬 ↗ ⚙.
    // ТВ: пульт «вверх/вниз» — предыдущий/следующий, «ОК» — пауза. Каждый шортс повторяется, пока не листнёте.
    private var shortsMode = false
    private var shortsUi = false
    private var shortsLoading = false

    private var shortsTitle: TextView? = null
    private var shortsChannel: TextView? = null
    private var shortsSub: TextView? = null
    private var shortsAvatar: android.widget.ImageView? = null
    private var shortsLike: TextView? = null
    private var shortsProgress: android.widget.ProgressBar? = null

    private fun applyShortsLayout() {
        if (shortsUi) { shortsInfo(); return }
        shortsUi = true
        val d = resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        if (!isTv()) requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        setControls(false)
        val root = findViewById<View>(R.id.root) as android.view.ViewGroup
        val uri = { svc?.current()?.uri.orEmpty() }
        // правый столбец: значок и подпись под ним — как в Shorts
        val col = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL }
        fun b(icon: Int, label: String, click: () -> Unit): TextView = TextView(this).apply {
            text = label; textSize = 12.5f; setTextColor(android.graphics.Color.WHITE); gravity = android.view.Gravity.CENTER
            setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt())
            setCompoundDrawablesWithIntrinsicBounds(null, androidx.core.content.ContextCompat.getDrawable(context, icon)?.mutate()?.apply {
                setBounds(0, 0, px(30f), px(30f)) }, null, null)
            compoundDrawablePadding = px(4f); isFocusable = true; isClickable = true
            setPadding(px(6f), px(6f), px(6f), px(6f))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), android.graphics.drawable.GradientDrawable().apply { setColor(0x44FFFFFF); cornerRadius = px(12f).toFloat() })
            }
            setOnClickListener { click() }
            layoutParams = android.widget.LinearLayout.LayoutParams(px(64f), -2).apply { bottomMargin = px(14f) }
        }
        shortsLike = b(R.drawable.ic_thumb_up, "Нравится") { rate(uri(), "like", "Отмечено: нравится") }
        col.addView(shortsLike)
        col.addView(b(R.drawable.ic_thumb_down, "Не нравится") { rate(uri(), "dislike", "Отмечено: не нравится") })
        col.addView(b(R.drawable.ic_comment, "Коммент.") { commentsMenu(uri()) })
        col.addView(b(R.drawable.ic_share, "Поделиться") { ytShare() })
        col.addView(b(R.drawable.ic_more_vert, "Ещё") { ytSettings() })
        if (isTv()) { col.addView(b(R.drawable.ic_skip_prev, "Назад") { shortsGo(-1) }); col.addView(b(R.drawable.ic_skip_next, "Дальше") { shortsGo(1) }) }
        root.addView(col, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.END or android.view.Gravity.BOTTOM).apply { setMargins(0, 0, px(4f), px(28f)) })
        // снизу слева: канал, «Подписаться», название
        val info = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val chRow = android.widget.LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        shortsAvatar = android.widget.ImageView(this).apply { clipToOutline = true; outlineProvider = YtSheet.circle(); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0x33FFFFFF) }
        chRow.addView(shortsAvatar, android.widget.LinearLayout.LayoutParams(px(34f), px(34f)).apply { marginEnd = px(8f) })
        shortsChannel = TextView(this).apply { setTextColor(android.graphics.Color.WHITE); textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD; maxLines = 1; setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt()) }
        chRow.addView(shortsChannel, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
        shortsSub = YtSheet.subscribeButton(this, false) { b -> shortsChannelUrl?.let { ch -> ytSubscribe(ch, shortsChannel?.text?.toString().orEmpty(), b.tag as Boolean) } }
            .apply { textSize = 12.5f; setPadding(px(12f), px(5f), px(12f), px(5f)) }
        chRow.addView(shortsSub)
        info.addView(chRow)
        shortsTitle = TextView(this).apply { setTextColor(android.graphics.Color.WHITE); textSize = 14.5f; maxLines = 2; setPadding(0, px(8f), 0, 0); setShadowLayer(6f, 0f, 1f, 0xAA000000.toInt()) }
        info.addView(shortsTitle)
        root.addView(info, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM).apply { setMargins(px(14f), 0, px(80f), px(20f)) })
        // тонкая полоса прогресса внизу
        shortsProgress = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x55FFFFFF)
        }
        root.addView(shortsProgress, FrameLayout.LayoutParams(-1, px(3f), android.view.Gravity.BOTTOM))
        // «назад» сверху слева
        root.addView(ImageButton(this, null, 0, R.style.CtrlBtn).apply { setImageResource(R.drawable.ic_back); contentDescription = "Назад"; setOnClickListener { finish() } },
            FrameLayout.LayoutParams(px(48f), px(48f), android.view.Gravity.TOP or android.view.Gravity.START).apply { setMargins(px(6f), px(18f), 0, 0) })
        shortsInfo()
    }

    private var shortsChannelUrl: String? = null

    /** Подписи под текущий шортс: канал, аватар, название, лайки. */
    private fun shortsInfo() {
        val cur = svc?.current() ?: return
        shortsTitle?.text = cur.name
        shortsChannel?.text = ""; shortsAvatar?.setImageDrawable(null); shortsLike?.text = "Нравится"
        val u = cur.uri
        Thread {
            val i = runCatching { com.kino.app.player.YouTube.info(u) }.getOrNull() ?: return@Thread
            runOnUiThread {
                if (svc?.current()?.uri != u) return@runOnUiThread
                shortsTitle?.text = i.name
                shortsChannel?.text = i.uploaderName.orEmpty()
                shortsChannelUrl = i.uploaderUrl
                i.uploaderAvatars?.maxByOrNull { it.height }?.url?.let { a -> shortsAvatar?.let { ImageLoader.load(it, a) } }
                if (i.likeCount >= 0) shortsLike?.text = Num.short(i.likeCount)
                shortsSub?.let { b -> YtSheet.paintSub(b, i.uploaderUrl?.let { com.kino.app.data.YtStore.subscribed(this, it) } == true) }
            }
        }.start()
    }

    /** Следующий (+1) / предыдущий (−1) шортс; в конце ленты — подгружаем ещё. */
    private fun shortsGo(dir: Int) {
        val s = svc ?: return
        val to = s.index + dir
        if (to < 0) { info("Это первый шортс"); return }
        if (to <= s.items.lastIndex) { s.playIndex(to); s.loopOne = true; return }
        if (shortsLoading) return
        shortsLoading = true
        info("Загружаю ещё Shorts…")
        Thread {
            val have = s.items.map { com.kino.app.player.YouTube.videoId(it.uri) }.toHashSet()
            val more = runCatching { com.kino.app.player.YtAccount.shortsPage(null, listOf("shorts", "смешные shorts", "shorts игры", "shorts музыка", "shorts факты").random()).items }
                .getOrDefault(emptyList()).filter { com.kino.app.player.YouTube.videoId(it.url) !in have }
            runOnUiThread {
                shortsLoading = false
                if (more.isEmpty()) { info("Больше Shorts не нашлось"); return@runOnUiThread }
                more.forEach { v -> s.items += com.kino.app.player.PlaybackService.Item(v.url, v.title.ifBlank { "Shorts" }) }
                s.playIndex(to); s.loopOne = true
            }
        }.start()
    }

    private fun ytShare() {
        val u = svc?.current()?.uri ?: return
        runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, u), "Поделиться")) }
    }

    private fun applyYtLayout() {
        if (ytLayout) return
        ytLayout = true
        val d = resources.displayMetrics.density
        val tv = isTv()
        val uri = { svc?.current()?.uri.orEmpty() }
        // лишнее прячем, не удаляя: их обработчики вызываются из ⚙
        val stash = FrameLayout(this).apply { visibility = View.GONE }
        (controls as android.view.ViewGroup).addView(stash)
        listOf(R.id.audioBtn, R.id.downloadBtn, R.id.lockBtn, R.id.qualityBtn, R.id.speedBtn, R.id.aspectBtn)
            .forEach { id -> findViewById<View>(id)?.let { detach(it); stash.addView(it) } }
        epButton?.let { detach(it); stash.addView(it) }

        val back = findViewById<ImageButton>(R.id.backBtn)
        val more = findViewById<View>(R.id.moreBtn)
        val subs = findViewById<View>(R.id.subsBtn)
        val top = back.parent as android.widget.LinearLayout
        val prev = findViewById<View>(R.id.prevBtn); val next = findViewById<View>(R.id.nextBtn)
        val center = playBtn.parent as android.widget.LinearLayout
        val bottom = seek.parent.parent as android.widget.LinearLayout
        val rotate = findViewById<ImageButton>(R.id.rotateBtn)
        val nextChip = findViewById<View>(R.id.nextChip)
        listOf(curTime, seek, totalTime, rotate, nextChip).forEach { detach(it) }
        bottom.removeAllViews()
        val gear = ytBtn(R.drawable.ic_settings, "Настройки") { ytSettings() }
        val comments = { ytBtn(R.drawable.ic_comment, "Комментарии") { commentsMenu(uri()) } }
        val seekLp = android.widget.LinearLayout.LayoutParams(-1, -2)
        // шкала — красная, как в YouTube
        android.content.res.ColorStateList.valueOf(0xFFFF0033.toInt()).let { red -> seek.progressTintList = red; seek.thumbTintList = red }

        if (!tv) {
            // ----- телефон -----
            back.setImageResource(R.drawable.ic_expand_more)
            detach(more); detach(subs)
            top.addView(subs); top.addView(gear); top.addView(more)
            val row1 = android.widget.LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            // «10:28 / 17:23» вплотную, как в YouTube
            listOf(curTime, totalTime).forEach { t -> t.minWidth = 0; t.minimumWidth = 0; t.setPadding(0, 0, 0, 0); t.gravity = android.view.Gravity.START; t.textSize = 13f }
            row1.addView(curTime)
            row1.addView(TextView(this).apply { text = " / "; setTextColor(0xCCFFFFFF.toInt()); textSize = 13f })
            row1.addView(totalTime)
            row1.addView(View(this), android.widget.LinearLayout.LayoutParams(0, 1, 1f))
            rotate.setImageResource(R.drawable.ic_fullscreen); rotate.contentDescription = "Во весь экран"
            row1.addView(rotate)
            bottom.addView(row1, android.widget.LinearLayout.LayoutParams(-1, -2).apply { marginStart = (4 * d).toInt() })
            bottom.addView(seek, seekLp)
            val actions = android.widget.LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, (6 * d).toInt(), 0, 0) }
            actions.addView(ytPill(R.drawable.ic_info, "Описание") { ytDescription() })
            // 👍 и 👎 — одна «таблетка» с числом лайков, как в YouTube
            val likePill = ytPill(R.drawable.ic_thumb_up, "Нравится") { rate(uri(), "like", "Отмечено: нравится") }
            actions.addView(likePill)
            (likePill.layoutParams as android.widget.LinearLayout.LayoutParams).marginEnd = 0
            likePill.background = android.graphics.drawable.GradientDrawable().apply { setColor(0x33FFFFFF); val r = 18 * d
                cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) }
            val disPill = ytPill(R.drawable.ic_thumb_down, "") { rate(uri(), "dislike", "Отмечено: не нравится") }
            disPill.background = android.graphics.drawable.GradientDrawable().apply { setColor(0x33FFFFFF); val r = 18 * d
                cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f) }
            actions.addView(android.view.View(this).apply { setBackgroundColor(0x55FFFFFF) }, android.widget.LinearLayout.LayoutParams((1 * d).toInt(), (22 * d).toInt()))
            actions.addView(disPill)
            Thread { runCatching { com.kino.app.player.YouTube.info(uri()).likeCount }.getOrNull()?.takeIf { it >= 0 }?.let { n ->
                runOnUiThread { likePill.text = Num.short(n) } } }.start()
            actions.addView(ytPill(R.drawable.ic_comment, "Комментарии") { commentsMenu(uri()) })
            actions.addView(ytPill(R.drawable.ic_bookmark, "Сохранить") { ytSave() })
            actions.addView(ytPill(R.drawable.ic_download, "Скачать") { download() })
            actions.addView(ytPill(R.drawable.ic_share, "Поделиться") { ytShare() })
            (nextChip.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.marginStart = 0
            actions.addView(nextChip)
            bottom.addView(android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false; addView(actions) }, android.widget.LinearLayout.LayoutParams(-1, -2))
        } else {
            // ----- Android TV -----
            listOf(back, more, subs).forEach { detach(it) }
            stash.addView(back)   // на ТВ «Назад» — кнопка пульта
            stash.addView(nextChip); stash.addView(rotate) // на ТВ «Дальше» — кнопка ⏭ (раньше «Дальше» терялся и плеер падал)
            (findViewById<TextView>(R.id.title)).textSize = 20f
            center.visibility = View.GONE
            listOf(prev, playBtn, next).forEach { detach(it) }
            bottom.addView(seek, seekLp)
            val times = android.widget.LinearLayout(this)
            curTime.minWidth = 0
            times.addView(curTime)
            times.addView(View(this), android.widget.LinearLayout.LayoutParams(0, 1, 1f))
            times.addView(totalTime)
            bottom.addView(times, android.widget.LinearLayout.LayoutParams(-1, -2).apply { marginStart = (8 * d).toInt(); marginEnd = (8 * d).toInt() })
            val row = android.widget.LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, (8 * d).toInt(), 0, 0) }
            val px = (52 * d).toInt()
            listOf(prev, playBtn, next).forEach { v ->
                row.addView(v, android.widget.LinearLayout.LayoutParams(px, px).apply { marginEnd = (8 * d).toInt() })
            }
            playBtn.setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
            row.addView(View(this), android.widget.LinearLayout.LayoutParams(0, 1, 1f))
            tvLike = ytBtn(R.drawable.ic_yt_like, "Нравится") {}
            tvDislike = ytBtn(R.drawable.ic_yt_like, "Не нравится") {}.apply { rotation = 180f; scaleX = -1f }
            tvSave = ytBtn(R.drawable.ic_yt_save, "Сохранить") {}
            row.addView(subs); row.addView(tvLike); row.addView(tvDislike); row.addView(comments())
            row.addView(tvSave)
            tvActsUri = null; bindTvActions()
            row.addView(ytBtn(R.drawable.ic_info, "Описание") { ytDescription() })
            row.addView(gear); row.addView(more)
            bottom.addView(row, android.widget.LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun moreMenu(anchor: View) {
        val s = svc ?: return
        val it = s.current() ?: return
        val bg = prefs().getBoolean("bg", true)
        val sections = ArrayList<Pair<String, List<MItem>>>()
        sections += "Видео" to buildList {
            if (s.referer.startsWith("http")) add(MItem(R.drawable.ic_globe, "Открыть страницу на сайте", Uri.parse(epDriver?.page ?: s.referer).host.orEmpty().removePrefix("www.")) { openSitePage() })
            if (embed != null) add(MItem(R.drawable.ic_layers, "Качество", embedQualityLabel()) { embedQuality() })
            if (embed == null && s.qualities.size > 1) add(MItem(R.drawable.ic_layers, "Качество", s.qualities[s.qualityIdx].label.substringBefore(" ·")) { qualityMenu() })
            add(MItem(R.drawable.ic_speed, "Аппаратное декодирование", toggle = s.hw) {
                s.setHwDecoding(!s.hw); info(if (s.hw) "Аппаратное декодирование" else "Программное декодирование") })
            add(MItem(R.drawable.ic_play, "Играть в фоне", toggle = bg) {
                prefs().edit().putBoolean("bg", !bg).apply(); info(if (!bg) "Будет играть в фоне" else "В фоне — пауза") })
            add(MItem(R.drawable.ic_history, "Таймер сна", sleepLabel ?: "выкл") { sleepMenu() })
            if (com.kino.app.player.YouTube.isYoutube(it.uri)) {
                if (ytChapters.isNotEmpty()) add(MItem(R.drawable.ic_list, "Главы", "${ytChapters.size}") { chaptersMenu() })
                add(MItem(R.drawable.ic_info, "Комментарии") { commentsMenu(it.uri) })
                if (ytSigned) {
                    add(MItem(R.drawable.ic_star, "👍  Нравится") { rate(it.uri, "like", "Отмечено: нравится") })
                    add(MItem(R.drawable.ic_star, "👎  Не нравится") { rate(it.uri, "dislike", "Отмечено: не нравится") })
                }
                val ap = prefs().getBoolean("yt_autoplay", true)
                add(MItem(R.drawable.ic_skip_next, "Автопереход к следующему", toggle = ap) {
                    prefs().edit().putBoolean("yt_autoplay", !ap).apply()
                    info(if (!ap) "Следующий ролик включится сам" else "После ролика — выбор «Дальше»") })
            }
        }
        sections += "Субтитры" to listOf(
            MItem(R.drawable.ic_globe, "Найти в интернете") { findSubs(com.kino.app.data.SubSearch.query(it.name)) },
            MItem(R.drawable.ic_subtitles, "Сдвиг по времени") { subDelayMenu() },
            MItem(R.drawable.ic_file_open, "Субтитры из файла…") { runCatching { subPicker.launch(arrayOf("*/*")) }.onFailure { android.widget.Toast.makeText(this, "На этом устройстве нет окна выбора файла", android.widget.Toast.LENGTH_LONG).show() } }
        )
        sections += "Серии и список" to buildList {
            if (s.referer.startsWith("http")) {
                add(MItem(R.drawable.ic_list, "Серии со страницы сайта") { episodesMenu() })
                if (epDriver?.next() != null) add(MItem(R.drawable.ic_skip_next, "Следующая серия") { epDriver?.next()?.let { e -> playEpisode(e) } })
            }
            add(MItem(R.drawable.ic_list, "Плейлист", "${s.items.size}") {
                YtSheet.choice(this@PlayerActivity, "Плейлист", s.items.map { x -> x.name }, s.index) { w -> s.playIndex(w) }
            })
            add(MItem(R.drawable.ic_skip_next, "Заставка, титры, реклама", if (soundSegs.isNotEmpty()) "найдены" else if (soundNote.startsWith("Слушаю")) "слушаю…" else "") { soundMenu() })
        }
        sections += "Поделиться и устройства" to buildList {
            // ⭐ избранное (и YouTube тоже): на главной в ряду «Избранное», продолжить с места
            run {
                // страница сайта — как в истории (по ней узнаём сериал целиком)
                val page = com.kino.app.data.Repo.recent.firstOrNull { r -> r.uri == it.uri }?.page?.takeIf { p -> p.isNotBlank() }
                    ?: s.referer.takeIf { r -> r.startsWith("http") && !com.kino.app.player.YouTube.isYoutube(it.uri) }.orEmpty()
                add(MItem(R.drawable.ic_star, "В избранное", toggle = com.kino.app.data.Repo.isFav(it.uri, page)) {
                    val on = com.kino.app.data.Repo.toggleFav(it.uri, it.name, page)
                    info(if (on) "⭐ В избранном — на главной" else "Убрано из избранного") })
            }
            add(MItem(R.drawable.ic_tv, "Продолжить на другом устройстве") { handoff() })
            if (com.kino.app.Trail.allowed(this@PlayerActivity)) add(MItem(R.drawable.ic_code, "Отчёт за ${com.kino.app.Trail.KEEP_MIN} минут") { com.kino.app.Trail.open(this@PlayerActivity) })
            add(MItem(R.drawable.ic_people, if (com.kino.app.player.Together.role.isEmpty()) "Смотреть вместе…" else "Выйти из совместного просмотра") { togetherMenu() })
            if (s.streamUrl()?.startsWith("http") == true) add(MItem(R.drawable.ic_download, "Скачать") { download() })
            // видео как обои: телефон — живые обои, ТВ — видеофон лаунчера
            if (!com.kino.app.player.YouTube.isYoutube(it.uri)) {
                val src = s.streamUrl()?.takeIf { u -> u.startsWith("http") } ?: it.uri
                val tvMode = isTv()
                add(MItem(R.drawable.ic_tv, "Сделать заставкой Kino") { Splash.set(this@PlayerActivity, src, s.referer) })
                add(MItem(R.drawable.ic_image, if (tvMode) "Сделать фоном лаунчера" else "Сделать обоями") {
                    com.kino.app.player.VideoWallpaper.set(this@PlayerActivity, src, s.referer, tvMode) })
            }
        }
        sections += "Открыть иначе" to buildList {
            if (it.uri.startsWith("http")) add(MItem(R.drawable.ic_globe, "В веб-плеере") {
                startActivity(Intent(this@PlayerActivity, WebPlayerActivity::class.java).putExtra("url", it.uri).putExtra("referer", s.referer)); finish() })
            add(MItem(R.drawable.ic_more_vert, "Во внешнем плеере") {
                runCatching {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(it.uri), "video/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Открыть в…"))
                }
            })
            if (!isTv()) add(MItem(R.drawable.ic_layers, "Смотреть в VR") {
                if (VrOpen.open(this@PlayerActivity, if (com.kino.app.player.YouTube.isYoutube(it.uri)) it.uri else s.streamUrl() ?: it.uri, it.name, s.referer)) s.mp.pause() })
            add(MItem(R.drawable.ic_info, "Информация о видео") { showInfo() })
        }
        showSheet(it.name, sections)
    }

    private fun showSheet(title: String, sections: List<Pair<String, List<MItem>>>) {
        if (sheet != null) return
        setControls(false)
        val c = this
        val dp = resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()
        val accent = androidx.core.content.ContextCompat.getColor(c, R.color.accent)
        val root = findViewById<android.view.ViewGroup>(android.R.id.content)
        val scrim = android.widget.FrameLayout(c).apply {
            setBackgroundColor(0x66000000); isClickable = true
            setOnClickListener { hideSheet() }
        }
        val panel = android.widget.LinearLayout(c).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF2141418.toInt())
                cornerRadii = floatArrayOf(px(24f).toFloat(), px(24f).toFloat(), 0f, 0f, 0f, 0f, px(24f).toFloat(), px(24f).toFloat())
            }
            isClickable = true
            elevation = px(16f).toFloat()
        }
        // шапка
        panel.addView(android.widget.LinearLayout(c).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(px(22f), px(20f), px(22f), px(10f))
            addView(android.widget.TextView(c).apply {
                text = "Настройки"; setTextColor(android.graphics.Color.WHITE); textSize = 20f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
            addView(android.widget.TextView(c).apply {
                text = title; setTextColor(0x99FFFFFF.toInt()); textSize = 12.5f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, px(3f), 0, 0)
            })
        })
        val list = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(px(10f), 0, px(10f), px(16f)) }
        var first: android.view.View? = null
        for ((name, items) in sections) {
            if (items.isEmpty()) continue
            list.addView(android.widget.TextView(c).apply {
                text = name.uppercase(); setTextColor(accent); textSize = 11f; letterSpacing = 0.08f
                typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(px(12f), px(14f), 0, px(6f))
            })
            val group = android.widget.LinearLayout(c).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = px(16f).toFloat(); setColor(0x14FFFFFF) }
                clipToOutline = true
            }
            for (m in items) {
                val row = android.widget.LinearLayout(c).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(px(14f), px(12f), px(14f), px(12f)); isFocusable = true; isClickable = true
                    val norm = android.graphics.drawable.ColorDrawable(0)
                    val foc = android.graphics.drawable.GradientDrawable().apply { cornerRadius = px(14f).toFloat(); setColor((accent and 0x00FFFFFF) or 0x40000000); setStroke(px(2f), accent) }
                    background = norm
                    setOnFocusChangeListener { v, f -> v.background = if (f) foc else norm }
                    setOnClickListener { hideSheet(); m.act() }
                }
                row.addView(android.widget.ImageView(c).apply {
                    setImageResource(m.icon); setColorFilter(0xE6FFFFFF.toInt())
                    background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = px(10f).toFloat(); setColor(0x1FFFFFFF) }
                    setPadding(px(7f), px(7f), px(7f), px(7f))
                }, android.widget.LinearLayout.LayoutParams(px(34f), px(34f)).apply { marginEnd = px(14f) })
                row.addView(android.widget.TextView(c).apply {
                    text = m.title; setTextColor(android.graphics.Color.WHITE); textSize = 15f; maxLines = 2
                }, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                when {
                    m.toggle != null -> row.addView(android.widget.TextView(c).apply {
                        text = if (m.toggle) "вкл" else "выкл"; textSize = 12f; gravity = android.view.Gravity.CENTER
                        setTextColor(if (m.toggle) android.graphics.Color.WHITE else 0xB3FFFFFF.toInt())
                        setPadding(px(10f), px(4f), px(10f), px(4f))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = px(12f).toFloat(); setColor(if (m.toggle) accent else 0x26FFFFFF)
                        }
                    })
                    m.value != null -> row.addView(android.widget.TextView(c).apply {
                        text = m.value + "  ›"; setTextColor(0x99FFFFFF.toInt()); textSize = 13f
                    })
                    else -> row.addView(android.widget.TextView(c).apply { text = "›"; setTextColor(0x66FFFFFF); textSize = 18f })
                }
                group.addView(row, android.widget.LinearLayout.LayoutParams(-1, -2))
                if (first == null) first = row
            }
            list.addView(group, android.widget.LinearLayout.LayoutParams(-1, -2))
        }
        panel.addView(android.widget.ScrollView(c).apply { isVerticalScrollBarEnabled = false; addView(list) },
            android.widget.LinearLayout.LayoutParams(-1, 0, 1f))
        val w = minOf(px(if (isTv()) 420f else 380f), (resources.displayMetrics.widthPixels * 0.9f).toInt())
        scrim.addView(panel, android.widget.FrameLayout.LayoutParams(w, -1, android.view.Gravity.END))
        root.addView(scrim, android.widget.FrameLayout.LayoutParams(-1, -1))
        panel.translationX = w.toFloat(); scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(160).start()
        panel.animate().translationX(0f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
        sheet = scrim
        first?.post { first?.requestFocus() }
    }

    private fun hideSheet() {
        val s = sheet ?: return
        sheet = null
        val panel = (s as android.view.ViewGroup).getChildAt(0)
        panel.animate().translationX(panel.width.toFloat()).setDuration(170).start()
        s.animate().alpha(0f).setDuration(170).withEndAction { (s.parent as? android.view.ViewGroup)?.removeView(s) }.start()
    }

    private fun showInfo() {
        val s = svc ?: return
        val it = s.current() ?: return
        val v = if (s.vlcIsBusy) null else s.mp.currentVideoTrack
        val text = buildString {
            append("Файл: ${it.name}\n")
            append("Путь: ${it.uri}\n")
            if (duration > 0) append("Длительность: ${fmt(duration)}\n")
            if (v != null) append("Видео: ${v.width}×${v.height}, кодек ${v.codec ?: "?"}\n")
            s.qualities.getOrNull(s.qualityIdx)?.let { q -> append("Качество: ${q.label}\n") }
            append("Аудиодорожек: ${s.tracks.audio.size}, субтитров: ${s.tracks.spu.size}\n")
            append("Декодирование: ${if (s.hw) "аппаратное (авто)" else "программное"}")
        }
        MaterialAlertDialogBuilder(this).setTitle("Информация").setMessage(text).setPositiveButton("OK", null).show()
    }

    private fun showError(msg: String) {
        if (isFinishing) return
        handler.post {
            val s = svc ?: return@post
            val it = s.current()
            val b = MaterialAlertDialogBuilder(this).setTitle("Не удалось воспроизвести").setMessage(msg)
                .setNegativeButton("Закрыть") { _, _ -> finish() }
            // страница сайта, откуда видео (есть у видео с сайтов и у присланных с телефона)
            val page = intent.getStringExtra("page")?.takeIf { p -> p.startsWith("http") }
                ?: com.kino.app.data.Repo.recent.firstOrNull { r -> r.uri == it?.uri }?.page?.takeIf { p -> p.startsWith("http") }
            val yt = it != null && com.kino.app.player.YouTube.isYoutube(it.uri)
            if (yt) {
                // YouTube: смотреть на самом сайте (встроенный браузер, вход в аккаунт работает), «Следующий» — сбоку
                b.setPositiveButton("Смотреть как сайт") { _, _ ->
                    startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", it!!.uri).putExtra("stay", true)); finish()
                }
                if (s.index < s.items.lastIndex) b.setNeutralButton("Следующий") { _, _ -> s.next() }
                b.show(); return@post
            }
            if (page != null) b.setPositiveButton("Открыть на сайте") { _, _ ->
                startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", page)); finish()
            }
            else if (s.index < s.items.lastIndex) b.setPositiveButton("Следующий") { _, _ -> s.next() }
            else if (it != null && it.uri.startsWith("http")) b.setPositiveButton("Веб-плеер") { _, _ ->
                startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", it.uri).putExtra("referer", s.referer)); finish()
            }
            if (s.hw) b.setNeutralButton("Без аппаратного") { _, _ -> s.setHwDecoding(false) }
            b.show()
        }
    }

    // ---------------- утилиты ----------------

    private fun nameOf(u: String) = Uri.decode(u.substringBefore("?").trimEnd('/').substringAfterLast('/')).ifBlank { u }

    private fun displayName(u: Uri): String {
        if (u.scheme == "content") runCatching {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)
            }
        }
        return nameOf(u.toString())
    }

    private fun hideSystemUi() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !controlsVisible) hideSystemUi()
    }

    companion object {
        /** плеер, который сейчас в маленьком окне Android */
        private var pip: java.lang.ref.WeakReference<PlayerActivity>? = null
        fun inWindow(): PlayerActivity? = pip?.get()?.takeIf { !it.isFinishing && !it.isDestroyed && it.inPip() }
        const val EXTRA_FROM_SERVICE = "fromService"
        const val EXTRA_PIP = "pipNow"
        /** полный экран из экрана просмотра YouTube: свайп вниз / поворот — назад туда */
        const val EXTRA_FROM_WATCH = "fromWatch"
        /** значок «трансляция» в YouTube-разделе: сразу «Продолжить на…» (проектор/ТВ с Kino) */
        const val EXTRA_HANDOFF = "handoffNow"

        fun fmt(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }

        fun open(ctx: Context, uris: List<String>, names: List<String>, index: Int, referer: String = "",
                 titleId: String? = null, sourceId: String? = null, startAt: Long = -1L, shorts: Boolean = false, listTitle: String? = null) {
            // Shorts — свой экран, как в YouTube, а не обычный плеер
            if (shorts) { ShortsActivity.open(ctx, uris, names, index); return }
            // телефон: ролики YouTube — экран просмотра как в YouTube (видео сверху, лента под ним)
            if (YtWatchActivity.wants(ctx, uris, index)) { YtWatchActivity.open(ctx, uris, names, index, startAt, referer, titleId, sourceId, listTitle); return }
            // поток читает только плеер сайта — сразу страница серии, с того же места
            if (referer.startsWith("http") && com.kino.app.player.SiteOnly.known(ctx, uris.getOrNull(index))) {
                ctx.startActivity(Intent(ctx, WebPlayerActivity::class.java)
                    .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    .putExtra("url", referer).putExtra("stay", true).putExtra("startAt", startAt))
                return
            }
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java)
                .putExtra("shorts", shorts)
                .apply { if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                .putExtra("startAt", startAt)
                .putStringArrayListExtra("uris", ArrayList(uris))
                .putStringArrayListExtra("names", ArrayList(names))
                .putExtra("index", index).putExtra("referer", referer)
                .putExtra("titleId", titleId).putExtra("sourceId", sourceId))
        }
    }
}

private const val CHIP_MS = 10_000L

/** Фон плашки «Пропустить»: за отведённое время плавно заливается слева направо. Время берём по часам: анимации в системе могут быть выключены. */
private class ChipFill(private val d: Float) : android.graphics.drawable.Drawable() {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path(); private val r = android.graphics.RectF()
    private var from = 0L; private var len = 1L; private var a = 255
    var focused = false; set(v) { field = v; invalidateSelf() }
    /** идёт запись отметки — кнопка красная */
    var rec = false; set(v) { if (field != v) { field = v; invalidateSelf() } }
    fun run(ms: Long) { from = android.os.SystemClock.uptimeMillis(); len = ms; invalidateSelf() }
    override fun draw(c: android.graphics.Canvas) {
        val q = ((android.os.SystemClock.uptimeMillis() - from).toFloat() / len).coerceIn(0f, 1f)
        r.set(bounds); val k = 24 * d
        p.style = android.graphics.Paint.Style.FILL; p.color = if (rec) 0xFFE53935.toInt() else 0xFFB4B4B4.toInt(); p.alpha = a; c.drawRoundRect(r, k, k, p)
        path.reset(); path.addRoundRect(r, k, k, android.graphics.Path.Direction.CW)
        val n = c.save(); c.clipPath(path); p.color = if (rec) 0xFFE53935.toInt() else android.graphics.Color.WHITE; p.alpha = a; c.drawRect(r.left, r.top, r.left + r.width() * q, r.bottom, p); c.restoreToCount(n)
        if (focused) { p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 3 * d; p.color = 0xFFFF6D00.toInt(); r.inset(1.5f * d, 1.5f * d); c.drawRoundRect(r, k, k, p) }
        if (q < 1f) invalidateSelf()
    }
    override fun setAlpha(v: Int) { a = v; invalidateSelf() }
    override fun setColorFilter(f: android.graphics.ColorFilter?) { p.colorFilter = f }
    @Deprecated("нужно системе") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
