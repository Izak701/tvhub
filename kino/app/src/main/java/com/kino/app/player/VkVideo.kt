package com.kino.app.player

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * ВК Видео (vkvideo.ru, vk.com/video…): прямые ссылки на ролик для плеера Kino.
 * Как в yt-dlp: al_video.php?act=show → player.params[0] (url240…url2160 — mp4, hls — поток).
 * Куки из браузера Kino — работают и ролики, которые видны только после входа.
 */
object VkVideo {
    private val idRe = Regex("""(?:^|[/.=])(?:video|clip)(-?\d+_\d+)""")
    private val hostRe = Regex("""^https?://(?:[a-z0-9-]+\.)?(?:vkvideo\.ru|vk\.com|vk\.ru)/""", RegexOption.IGNORE_CASE)

    fun isVk(u: String): Boolean = hostRe.containsMatchIn(u) && videoId(u) != null
    fun videoId(u: String): String? = if (!hostRe.containsMatchIn(u)) null
        else idRe.find(u.substringBefore('#'))?.groupValues?.get(1)
            ?: Regex("""video_ext\.php\?.*?oid=(-?\d+).*?[?&]id=(\d+)""").find(u)?.let { "${it.groupValues[1]}_${it.groupValues[2]}" }

    /** Запрос на сайте ВК Видео. */
    fun searchUrl(q: String) = "https://vkvideo.ru/?q=" + URLEncoder.encode(q, "UTF-8")

    class Error(msg: String) : Exception(msg)

    /** Ответ сайта, полученный прямо со страницы ВК в браузере Kino (те же куки и защита, что у самого сайта). */
    private val fromPage = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<PlaybackService.Quality>>>()

    /** Браузер Kino прислал ответ al_video.php — разобрать и запомнить. @return сколько качеств нашлось */
    fun putFromPage(id: String, body: String): Int {
        val p = runCatching { parse(body) }.getOrNull() ?: return 0
        val q = build(p)
        if (q.isNotEmpty()) fromPage[id] = System.currentTimeMillis() to q
        return q.size
    }

    fun qualities(url: String): List<PlaybackService.Quality> {
        val id = videoId(url) ?: throw Error("не ссылка на ролик")
        fromPage[id]?.takeIf { System.currentTimeMillis() - it.first < 20 * 60_000 }?.let { return it.second }
        var last: Throwable? = null
        for (host in listOf("vkvideo.ru", "vk.com")) {
            val p = runCatching { params(host, id) }.onFailure { last = it }.getOrNull() ?: continue
            val out = build(p)
            if (out.isNotEmpty()) return out
        }
        throw (last as? Error) ?: Error(last?.message ?: "ролик недоступен")
    }

    private fun cookies(host: String): String = runCatching {
        val cm = android.webkit.CookieManager.getInstance()
        listOfNotNull(cm.getCookie("https://$host"), cm.getCookie("https://vk.com").takeIf { host != "vk.com" })
            .joinToString("; ")
    }.getOrDefault("")

    private fun params(host: String, id: String): JSONObject {
        val ep = "https://$host/al_video.php?act=show"
        val c = URL(ep).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", com.kino.app.ui.Play.currentUa)
        c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
        c.setRequestProperty("Referer", "https://$host/video$id")
        c.setRequestProperty("Origin", "https://$host")
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        cookies(host).takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Cookie", it) }
        c.outputStream.use { it.write("act=show&al=1&video=$id".toByteArray()) }
        val cs = c.contentType?.substringAfter("charset=", "")?.trim()?.ifBlank { null } ?: "UTF-8"
        val code = c.responseCode
        if (code !in 200..299) throw Error("сайт ответил $code")
        val body = c.inputStream.use { String(it.readBytes(), runCatching { charset(cs) }.getOrDefault(Charsets.UTF_8)) }
        return parse(body)
    }

    private fun parse(body: String): JSONObject {
        val start = body.indexOf('{')
        if (start < 0) throw Error("непонятный ответ сайта: " + body.take(60).replace(Regex("\\s+"), " "))
        val json = JSONObject(body.substring(start))
        val payload = json.optJSONArray("payload")
        when (payload?.opt(0)?.toString()) {
            "3" -> throw Error("войдите в ВК в браузере Kino — ролик доступен только после входа")
            "8" -> throw Error(payload.optJSONArray(1)?.optString(0)?.replace(Regex("<[^>]+>"), "")?.take(120) ?: "ролик недоступен")
        }
        return find(json) ?: throw Error("ролик недоступен (удалён, закрыт или трансляция; код ${payload?.opt(0)})")
    }

    /** Ищем объект с ссылками на видео (player.params[0]) в любом месте ответа. */
    private val streamKey = Regex("""^(?:(?:url|cache)\d+|hls|hls_ondemand|dash_sep|dash_ondemand)$""")

    private fun find(v: Any?, depth: Int = 0): JSONObject? = if (depth > 12) null else when (v) {
        is JSONObject -> {
            if (v.keys().asSequence().any { streamKey.matches(it) && v.optString(it).let { s -> s.startsWith("http") || s.startsWith("//") } }) v
            else v.keys().asSequence().firstNotNullOfOrNull { find(v.opt(it), depth + 1) }
        }
        is JSONArray -> (0 until v.length()).firstNotNullOfOrNull { find(v.opt(it), depth + 1) }
        // часть ответа ВК присылает JSON строкой
        is String -> if (v.length > 20 && (v.startsWith("{") || v.startsWith("[")) && v.contains("url"))
            runCatching { find(if (v.startsWith("{")) JSONObject(v) else JSONArray(v), depth + 1) }.getOrNull() else null
        else -> null
    }

    private fun abs(u: String) = if (u.startsWith("//")) "https:$u" else u

    private fun build(p: JSONObject): List<PlaybackService.Quality> {
        val mp4 = p.keys().asSequence().mapNotNull { k ->
            val h = Regex("""^(?:url|cache)(\d+)$""").find(k)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
            val u = p.optString(k).takeIf { it.startsWith("http") || it.startsWith("//") } ?: return@mapNotNull null
            h to abs(u)
        }.toMap().toSortedMap(compareByDescending { it })
        val out = ArrayList<PlaybackService.Quality>()
        mp4.forEach { (h, u) -> out += PlaybackService.Quality("${h}p", u, height = h) }
        (p.optString("hls").ifBlank { p.optString("hls_ondemand") }).takeIf { it.startsWith("http") || it.startsWith("//") }
            ?.let { out += PlaybackService.Quality("Авто (HLS)", abs(it)) }
        return out
    }

    /** Название ролика (для истории), если пришло вместе со ссылками. */
    fun title(p: JSONObject): String? = p.optString("md_title").ifBlank { null }
}
