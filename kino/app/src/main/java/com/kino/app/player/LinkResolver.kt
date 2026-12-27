package com.kino.app.player

import com.kino.app.data.Fetcher
import com.kino.app.data.Formats
import com.kino.app.ui.Play
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Само разбирается со ссылкой и находит все доступные качества:
 *  • «[1080p]url,[720p]url» (Playerjs) — без запросов;
 *  • HLS master (.m3u8) — варианты потока; DASH (.mpd) — ограничение высоты;
 *  • страница / ссылка без расширения — ищет плеер (Playerjs, JW, Video.js, Plyr, <source>, m3u8);
 *  • файл с качеством в имени (…_720p.mp4, /1080/…) — проверяет соседние качества на сервере.
 * Первый элемент списка — то, что играть по умолчанию (если «Авто» — исходная ссылка).
 */
object LinkResolver {
    /** На странице нет видео, которое можно достать без браузера. */
    class NoVideo : Exception("На странице не найдено видео")

    private val HEIGHTS = listOf(2160, 1440, 1080, 720, 480, 360, 240)
    private val qToken = Regex("(?<![0-9])(2160|1440|1080|720|480|360|240)(p)?(?![0-9])", RegexOption.IGNORE_CASE)

    fun isMulti(u: String) = u.trimStart().startsWith("[") && u.contains("]")

    /** Нужно ли что-то выяснять по сети / разбирать. */
    fun needsResolve(u: String): Boolean {
        if (isMulti(u)) return true
        if (YouTube.isYoutube(u)) return true
        if (VkVideo.isVk(u)) return true
        val l = u.lowercase()
        if (!l.startsWith("http")) return false
        if (l.contains(".m3u8") || l.contains(".mpd")) return true
        val name = l.substringBefore('?').substringAfterLast('/')
        val ext = Formats.ext(name)
        if (ext.isEmpty() || ext in setOf("html", "htm", "php", "asp", "aspx", "json")) return true
        return Formats.isVideo(name) && qToken.containsMatchIn(l.substringBefore('?'))
    }

    fun resolve(url: String, referer: String): List<PlaybackService.Quality> {
        if (isMulti(url)) return multi(url)
        if (YouTube.isYoutube(url)) return YouTube.qualities(url)
        if (VkVideo.isVk(url)) return VkVideo.qualities(url)
        val l = url.lowercase()
        if (l.contains(".mpd")) return dashCaps()
        if (l.contains(".m3u8")) return hls(url, referer)

        val name = l.substringBefore('?').substringAfterLast('/')
        if (Formats.isVideo(name) || Formats.isAudio(name)) return siblings(url, referer)

        // неизвестно что — смотрим тип ответа
        val type = contentType(url, referer)
        return when {
            type.contains("mpegurl") -> hls(url, referer)
            type.contains("dash") -> dashCaps()
            type.startsWith("video") || type.startsWith("audio") || type.contains("octet-stream") -> emptyList()
            else -> page(url, referer)
        }
    }

    // ---------- «[1080p]a,[720p]b» ----------

    fun multi(s: String): List<PlaybackService.Quality> {
        val parts = Regex("\\[([^\\]]*)\\]\\s*([^,\\[]+)").findAll(s).map { m ->
            val label = m.groupValues[1].trim()
            val u = m.groupValues[2].trim().substringBefore(" or ").trim()
            PlaybackService.Quality(label.ifBlank { "Вариант" }, u, height(label))
        }.filter { it.url!!.startsWith("http") || it.url.startsWith("/") }.toList()
        return sortQ(parts)
    }

    // ---------- HLS / DASH ----------

