package com.kino.app.data

import com.kino.app.ui.Play
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Загрузка данных по «общей ссылке»: M3U, HLS, JSON (Kino / Playerjs / список), HTML-страница. */
object Fetcher {

    fun get(url: String, referer: String = ""): String = getWithUrl(url, referer).first

    /** @return текст и итоговый адрес после перенаправлений */
    fun getWithUrl(url: String, referer: String = ""): Pair<String, String> {
        var u = URL(url)
        repeat(6) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000; c.readTimeout = 20000
            c.setRequestProperty("User-Agent", Play.UA)
            c.setRequestProperty("Accept", "*/*")
            if (referer.isNotBlank()) c.setRequestProperty("Referer", referer)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: error("Пустое перенаправление")
                u = URL(u, loc); c.disconnect(); return@repeat
            }
            if (code >= 400) { c.disconnect(); error("HTTP $code") }
            return (c.inputStream.use { it.readBytes().decodeToString() } to u.toString()).also { c.disconnect() }
        }
        error("Слишком много перенаправлений")
    }

    // ---------- Серии для источника ----------

    fun episodes(url: String, referer: String, isMovie: Boolean): MutableList<Episode> {
        val text = get(url, referer).trimStart('﻿').trim()
        // сам HLS-поток — это одно видео
        if (text.startsWith("#EXTM3U") && text.contains("#EXT-X-")) return mutableListOf(Episode(defName(1, isMovie), url))
        if (text.startsWith("{") || text.startsWith("[")) {
            runCatching { jsonEpisodes(text, isMovie) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return resolve(it, url) }
        }
        if (text.startsWith("#EXTM3U") || looksLikeList(text)) {
            return resolve(parseEpisodes(text, isMovie), url)
        }
        return htmlEpisodes(text, url, isMovie)
    }

    private fun looksLikeList(t: String) = t.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(10)
        .all { it.startsWith("http") || it.startsWith("#") || it.contains("| http") || it.contains("|http") }

    private fun defName(n: Int, isMovie: Boolean) =
        if (isMovie) (if (n == 1) "Фильм" else "Часть $n") else "Серия $n"

    private fun jsonEpisodes(text: String, isMovie: Boolean): MutableList<Episode> {
        val out = mutableListOf<Episode>()
        if (text.startsWith("[")) collect(JSONArray(text), "", out)
        else {
            val o = JSONObject(text)
            val titles = o.optJSONArray("titles")
            when {
                // формат Kino: берём первый тайтл / первый источник
                titles != null -> titles.objects().firstOrNull()?.let { Title.from(it) }?.sources?.firstOrNull()?.episodes?.let { out += it }
                o.has("sources") -> Title.from(o).sources.firstOrNull()?.episodes?.let { out += it }
                else -> {
                    val arr = listOf("episodes", "items", "playlist", "folder", "videos", "data")
                        .firstNotNullOfOrNull { o.optJSONArray(it) }
                    if (arr != null) collect(arr, "", out)
                    else {
                        val f = o.optString("file")
                        // Playerjs: "file" может быть строкой-JSON с плейлистом
                        if (f.trim().startsWith("[")) collect(JSONArray(f), "", out)
                        else if (f.isNotBlank()) out += Episode("", firstQuality(f))
                    }
                }
            }
        }
        out.forEachIndexed { i, e -> if (e.name.isBlank()) e.name = defName(i + 1, isMovie) }
        return out
    }

    /** Рекурсивно: поддерживает сезоны (folder/episodes внутри элементов). */
    private fun collect(arr: JSONArray, prefix: String, out: MutableList<Episode>) {
        for (i in 0 until arr.length()) {
            val any = arr.opt(i)
            if (any is String) { out += Episode("", any); continue }
            val o = any as? JSONObject ?: continue
            val name = listOf("name", "title", "comment", "label").map { o.optString(it) }.firstOrNull { it.isNotBlank() }.orEmpty()
            val nested = listOf("folder", "episodes", "items", "playlist").firstNotNullOfOrNull { o.optJSONArray(it) }
            if (nested != null) { collect(nested, listOf(prefix, name).filter { it.isNotBlank() }.joinToString(" · "), out); continue }
            val url = listOf("url", "file", "link", "src", "stream", "hls").map { o.optString(it) }.firstOrNull { it.isNotBlank() } ?: continue
            out += Episode(listOf(prefix, name).filter { it.isNotBlank() }.joinToString(" · "), firstQuality(url))
        }
    }

    /** Playerjs-строки вида "[720p]https://a.mp4,[1080p]https://b.mp4" — берём лучшее качество. */
    private fun firstQuality(f: String): String {
        if (!f.startsWith("[")) return f.substringBefore(" or ").trim()
        val n = Regex("\\[[^\\]]*\\]\\s*http").findAll(f).count()
        // несколько качеств — сохраняем строку целиком, плеер даст выбор
        return if (n > 1) f.trim() else f.substringAfter("]").substringBefore(",").substringBefore(" or ").trim()
    }

    private val videoRe = Regex("""https?://[^\s"'<>\\]+?\.(?:m3u8|mp4|mkv|webm|mpd)(?:[?#][^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
    private val iframeRe = Regex("""<iframe[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    private fun htmlEpisodes(html: String, base: String, isMovie: Boolean): MutableList<Episode> {
        // листинг папки / страница со ссылками на файлы
        val files = SiteParser.parse(html, base).filter { !it.isDir && !Formats.isPlaylist(it.name) }
        if (files.isNotEmpty()) return files.map { Episode(it.name.substringBeforeLast('.'), it.url) }.toMutableList()
        val text = html.replace("\\/", "/")
        var urls = videoRe.findAll(text).map { it.value }.distinct().toList()
        if (urls.isEmpty()) urls = iframeRe.findAll(text).map { abs(base, it.groupValues[1]) }.distinct().toList()
        return urls.mapIndexed { i, u -> Episode(defName(i + 1, isMovie), u) }.toMutableList()
    }

    private fun abs(base: String, u: String): String = runCatching { URL(URL(base), u).toString() }.getOrDefault(u)

    private fun resolve(list: MutableList<Episode>, base: String) = list.onEach { it.url = abs(base, it.url) }

    // ---------- Каталог тайтлов ----------

    fun catalog(url: String): List<Title> {
        val text = get(url).trimStart('﻿').trim()
        if (text.startsWith("{") || text.startsWith("[")) {
            val arr = if (text.startsWith("[")) JSONArray(text) else JSONObject(text).optJSONArray("titles") ?: JSONArray()
            return arr.objects().map { o ->
                val t = Title.from(o)
                if (!o.has("id")) t.id = "cat:" + md5(url + "|" + t.name)
                t
            }
        }
        return m3uCatalog(text, url)
    }

    /** M3U: каждая запись — фильм; group-title → жанр, tvg-logo → постер. */
    private fun m3uCatalog(text: String, base: String): List<Title> {
        val out = mutableListOf<Title>()
        var info: String? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF", true)) { info = line; continue }
            if (line.isEmpty() || line.startsWith("#")) continue
            val u = abs(base, line)
            val inf = info.orEmpty()
            fun attr(n: String) = Regex("""$n="([^"]*)"""").find(inf)?.groupValues?.get(1).orEmpty()
            val name = inf.substringAfterLast(",", "").trim().ifEmpty { u.substringAfterLast("/").substringBefore("?") }
            out += Title(
                id = "m3u:" + md5(u), name = name, poster = attr("tvg-logo"), genres = attr("group-title"), isMovie = true,
                sources = mutableListOf(Source(id = "m3u-src:" + md5(u), name = "Каталог", episodes = mutableListOf(Episode("Фильм", u))))
            )
            info = null
        }
        return out
    }

    fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
