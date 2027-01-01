package com.kino.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import com.kino.app.R
import com.kino.app.data.Fetcher
import com.kino.app.data.Progress
import com.kino.app.data.Repo
import com.kino.app.ui.Play
import com.kino.app.ui.PlayerActivity
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * Служба воспроизведения: LibVLC, плейлист, качество, MediaSession (шторка, экран блокировки,
 * кнопки гарнитуры), аудиофокус, фоновое воспроизведение.
 */
class PlaybackService : Service() {

    inner class LocalBinder : Binder() { val service: PlaybackService get() = this@PlaybackService }
    private val binder = LocalBinder()
    override fun onBind(intent: Intent?) = binder

    data class Item(val uri: String, val name: String)
    /** Вариант качества: url — отдельный поток HLS, maxHeight — ограничение для DASH/адаптивных. */
    data class Quality(val label: String, val url: String? = null, val height: Int = 0, val maxHeight: Int = 0, val bw: Long = 0,
                       /** отдельная звуковая дорожка (YouTube: видео без звука) */ val audio: String? = null,
                       /** запасные звуковые дорожки — если первая не загрузилась (у части роликов VEVO) */ val audioAlts: List<String> = emptyList())

    interface Listener {
        fun onVlcEvent(ev: MediaPlayer.Event)
        fun onStateChanged()
        fun onError(msg: String)
        fun onClosed()
        /** ссылка — страница, видео достаётся только через браузер; stay — смотреть на сайте, не возвращаться в плеер */
        fun onNeedWeb(url: String, stay: Boolean = false) {}
        /** ролик YouTube не отдаётся нашему плееру — играть его плеером YouTube (YtEmbed) прямо в экране Kino, с нашими кнопками */
        fun onNeedYtSite(url: String, startMs: Long = 0L) { onNeedWeb(url, true) }
        /** у ролика YouTube только поток HLS — его играет [YtHls] на экране Kino; true — экран взял ролик */
        fun onYtHls(play: (YtHls) -> Unit): Boolean = false
        /** режим «Спрашивать качество»: найдено несколько вариантов */
        fun onAskQuality() {}
        /** связь с видео пропала и сама не вернулась: зритель решает — повторить с [at], качество ниже или сайт */
        fun onNetError(msg: String, at: Long) = onError(msg)
        /** короткое сообщение поверх видео */
        fun onInfo(msg: String) {}
        /** ролик YouTube досмотрен до конца */
        fun onYoutubeEnded() { onClosed() }
        /** изменились отрезки (SponsorBlock) — перерисовать шкалу */
        fun onSegments() {}
        /** ссылка на поток с сайта не открылась: невидимо обновить её со страницы сайта. true — взялись */
        fun onNeedFreshLink(): Boolean = false
        /** обновился список дорожек ([tracks]) */
        fun onTracks() {}
    }

    var listener: Listener? = null

    lateinit var libVlc: LibVLC; private set
    lateinit var mp: MediaPlayer; private set
    val items = mutableListOf<Item>()
    var index = 0; private set
    var referer = ""; private set
    var titleId: String? = null; private set
    private val traktSent = HashSet<String>()
    var sourceId: String? = null; private set
    var durationMs = 0L; private set
    var rate = 1f; private set
    var hw = true
    var qualities: List<Quality> = emptyList(); private set
    var qualityIdx = 0; private set
    var startedAt = 0L; private set
    /** Видео продолжено с сохранённого места — плеер спросит «Продолжить или сначала». */
    @Volatile var resumeAsk = 0L
    /** Куда перемотать, если поток не принял :start-time (часто у HLS с сайтов). */
    private var pendingStart = 0L
    /** Не сохранять позицию, пока перемотка на сохранённое место не применилась. */
    private var noSaveUntil = 0L

    private var pfd: ParcelFileDescriptor? = null
    private var loadToken = 0
    private var foreground = false
    private var resumeOnFocus = false
    private lateinit var session: MediaSessionCompat
    private val handler = Handler(Looper.getMainLooper())
    private val am by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private fun prefs() = getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val saver = object : Runnable {
        override fun run() {
            savePos(); handler.postDelayed(this, 10_000)
        }
    }