    fun hls(url: String, referer: String): List<PlaybackService.Quality> {
        val text = Fetcher.get(url, referer)
        if (SiteOnly.isEncrypted(text)) throw SiteOnly.Encrypted()
        // сайт отдал уже одно качество (…/720.mp4:hls:manifest.m3u8, …/hls/720/index.m3u8) — ищем соседние 360/480/1080…
        if (!text.contains("#EXT-X-STREAM-INF")) return runCatching { siblings(url, referer) }.getOrDefault(emptyList())
        val base = URL(url)
        val out = mutableListOf<PlaybackService.Quality>()
        val lines = text.lines()
        for (i in lines.indices) {
            val l = lines[i].trim()
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            val uri = lines.drop(i + 1).map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: continue
            val h = Regex("RESOLUTION=\\d+x(\\d+)").find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val bw = Regex("[^-]BANDWIDTH=(\\d+)").find(",$l")?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val name = Regex("NAME=\"([^\"]+)\"").find(l)?.groupValues?.get(1)
            val label = when {
                h > 0 -> "${h}p" + if (bw > 0) " · ${bw / 1000} кбит/с" else ""
                name != null -> name
                bw > 0 -> "${bw / 1000} кбит/с"
                else -> "Вариант ${out.size + 1}"
            }
            out += PlaybackService.Quality(label, URL(base, uri).toString(), h, bw = bw)
        }
        if (out.size < 2) return emptyList()
        val uniq = out.sortedWith(compareByDescending<PlaybackService.Quality> { it.height }.thenByDescending { it.bw })
            .distinctBy { if (it.height > 0) it.height.toString() else it.url!! }
        return listOf(PlaybackService.Quality("Авто")) + uniq
    }

    private fun dashCaps() = listOf(PlaybackService.Quality("Авто")) +
        HEIGHTS.dropLast(1).map { PlaybackService.Quality("до ${it}p", height = it, maxHeight = it) }

    // ---------- соседние качества файла ----------

