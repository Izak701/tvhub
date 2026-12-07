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
        synchronized(cache) { cache[key]?.takeIf { System.currentTimeMillis() - it.at < 5 * 60_000L }?.let { return it.info } }
        init()
        val i = StreamInfo.getInfo(NewPipe.getServiceByUrl(key), key)
        synchronized(cache) { cache[key] = Cached(System.currentTimeMillis(), i) }
        return i
    }

    fun title(url: String): String? = runCatching { info(url).name }.getOrNull()?.takeIf { it.isNotBlank() }

    fun qualities(url: String): List<PlaybackService.Quality> {
        val i = info(url)
        val out = ArrayList<PlaybackService.Quality>()
        // эфир / HLS — одна адаптивная ссылка со звуком
        if (!i.hlsUrl.isNullOrBlank()) out += PlaybackService.Quality("Авто", i.hlsUrl)
        val audio = i.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            // основная дорожка (не дубляж), лучшая по битрейту; m4a надёжнее webm на старых ТВ
            .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                runCatching { it.audioTrackType?.name == "ORIGINAL" }.getOrDefault(false)
            }.thenByDescending { (it.format?.suffix == "m4a") }.thenByDescending { it.averageBitrate })
            .firstOrNull()?.content
        val seen = HashSet<Int>()
        // видео без звука + отдельный звук: все качества до 4K
        if (audio != null) {
            i.videoOnlyStreams
                .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height > 0 }
                // при равной высоте — mp4 (H.264) раньше webm (VP9): его умеет любой ТВ
                .sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream> { it.height }
                    .thenByDescending { it.format?.suffix == "mp4" })
                .forEach { v ->
                    if (seen.add(v.height)) out += PlaybackService.Quality(label(v.height, v.fps), v.content, v.height, audio = audio)
                }
        }
        // обычные потоки со звуком (обычно 360p) — запасной вариант
        i.videoStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height > 0 }
            .sortedByDescending { it.height }
            .forEach { v -> if (seen.add(v.height)) out += PlaybackService.Quality(label(v.height, v.fps), v.content, v.height) }
        if (out.isEmpty()) throw LinkResolver.NoVideo()
        return out.sortedByDescending { if (it.height == 0) 99999 else it.height }
    }

    private fun label(h: Int, fps: Int) = (if (h >= 2160) "4K" else "${h}p") + (if (fps > 30) " $fps" else "")

    /** Сеть для NewPipe на обычном HttpURLConnection — без лишних библиотек. */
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
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0")
                for ((k, vs) in request.headers()) for (v in vs) c.addRequestProperty(k, v)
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
                return Response(code, msg, headers, body, u)
            }
        }
    }
}