    private val focusRequest by lazy {
        AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributesCompat.Builder()
                .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                .setContentType(AudioAttributesCompat.CONTENT_TYPE_MOVIE).build())
            .setOnAudioFocusChangeListener { f ->
                when (f) {
                    AudioManager.AUDIOFOCUS_LOSS -> pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (isPlayingNow()) { resumeOnFocus = true; pause() }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> mp.setVolume(30)
                    AudioManager.AUDIOFOCUS_GAIN -> { mp.setVolume(100); if (resumeOnFocus) { resumeOnFocus = false; play() } }
                }
            }.build()
    }

    /** Выдернули наушники — пауза. */
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (isPlayingNow()) pause() }
    }

    // ---------------- жизненный цикл ----------------

    override fun onCreate() {
        super.onCreate()
        instance = this
        hw = prefs().getBoolean("hw", true)
        // субтитры: размер, цвет, фон — из настроек (Ещё → Плеер → «Субтитры»)
        val sp = getSharedPreferences("settings", MODE_PRIVATE)
        val subOpts = arrayListOf<String>()
        sp.getInt("sub_size", 0).takeIf { it > 0 }?.let { subOpts += "--freetype-rel-fontsize=$it" }
        subOpts += "--freetype-color=" + sp.getInt("sub_color", 0xFFFFFF)
        if (sp.getBoolean("sub_bg", false)) { subOpts += "--freetype-background-opacity=150"; subOpts += "--freetype-background-color=0" }
        subOpts += "--freetype-outline-thickness=4"
        subOpts.addAll(listOf(
            "--http-reconnect", "--network-caching=2000", "--file-caching=800",
            "--audio-time-stretch", "--sub-autodetect-file", "--avcodec-skiploopfilter=1",
            // Dolby (AC-3/E-AC-3), DTS, TrueHD — всегда расшифровываем сами в обычный звук, а не отдаём «как есть»:
            // динамик, Bluetooth и многие ТВ такой поток не играют — видео шло без звука
            "--no-spdif"
        ))
        libVlc = LibVLC(this, subOpts)
        mp = MediaPlayer(libVlc)
        mp.setEventListener { onEvent(it) }

        session = MediaSessionCompat(this, "KinoPlayer").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onSkipToNext() = nextOrSkip()
                override fun onMediaButtonEvent(i: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val e = i.getParcelableExtra<android.view.KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return super.onMediaButtonEvent(i)
                    return keys.handle(e) || super.onMediaButtonEvent(i)
                }
                override fun onSkipToPrevious() = prev()
                override fun onSeekTo(pos: Long) = seekTo(pos)
                override fun onFastForward() = seekBy(30_000)
                override fun onRewind() = seekBy(-10_000)
                override fun onStop() = close()
            })
            setSessionActivity(openPlayerIntent())
            isActive = true
        }
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Плеер", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
        ContextCompat.registerReceiver(this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            A_TOGGLE -> toggle()
            A_NEXT -> next()
            A_PREV -> prev()
            A_FWD -> seekBy(30_000)
            A_REW -> seekBy(-10_000)
            A_CLOSE -> close()
        }
        return START_NOT_STICKY
    }

    /** Маленькое окно закрыли сами — видео забрал мини-плеер (время этой передачи). */
    var handedAt = -10_000L

    /** Смахнули Kino из недавних — остановить. Но задача закрытого нами маленького окна тоже «удаляется»: тогда видео идёт дальше. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (android.os.SystemClock.uptimeMillis() - handedAt > 3000) close()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        handler.removeCallbacksAndMessages(null)
        savePos()
        com.kino.app.data.HomeCloud.release()
        runCatching { unregisterReceiver(noisy) }
        AudioManagerCompat.abandonAudioFocusRequest(am, focusRequest)
        session.isActive = false; session.release()
        mp.setEventListener(null)
        // stop/release у LibVLC может ждать сеть несколько секунд — не на главном потоке (было «зависание»)
        val m = mp; val lib = libVlc; val p = pfd; pfd = null
        dropPicture()
        // плеер вот-вот исчезнет: экраны, у которых ещё осталась ссылка на службу, больше его не спрашивают.
        // Вопрос к нему в момент release() ронял всё приложение внутри VLC
        vlcBusy.addAndGet(1_000_000)
        vlcStopper.execute { runCatching { m.stop() }; runCatching { m.release() }; runCatching { lib.release() }; runCatching { p?.close() } }
        super.onDestroy()
    }

    // ---------------- плейлист ----------------

    /** @param startAtMs −1 — с сохранённого места (со спросом), иначе с этой позиции без вопросов */
    fun setPlaylist(list: List<Item>, start: Int, referer: String, titleId: String?, sourceId: String?, startAtMs: Long = -1L) {
        loopOne = false
        savePos()
        if (referer != this.referer || !referer.startsWith("http")) pickedH = 0   // другое видео, а не свежая ссылка или серия
        items.clear(); items += list
        index = start.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        this.referer = referer; this.titleId = titleId; this.sourceId = sourceId
        freshItem = true
        playCurrent(startAtMs)
    }


    fun playIndex(i: Int) {
        if (i !in items.indices) return
        savePos(); index = i; freshItem = true; playCurrent()
    }

    /** Ролик включают «с нуля» (открыли, следующий в списке) — только тогда музыку начинаем сначала; восстановление после сбоя — с того же места. */
    private var freshItem = false

    fun next() = playIndex(index + 1)

    // ---------------- очередь («Добавить в очередь», как в YouTube) ----------------

    /** Последний добавленный в очередь: новые встают после него — по порядку добавления. */
    private var queueEnd = -1

    /** Поставить видео в очередь после текущего. @return false — сейчас ничего не играет (включите его как обычно). */
    fun enqueue(uri: String, name: String): Boolean {
        if (current() == null) return false
        if (queueEnd < index) queueEnd = index
        val at = (queueEnd + 1).coerceAtMost(items.size)
        items.add(at, Item(uri, name)); queueEnd = at
        updateSession()
        return true
    }

    /** Есть ли в очереди что-то после текущего (играет и без автовоспроизведения). */
    fun hasQueued() = queueEnd > index && index < items.lastIndex

    // ---------------- таймер сна ----------------

    @Volatile var sleepLabel: String? = null; private set
    @Volatile var sleepAtEnd = false; private set
    /** Таймер сработал в конце видео — экрану: не включать следующее. */
    @Volatile var sleptAtEnd = false
    private var fadeVol = 100
    private val sleepFade = object : Runnable {
        override fun run() {
            fadeVol -= 5
            if (fadeVol <= 0) { pause(); runCatching { mp.volume = 100 }; sleepLabel = null; listener?.onStateChanged(); return }
            runCatching { mp.volume = fadeVol }; handler.postDelayed(this, 1000)
        }
    }
    private val sleepStart = Runnable { fadeVol = 100; handler.post(sleepFade) }

    /** Таймер сна: через [minutes] минут (звук плавно стихает 20 с) или [atEnd] — в конце видео; null и false — выключить. */
    fun setSleep(minutes: Int?, atEnd: Boolean, label: String?) {
        handler.removeCallbacks(sleepStart); handler.removeCallbacks(sleepFade); runCatching { mp.volume = 100 }
        sleepAtEnd = atEnd; sleepLabel = label; sleptAtEnd = false
        if (minutes != null) handler.postDelayed(sleepStart, (minutes * 60_000L - 20_000L).coerceAtLeast(1000L))
    }

    /** Включить выбранный ролик сразу после текущего (из панели «Дальше»). */
    fun playNextInserted(uri: String, name: String) {
        val at = (index + 1).coerceAtMost(items.size)
        items.add(at, Item(uri, name))
        playIndex(at)
    }

    /** «Следующее» с наушников: следующий файл, а если его нет — вперёд на 30 с. */
    fun nextOrSkip() {
        if (index < items.lastIndex) next()
        else if (episodeNav?.invoke(true) != true) seekBy(30_000) // серии со страницы сайта, иначе перемотка
    }

    /** Переключение серий со страницы сайта (ставит экран плеера). true — серия переключается. */
    var episodeNav: ((forward: Boolean) -> Boolean)? = null

    /** Кнопки наушников/колонки (и в фоне, и на экране плеера). */
    val keys by lazy { MediaKeys({ toggle() }, { play() }, { pause() }, { nextOrSkip() }, { prev() }, { seekBy(it) }) }
    fun prev() {
        if (index > 0 && posNow() <= 5000) playIndex(index - 1)
        else if (index == 0 && posNow() <= 5000 && episodeNav?.invoke(false) == true) Unit // предыдущая серия с сайта
        else seekTo(0)
    }

    fun current() = items.getOrNull(index)

    /**
     * Ролик просили включить плеером YouTube (ссылка, место в мс). Отказ приходит быстро и мог достаться экрану, который
     * уже закрывается (плеер → экран просмотра), — новый экран забирает просьбу отсюда, иначе остался бы чёрным.
     */
    var siteAsked: Pair<String, Long>? = null
        private set

    /** @param startAtMs позиция старта (−1 — сохранённая), keepQuality — не сбрасывать выбор качества */
    fun playCurrent(startAtMs: Long = -1L, keepQuality: Boolean = false) {
        val it = current() ?: return
        handler.removeCallbacks(reopen); parked = -1L
        dropSolo()
        ext?.pause()   // следующий ролик пробует наш плеер; плеер YouTube (если был) — на паузу
        val fresh = freshItem; freshItem = false
        var start = if (startAtMs >= 0) startAtMs else resumePos(it)
        resumeAsk = if (startAtMs < 0 && start > 0) start else 0L
        if (!keepQuality) musicNow = false
        val token = ++loadToken
        siteAsked = null
        if (!keepQuality) {
            stallStep = 0; swDecode = false
            if (current()?.uri != earlyUri) { earlyUri = current()?.uri; earlyStep = 0; noChunk = false; midEndTries = 0; audioStep = 0 }
            qualities = emptyList(); qualityIdx = 0
            if (LinkResolver.needsResolve(it.uri)) {
                // сначала читаем master-плейлист, чтобы сразу стартовать в нужном качестве
                Thread {
                    val r = runCatching { LinkResolver.resolve(it.uri, StreamHeaders.referer(it.uri, referer)) }
                    val q = r.getOrDefault(emptyList())
                    com.kino.app.Trail.add("плеер", "разбор ссылки: " + r.fold({ l -> "качеств ${l.size}" }, { e -> "${e.javaClass.simpleName}: ${e.message}" }))
                    handler.post {
                        if (token != loadToken) return@post
                        if (r.exceptionOrNull() is LinkResolver.NoVideo && listener != null) {
                            listener?.onNeedWeb(it.uri); return@post
                        }
                        // YouTube не разобрался — не подсовываем плееру страницу сайта, а говорим, что случилось
                        val err = r.exceptionOrNull()
                        if (err is SiteOnly.Encrypted) {   // поток читает только плеер сайта — открываем серию на сайте
                            if (it.uri.startsWith("http")) SiteOnly.mark(this, it.uri)
                            val page = referer.takeIf { p -> p.startsWith("http") }
                            if (page != null && listener != null) listener?.onNeedWeb(page, true)
                            else err("Это видео открывается только в плеере сайта.")
                            return@post
                        }
                        if (err != null && VkVideo.isVk(it.uri)) {
                            android.util.Log.e("KinoVK", "resolve failed", err)
                            // ссылки не достались — открыть ролик на сайте ВК в браузере Kino: видео пойдёт там и вернётся в плеер
                            listener?.onNeedWeb(it.uri); return@post
                        }
                        if (err != null && YouTube.isYoutube(it.uri)) {
                            android.util.Log.e("KinoYT", "resolve failed", err)
                            // «This video is not available» — обычно ролик «для детей»: YouTube не отдаёт его сторонним плеерам,
                            // а на сайте он идёт. Сразу открываем сайт YouTube вместо окна с ошибкой.
                            val na = err.javaClass.simpleName.contains("ContentNotAvailable") || (err.message ?: "").contains("UNPLAYABLE")
                            // «Подтвердите, что вы не робот» — так же: официальный плеер YouTube в этой сети ролики играет
                            val bot = YouTube.isBotCheck(err)
                            if ((na || bot) && listener != null) {
                                com.kino.app.Trail.add("плеер", (if (bot) "YouTube просит «не робот»" else "ролик не отдан") + " — включаю плеер YouTube")
                                siteAsked = it.uri to start
                                listener?.onNeedYtSite(it.uri, start); return@post
                            }
                            lastResolveError = YouTube.explain(err)
                            err("YouTube: ${lastResolveError}"); return@post
                        }
                        qualities = q; qualityIdx = preferredQuality(q)
                        // музыка — всегда с начала (кроме ссылки с отметкой времени «&t=») и без «Продолжить с…»
                        if (YouTube.isYoutube(it.uri) && YouTube.isMusic(it.uri)) {
                            musicNow = true
                            if (fresh && !Regex("[?&#](t|start)=\\d").containsMatchIn(it.uri)) { start = 0L; resumeAsk = 0L }
                        }
                        startMedia(it, start)
                        if (qualityMode() == "ask" && q.count { v -> v.url != null || v.maxHeight > 0 } > 1) listener?.onAskQuality()
                    }
                }.start()
                listener?.onStateChanged()
                return
            }
        }
        startMedia(it, start)
    }

    private fun startMedia(it: Item, startMs: Long) {
        closePfd()
        durationMs = 0L; maxTime = 0L; shape = 0f; creditsAt = 0L
        // «Авто» — один раз, при старте, лучшее под экран (сам VLC менял бы качество посреди просмотра)
        val q = qualities.getOrNull(qualityIdx)?.let { if (it.url == null && it.maxHeight == 0) qualities[bestIndex(qualities)] else it }
        // «[1080p]a,[720p]b» без найденных вариантов — берём последнюю ссылку
        val raw = q?.url ?: if (LinkResolver.isMulti(it.uri)) it.uri.substringAfterLast(']').substringBefore(',').trim() else it.uri
        val ref = StreamHeaders.referer(raw, referer)
        if (YtHls.handles(raw) && YouTube.isYoutube(it.uri)) { startHls(it, raw, startMs); return }
        com.kino.app.Trail.add("плеер", "открываю " + com.kino.app.Trail.link(raw) + " · откуда " + com.kino.app.Trail.link(ref) + " · страница " + com.kino.app.Trail.link(referer))
        // видео с сайта — через посредника: куки, Origin/Referer плеера, снятие маскировки кусков
        val viaProxy = raw.startsWith("http") && referer.startsWith("http") && !YouTube.isYoutube(raw) && !YouTube.isYoutube(referer) &&
            prefs().getBoolean("proxy", true)
        // YouTube: файл целиком отдаётся медленно — берём кусками через посредника (полная скорость)
        fun ytChunk(u: String) = u.contains("googlevideo.com/videoplayback") && !noChunk && prefs().getBoolean("yt_chunks", true)
        val url = if (viaProxy) StreamProxy.wrap(raw, ref) else if (ytChunk(raw)) StreamProxy.wrapYoutube(raw) else raw
        cloudFile = false
        val file = if (asFile == raw || com.kino.app.data.HomeCloud.asFile(raw)) com.kino.app.data.HomeCloud.file(this, raw) else null
        val media = runCatching {
            when {
                file != null -> { pfd = file; cloudFile = true; Media(libVlc, file.fileDescriptor) }
                url.startsWith("content://") -> {
                    pfd = contentResolver.openFileDescriptor(Uri.parse(url), "r")
                    Media(libVlc, pfd!!.fileDescriptor)
                }
                url.startsWith("/") -> Media(libVlc, url)
                else -> Media(libVlc, Uri.parse(url))
            }
        }.getOrElse { e -> err("Не удалось открыть: ${e.message}"); return }

        media.setHWDecoderEnabled(hw && !swDecode, false)
        media.addOption(":http-user-agent=${Play.currentUa}")
        if (ref.isNotBlank() && !viaProxy) media.addOption(":http-referrer=$ref")
        if (url.startsWith("http") && slowNet()) media.addOption(":network-caching=8000")   // интернет медленный — запас побольше
        // данные опоздали больше предела (у VLC 5 с) — он сбрасывает часы, и видео прыгает назад. С пределом больше — просто догружает.
        // network-caching на HLS не действует: запас там у VLC всегда 1 с
        if (url.startsWith("http")) media.addOption(":clock-jitter=20000")
        if (file != null) media.addOption(":file-caching=3000")
        StreamProxy.trouble = 0; bufPct = 0f; rebufAt = 0L; lastPos = startMs.coerceAtLeast(0)
        media.addOption(":adaptive-logic=highest")   // держать качество, не снижать при слабой сети
        media.addOption(":adaptive-maxheight=${q?.maxHeight?.takeIf { h -> h > 0 } ?: deviceMaxHeight()}")
        audioNow = q?.audio?.let { a0 ->
            // запасной звук: 1 — свежая ссылка, дальше — другие дорожки
            val a = if (audioStep >= 2) q.audioAlts.getOrNull(audioStep - 2) ?: a0 else a0
            media.addOption(":input-slave=" + if (ytChunk(a)) StreamProxy.wrapYoutube(a) else a); a
        }
        handler.removeCallbacks(audioCheck)
        audioPolls = 0; audioPoked = false; audioFrom = -1L
        if (audioNow != null) handler.postDelayed(audioCheck, 2000)
        // продолжение: стартуем с начала и, как только поток пошёл, перематываем сами и проверяем,
        // что действительно оказались на нужном месте (":start-time" многие потоки игнорируют или на нём виснут)
        if (startMs > 0 && startFallback == it.uri) media.addOption(":start-time=${startMs / 1000.0}")
        resumeTries = 0
        startedAt = startMs
        pendingStart = startMs
        noSaveUntil = if (startMs > 0) System.currentTimeMillis() + 60_000 else 0L

        requestFocus()
        // setMedia сначала останавливает прежний поток — у сетевого это секунды («зависание» на главном потоке).
        // Делаем в той же фоновой очереди, что и остановки: порядок сохраняется, экран не ждёт.
        val m = mp; val r = rate
        tracksGen++; tracks = Tracks(); tracksAsked.set(false)
        lastVlcTime = startMs.coerceAtLeast(0); lastVlcLen = 0L
        vlcBg { runCatching { m.setMedia(media); m.play(); m.setRate(r) }; media.release() }

        Repo.touchRecent(it.uri, it.name, referer)
        catalogTitle()?.let { t -> t.lastEpisodeUrl = it.uri; t.lastWatchedAt = System.currentTimeMillis(); Repo.save() }
        handler.removeCallbacks(saver); handler.postDelayed(saver, 10_000)
        stallSince = 0L; lastTime = -1L
        handler.removeCallbacks(stallCheck); handler.postDelayed(stallCheck, 3000)
        loopFar = startMs.coerceAtLeast(0); loopBacks = 0; loopLast = -1L; loopFirstAt = 0L
        handler.removeCallbacks(loopCheck); handler.postDelayed(loopCheck, 4000)
        frozenAt = 0L; frozenShown = -1
        handler.removeCallbacks(frozenCheck); handler.postDelayed(frozenCheck, 5000)
        if (YouTube.isYoutube(it.uri)) youtubeExtras(it)
        updateSession()
        listener?.onStateChanged()
    }

    /** Поток HLS готового ролика YouTube: VLC на нём падает вместе с Kino — играет ExoPlayer ([YtHls]). */
    private fun startHls(it: Item, hls: String, startMs: Long) {
        com.kino.app.Trail.add("плеер", "у ролика только HLS — играет ExoPlayer")
        listOf(stallCheck, loopCheck, audioCheck, frozenCheck).forEach { r -> handler.removeCallbacks(r) }
        audioNow = null; pendingStart = 0L; noSaveUntil = 0L; startedAt = startMs
        tracksGen++; tracks = Tracks(); tracksAsked.set(false)
        val m = mp; vlcBg { runCatching { m.stop() } }   // прежний ролик VLC отпускает декодер
        Repo.touchRecent(it.uri, it.name, referer)
        val token = loadToken; val id = YouTube.videoId(it.uri).orEmpty(); val cap = hlsCap()
        Thread {
            val subs = YouTube.subtitles(it.uri)
            handler.post {
                if (token != loadToken || current()?.uri != it.uri) return@post
                youtubeExtras(it)
                val play = { e: YtHls -> e.load(id, hls, startMs, cap, rate, subs) }
                listener?.onStateChanged()
                // экран свёрнут — следующий ролик берёт тот же плеер, если он уже был, а если не было — свой, только звук
                if (listener?.onYtHls(play) != true) (ext as? YtHls)?.let(play) ?: alone(it, play)
                updateSession()
            }
        }.start()
    }

    /** HLS без экрана (свёрнуто, погас экран, мини-плеер): звук идёт, картинка появится, когда экран откроют. */
    private var solo: YtHls? = null

    private fun alone(it: Item, play: (YtHls) -> Unit) {
        com.kino.app.Trail.add("плеер", "экрана нет — HLS играет звуком")
        val e = YtHls(this); solo = e
        e.cb = object : YtEmbed.Callback {
            override fun onEnded() {
                if (sleepAtEnd) { setSleep(null, false, null); sleptAtEnd = true; pause() }
                else if (index < items.lastIndex && (prefs().getBoolean("yt_autoplay", true) || hasQueued())) playIndex(index + 1)
            }
            override fun onFailed(code: Int) {
                // на экране включится плеер сайта YouTube, с этого же места
                val at = e.timeMs; dropSolo(); siteAsked = it.uri to at
                com.kino.app.Trail.add("плеер", "HLS в фоне не пошёл ($code)"); updateSession()
            }
        }
        play(e)
        attachExt(e)
    }

    /** Место уже сохранено теми, кто зовёт: сначала отвязываем, иначе оно записалось бы следующему ролику. */
    private fun dropSolo() { val e = solo ?: return; solo = null; e.cb = null; if (ext === e) attachExt(null); e.release() }

    /** Экран открыли, пока HLS играл звуком: продолжить на нём с того же места. */
    fun adoptHls() { val e = solo ?: return; playCurrent(e.timeMs, keepQuality = true) }

    /** Качество для HLS по тем же правилам, что и у обычных роликов. */
    private fun hlsCap(): Int {
        if (pickedH > 0) return pickedH
        prefs().getInt("yt_max_h", 0).let { if (it > 0) return it }
        return when (qualityMode()) {
            "best", "ask" -> deviceMaxHeight()
            "data" -> 144
            else -> prefs().getInt("qualityH", 0).takeIf { it > 0 } ?: deviceMaxHeight()
        }
    }

    /** Качество HLS выбрали руками — держим и на следующих роликах. */
    fun pickHlsHeight(h: Int) {
        pickedH = h; prefs().edit().putInt("qualityH", h).apply()
        ext?.let { (it as? YtHls)?.pickHeight(h) }
    }

    // ---------------- управление ----------------

    // ---------- «чужой» плеер: ролик играет плеер YouTube (YtEmbed) на экране Kino ----------
    // Тогда кнопки наушников/колонки, шторка, экран блокировки, пауза при отключении и история
    // работают через него — так же, как с нашим плеером.
    interface Ext {
        val playing: Boolean
        val timeMs: Long
        val lenMs: Long
        fun play()
        fun pause()
        fun seekTo(ms: Long)
        fun setRate(r: Float)
        /** ширина / высота картинки; 0 — неизвестно */
        val shape: Float get() = 0f
        /** звук (аудиофокус) берёт себе сам; служба его держать не должна — иначе каждый старт ролика для неё «звук забрали», и она ставит паузу */
        val ownFocus: Boolean get() = false
    }
    var ext: Ext? = null; private set

    /** Форма видео: ширина / высота с учётом поворота; 0 — ещё неизвестна. */
    var shape = 0f; private set

    /** Узнать форму видео. VLC спрашиваем в фоне: на главном потоке он мог бы ждать смену потока. */
    fun readShape(then: () -> Unit) {
        ext?.shape?.takeIf { it > 0 }?.let { shape = it; then(); return }
        val gen = tracksGen; val m = mp
        vlcStopper.execute {
            val r = runCatching { m.currentVideoTrack }.getOrNull()?.takeIf { it.width > 0 && it.height > 0 }?.let { t ->
                val w = t.width * (if (t.sarNum > 0 && t.sarDen > 0) t.sarNum.toFloat() / t.sarDen else 1f)
                if (t.orientation >= 4) t.height / w else w / t.height   // 4…7 — снято боком
            } ?: return@execute
            handler.post { if (gen == tracksGen) { shape = r; then() } }
        }
    }

    /** Отсюда у текущего видео титры (подтверждено другой серией): дошли — серия просмотрена. */
    var creditsAt = 0L

    fun attachExt(e: Ext?) {
        if (ext === e) return
        ext = e
        if (e != null) {
            runCatching { mp.pause() }
            focusForNow()
            handler.removeCallbacks(saver); handler.postDelayed(saver, 10_000)
            // история YouTube: как и у нашего плеера — через 15 секунд просмотра
            handler.removeCallbacks(markWatched); handler.postDelayed(markWatched, 15_000)
        }
        updateSession()
    }
    /** состояние «чужого» плеера изменилось (играет/пауза/время) — обновить шторку */
    fun extChanged() { if (ext != null) updateSession() }

    fun isPlayingNow(): Boolean = ext?.playing ?: runCatching { mp.isPlaying }.getOrDefault(false)
    fun posNow(): Long = ext?.timeMs ?: vlcTime()

    /** Пока VLC в фоне меняет/останавливает поток, он держит плеер секунды — тогда не спрашиваем его, а отдаём последнее. */
    private val vlcBusy = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var lastVlcTime = 0L
    @Volatile private var lastVlcLen = 0L
    fun vlcTime(): Long = if (parked >= 0) parked else if (vlcBusy.get() > 0) lastVlcTime else runCatching { mp.time }.getOrDefault(lastVlcTime).also { lastVlcTime = it }
    fun vlcLen(): Long = if (vlcBusy.get() > 0) lastVlcLen else runCatching { mp.length }.getOrDefault(lastVlcLen).also { lastVlcLen = it }

    /** Тяжёлое для VLC (смена потока, остановка) — в фоновой очереди; экран тем временем его не ждёт. */
    private fun vlcBg(block: () -> Unit) {
        vlcBusy.incrementAndGet()
        vlcStopper.execute { try { runCatching(block) } finally { vlcBusy.decrementAndGet() } }
    }
    /** VLC занят сменой/остановкой потока: прямой вопрос к нему сейчас подвесил бы экран. */
    val vlcIsBusy: Boolean get() = vlcBusy.get() > 0

    /**
     * Экран исчезает, а VLC занят сменой/остановкой потока: его окно само зовёт setVideoTrack(-1) и ждёт секунды — «зависание».
     * Обнуляем его счётчик картинок, тогда он не ждёт, а дорожку выключаем в фоне следом.
     */
    fun freePicture() {
        if (!vlcIsBusy) return
        val m = mp
        runCatching { voutCount.setInt(m, 0) }.onFailure { android.util.Log.e("KinoPlay", "mVoutCount", it) }
        vlcBg { if (!m.vlcVout.areViewsAttached()) m.setVideoTrackEnabled(false) }
    }

    /**
     * Отвязать картинку от экрана (звук идёт дальше), не подвешивая экран. Видеодорожку выключаем только в фоне:
     * на главном потоке VLC мог ждать сеть дольше 6 секунд — «зависание» при сворачивании в мини-плеер.
     */
    fun dropPicture() {
        val m = mp
        if (runCatching { m.vlcVout.areViewsAttached() }.getOrDefault(false)) {
            vlcBusy.incrementAndGet()
            detachNow(m) { vlcBusy.decrementAndGet() }
        }
        runCatching { m.detachViews() }
    }

    /** Экрана у видео нет — картинку не декодируем (в фоне). */
    fun videoOff() { val m = mp; vlcBg { if (!m.vlcVout.areViewsAttached()) m.setVideoTrackEnabled(false) } }

    /** Картинка снова нужна. */
    fun showPicture() = vlcDo { if (mp.videoTrack == -1) mp.setVideoTrackEnabled(true) }

    /** Дорожки звука и субтитров и какие из них включены (-1 — выключено). */
    data class Tracks(val audio: List<MediaPlayer.TrackDescription> = emptyList(), val spu: List<MediaPlayer.TrackDescription> = emptyList(),
                      val audioId: Int = -1, val spuId: Int = -1)
    /** Последний известный список. VLC о дорожках спрашиваем только в фоне: на главном потоке этот вопрос ждал смену потока — «зависание». */
    @Volatile var tracks = Tracks(); private set
    @Volatile private var tracksGen = 0   // номер запуска: ответ про прежнее видео не берём
    private val tracksAsked = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Перечитать дорожки (в очереди VLC, то есть после смены потока); [then] — на главном потоке, если видео за это время не сменили. */
    fun refreshTracks(then: (() -> Unit)? = null) {
        if (!tracksAsked.compareAndSet(false, true) && then == null) return   // уже в очереди
        val gen = tracksGen; val m = mp
        vlcStopper.execute {
            tracksAsked.set(false)
            val t = runCatching {
                Tracks(m.audioTracks?.filter { it.id >= 0 }.orEmpty(), m.spuTracks?.filter { it.id >= 0 }.orEmpty(), m.audioTrack, m.spuTrack)
            }.getOrNull() ?: return@execute
            handler.post {
                if (gen != tracksGen) return@post
                tracks = t; listener?.onTracks(); then?.invoke()
            }
        }
    }
    fun pickAudio(id: Int) { tracks = tracks.copy(audioId = id); vlcDo { mp.setAudioTrack(id) } }
    fun pickSpu(id: Int) { tracks = tracks.copy(spuId = id); vlcDo { mp.setSpuTrack(id) } }

    fun setSubDelay(ms: Long) = vlcDo { mp.setSpuDelay(ms * 1000) }

    private fun lenNow(): Long = ext?.lenMs ?: durationMs

    /**
     * Место, где видео стояло на паузе, когда экран ушёл (заставка, сон, «Домой»). Декодер картинки и звук система к этому времени забрала,
     * и обычное «играть» давало застывший кадр без звука — поэтому поток открываем заново с этого места. −1 — не нужно.
     */
    private var parked = -1L
    fun park(paused: Boolean = !isPlayingNow()) {   // сразу после pause() VLC ещё говорит «играет» — тогда paused = true
        if (ext != null || current() == null || !paused) return
        val at = posNow(); if (at > 0 && durationMs > 0) {
            parked = at; com.kino.app.Trail.add("плеер", "экран ушёл на паузе, место ${fmtMs(at)}")
            // старый поток закрываем совсем: иначе после заставки VLC оживлял его декодер на том же экране рядом с новым —
            // на слабой приставке звук шёл, а картинка стояла
            val gen = tracksGen; val m = mp
            vlcBg { if (parked >= 0 && gen == tracksGen) m.stop() }
        }
    }
    val isParked: Boolean get() = parked >= 0
    private fun unpark(): Boolean {
        val at = parked; if (at < 0 || ext != null) return false
        com.kino.app.Trail.add("плеер", "после заставки — открываю заново с ${fmtMs(at)}")
        playCurrent(at, keepQuality = true)
        return true
    }

    fun play() { if (unpark()) return; focusForNow(); ext?.let { it.play(); updateSession(); return }; vlcDo { mp.play() }; updateSession() }
    fun pause() { ext?.let { it.pause(); updateSession(); return }; vlcDo { mp.pause() }; savePos(); updateSession() }

    /** Сразу, а если VLC сейчас занят сменой потока — следом за ней в фоне (иначе экран ждал бы). */
    private fun vlcDo(block: () -> Unit) { if (vlcBusy.get() > 0) vlcBg(block) else runCatching(block) }
    fun toggle() { if (isPlayingNow()) pause() else play() }

    private var seekTarget = 0L
    private var seekAt = 0L

    /**
     * Сторож зацикливания: время само откатилось назад (без перемотки) — второй раз за минуту
     * тихо открываем поток заново с самого дальнего места +1 с.
     */
    private var loopFar = 0L
    private var loopLast = -1L
    private var loopBacks = 0
    private var loopFirstAt = 0L
    private var loopReopenAt = 0L
    /** Когда поток последний раз догружался посреди просмотра (не при старте и не после перемотки). */
    private var rebufAt = 0L
    private var netLoops = 0
    private var netLoopAt = 0L
    private val loopCheck = object : Runnable {
        override fun run() {
            handler.postDelayed(this, 1000)
            if (ext != null) return
            val playing = runCatching { mp.isPlaying }.getOrDefault(false)
            val t = vlcTime()
            if (!playing || t < 0 || durationMs <= 0) return
            val now = System.currentTimeMillis()
            if (now - seekAt < 4000) { loopFar = maxOf(t, seekTarget); loopLast = t; return }   // идёт наша перемотка
            if (loopLast >= 0 && t < loopLast - 1500 && t < loopFar - 1500) {
                if (now - loopFirstAt > 60_000) { loopFirstAt = now; loopBacks = 0 }
                loopBacks++
                // сторож сам открывает поток заново со 2-го отката — это восстановление, не ошибка (в журнал, не на экран)
                android.util.Log.i("KinoYT", "loop: back to $t (far $loopFar), #$loopBacks")
                if (loopBacks >= 2) {
                    loopBacks = 0
                    // недавно не хватало данных — это медленный интернет, а не цикл: переоткрытие выбросило бы уже загруженное.
                    // Больше двух раз за 3 минуты — всё же открываем заново
                    if (now - netLoopAt > 180_000) netLoops = 0
                    if (now - rebufAt < 60_000 && netLoops < 2) {
                        netLoops++; netLoopAt = now
                        prefs().edit().putLong("net_slow_at", now).apply()
                        com.kino.app.Trail.add("плеер", "откат из-за медленной сети — не переоткрываю")
                        listener?.onInfo("Медленный интернет — загружаю…")
                        loopFar = t; loopLast = t
                        return
                    }
                    // переоткрытие не помогло (снова цикл за 2 мин) — это уже ошибка, видна в режиме разработчика
                    if (now - loopReopenAt < 120_000) android.util.Log.w("KinoYT", "loop persists after reopen at $t (far $loopFar)")
                    loopReopenAt = now
                    val to = (loopFar + 1000).coerceAtMost(durationMs - 1000)
                    seekAt = now; seekTarget = to; loopLast = -1L
                    playCurrent(to, keepQuality = true)
                    return
                }
            }
            loopLast = t
            if (t > loopFar) loopFar = t
        }
    }

    // ---------------- картинка застыла, а звук идёт ----------------

    private var frozenShown = -1
    private var frozenAt = 0L
    private var frozenFrom = 0L
    private var frozenUri: String? = null
    private var frozenMoved = false   // в этом видео кадры точно менялись (а не обложка у музыки)
    private var frozenFixes = 0

    /** Время идёт, а новых кадров на экране нет 6 с: открываем заново с этого места, во второй раз — программным декодером. */
    private val frozenCheck = object : Runnable {
        override fun run() {
            handler.postDelayed(this, 2000)
            if (ext != null || parked >= 0 || vlcIsBusy) return
            val uri = current()?.uri ?: return
            if (uri != frozenUri) { frozenUri = uri; frozenMoved = false; frozenFixes = 0; frozenShown = -1 }
            val now = System.currentTimeMillis()
            if (!isPlayingNow() || !mp.vlcVout.areViewsAttached() || bufPct < 100f || now - seekAt < 8000) { frozenShown = -1; return }
            val shown = runCatching { mp.media?.let { m -> try { m.stats?.displayedPictures } finally { m.release() } } }.getOrNull() ?: return
            val t = vlcTime()
            if (shown > 50) frozenMoved = true
            if (shown != frozenShown) { frozenShown = shown; frozenAt = now; frozenFrom = t; return }
            if (!frozenMoved || frozenFixes >= 2 || now - frozenAt < 6000 || t - frozenFrom < 4000) return
            if (runCatching { mp.videoTrack }.getOrDefault(-1) == -1) return   // видео выключено
            frozenFixes++; frozenShown = -1
            if (frozenFixes == 2) swDecode = true
            com.kino.app.Trail.add("плеер", "картинка застыла на ${fmtMs(frozenFrom)}, звук идёт — открываю заново ($frozenFixes)")
            android.util.Log.i("KinoPlay", "frozen picture at=$frozenFrom shown=$shown fix=$frozenFixes")
            playCurrent(frozenFrom, keepQuality = true)
        }
    }

    fun seekTo(ms: Long) {
        ext?.let { e -> e.seekTo(ms.coerceIn(0, if (e.lenMs > 0) e.lenMs - 500 else Long.MAX_VALUE)); updateSession(); return }
        if (durationMs <= 0) return
        if (parked >= 0) parked = ms.coerceIn(0, durationMs - 500)
        seekTarget = ms.coerceIn(0, durationMs - 500); seekAt = System.currentTimeMillis()
        loopFar = seekTarget; loopBacks = 0; loopLast = -1L   // перемотали сами — это не цикл
        val to = seekTarget; vlcDo { mp.setTime(to) }
        updateSession(to)
    }

    /** Несколько нажатий подряд складываются: пока поток догружается, vlcTime() ещё старый. */
    fun seekBy(ms: Long) {
        ext?.let { e -> seekTo(e.timeMs + ms); return }
        val base = if (System.currentTimeMillis() - seekAt < 2500) seekTarget else vlcTime()
        seekTo(base + ms)
    }

    /** Куда перематываем сейчас (для полосы, пока поток догружается), или -1. */
    fun pendingSeek(): Long = if (System.currentTimeMillis() - seekAt < 2500) seekTarget else -1L

    fun setSpeed(r: Float) { rate = r; ext?.setRate(r); vlcDo { mp.setRate(r) }; updateSession() }

    /** качество, выбранное руками: держим его при обновлении ссылки и на следующих сериях (0 — не выбирали) */
    private var pickedH = 0

    fun setQuality(i: Int) {
        if (i !in qualities.indices) return
        qualityIdx = i
        pickedH = maxOf(qualities[i].height, qualities[i].maxHeight)
        prefs().edit().putInt("qualityH", qualities[i].height.coerceAtLeast(qualities[i].maxHeight)).apply()
        val pos = posNow()
        playCurrent(pos, keepQuality = true)
    }

    fun setHwDecoding(on: Boolean) {
        hw = on
        prefs().edit().putBoolean("hw", on).apply()
        playCurrent(vlcTime(), keepQuality = true)
    }

    // ---------------- YouTube: субтитры, пропуск спонсоров, история в аккаунте (как в SmartTube) ----------------

    /** отрезки SponsorBlock текущего ролика (для шкалы и кнопки «Пропустить») */
    @Volatile var sponsor: List<Triple<Long, Long, String>> = emptyList()
        private set
    private val skipped = HashSet<Long>()

    private fun youtubeExtras(item: Item) {
        sponsor = emptyList(); skipped.clear(); listener?.onSegments()
        handler.removeCallbacks(sponsorCheck)
        val u = item.uri
        Thread {
            // субтитры YouTube — дорожками в меню «Субтитры»
            val subs = YouTube.subtitles(u)
            if (subs.isNotEmpty()) handler.post {
                if (current()?.uri != u || ext != null) return@post
                subs.forEach { (_, url) -> vlcDo { mp.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, Uri.parse(url), false) } }
            }
            // SponsorBlock
            if (prefs().getBoolean("sponsorblock", true)) {
                val seg = YouTube.sponsorSegments(u, Segments.wanted(this))
                if (seg.isNotEmpty()) handler.post {
                    if (current()?.uri == u) { sponsor = seg; handler.post(sponsorCheck); listener?.onSegments() }
                }
            }
        }.start()
        // история в аккаунте YouTube: посмотрели 15 секунд — отмечаем
        handler.removeCallbacks(markWatched)
        handler.postDelayed(markWatched, 15_000)
    }

    private val sponsorCheck = object : Runnable {
        override fun run() {
            val seg = sponsor
            if (seg.isEmpty()) return
            val t = posNow()
            // сами пропускаем только «Пропускать сразу»; «Спрашивать» — кнопка в плеере
            for ((a, b, cat) in seg) if (t in a until b - 500 && a !in skipped && Segments.mode(this@PlaybackService, cat) == Segments.AUTO) {
                skipped += a
                ext?.seekTo(b) ?: vlcDo { mp.setTime(b) }
                listener?.onInfo("Пропущено: " + YouTube.sponsorName(cat))
                break
            }
            handler.postDelayed(this, 500)
        }
    }

    private var historyWarned = false
    private var historyOk = false
    private val markWatched = Runnable {
        val u = current()?.uri ?: return@Runnable
        if (!YouTube.isYoutube(u) || !prefs().getBoolean("yt_history", true)) return@Runnable
        val id = Repo.bare(u).removePrefix("youtube:").takeIf { it.length == 11 } ?: return@Runnable
        Thread {
            if (!YtAccount.signedIn()) {   // без входа история в YouTube не пишется — сказать об этом один раз
                if (!historyWarned) { historyWarned = true; handler.post { listener?.onInfo("История YouTube не сохраняется: войдите в аккаунт YouTube (⚙ → Аккаунт)") } }
                return@Thread
            }
            runCatching { YtAccount.markWatched(id) }.onSuccess {
                // проверяем по-настоящему: ролик появился в «Вы → История» аккаунта?
                Thread.sleep(4000)
                val there = runCatching { YtAccount.inHistory(id) }
                android.util.Log.i("KinoYT", "history check $id → ${there.getOrNull()} ${there.exceptionOrNull()?.message.orEmpty()}")
                when (there.getOrNull()) {
                    true -> if (!historyOk) { historyOk = true; handler.post { listener?.onInfo("✓ Записано в историю YouTube") } }
                    false -> handler.post { listener?.onInfo("История YouTube: запрос принят, но ролика в истории нет. Проверьте, не приостановлена ли история в аккаунте (YouTube → Вы → История)") }
                    else -> if (!historyOk) { historyOk = true; handler.post { listener?.onInfo("Записано в историю YouTube") } }
                }
                com.kino.app.data.YtContinue.refreshSoon(applicationContext)
            }.onFailure { e ->
                android.util.Log.w("KinoYT", "history failed", e)
                handler.post { listener?.onInfo("История YouTube: не записалось — ${e.message}") }
            }
        }.start()
    }

    // ---------------- видео «стоит»: картинки нет, время не идёт ----------------

    /** самая дальняя позиция этого запуска; ловим «конец» без воспроизведения */
    @Volatile private var maxTime = 0L
    /** последняя причина, почему YouTube не отдал ссылки (для сообщения и отчёта) */
    @Volatile var lastResolveError: String? = null
    private var earlyStep = 0

    /** Звук отдельной дорожкой (YouTube): шаг запасного варианта и что сейчас подключено. */
    private var audioStep = 0
    private var audioNow: String? = null

    /**
     * Видео идёт, а звука нет (дорожка не загрузилась или выключена) — у части музыкальных роликов.
     * Включаем найденную дорожку; если её нет — та же напрямую, потом другие дорожки, с того же места.
     */
    private var audioPolls = 0
    private var audioPoked = false      // дорожку уже перевключали
    private var audioFrom = -1L         // с какого места видео пошло
    /** Проверяем, пока звук не подтвердится: на проекторе видео может начаться и через 10 секунд. */
    private val audioCheck = object : Runnable {
        override fun run() {
            if (audioNow == null || ext != null || ++audioPolls > 120) return
            handler.postDelayed(this, 1500)
            if (vlcIsBusy || !runCatching { mp.isPlaying }.getOrDefault(false)) return
            val t = vlcTime()
            if (t <= 0) return
            // перемотка на место продолжения — отсчёт заново
            if (audioFrom < 0 || t < audioFrom || System.currentTimeMillis() - seekAt < 2500) { audioFrom = t; return }
            if (t - audioFrom < 2000) return    // видео идёт меньше 2 секунд — звук ещё мог не подойти
            val m = mp; val gen = tracksGen
            refreshTracks {
                vlcStopper.execute {
                    val sound = soundPlayed(m)
                    handler.post { if (gen == tracksGen) checkAudio(sound) }
                }
            }
        }
    }

    /** Дошёл ли звук до динамика; null — плеер не ведёт счёт. */
    private fun soundPlayed(m: MediaPlayer): Boolean? = runCatching {
        val media = m.media ?: return null
        try {
            val st = media.stats ?: return null
            if (st.decodedVideo <= 0 && st.decodedAudio <= 0) null else st.playedAbuffers > 0
        } finally { media.release() }
    }.getOrNull()

    private fun checkAudio(sound: Boolean?) {
        if (audioNow == null || !runCatching { mp.isPlaying }.getOrDefault(false)) return
        val real = tracks.audio
        val q = qualities.getOrNull(qualityIdx)
        when {
            real.isNotEmpty() && tracks.audioId < 0 -> {
                android.util.Log.w("KinoYT", "звук был выключен — включаю"); audioFrom = -1L; pickAudio(real[0].id)
            }
            real.isNotEmpty() && sound != false -> handler.removeCallbacks(audioCheck)   // звук есть
            // дорожка есть, но молчит — включить её заново, видео не прерывая
            real.isNotEmpty() && !audioPoked -> {
                audioPoked = true; audioFrom = -1L
                android.util.Log.w("KinoYT", "дорожка молчит — включаю заново")
                val id = tracks.audioId; vlcDo { mp.setAudioTrack(-1); mp.setAudioTrack(id) }
            }
            tooManyRestarts() -> handler.removeCallbacks(audioCheck)
            q != null && audioStep < 1 + q.audioAlts.size -> {
                audioStep++
                android.util.Log.i("KinoYT", "нет звука — запасной вариант $audioStep/${1 + q.audioAlts.size}")
                val at = vlcTime().coerceAtLeast(0L); val u = current()?.uri
                if (audioStep != 1 || u == null || !YouTube.isYoutube(u)) { playCurrent(at, keepQuality = true); return }
                // прежняя ссылка на звук устарела или отказана: берём свежие, качество оставляем
                handler.removeCallbacks(audioCheck)
                val token = loadToken
                Thread {
                    YouTube.forget(u)
                    val l = runCatching { YouTube.checked(u) }.getOrNull()
                    handler.post {
                        if (token != loadToken || current()?.uri != u) return@post
                        l?.indexOfFirst { it.height == q.height }?.takeIf { it >= 0 }?.let { i -> qualities = l; qualityIdx = i }
                        playCurrent(at, keepQuality = true)
                    }
                }.start()
            }
            else -> {
                handler.removeCallbacks(audioCheck)
                android.util.Log.w("KinoYT", "нет звука — запасные варианты кончились")
                listener?.onInfo("Звук не загрузился — попробуйте другое качество в меню плеера")
            }
        }
    }
    /** YouTube напрямую, без посредника (если с ним не пошло) */
    private var noChunk = false

    /**
     * Видео «закончилось», не начавшись: пробуем по очереди — свежие ссылки, другой способ (HLS),
     * без посредника; не вышло — сообщаем причину (код ответа сервера), чтобы было что прислать в отчёте.
     */
    private var midEndTries = 0
    private var midEndAt = 0L
    /** Повторять текущее видео. */
    var loopOne = false
    /** Автоперезапусков одного ролика за минуту — защита от зацикливания (видео «прыгает» назад каждые несколько секунд). */
    private val restarts = ArrayList<Long>()
    private var restartsUri: String? = null
    private fun tooManyRestarts(): Boolean {
        val u = current()?.uri; val now = System.currentTimeMillis()
        if (u != restartsUri) { restartsUri = u; restarts.clear() }
        restarts.removeAll { now - it > 60_000 }
        restarts += now
        if (restarts.size <= 4) return false
        android.util.Log.w("KinoYT", "слишком много перезапусков — останавливаю восстановление")
        return true
    }

    /** Ошибка для зрителя — и в журнал как ошибка (в режиме разработчика всплывёт с подробностями). */
    private fun err(m: String) { android.util.Log.e("KinoPlay", m); com.kino.app.Trail.add("плеер", "ОШИБКА: $m"); listener?.onError(m) }

    // ---------------- медленный интернет: ждём и повторяем ту же ссылку, на сайт сами не уходим ----------------

    /** Заполнение буфера VLC, %: меньше 100 — ждёт данные. */
    @Volatile private var bufPct = 100f
    /** Последнее показанное место (после обрыва VLC отвечает 0). */
    @Volatile private var lastPos = 0L
    private var netTry = 0
    private var netAt = 0L
    private var netUri: String? = null
    private var reopenAt = 0L
    private var stallTold = false
    private val reopen = Runnable { playCurrent(reopenAt, keepQuality = true) }

    /** За последние 6 часов видео вставало из-за сети — держим больший запас. */
    private fun slowNet() = System.currentTimeMillis() - prefs().getLong("net_slow_at", 0L) < 6 * 3600_000L
    private fun netWaiting() = bufPct < 100f || StreamProxy.waitingNet

    private fun resumeAt(): Long = when {
        pendingStart > 0 || System.currentTimeMillis() < noSaveUntil -> maxOf(startedAt, lastPos)   // до сохранённого места ещё не дошли
        else -> lastPos
    }

    /** Та же ссылка с того же места через 2, 5 и 10 секунд. false — попытки кончились. */
    private fun retryNet(at: Long): Boolean {
        val u = current()?.uri ?: return false
        val now = System.currentTimeMillis()
        if (u != netUri || now - netAt > 180_000) netTry = 0
        if (netTry >= 3) return false
        netUri = u; netAt = now
        prefs().edit().putLong("net_slow_at", now).apply()
        val wait = longArrayOf(2000, 5000, 10_000)[netTry++]
        com.kino.app.Trail.add("плеер", "связь прервалась на ${fmtMs(at)}, попытка $netTry из 3")
        listener?.onInfo("Связь прервалась — продолжу с ${fmtMs(at)} (попытка $netTry из 3)")
        reopenAt = at
        handler.removeCallbacks(reopen); handler.postDelayed(reopen, wait)
        return true
    }

    private var freshUri: String? = null
    private var freshAt = 0L
    private var freshN = 0

    /** Ролик YouTube по новой ссылке с того же места: старая устарела или сменилась сеть (Wi‑Fi ↔ мобильная). false — три раза не помогло. */
    private fun freshYoutube(at: Long): Boolean {
        val u = current()?.uri ?: return false
        val now = System.currentTimeMillis()
        if (u != freshUri || now - freshAt > 180_000) freshN = 0
        if (freshN >= 3) return false
        freshUri = u; freshAt = now; freshN++
        com.kino.app.Trail.add("плеер", "YouTube: беру свежую ссылку, место ${fmtMs(at)}")
        listener?.onInfo("Видео остановилось — беру свежую ссылку")
        YouTube.forgetCaches(); playCurrent(at)
        return true
    }

    private fun netErr(at: Long) {
        val m = "Интернет слишком медленный или связь пропала. Место ${fmtMs(at)} сохранено."
        com.kino.app.Trail.add("плеер", "ОШИБКА СЕТИ на ${fmtMs(at)}")
        listener?.onNetError(m, at)
    }

    /** «Повторить» в окне о связи; [q] — номер качества, если зритель выбрал ниже. */
    fun retry(at: Long, q: Int? = null) {
        netTry = 0; midEndTries = 0; stallStep = 0; restarts.clear()
        if (q != null && q in qualities.indices) { qualityIdx = q; pickedH = maxOf(qualities[q].height, qualities[q].maxHeight) }
        playCurrent(at, keepQuality = true)
    }

    /** Ближайшее качество ниже нынешнего (для окна о связи) или null. */
    fun lowerQuality(): Int? {
        val h = qualities.getOrNull(qualityIdx)?.let { if (it.url == null && it.maxHeight == 0) qualities[bestIndex(qualities)] else it }?.height ?: return null
        return qualities.withIndex().filter { it.value.height in 1 until h }.maxByOrNull { it.value.height }?.index
    }

    private fun midEnd(at: Long) {
        val it = current() ?: return
        // ссылка годная, подвёл интернет — новую у сайта не просим
        if (StreamProxy.trouble == StreamProxy.NET) { if (!retryNet(at)) netErr(at); return }
        if (tooManyRestarts()) { err("Видео постоянно обрывается. Попробуйте другое качество или откройте позже."); return }
        listener?.onInfo("Связь с видео прервалась — продолжаю с ${at / 60000}:${"%02d".format(at / 1000 % 60)}")
        val yt = YouTube.isYoutube(it.uri)
        if (yt) { if (StreamProxy.trouble != StreamProxy.DENIED || !freshYoutube(at)) { YouTube.forgetCaches(); playCurrent(at, keepQuality = true) }; return }
        // сайт: ссылка могла протухнуть — свежая со страницы продолжит с текущего места
        if (referer.startsWith("http") && listener?.onNeedFreshLink() == true) return
        playCurrent(at, keepQuality = true)
    }

    private fun earlyFail() {
        val it = current() ?: return
        if (StreamProxy.trouble == StreamProxy.NET) { val at = resumeAt(); if (!retryNet(at)) netErr(at); return }
        android.util.Log.w("KinoYT", "early end step=$earlyStep q=$qualityIdx/${qualities.size} uri=${it.uri}")
        com.kino.app.Trail.add("плеер", "видео сразу закончилось, попытка $earlyStep")
        val yt = YouTube.isYoutube(it.uri)
        val hls = qualities.indexOfLast { q -> q.height == 0 && q.url != null }
        when {
            tooManyRestarts() -> err("Видео постоянно обрывается. Попробуйте другое качество или откройте позже.")
            earlyStep == 0 -> {
                earlyStep = 1
                if (yt) YouTube.forgetCaches()
                listener?.onInfo("Видео не загрузилось — пробую ещё раз")
                // уже шло — с того же места (а не с сохранённого: у музыки место не сохраняется)
                playCurrent(if (maxTime > 5000) maxTime else -1L)
                earlyStep = 1
            }
            yt && earlyStep == 1 && hls >= 0 && hls != qualityIdx -> {
                earlyStep = 2
                listener?.onInfo("Пробую другой способ загрузки (HLS)")
                qualityIdx = hls; playCurrent(keepQuality = true)
            }
            yt && earlyStep <= 2 && !noChunk -> {
                earlyStep = 3; noChunk = true
                qualityIdx = preferredQuality(qualities)
                listener?.onInfo("Пробую напрямую, без посредника")
                playCurrent(keepQuality = true)
            }
            !yt -> if (listener?.onNeedFreshLink() != true) err("Видео не загрузилось. Попробуйте другое качество или источник.")
            else -> {
                earlyStep = 4
                val q = qualities.getOrNull(0)
                Thread {
                    val v = YouTube.check(q?.url); val a = q?.audio?.let { YouTube.check(it) }
                    val info = "клиент ${YouTube.clientOf(q?.url)}, видео: $v" + (a?.let { ", звук: $it" } ?: "") + ", вариантов: ${qualities.size}"
                    handler.post {
                        err("YouTube не отдал это видео ($info).\nЕсли повторяется — «Сообщить об ошибке» в меню ⋮ (пришлите этот текст) или откройте ролик как сайт.")
                    }
                }.start()
            }
        }
    }
    private var earlyUri: String? = null
    private var stallSince = 0L
    private var lastTime = -1L
    private var stallStep = 0
    /** программное декодирование только для этого видео (не меняет настройку) */
    private var swDecode = false

    /**
     * Играет, а время стоит 15 с: пробуем по очереди — программное декодирование,
     * страницу сайта во встроенном браузере. Качество сами не снижаем: его выбирает зритель. Чтобы не сидеть перед чёрным экраном без объяснений.
     */
    private val stallCheck = object : Runnable {
        override fun run() {
            handler.postDelayed(this, 2000)
            val t = vlcTime()
            val playing = runCatching { mp.isPlaying }.getOrDefault(false)
            // фильм из облака играет, а длины нет («LIVE») — открываем его как файл, тогда есть и длина, и перемотка
            current()?.uri?.let { u ->
                if (ext == null && playing && durationMs <= 0 && t > 1000 && asFile != u && Build.VERSION.SDK_INT >= 26 && com.kino.app.data.HomeCloud.mine(u)) {
                    asFile = u
                    playCurrent(if (pendingStart > 0) pendingStart else t, keepQuality = true)
                    return
                }
            }
            if (!playing || t != lastTime) { lastTime = t; stallSince = 0L; stallTold = false; if (t > 5000) stallStep = 0; return }
            val now = System.currentTimeMillis()
            if (stallSince == 0L) { stallSince = now; return }
            if (now - stallSince < 15_000) return
            // данные ещё идут из сети — дело не в декодере: ждём до 45 с, потом открываем ту же ссылку заново
            val yt = current()?.uri?.let { u -> YouTube.isYoutube(u) } == true
            if (if (yt) StreamProxy.waitingNet || StreamProxy.trouble == StreamProxy.NET else netWaiting() || cloudFile) {
                if (!stallTold) {
                    stallTold = true
                    prefs().edit().putLong("net_slow_at", now).apply()
                    com.kino.app.Trail.add("плеер", "жду данные из сети")
                    listener?.onInfo("Медленный интернет — загружаю…")
                }
                if (now - stallSince < 45_000) return
                stallSince = 0L; stallTold = false
                val at = resumeAt()
                if (!retryNet(at)) { vlcDo { mp.pause() }; netErr(at) }
                return
            }
            stallSince = 0L
            when {
                yt && StreamProxy.trouble == StreamProxy.DENIED -> if (!freshYoutube(t)) netErr(resumeAt())
                stallStep <= 1 && hw && !swDecode -> {
                    stallStep = 2; swDecode = true
                    listener?.onInfo("Видео не идёт — пробую программное декодирование")
                    playCurrent(t, keepQuality = true)
                }
                stallStep <= 2 && referer.startsWith("http") -> {
                    stallStep = 3
                    if (listener?.onNeedFreshLink() != true) netErr(resumeAt())
                }
                stallStep <= 2 -> {
                    stallStep = 3
                    // YouTube: берём свежую ссылку; не помогло — окно с «Повторить», место не теряется
                    if (!yt) err("Видео не идёт: сервер не отдаёт поток. Попробуйте другое качество или источник.")
                    else if (!freshYoutube(t)) netErr(resumeAt())
                }
            }
        }
    }

    /** Остановить и убрать уведомление. */
    fun close() {
        handler.removeCallbacks(reopen)
        handler.removeCallbacks(stallCheck); handler.removeCallbacks(loopCheck); handler.removeCallbacks(audioCheck); handler.removeCallbacks(frozenCheck)
        handler.removeCallbacks(sponsorCheck); handler.removeCallbacks(markWatched)
        savePos()
        dropSolo()
        handler.removeCallbacks(saver)
        // после остановки плеер говорит «позиция 0» — дальше ничего не сохраняем, иначе место просмотра затрётся
        durationMs = 0L
        val m = mp
        val gen = tracksGen
        if (!vlcIsBusy) runCatching { m.pause() }   // занят — ждать не будем: остановка всё равно следом в очереди
        dropPicture()
        // в фоне; если за это время включили другое видео — его не трогаем
        vlcBg { if (gen == tracksGen) m.stop() }
        AudioManagerCompat.abandonAudioFocusRequest(am, focusRequest)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
        listener?.onClosed()
        stopSelf()
    }

    private fun requestFocus() { AudioManagerCompat.requestAudioFocus(am, focusRequest) }
    /** Взять звук для того, кто играет сейчас; плеер YouTube берёт его сам. */
    private fun focusForNow() {
        if (ext?.ownFocus != true) { requestFocus(); return }
        resumeOnFocus = false
        AudioManagerCompat.abandonAudioFocusRequest(am, focusRequest)
    }

    // ---------------- события ----------------

    private fun onEvent(ev: MediaPlayer.Event) {
        when (ev.type) {
            MediaPlayer.Event.Playing, MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected -> refreshTracks()
        }
        when (ev.type) {
            MediaPlayer.Event.Playing -> { com.kino.app.Trail.add("плеер", "играет"); ext = null; updateSession() }   // снова играет наш плеер — плеер YouTube отцепляем
            MediaPlayer.Event.Paused -> updateSession()
            MediaPlayer.Event.LengthChanged -> { if (parked < 0 || ev.lengthChanged > 0) durationMs = ev.lengthChanged; updateSession() }
            MediaPlayer.Event.TimeChanged -> {
                if (maxTime - startedAt < 3000 && ev.timeChanged - startedAt >= 3000) android.util.Log.i("KinoYT", "playing ok t=${ev.timeChanged} q=$qualityIdx/${qualities.size}")
                if (ev.timeChanged > 0) lastPos = ev.timeChanged
                if (ev.timeChanged > maxTime) maxTime = ev.timeChanged; applyPendingStart()
                // после обрыва снова отыграли 2 минуты — связь наладилась, следующий обрыв считаем заново (длинный фильм может оборваться не раз)
                if (midEndTries > 0 && ev.timeChanged - midEndAt > 120_000) midEndTries = 0
            }
            MediaPlayer.Event.Buffering -> {
                bufPct = ev.buffering
                if (bufPct < 100f && maxTime - startedAt > 3000 && System.currentTimeMillis() - seekAt > 10_000) rebufAt = System.currentTimeMillis()
                Awake.ping(this) }   // грузится — лаунчеру: заставку не включать
            MediaPlayer.Event.EndReached -> {
                // «закончилось», так и не начав играть — это сбой загрузки, а не конец ролика
                if (maxTime - startedAt < 3000 && (durationMs <= 0 || durationMs > 10_000)) {
                    handler.post { earlyFail() }
                    listener?.onVlcEvent(ev); return
                }
                // «Повтор» (как в YouTube) — то же видео сначала
                if (loopOne && current() != null) { handler.post { playCurrent(0L, keepQuality = true) }; listener?.onVlcEvent(ev); return }
                // «Видео закончилось» посреди просмотра: поток оборвался (ссылка протухла, сеть, посредник) —
                // это не конец ролика. Тихо открываем заново с того же места (до 3 раз на ролик).
                val at = vlcTime().coerceAtLeast(maxTime)
                if (durationMs > 60_000 && at in 5_000 until durationMs - 20_000) {
                    // обычное восстановление — не ошибка (в «Режиме разработчика» не всплывает, в журнале остаётся)
                    if (midEndTries < 3) {
                        midEndTries++; midEndAt = at
                        android.util.Log.i("KinoYT", "mid end at=$at dur=$durationMs try=$midEndTries")
                        handler.post { midEnd(at) }
                        listener?.onVlcEvent(ev); return
                    }
                    // попытки кончились — это ошибка, а не конец ролика: не отмечаем просмотренным и не листаем дальше
                    android.util.Log.w("KinoYT", "mid end: не удалось продолжить at=$at dur=$durationMs")
                    if (StreamProxy.trouble == StreamProxy.NET) handler.post { netErr(at) }
                    else handler.post { err("Видео обрывается на ${at / 60000}:${"%02d".format(at / 1000 % 60)}. Проверьте интернет и попробуйте ещё раз.") }
                    listener?.onVlcEvent(ev); return
                }
                markWatched(index)
                // таймер сна «в конце видео»: дальше ничего не включаем
                if (sleepAtEnd) {
                    sleepAtEnd = false; sleepLabel = null; sleptAtEnd = true
                    handler.post { if (current()?.uri?.let { u -> YouTube.isYoutube(u) } == true) listener?.onYoutubeEnded() ?: close() else listener?.onClosed() ?: close() }
                    listener?.onVlcEvent(ev); return
                }
                // YouTube без автоперехода: не листаем очередь сами — показываем «Дальше», выбор за вами (очередь — играет)
                val ytStop = current()?.uri?.let { u -> YouTube.isYoutube(u) } == true && !prefs().getBoolean("yt_autoplay", true) && !hasQueued()
                if (ytStop) handler.post { listener?.onYoutubeEnded() ?: close() }
                else if (index < items.lastIndex) handler.post { index++; freshItem = true; playCurrent() }
                else handler.post {
                    when {
                        listener == null -> close()
                        // YouTube закончился — не закрываем, а показываем, что смотреть дальше (выбор за вами)
                        current()?.uri?.let { u -> YouTube.isYoutube(u) } == true -> listener?.onYoutubeEnded()
                        else -> listener?.onClosed()
                    }
                }
            }
            MediaPlayer.Event.EncounteredError -> {
                com.kino.app.Trail.add("плеер", "VLC: ошибка потока")
                if (StreamProxy.trouble == StreamProxy.NET) {
                    val at = resumeAt()
                    handler.post { if (!retryNet(at)) netErr(at) }
                    listener?.onVlcEvent(ev); return
                }
                val u = qualities.getOrNull(qualityIdx)?.url ?: current()?.uri
                // видео с сайта: старая ссылка протухла — тихо берём свежую со страницы
                if (referer.startsWith("http") && !YouTube.isYoutube(current()?.uri.orEmpty()) && listener?.onNeedFreshLink() == true) {
                    listener?.onVlcEvent(ev); return
                }
                Thread {
                    val chk = if (u?.startsWith("http") == true) YouTube.check(u) else ""
                    android.util.Log.e("KinoYT", "vlc error q=$qualityIdx/${qualities.size} url=${u?.take(120)} check=$chk")
                    val why = when {
                        chk.startsWith("HTTP 4") -> "Сервер не отдаёт видео ($chk): ссылка устарела, закрыта или нужна страница сайта."
                        chk.startsWith("HTTP 5") -> "Сервер видео сейчас не работает ($chk). Попробуйте позже."
                        chk.isNotEmpty() && !chk.startsWith("HTTP") -> "Нет связи с сервером видео ($chk)."
                        else -> "Плеер не смог открыть это видео (формат или повреждённый файл)."
                    }
                    handler.post { err(why) }
                }.start()
            }
        }
        listener?.onVlcEvent(ev)
    }

    private var resumeTries = 0
    private var startFallback: String? = null   // ролик, где перемотка не берётся — тогда стартуем сразу с места

    /** Поток начал играть — перемотать на место продолжения и убедиться, что попали. */
    private fun applyPendingStart() {
        val target = pendingStart
        if (target <= 0 || durationMs <= 0 || vlcTime() <= 0) return
        pendingStart = 0
        if (target >= durationMs - 5000) { noSaveUntil = 0; return }
        resumeSeek(target)
    }

    private fun resumeSeek(target: Long) {
        val uri = current()?.uri
        noSaveUntil = System.currentTimeMillis() + 60_000
        val since = System.currentTimeMillis()
        if (kotlin.math.abs(vlcTime() - target) > 3000) { seekTarget = target; seekAt = System.currentTimeMillis(); vlcDo { mp.setTime(target) } }
        handler.postDelayed(object : Runnable { override fun run() {
            if (current()?.uri != uri || startedAt != target) return   // уже другое видео или «Сначала»
            // перемотка ещё догружается (медленный интернет): повторная сбросила бы уже загруженное
            if (netWaiting() && System.currentTimeMillis() - since < 40_000) { handler.postDelayed(this, 1800); return }
            val now = vlcTime()
            // на месте: перемотка встаёт на ближайший ключевой кадр, у YouTube они через 2–5 с — попасть на 4 с раньше нормально
            // (раньше это считалось промахом: лишняя повторная перемотка — рывок и «ошибка» в режиме разработчика)
            if (now >= target - 6000 && now <= target + 20_000) {
                noSaveUntil = System.currentTimeMillis() + 2500; resumeTries = 0
                updateSession()
                return
            }
            resumeTries++
            android.util.Log.i("KinoYT", "resume seek missed: at=$now want=$target try=$resumeTries")
            when {
                resumeTries < 5 -> resumeSeek(target)                       // ещё раз
                resumeTries == 5 && uri != null && startFallback != uri -> { // перемотка не берётся — открыть сразу с места
                    startFallback = uri; startMedia(current()!!, target)
                }
                else -> { noSaveUntil = 0; android.util.Log.w("KinoYT", "resume seek failed: want=$target")
                    listener?.onInfo("Не удалось перейти на ${fmtMs(target)} — перемотайте вручную") }
            }
        } }, 1800)
    }

    /** «Продолжить с …» в вопросе: проверить, что стоим на этом месте (если нет — перемотать и проверить ещё раз). */
    fun ensureResume(at: Long) {
        if (ext != null) return   // YtHls сразу стартовал с этого места
        startedAt = at; resumeTries = 0
        if (durationMs > 0 && vlcTime() > 0) { pendingStart = 0; resumeSeek(at) } else pendingStart = at
    }

    private fun fmtMs(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

    /** «Сначала» в вопросе о продолжении. */
    fun restartFromBeginning() {
        resumeAsk = 0; pendingStart = 0; noSaveUntil = 0
        ext?.seekTo(0) ?: vlcDo { mp.setTime(0) }
        current()?.let { c -> progressKeys(c).forEach { k -> Repo.progress[k]?.apply { position = 0; time = System.currentTimeMillis() } }; Repo.saveProgress() }
        startedAt = 0
        updateSession()
    }

    // ---------------- прогресс ----------------

    /**
     * Ключи прогресса. Ссылки на поток с сайтов часто содержат одноразовый токен и меняются при каждом
     * открытии, поэтому позицию храним ещё и по «странице сайта + название» и по ссылке без параметров.
     */
    private fun progressKeys(it: Item, forRead: Boolean = false): List<String> = Repo.progressKeys(it.uri, it.name, referer, forRead)

    private fun resumePos(it: Item): Long {
        // самая свежая запись среди всех ключей
        val p = progressKeys(it, forRead = true).mapNotNull { k -> Repo.progress[k] }.maxByOrNull { it.time } ?: return 0
        if (p.watched || p.position < 5000) return 0
        if (p.duration > 0 && p.position > p.duration - 10_000) return 0
        return p.position
    }

    /** Сейчас играет музыка (YouTube «Музыка»): место не запоминаем — в следующий раз снова с начала. */
    @Volatile var musicNow = false

    fun savePos() {
        if (!::mp.isInitialized) return
        if (musicNow) return
        val it = current() ?: return
        val e = ext
        val durationMs = e?.lenMs ?: durationMs   // плеер YouTube (YtEmbed) — его время
        if (durationMs <= 0) return
        if (e == null && (pendingStart > 0 || System.currentTimeMillis() < noSaveUntil)) return // ещё не перемотали на сохранённое место
        val pos = e?.timeMs ?: vlcTime()
        // 0 / −1 — плеер остановлен или ещё не начал: не затираем сохранённое место
        // («Сначала» сбрасывает позицию отдельно, в restartFromBeginning)
        if (pos <= 0) return
        val now = System.currentTimeMillis()
        // досмотрели больше 80 % — отметить в Trakt (один раз за видео)
        if (pos > durationMs * 0.8 && durationMs > 5 * 60_000 && traktSent.add(it.uri) && com.kino.app.data.Trakt.signedIn(this)) {
            val t = titleId?.let { id -> Repo.get(id) }
            val name = it.name; val ctx = applicationContext
            Thread { runCatching { com.kino.app.data.Trakt.markWatched(ctx, if (t != null && !t.isMovie) "${t.name} $name" else (t?.name ?: name), t?.tmdbId ?: 0, t?.isMovie) } }.start()
        }
        progressKeys(it).forEach { k ->
            val pr = Repo.progress.getOrPut(k) { Progress() }
            pr.position = pos; pr.duration = durationMs; pr.time = now
            pr.watched = Repo.seen(pos, durationMs) || (creditsAt > 0 && pos >= creditsAt)
        }
        Repo.saveProgress()
        com.kino.app.data.HomeCloud.seen(it.uri, pos, durationMs)
    }

    private fun markWatched(i: Int) {
        val t = catalogTitle()
        val src = t?.sources?.firstOrNull { it.id == sourceId }
        if (t != null && src != null) Repo.setWatched(t, src, i, true)
        else items.getOrNull(i)?.let {
            Repo.progress.getOrPut(it.uri) { Progress() }.apply { watched = true; position = 0; time = System.currentTimeMillis() }
            Repo.saveProgress()
        }
    }

    private fun catalogTitle() = titleId?.let { Repo.get(it) }

    // ---------------- качество ----------------

    /** remember — как в прошлый раз, best — наилучшее, ask — спрашивать (старт с лучшего), data — экономия трафика */
    fun qualityMode(): String = prefs().getString("quality_mode", "best")!!

    /** URL, который сейчас играет (с учётом выбранного качества) — для скачивания. */
    fun streamUrl(): String? {
        val it = current() ?: return null
        val q = qualities.getOrNull(qualityIdx)
        return q?.url ?: if (LinkResolver.isMulti(it.uri)) it.uri.substringAfterLast(']').substringBefore(',').trim() else it.uri
    }

    /**
     * Потолок качества для этого устройства: выше экрана смысла нет, а 4K/1440p (VP9) на слабых приставках
     * и проекторах не успевают декодироваться — видео стоит. Мало памяти — не выше 720p.
     */
    private fun deviceMaxHeight(): Int {
        val dm = resources.displayMetrics
        val short = minOf(dm.widthPixels, dm.heightPixels)
        val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val lowMem = am.isLowRamDevice || mi.totalMem < 1_600L * 1024 * 1024
        val screen = when { short <= 800 -> 720; short <= 1200 -> 1080; short <= 1600 -> 1440; else -> 2160 }
        return if (lowMem) minOf(screen, 720) else screen
    }

    private fun bestIndex(q: List<Quality>): Int {
        val cap = deviceMaxHeight()
        val fit = q.withIndex().filter { it.value.height in 1..cap }
        if (fit.isNotEmpty()) return fit.maxByOrNull { it.value.height * 10L + (it.value.bw / 1_000_000).coerceAtMost(9) }!!.index
        val withH = q.withIndex().filter { it.value.height > 0 }
        if (withH.isNotEmpty()) return withH.minByOrNull { it.value.height }!!.index
        // только ограничения DASH: «Авто» без ограничения — лучшее
        val auto = q.indexOfFirst { it.maxHeight == 0 && it.height == 0 }
        return if (auto >= 0) auto else 0
    }

    private fun lowestIndex(q: List<Quality>): Int {
        val withH = q.withIndex().filter { it.value.height > 0 }
        if (withH.isNotEmpty()) return withH.minByOrNull { it.value.height }!!.index
        val caps = q.withIndex().filter { it.value.maxHeight > 0 }
        return caps.minByOrNull { it.value.maxHeight }?.index ?: 0
    }

    /** «Авто» (если есть) или ближайшее не выше сохранённого; без настройки — лучшее. */
    private fun preferredQuality(q: List<Quality>): Int {
        if (q.isEmpty()) return 0
        if (pickedH > 0) q.withIndex().filter { it.value.height in 1..pickedH }.maxByOrNull { it.value.height }?.let { return it.index }
        // YouTube: «Качество по умолчанию» из Настроек YouTube — лучшее, но не выше выбранного
        val ytCap = prefs().getInt("yt_max_h", 0)
        if (ytCap > 0 && current()?.uri?.let { YouTube.isYoutube(it) } == true) {
            q.withIndex().filter { it.value.height in 1..ytCap }.maxByOrNull { it.value.height }?.let { return it.index }
        }
        when (qualityMode()) {
            "best", "ask" -> return bestIndex(q)
            "data" -> return lowestIndex(q)
        }
        val pref = prefs().getInt("qualityH", 0)
        if (pref <= 0) {
            // слабое устройство (проектор): «лучшее» = не выше экрана. Больше экран не покажет, а 4K/1440p — это
            // VP9/AV1 без аппаратного декодера: рывки, нагрев и нехватка памяти. 1080p и ниже — H.264 (аппаратно).
            if (!com.kino.app.data.DeviceTier.strong(this)) {
                val dm = resources.displayMetrics
                val cap = maxOf(720, minOf(1080, minOf(dm.widthPixels, dm.heightPixels)))
                q.withIndex().filter { it.value.height in 1..cap }.maxByOrNull { it.value.height }?.let { return it.index }
            }
            return 0
        }
        val i = q.indexOfFirst { it.height in 1..pref }
        return if (i >= 0) i else q.lastIndex
    }

    // ---------------- шторка ----------------

    private fun openPlayerIntent(): PendingIntent = PendingIntent.getActivity(this, 0,
        Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_FROM_SERVICE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun action(a: String, code: Int): PendingIntent = PendingIntent.getService(this, code,
        Intent(this, PlaybackService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun subtitleText(): String = buildString {
        if (items.size > 1) append("${index + 1} из ${items.size}")
        qualities.getOrNull(qualityIdx)?.takeIf { qualityIdx > 0 }?.let { if (isNotEmpty()) append(" · "); append(it.label.substringBefore(" ·")) }
    }

    /** @param at место, куда только что перемотали: VLC ещё говорит старое время, и шторка показывала бы его */
    private fun updateSession(at: Long = -1L) {
        val it = current() ?: return
        val playing = isPlayingNow()
        session.setMetadata(MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, it.name)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, it.name)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitleText().ifBlank { "Kino Player" })
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, lenNow())
            .build())
        var actions = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_FAST_FORWARD or PlaybackStateCompat.ACTION_REWIND
        if (lenNow() > 0) actions = actions or PlaybackStateCompat.ACTION_SEEK_TO
        actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_NEXT // нет следующего — перемотка вперёд
        session.setPlaybackState(PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                (if (at >= 0) at else posNow()).coerceAtLeast(0), if (playing) rate else 0f)
            .build())
        showNotification(playing)
    }

    private fun showNotification(playing: Boolean) {
        val it = current() ?: return
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.n_play)
            .setContentTitle(it.name)
            .setContentText(subtitleText().ifBlank { "Kino Player" })
            .setContentIntent(openPlayerIntent())
            .setDeleteIntent(action(A_CLOSE, 6))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(playing)
            .addAction(R.drawable.n_prev, "Предыдущий", action(A_PREV, 1))
            .addAction(R.drawable.n_rew, "−10 с", action(A_REW, 2))
            .addAction(if (playing) R.drawable.n_pause else R.drawable.n_play, if (playing) "Пауза" else "Играть", action(A_TOGGLE, 3))
            .addAction(R.drawable.n_fwd, "+30 с", action(A_FWD, 4))
            .addAction(R.drawable.n_next, "Следующий", action(A_NEXT, 5))
            .setStyle(androidx.media.app.NotificationCompat.MediaStyle()
                .setMediaSession(session.sessionToken)
                .setShowActionsInCompactView(1, 2, 3))
            .build()

        if (!foreground) {
            runCatching {
                ServiceCompat.startForeground(this, NOTIF_ID, n,
                    if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
                foreground = true
            }
        } else runCatching { NotificationManagerCompat.from(this).notify(NOTIF_ID, n) }
    }

    /** Этот фильм облака по ссылке не отдаёт длину — открываем как файл. */
    private var asFile: String? = null
    /** Сейчас играет файл, который облако ещё докачивает из сети. */
    private var cloudFile = false

    private fun closePfd() { if (cloudFile) com.kino.app.data.HomeCloud.cut(); runCatching { pfd?.close() }; pfd = null }

    companion object {
        /** Остановка плеера в фоне, по порядку (stop → release). */
        internal val vlcStopper = java.util.concurrent.Executors.newSingleThreadExecutor()

        private val voutCount by lazy { MediaPlayer::class.java.getDeclaredField("mVoutCount").apply { isAccessible = true } }

        /** Отвязать картинку ДО остановки в фоне. Иначе экран, закрываясь, сам отвязывает её через VLC,
         *  а тот ждёт, пока фоновая остановка отпустит плеер (сеть — секунды): «зависание» на главном потоке. */
        fun detachNow(m: org.videolan.libvlc.MediaPlayer, done: () -> Unit = {}) {
            if (!runCatching { m.vlcVout.areViewsAttached() }.getOrDefault(false)) { done(); return }
            val off = java.util.concurrent.CountDownLatch(1)
            vlcStopper.execute {
                // даже если опоздали: новое окно включит дорожку следом (showPicture встаёт в ту же очередь)
                try { runCatching { m.setVideoTrackEnabled(false) } } finally { off.countDown(); done() }
            }
            // обычно это миллисекунды; VLC занят — не ждём, счётчик картинок в нуле не даёт ему ждать самому
            runCatching { off.await(400, java.util.concurrent.TimeUnit.MILLISECONDS) }
            runCatching { voutCount.setInt(m, 0) }.onFailure { android.util.Log.e("KinoPlay", "mVoutCount", it) }
            runCatching { m.vlcVout.detachViews() }
        }

        /** Запущенная служба (для мини-плеера: играет ли что-то сейчас). */
        @Volatile var instance: PlaybackService? = null

        const val CHANNEL = "player"
        const val NOTIF_ID = 42
        const val A_TOGGLE = "kino.toggle"
        const val A_NEXT = "kino.next"
        const val A_PREV = "kino.prev"
        const val A_FWD = "kino.fwd"
        const val A_REW = "kino.rew"
        const val A_CLOSE = "kino.close"
    }
}