    private fun siblings(url: String, referer: String): List<PlaybackService.Quality> {
        val path = url.substringBefore('?')
        val m = qToken.findAll(path).lastOrNull() ?: return emptyList()
        val cur = m.groupValues[1].toInt()
        val pool = Executors.newFixedThreadPool(4)
        val checks = HEIGHTS.filter { it != cur }.map { h ->
            val cand = path.replaceRange(m.range, h.toString() + m.groupValues[2]) + url.removePrefix(path)
            h to pool.submit(Callable { exists(cand, referer) })
                .let { f -> cand to f }
        }
        val found = mutableListOf(PlaybackService.Quality("${cur}p", url, cur))
        val until = System.currentTimeMillis() + 8000   // на все вместе: при медленном интернете ждали по 6 с на каждое
        checks.forEach { (h, pair) ->
            val ok = runCatching { pair.second.get((until - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (ok) found += PlaybackService.Quality("${h}p", pair.first, h)
        }
        pool.shutdownNow()
        return if (found.size > 1) sortQ(found) else emptyList()
    }

    private fun open(url: String, referer: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 5000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", Play.UA)
        c.setRequestProperty("Range", "bytes=0-0")
        if (referer.isNotBlank()) c.setRequestProperty("Referer", referer)
        return c
    }

    private fun exists(url: String, referer: String): Boolean = runCatching {
        val c = open(url, referer)
        val code = c.responseCode
        val type = c.contentType.orEmpty().lowercase()
        c.disconnect()
        (code == 200 || code == 206) && !type.startsWith("text/")
    }.getOrDefault(false)

    private fun contentType(url: String, referer: String): String = runCatching {
        val c = open(url, referer)
        c.responseCode
        val t = c.contentType.orEmpty().lowercase()
        c.disconnect(); t
    }.getOrDefault("")

    // ---------- страница с плеером ----------

    private val fileRe = Regex("""["']?file["']?\s*:\s*["']([^"']{8,})["']""")
    private val srcObjRe = Regex("""\{[^{}]*?["']?(?:file|src)["']?\s*:\s*["']([^"']+)["'][^{}]*\}""")
    private val labelRe = Regex("""["']?(?:label|res|quality|size|height)["']?\s*:\s*["']?([^"',}\s]+)""")
    private val sourceTagRe = Regex("""<source[^>]+>""", RegexOption.IGNORE_CASE)
    private val attr = { tag: String, a: String -> Regex("""$a\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1) }
    private val m3u8Re = Regex("""https?://[^\s"'<>\\]+?\.m3u8(?:\?[^\s"'<>\\]*)?""")
    private val mp4Re = Regex("""https?://[^\s"'<>\\]+?\.(?:mp4|webm|mkv)(?:\?[^\s"'<>\\]*)?""")

    private fun page(url: String, referer: String): List<PlaybackService.Quality> {
        val (raw, final) = Fetcher.getWithUrl(url, referer)
        val t = raw.replace("\\/", "/")
        val base = URL(final)
        fun abs(u: String) = runCatching { URL(base, u).toString() }.getOrDefault(u)
        val ref = final

        // Playerjs: file:"[720p]…,[1080p]…" или file:"https://….m3u8"
        fileRe.findAll(t).map { it.groupValues[1] }.forEach { f ->
            if (isMulti(f)) multi(f).takeIf { it.isNotEmpty() }?.let { return it }
            if (f.contains(".m3u8")) return hlsOrSingle(abs(f), ref)
            if (Formats.isVideo(f.substringBefore('?').substringAfterLast('/'))) return listOf(PlaybackService.Quality("Видео", abs(f)))
        }
        // JW Player / Video.js / Plyr: sources:[{file|src:…, label:"720p"}]
        val objs = srcObjRe.findAll(t).mapNotNull { m ->
            val u = m.groupValues[1]
            if (!(u.contains(".m3u8") || u.contains(".mpd") || Formats.isVideo(u.substringBefore('?').substringAfterLast('/')))) return@mapNotNull null
            val lab = labelRe.find(m.value)?.groupValues?.get(1).orEmpty()
            PlaybackService.Quality(lab.ifBlank { "Вариант" }, abs(u), height(lab))
        }.distinctBy { it.url }.toList()
        if (objs.size > 1) return sortQ(objs)
        // <source src size label>
        val tags = sourceTagRe.findAll(t).mapNotNull { m ->
            val src = attr(m.value, "src") ?: return@mapNotNull null
            val lab = attr(m.value, "label") ?: attr(m.value, "size") ?: attr(m.value, "res") ?: ""
            PlaybackService.Quality(lab.ifBlank { "Вариант" }, abs(src), height(lab))
        }.distinctBy { it.url }.toList()
        if (tags.size > 1) return sortQ(tags)
        (objs + tags).firstOrNull()?.let { q -> return if (q.url!!.contains(".m3u8")) hlsOrSingle(q.url, ref) else listOf(q) }
        // прямые ссылки в коде
        m3u8Re.find(t)?.let { return hlsOrSingle(it.value, ref) }
        val mp4 = mp4Re.findAll(t).map { it.value }.distinct().toList()
        if (mp4.isNotEmpty()) return sortQ(mp4.map { PlaybackService.Quality(height(it).takeIf { h -> h > 0 }?.let { h -> "${h}p" } ?: "Видео", it, height(it)) })
        throw NoVideo()
    }

    /** master → варианты; иначе один поток (страница → поток). */
    private fun hlsOrSingle(u: String, ref: String): List<PlaybackService.Quality> =
        runCatching { hls(u, ref) }.onFailure { if (it is SiteOnly.Encrypted) throw it }.getOrDefault(emptyList()).ifEmpty { listOf(PlaybackService.Quality("Видео", u)) }

    private fun height(label: String): Int {
        Regex("(\\d{3,4})\\s*p", RegexOption.IGNORE_CASE).find(label)?.let { return it.groupValues[1].toInt() }
        qToken.find(label)?.let { return it.groupValues[1].toInt() }
        val l = label.lowercase()
        return when {
            "4k" in l || "uhd" in l -> 2160
            "fullhd" in l || "fhd" in l || "full hd" in l -> 1080
            l == "hd" || "hd " in l -> 720
            "sd" in l -> 480
            else -> label.toIntOrNull()?.takeIf { it in 144..4320 } ?: 0
        }
    }

    private fun sortQ(l: List<PlaybackService.Quality>) =
        l.distinctBy { it.url }.sortedByDescending { it.height }
}
