package com.kino.app.player

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.net.HttpURLConnection
import java.net.URL

/**
 * YouTube в нашем плеере: ссылку «Поделиться» из приложения YouTube разбираем (NewPipe Extractor)
 * в прямые потоки — без рекламы и с нашим интерфейсом. Высокие качества идут без звука, звук
 * подключаем отдельной дорожкой.
 */
object YouTube {
    private val re = Regex("""(?i)^https?://([a-z0-9-]+\.)?(youtube\.com|youtu\.be|youtube-nocookie\.com)/""")
    fun isYoutube(url: String) = re.containsMatchIn(url.trim())

    @Volatile private var inited = false
    private fun init() {
        if (inited) return
        synchronized(this) {
            if (!inited) {
                NewPipe.init(Http, Localization("ru", "RU"), ContentCountry("RU"))
                inited = true
            }
        }
    }

    private class Cached(val at: Long, val info: StreamInfo)
    private val cache = HashMap<String, Cached>()

    /** Сведения о видео (5 минут храним: название нужно раньше, чем плеер начнёт играть). */
    fun info(url: String): StreamInfo {
        val key = url.trim()
        fun known() = synchronized(cache) { cache[key]?.takeIf { System.currentTimeMillis() - it.at < 5 * 60_000L }?.info }
        known()?.let { return it }
        // YouTube этот ролик только что не отдал — сразу к запасному плееру, а не разбирать впустую ещё раз
        refused[key]?.takeIf { System.currentTimeMillis() - it.at < 3 * 60_000L && it.signed == YtAccount.signedIn() }?.let { throw it.e }
        // тот же ролик уже разбирают (плеер и подписи просят его одновременно) — ждём, а не разбираем второй раз
        return synchronized(busy.getOrPut(key) { Any() }) { try { known() ?: load(key) } catch (e: Exception) {
            if (e.javaClass.simpleName.contains("ContentNotAvailable")) { if (refused.size > 200) refused.clear(); refused[key] = No(System.currentTimeMillis(), YtAccount.signedIn(), e) }
            throw e
        } finally { busy.remove(key) } }
    }

    private class No(val at: Long, val signed: Boolean, val e: Exception)
    private val refused = java.util.concurrent.ConcurrentHashMap<String, No>()
    private val busy = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /** Ссылки ролика не пошли — в следующий раз взять свежие. */
    fun forget(url: String) { refused.remove(url.trim()); synchronized(cache) { cache.remove(url.trim()) } }

    private fun load(key: String): StreamInfo {
        init()
        val i = try {
            StreamInfo.getInfo(NewPipe.getServiceByUrl(key), key)
        } catch (e: Exception) {
            // «Подтвердите, что вы не робот» — с вашим входом в YouTube (куки браузера Kino) обычно пускает
            // «Видео недоступно» (UNPLAYABLE) — часть роликов YouTube отдаёт только вошедшему: официальное приложение их играет
            val n = e.javaClass.simpleName; val m = e.message ?: ""
            val bot = isBotCheck(e)
            val na = n.contains("ContentNotAvailable") || m.contains("UNPLAYABLE") || m.contains("LOGIN_REQUIRED")
            // причину — в окно отказа: если и встроенный плеер YouTube не включит ролик, там предложат войти
            if (bot) videoId(key)?.let { refusals[it] = "LOGIN_REQUIRED: YouTube просит подтвердить, что вы не робот" }
            if (!(bot || na) || !YtAccount.signedIn()) throw e
            android.util.Log.i("KinoYT", "$n — retry with account cookies")
            withAccount.set(true)
            try { StreamInfo.getInfo(NewPipe.getServiceByUrl(key), key) } finally { withAccount.set(false) }
        }
        synchronized(cache) { cache[key] = Cached(System.currentTimeMillis(), i) }
        videoId(key)?.let { refusals.remove(it) }
        return i
    }

    /** «Обновить»: забыть сохранённое (сведения о роликах, похожие). */
    fun forgetCaches() {
        refused.clear()
        synchronized(cache) { cache.clear() }
        synchronized(relCache) { relCache.clear() }
    }

