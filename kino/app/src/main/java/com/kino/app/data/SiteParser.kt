package com.kino.app.data

import android.net.Uri
import android.text.Html
import org.json.JSONArray
import java.net.URL

/** Разбор страницы сайта: листинги nginx/Apache/Caddy (HTML и JSON), обычные страницы со ссылками и <video>. */
object SiteParser {
    data class Entry(val name: String, val url: String, val isDir: Boolean, val size: Long = -1)

    fun list(url: String): List<Entry> {
        val (text, finalUrl) = Fetcher.getWithUrl(url)
        return parse(text, finalUrl)
    }

    private val linkRe = Regex("""<a\s[^>]*?href\s*=\s*["']([^"'#]+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val srcRe = Regex("""<(?:video|source|audio)\s[^>]*?src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val rawRe = Regex("""https?://[^\s"'<>\\]+?\.(?:mp4|mkv|webm|avi|mov|m4v|ts|m3u8|mpd|mp3|flac|m4a)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)

    fun parse(text: String, base: String): List<Entry> {
        val t = text.trim()
        if (t.startsWith("[")) runCatching { return sort(jsonListing(t, base)) }

        val baseUrl = URL(base)
        val basePath = baseUrl.path.let { if (it.endsWith("/")) it else it.substringBeforeLast('/') + "/" }
        val dirs = LinkedHashMap<String, Entry>()
        val files = LinkedHashMap<String, Entry>()
        val pages = LinkedHashMap<String, Entry>()

        for (m in linkRe.findAll(t)) {
            val href = Html.fromHtml(m.groupValues[1]).toString().trim()
            if (href.isEmpty() || href.startsWith("?") || href.startsWith("mailto:") || href.startsWith("javascript:")) continue
            val abs = runCatching { URL(baseUrl, href) }.getOrNull() ?: continue
            if (abs.protocol != "http" && abs.protocol != "https") continue
            val absStr = abs.toString()
            val path = abs.path
            val fileName = Uri.decode(path.trimEnd('/').substringAfterLast('/'))
            val label = Html.fromHtml(m.groupValues[2]).toString().trim()
                .takeIf { it.isNotBlank() && !it.endsWith("..>") && !it.endsWith("…") && it.length < 120 }
            when {
                Formats.isMedia(fileName) ->
                    files.putIfAbsent(absStr, Entry(fileName.ifBlank { label ?: absStr }, absStr, false))
                abs.host == baseUrl.host && path.endsWith("/") && path.startsWith(basePath) && path.length > basePath.length ->
                    dirs.putIfAbsent(absStr, Entry(fileName, absStr, true))
                abs.host == baseUrl.host && abs.toString() != base && !path.startsWith(basePath.trimEnd('/') + "/..") &&
                    Formats.ext(fileName) in setOf("", "html", "htm", "php", "asp", "aspx") ->
                    pages.putIfAbsent(absStr, Entry(label ?: fileName.ifBlank { path }, absStr, true))
            }
        }
        // <video src>, <source src> и прямые ссылки в скриптах
        srcRe.findAll(t).forEach { m ->
            runCatching { URL(baseUrl, m.groupValues[1]).toString() }.getOrNull()?.let { u ->
                files.putIfAbsent(u, Entry(Uri.decode(u.substringBefore('?').substringAfterLast('/')), u, false))
            }
        }
        rawRe.findAll(t.replace("\\/", "/")).forEach { m ->
            files.putIfAbsent(m.value, Entry(Uri.decode(m.value.substringBefore('?').substringAfterLast('/')), m.value, false))
        }
        // обычные страницы показываем, только если нет ни папок, ни файлов
        val result = dirs.values + files.values
        return sort(if (result.isEmpty()) pages.values.toList() else result)
    }

    /** nginx: autoindex_format json → [{"name":"a.mkv","type":"file","size":123}, {"name":"Сезон 1","type":"directory"}] */
    private fun jsonListing(t: String, base: String): List<Entry> {
        val b = if (base.endsWith("/")) base else "$base/"
        return JSONArray(t).objects().mapNotNull { o ->
            val name = o.optString("name").ifBlank { return@mapNotNull null }
            val dir = o.optString("type") == "directory" || o.optBoolean("is_dir")
            if (!dir && !Formats.isMedia(name)) return@mapNotNull null
            Entry(name, b + Uri.encode(name) + if (dir) "/" else "", dir, o.optLong("size", -1))
        }
    }

    private fun sort(l: List<Entry>) = l.sortedWith(compareBy<Entry> { !it.isDir }.thenComparator { a, b -> Formats.natural.compare(a.name, b.name) })
}