    /**
     * Музыка ли это — как решает сам YouTube: категория ролика «Музыка», каналы-«темы» YouTube Music
     * («Исполнитель - Topic»), VEVO. Музыку всегда включаем с начала. Берётся из уже загруженных сведений.
     */
    fun isMusic(url: String): Boolean {
        val i = synchronized(cache) { cache[url.trim()]?.info } ?: return false
        val cat = runCatching { i.category }.getOrNull().orEmpty()
        val up = i.uploaderName.orEmpty()
        return cat.equals("Music", true) || cat.equals("Музыка", true) ||
            up.endsWith(" - Topic", true) || up.endsWith(" - Тема", true) || up.contains("VEVO", true)
    }

    fun title(url: String): String? = runCatching { info(url).name }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Обычный звук (AAC/Opus), не Dolby: ec-3/ac-3 (itag 256/258/328/380) многие устройства не играют. */
    private fun plainAudio(a: org.schabi.newpipe.extractor.stream.AudioStream): Boolean {
        val c = runCatching { a.codec }.getOrNull().orEmpty().lowercase()
        val itag = runCatching { a.itag }.getOrDefault(0)
        return !(c.startsWith("ec-3") || c.startsWith("ac-3") || c.startsWith("eac3") || c.startsWith("ac3") || itag in setOf(256, 258, 325, 328, 380))
    }

    fun qualities(url: String): List<PlaybackService.Quality> {
        val i = info(url)
        val out = ArrayList<PlaybackService.Quality>()
        val audios = i.audioStreams
            // без Dolby (ec-3/ac-3, у клипов VEVO): телефон через Bluetooth/динамик его часто не воспроизводит — видео идёт без звука
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && plainAudio(it) }
            // основная дорожка (не дубляж), лучшая по битрейту; m4a надёжнее webm на старых ТВ
            .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                runCatching { it.audioTrackType?.name == "ORIGINAL" }.getOrDefault(false)
            }.thenByDescending { (it.format?.suffix == "m4a") }.thenByDescending { it.averageBitrate })
            .map { it.content }.distinct()
        val audio = audios.firstOrNull()
        val alts = audios.drop(1).take(3)
        val seen = HashSet<Int>()
        // видео без звука + отдельный звук: все качества до 4K
        if (audio != null) {
            i.videoOnlyStreams
                .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height > 0 }
                // при равной высоте — mp4 (H.264) раньше webm (VP9): его умеет любой ТВ
                .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream> { it.height }
                    .thenByDescending { it.format?.suffix == "mp4" })
                .forEach { v ->
                    if (seen.add(v.height)) out += PlaybackService.Quality(label(v.height, v.fps), v.content, v.height, audio = audio, audioAlts = alts)
                }
        }
        // обычные потоки со звуком (обычно 360p) — запасной вариант
        i.videoStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height > 0 }
            .sortedByDescending { it.height }
            .forEach { v -> if (seen.add(v.height)) out += PlaybackService.Quality(label(v.height, v.fps), v.content, v.height) }
        // HLS — только запасной вариант в конце: у обычных роликов звук в нём отдельной группой,
        // и VLC такой плейлист часто не открывает. У прямых эфиров других ссылок нет.
        val sorted = out.sortedByDescending { it.height }.toMutableList()
        if (!i.hlsUrl.isNullOrBlank()) sorted += PlaybackService.Quality(if (sorted.isEmpty()) "Авто" else "Авто (HLS, запасной)", i.hlsUrl)
        android.util.Log.i("KinoYT", "qualities ${sorted.size}: " + sorted.joinToString { it.label + "/" + clientOf(it.url) } + " hls=" + !i.hlsUrl.isNullOrBlank() +
            " audio=" + i.audioStreams.joinToString { "${runCatching { it.itag }.getOrDefault(0)}:${runCatching { it.codec }.getOrNull()}" })
        if (sorted.isEmpty()) throw LinkResolver.NoVideo()
        return sorted
    }

    /** YouTube отказал в этой ссылке. Нет связи или сервер занят — это не отказ. */
    private fun denied(url: String) = check(url).let { it == "HTTP 403" || it == "HTTP 404" || it == "HTTP 410" }

    /**
     * То же, что [qualities], но звук проверен: видео и звук — разные ссылки, и звук YouTube иногда не отдаёт (403), хотя видео идёт.
     * Раньше ролик начинался немым. Отказано — другая дорожка, нет рабочих — свежие ссылки.
     */
    fun checked(url: String): List<PlaybackService.Quality> {
        var l = qualities(url)
        for (fresh in 0..1) {
            val q = l.firstOrNull { it.audio != null } ?: return l
            if (!denied(q.audio!!)) return l
            val alt = q.audioAlts.firstOrNull { !denied(it) }
            android.util.Log.i("KinoYT", "звук отказан (403): " + if (alt != null) "беру другую дорожку" else "беру свежие ссылки")
            if (alt != null) return l.map { if (it.audio == null) it else it.copy(audio = alt, audioAlts = it.audioAlts.filter { a -> a != alt }) }
            if (fresh == 1) return l
            forget(url); l = qualities(url)
        }
        return l
    }

    /**
     * Потоки для ExoPlayer (Shorts): на каждое качество — кодек, который умеет почти любое устройство (H.264, затем VP9, AV1).
     * height здесь — короткая сторона кадра: у вертикального 1080p YouTube пишет высоту 1920. Поток HLS, если есть, — последним, с высотой 0.
     */
    fun shortStreams(url: String): List<PlaybackService.Quality> {
        val i = info(url)
        fun side(v: org.schabi.newpipe.extractor.stream.VideoStream) = if (v.width > 0 && v.height > 0) minOf(v.width, v.height) else v.height
        fun rank(v: org.schabi.newpipe.extractor.stream.VideoStream) = runCatching { v.codec }.getOrNull().orEmpty().let { if (it.startsWith("avc")) 0 else if (it.startsWith("vp")) 1 else if (it.startsWith("av01")) 3 else 2 }
        val audio = i.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && plainAudio(it) }
            .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> { runCatching { it.audioTrackType?.name == "ORIGINAL" }.getOrDefault(false) }
                .thenByDescending { it.format?.suffix == "m4a" }.thenByDescending { it.averageBitrate }).firstOrNull()?.content
        val out = ArrayList<PlaybackService.Quality>()
        if (audio != null) i.videoOnlyStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && side(it) > 0 }
            .groupBy { side(it) }.forEach { (h, l) -> l.minByOrNull { rank(it) }!!.let { out += PlaybackService.Quality("${h}p", it.content, h, audio = audio) } }
        i.videoStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && side(it) > 0 }
            .forEach { v -> if (out.none { it.height == side(v) }) out += PlaybackService.Quality("${side(v)}p", v.content, side(v)) }
        out.sortByDescending { it.height }
        if (!i.hlsUrl.isNullOrBlank()) out += PlaybackService.Quality("Авто", i.hlsUrl)
        if (out.isEmpty()) throw LinkResolver.NoVideo()
        return out
    }

    /**
     * Для скачивания: видео mp4 (H.264) не выше maxH + звук m4a — их можно склеить в обычный .mp4,
     * который откроется где угодно. Если раздельных нет — готовый поток со звуком (обычно 360p).
     * @return (видео, звук или null, высота)
     */
    fun downloadPair(url: String, maxH: Int): Triple<String, String?, Int> {
        val i = info(url)
        val a = i.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format?.suffix == "m4a" && plainAudio(it) }
            .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                runCatching { it.audioTrackType?.name == "ORIGINAL" }.getOrDefault(false)
            }.thenByDescending { it.averageBitrate }).firstOrNull()?.content
        val v = i.videoOnlyStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format?.suffix == "mp4" &&
                it.height in 1..maxH && (it.codec?.startsWith("avc") != false) }
            .maxByOrNull { it.height * 1000 + it.fps }
        if (a != null && v != null) return Triple(v.content, a, v.height)
        val muxed = i.videoStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.format?.suffix == "mp4" }
            .maxByOrNull { it.height } ?: throw LinkResolver.NoVideo()
        return Triple(muxed.content, null, muxed.height)
    }

    // ---------- обзор: поиск, каналы, подписки ----------

    /** Ролик в списке. date — мс (0 — неизвестно). */
    data class Vid(val url: String, val title: String, val channel: String, val channelUrl: String,
                   val thumb: String?, val duration: Long, val views: Long, val date: Long, val dateText: String,
                   val avatar: String? = null,
                   /** сколько уже посмотрено в аккаунте YouTube, % (−1 — неизвестно) */
                   val progress: Int = -1)

    data class Chan(val url: String, val name: String, val avatar: String?, val subs: Long = -1)

    private fun best(imgs: List<org.schabi.newpipe.extractor.Image>?): String? =
        imgs?.filter { it.url.isNotBlank() }?.maxByOrNull { if (it.height > 0) minOf(it.height, 480) else 1 }?.url

    private fun vid(i: org.schabi.newpipe.extractor.stream.StreamInfoItem) = Vid(
        i.url, i.name, i.uploaderName.orEmpty(), i.uploaderUrl.orEmpty(), best(i.thumbnails),
        i.duration, i.viewCount,
        runCatching { i.uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() ?: 0L }.getOrDefault(0L),
        com.kino.app.ui.Ago.text(i.textualUploadDate).orEmpty(),
        best(i.uploaderAvatars)
    )

    private fun yt(): org.schabi.newpipe.extractor.StreamingService { init(); return NewPipe.getService(0) }

    /** Поиск: ролики и каналы. */
    /**
     * Поиск как на YouTube: каналы отдельно; ролики и плейлисты (сезоны сериалов и т. п.) — в порядке выдачи.
     * В ленте: Vid — ролик, Chan с адресом …list=… — плейлист (4-е поле — число видео).
     */
    fun search(q: String): Pair<List<Any>, List<Chan>> {
        val s = yt()
        val info = org.schabi.newpipe.extractor.search.SearchInfo.getInfo(s, s.searchQHFactory.fromQuery(q))
        val feed = ArrayList<Any>(); val c = ArrayList<Chan>()
        for (it in info.relatedItems) when (it) {
            is org.schabi.newpipe.extractor.stream.StreamInfoItem -> if (!it.isShortFormContent) feed += vid(it)
            is org.schabi.newpipe.extractor.channel.ChannelInfoItem -> c += Chan(it.url, it.name, best(it.thumbnails), it.subscriberCount)
            is org.schabi.newpipe.extractor.playlist.PlaylistInfoItem -> feed += Chan(it.url, it.name, best(it.thumbnails), it.streamCount)
        }
        return feed to c
    }

    /** Канал: сведения и свежие ролики (вкладка «Видео»). */
    fun channel(url: String): Pair<Chan, List<Vid>> {
        val s = yt()
        val ci = org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(s, url)
        val ch = Chan(ci.url, ci.name, best(ci.avatars), ci.subscriberCount)
        val tab = ci.tabs.firstOrNull { it.contentFilters.contains(org.schabi.newpipe.extractor.channel.tabs.ChannelTabs.VIDEOS) }
            ?: return ch to emptyList()
        val ti = org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getInfo(s, tab)
        return ch to ti.relatedItems.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>().map { vid(it) }
    }

    /** ID канала (UC…) по ссылке вида /@имя. */
    fun channelInfoId(url: String): String = org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(yt(), url).id

    /** Аватар канала (для подписок из выгрузки Google, где его нет). */
    fun channelAvatar(url: String): String? = runCatching {
        best(org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(yt(), url).avatars)
    }.getOrNull()

    /** Новое в подписках: лента каждого канала (быстрый RSS), параллельно, свежие сверху. */
    fun feed(channels: List<String>): List<Vid> {
        val s = yt()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6)
        try {
            val futures = channels.map { url ->
                pool.submit<List<Vid>> {
                    // быстрый путь — RSS канала; YouTube его иногда отключает → читаем вкладку «Видео» канала
                    val rss = runCatching {
                        val f = s.getFeedExtractor(url) ?: return@runCatching emptyList<Vid>()
                        f.fetchPage()
                        f.initialPage.items.map { vid(it) }
                    }.getOrDefault(emptyList())
                    rss.ifEmpty { runCatching { channel(url).second.take(12) }.getOrDefault(emptyList()) }
                }
            }
            val until = System.currentTimeMillis() + 90_000
            return futures.flatMap { f -> runCatching { f.get((until - System.currentTimeMillis()).coerceAtLeast(1), java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(emptyList()) }
                .distinctBy { it.url }.sortedByDescending { it.date }
        } finally { pool.shutdownNow() }
    }

    /** Похожие ролики (как «дальше» на YouTube) — для бесконечной ленты в плеере. */
    /** Субтитры ролика (VTT): русские и английские, свои раньше автоматических. Пара: подпись → ссылка. */
    fun subtitles(url: String): List<Pair<String, String>> = runCatching {
        info(url).subtitles
            .filter { it.format == org.schabi.newpipe.extractor.MediaFormat.VTT }
            .filter { val l = it.languageTag.lowercase(); l.startsWith("ru") || l.startsWith("en") || l.startsWith("uk") }
            .sortedWith(compareBy({ if (it.languageTag.lowercase().startsWith("ru")) 0 else 1 }, { if (it.isAutoGenerated) 1 else 0 }))
            .take(4)
            .map { (it.displayLanguageName ?: it.languageTag) + (if (it.isAutoGenerated) " (авто)" else "") to it.content }
    }.getOrDefault(emptyList())

    /** SponsorBlock: отрезки с рекламой спонсора, самопиаром, просьбами подписаться, заставками (как в SmartTube). */
    fun sponsorSegments(url: String, wanted: List<String>): List<Triple<Long, Long, String>> = runCatching {
        val id = com.kino.app.data.Repo.bare(url).removePrefix("youtube:").takeIf { it.length == 11 } ?: return emptyList()
        if (wanted.isEmpty()) return emptyList()
        val cats = java.net.URLEncoder.encode(org.json.JSONArray(wanted).toString(), "UTF-8")
        val c = URL("https://sponsor.ajay.app/api/skipSegments?videoID=$id&categories=$cats").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        if (c.responseCode != 200) return emptyList()
        val a = org.json.JSONArray(c.inputStream.bufferedReader().use { it.readText() })
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i); val seg = o.optJSONArray("segment") ?: return@mapNotNull null
            Triple((seg.getDouble(0) * 1000).toLong(), (seg.getDouble(1) * 1000).toLong(), o.optString("category"))
        }.filter { it.second - it.first > 1000 }
    }.getOrDefault(emptyList())

    fun sponsorName(cat: String) = Segments.name(cat).lowercase()

    private val relCache = HashMap<String, Pair<Long, List<Vid>>>()

    /**
     * Похожие ролики. Только страница ролика, без разбора ссылок на видео: полный разбор (расшифровка
     * подписи) тяжёлый — на слабой приставке несколько таких подряд вешали экран и роняли Kino по памяти.
     */
    /** Проверка ссылки на поток для отчёта: код ответа или причина, почему нет связи. */
    fun check(url: String?): String {
        if (url.isNullOrBlank()) return "нет ссылки"
        return runCatching {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 10000
            c.setRequestProperty("Range", "bytes=0-1000")
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
            val code = c.responseCode; c.disconnect()
            "HTTP $code"
        }.getOrElse { e -> e.javaClass.simpleName + (e.message?.let { ": " + it.take(80) } ?: "") }
    }

    /** «Подтвердите, что вы не робот»: YouTube не отдаёт потоки этой сети — ролик включает его собственный плеер. */
    fun isBotCheck(e: Throwable) = e.javaClass.simpleName.contains("SignInConfirmNotBot") || (e.message ?: "").contains("not a bot", true)

    /** Понятное объяснение ошибки разбора YouTube. */
    fun explain(e: Throwable): String {
        val n = e.javaClass.simpleName
        val m = (e.message ?: "").take(160)
        return when {
            isBotCheck(e) ->
                "YouTube просит подтвердить, что вы не робот (так бывает с некоторых сетей/VPN). Откройте youtube.com в браузере Kino, войдите в аккаунт и попробуйте снова, или смените сеть. [$n]"
            n.contains("ReCaptcha") -> "YouTube показал капчу. Откройте youtube.com в браузере Kino и пройдите проверку. [$n]"
            n.contains("AgeRestricted") -> "Ролик 18+ — без входа YouTube его не отдаёт. [$n]"
            n.contains("GeographicRestriction") -> "Ролик недоступен в вашей стране. [$n]"
            n.contains("Private") -> "Это закрытое видео. [$n]"
            n.contains("ContentNotAvailable") || n.contains("Unavailable") -> "Видео недоступно: $m [$n]"
            e is java.net.UnknownHostException || e is java.net.SocketTimeoutException || e is java.net.ConnectException ->
                "Нет связи с YouTube: $m [$n]"
            else -> "не удалось получить ссылки на видео: $m [$n]"
        }
    }

    fun clientOf(url: String?): String = url?.let { android.net.Uri.parse(it).getQueryParameter("c") } ?: "?"

    data class Chapter(val startMs: Long, val title: String)
    /** Главы ролика (из описания/разметки YouTube). */
    fun chapters(url: String): List<Chapter> = runCatching {
        info(url).streamSegments.orEmpty().map { Chapter(it.startTimeSeconds * 1000L, it.title.orEmpty()) }.sortedBy { it.startMs }
    }.getOrDefault(emptyList())

    data class Comment(val author: String, val text: String, val likes: Int, val date: String, val avatar: String?)
    /** Комментарии (первая страница — ~20 самых популярных). */
    fun comments(url: String): List<Comment> {
        init()
        val ci = org.schabi.newpipe.extractor.comments.CommentsInfo.getInfo(NewPipe.getServiceByUrl(url.trim()), url.trim())
        return ci.relatedItems.orEmpty().map { c ->
            val raw = c.commentText?.content.orEmpty()
            val txt = if (android.os.Build.VERSION.SDK_INT >= 24) android.text.Html.fromHtml(raw, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                else @Suppress("DEPRECATION") android.text.Html.fromHtml(raw).toString()
            Comment(c.uploaderName.orEmpty(), txt.trim(), c.likeCount, com.kino.app.ui.Ago.text(c.textualUploadDate).orEmpty(), best(c.uploaderAvatars))
        }
    }

    /** Открытый плейлист — без входа (NewPipe). */
    fun playlist(url: String): Pair<String, List<Vid>> {
        init()
        val pi = org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(NewPipe.getServiceByUrl(url), url)
        return pi.name.orEmpty() to pi.relatedItems.orEmpty().filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>().map { vid(it) }
    }

    private val refusals = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Что YouTube ответил на запрос ролика, который он не отдал («LOGIN_REQUIRED: …»); пусто — не знаем. */
    fun refusal(id: String): String = refusals[id].orEmpty()

    fun videoId(url: String): String? = Regex("""(?:v=|youtu\.be/|shorts/|embed/|youtube:)([\w-]{11})""").find(url)?.groupValues?.get(1)

    fun related(url: String): List<Vid> {
        val k = url.trim()
        synchronized(relCache) { relCache[k]?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000L }?.let { return it.second } }
        val r = runCatching {
            val s = yt()
            val ex = s.getStreamExtractor(k)
            ex.fetchPage()
            val items = ex.relatedItems?.items.orEmpty()
            items.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>()
                .filter { !it.isShortFormContent && it.streamType != org.schabi.newpipe.extractor.stream.StreamType.LIVE_STREAM }
                .map { vid(it) }
        }.getOrDefault(emptyList()).ifEmpty {
            // новая разметка YouTube (lockupViewModel) экстрактор не понимает — берём со страницы сами
            val id = videoId(k)
            if (id == null) emptyList() else runCatching { YtAccount.related(id) }.getOrDefault(emptyList())
        }
        synchronized(relCache) { relCache[k] = System.currentTimeMillis() to r; if (relCache.size > 40) relCache.remove(relCache.keys.first()) }
        return r
    }

    /** «Главная» без аккаунта: популярное из доступных подборок YouTube. */
    /** Подсказки поиска, как в строке поиска YouTube. */
    fun suggest(q: String): List<String> = runCatching {
        init(); yt().suggestionExtractor.suggestionList(q).take(10)
    }.getOrDefault(emptyList())

    fun trending(): List<Vid> {
        val s = yt()
        val kl = s.kioskList
        val ids = listOf(kl.defaultKioskId) + kl.availableKiosks.filter { it != kl.defaultKioskId }
        for (id in ids) {
            val r = runCatching {
                val k = kl.getExtractorById(id, null)
                k.fetchPage()
                k.initialPage.items.filterIsInstance<org.schabi.newpipe.extractor.stream.StreamInfoItem>().map { vid(it) }
            }.getOrNull()
            if (!r.isNullOrEmpty()) return r
        }
        return emptyList()
    }

    private fun label(h: Int, fps: Int) = (if (h >= 2160) "4K" else "${h}p") + (if (fps > 30) " $fps" else "")

    /** Сеть для NewPipe на обычном HttpURLConnection — без лишних библиотек. */
    /** запросы этого потока идут с куки аккаунта YouTube */
    private val withAccount = ThreadLocal<Boolean>()

    private object Http : Downloader() {
        override fun execute(request: Request): Response {
            var u = request.url()
            var hops = 0
            while (true) {
                val c = URL(u).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 20000
                c.instanceFollowRedirects = false
                c.requestMethod = request.httpMethod()
                // заголовки NewPipe — как есть: свой User-Agent у каждого клиента YouTube (visionOS, Android…).
                // Раньше мы ставили свой UA и ДОБАВЛЯЛИ их — получался склеенный UA, и YouTube отказывал в видео.
                val hs = request.headers()
                for ((k, vs) in hs) vs.forEachIndexed { i, v -> if (i == 0) c.setRequestProperty(k, v) else c.addRequestProperty(k, v) }
                if (withAccount.get() == true && java.net.URL(u).host.endsWith("youtube.com")) {
                    YtAccount.cookies().takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Cookie", it) }
                    YtAccount.auth()?.let { a -> c.setRequestProperty("Authorization", a); c.setRequestProperty("X-Origin", "https://www.youtube.com") }
                }
                if (hs.keys.none { it.equals("User-Agent", true) })
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0")
                request.dataToSend()?.let { body ->
                    c.doOutput = true
                    c.outputStream.use { it.write(body) }
                }
                val code = c.responseCode
                if (code in 300..399 && hops++ < 5) {
                    val loc = c.getHeaderField("Location")
                    if (loc != null) { u = URL(URL(u), loc).toString(); c.disconnect(); continue }
                }
                val body = runCatching { (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } }.getOrNull() ?: ""
                val headers = c.headerFields.filterKeys { it != null }
                val msg = c.responseMessage ?: ""
                c.disconnect()
                if (code == 429) throw org.schabi.newpipe.extractor.exceptions.ReCaptchaException("YouTube просит подтверждение (капча)", u)
                return Response(code, msg, headers, kidsRetry(request, u, code, body) ?: body, u)
            }
        }

        /**
         * Детские ролики («made for kids») YouTube не отдаёт клиенту visionOS, которым пользуется NewPipe: UNPLAYABLE.
         * Раньше они шли через веб-плеер YouTube — на слабой приставке он тормозит. Клиенту IOS_PRODUCER YouTube их отдаёт
         * (так делает yt-dlp): H.264 до 1080p и AAC. Спрашиваем им тот же ролик и подменяем ответ; отказ — остаётся прежний ответ.
         */
        private fun kidsRetry(request: Request, u: String, code: Int, body: String): String? = runCatching {
            if (code != 200 || !u.contains("/youtubei/v1/player") || !body.contains("UNPLAYABLE")) return null
            fun status(b: String) = org.json.JSONObject(b).optJSONObject("playabilityStatus")?.optString("status")
            fun reason(b: String) = org.json.JSONObject(b).optJSONObject("playabilityStatus")?.optString("reason").orEmpty()
            if (status(body) != "UNPLAYABLE") return null
            val rq = org.json.JSONObject(String(request.dataToSend() ?: return null, Charsets.UTF_8))
            val client = rq.getJSONObject("context").getJSONObject("client")
            if (client.optString("clientName") != "VISIONOS") return null
            client.put("clientName", "IOS_PRODUCER").put("clientVersion", "0.147.945")
                .put("deviceModel", "iPhone16,2").put("osName", "iPhone").put("osVersion", "18.3.2.22D82")
            val c = URL(u).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15000; c.readTimeout = 20000
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("X-Goog-Api-Format-Version", "2")
                c.setRequestProperty("User-Agent", "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
                c.outputStream.use { it.write(rq.toString().toByteArray()) }
                val rc = c.responseCode
                val b = if (rc == 200) c.inputStream.bufferedReader().use { it.readText() } else ""
                val st = if (rc == 200) status(b) else "HTTP $rc"
                android.util.Log.i("KinoYT", "kids retry IOS_PRODUCER: $st")
                com.kino.app.Trail.add("youtube", "детский ролик, запасной способ: $st")
                rq.optString("videoId").takeIf { it.isNotEmpty() }?.let { id ->
                    if (st == "OK") refusals.remove(id) else refusals[id] = listOf(st.orEmpty(), if (rc == 200) reason(b) else "").filter { it.isNotBlank() }.joinToString(": ")
                }
                b.takeIf { st == "OK" }
            } finally { c.disconnect() }
        }.onFailure { android.util.Log.w("KinoYT", "kids retry failed: $it") }.getOrNull()
    }
}
