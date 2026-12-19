package com.kino.app.ui.home

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import com.kino.app.ui.ImageLoader
import com.kino.app.ui.Play
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Картинки для истории и сайтов — без TMDB:
 *  • видео с сайта → картинка страницы (og:image / poster);
 *  • локальный файл или прямая ссылка на mp4 → кадр из видео;
 *  • сайт → его иконка.
 * Найденные адреса запоминаются, кадры кешируются на диске.
 */
object Covers {
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val busy = HashSet<String>()
    private lateinit var app: Context
    private lateinit var dir: File

    fun init(ctx: Context) {
        app = ctx.applicationContext
        dir = File(app.cacheDir, "covers").apply { mkdirs() }
    }

    private fun prefs() = app.getSharedPreferences("covers", Context.MODE_PRIVATE)

    /** Картинка для видео из истории. */
    fun video(iv: ImageView, uri: String, page: String, name: String = "") {
        val key = "v:" + uri
        iv.tag = key
        cached(key)?.let { show(iv, key, it); return }
        if (prefs().getString(key, null) == "") return // уже искали, нет — остаётся заглушка
        resolve(key) { findVideoCover(uri, page, name) }
        pendingViews[key] = java.lang.ref.WeakReference(iv)
    }

    /** Иконка сайта. */
    fun site(iv: ImageView, url: String) {
        val host = runCatching { URL(url).host }.getOrNull() ?: return
        val key = "s:" + host
        iv.tag = key
        cached(key)?.let { show(iv, key, it); return }
        if (prefs().getString(key, null) == "") return // остаётся значок-заглушка
        pendingViews[key] = java.lang.ref.WeakReference(iv)
        resolve(key) { findSiteIcon(url) }
    }

    /** Адрес картинки (http… или file…), если уже известен. */
    fun known(uri: String): String? = cached("v:" + uri)

    private val pendingViews = HashMap<String, java.lang.ref.WeakReference<ImageView>>()

    /** Известная картинка. Кадр-обложку в кэше система или чистка могла удалить — тогда забываем его, и он соберётся заново. */
    private fun cached(key: String): String? {
        val v = prefs().getString(key, null)?.takeIf { it.isNotEmpty() } ?: return null
        if (v.startsWith("file:") && !File(v.removePrefix("file:")).exists()) { prefs().edit().remove(key).apply(); return null }
        return v
    }

    private fun show(iv: ImageView, key: String, img: String) {
        if (img.startsWith("file:")) {
            val f = File(img.removePrefix("file:"))
            val b = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
            if (b != null && iv.tag == key) put(iv, b, key)
        } else ImageLoader.loadBitmap(img) { b -> if (b != null && iv.tag == key) put(iv, b, key) }
    }

    private fun put(iv: ImageView, b: android.graphics.Bitmap, key: String) {
        iv.clearColorFilter()
        // обложки видео — на весь кадр, иконки сайтов — как есть
        if (key.startsWith("v:")) iv.scaleType = ImageView.ScaleType.CENTER_CROP
        else iv.scaleType = ImageView.ScaleType.CENTER_INSIDE
        iv.setImageBitmap(b)
    }

    private fun resolve(key: String, find: () -> String?) {
        synchronized(busy) { if (!busy.add(key)) return }
        pool.execute {
            val img = runCatching { find() }.getOrNull()
            main.post {
                synchronized(busy) { busy.remove(key) }
                prefs().edit().putString(key, img ?: "").apply()
                val iv = pendingViews.remove(key)?.get()
                if (img != null && iv != null && iv.tag == key) show(iv, key, img)
            }
        }
    }

    // ---------------- поиск ----------------

    /** Картинку страницы прислал встроенный браузер (сайт открыт — его og:image точно доступен). */
    fun rememberPage(page: String, img: String) {
        if (!::app.isInitialized || !page.startsWith("http") || !img.startsWith("http")) return
        val e = prefs().edit().putString("p:" + page.substringBefore('#'), img)
        // видео из истории с этой страницы, для которых картинку не нашли, — попробовать снова
        prefs().all.forEach { (k, v) -> if (k.startsWith("v:") && v == "") e.remove(k) }
        e.apply()
    }

    private fun findVideoCover(uri: String, page: String, name: String): String? {
        com.kino.app.player.YouTube.videoId(uri)?.takeIf { com.kino.app.player.YouTube.isYoutube(uri) }?.let { return "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
        if (page.startsWith("http")) {
            prefs().getString("p:" + page.substringBefore('#'), null)?.let { return it }
            pageImage(page)?.let { return it }
        }
        val fr = findFrame(uri)
        if (fr != null) return fr
        return tmdbByName(name)
    }

    /** По названию («Смотреть аниме Принцесса Мононоке онлайн…» → «Принцесса Мононоке») — кадр из TMDB. */
    /** «Смотреть аниме Принцесса Мононоке онлайн бесплатно…» → «Принцесса Мононоке». Серии и сезоны остаются. */
    fun cleanTitle(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("(?i)^\\s*смотреть\\s+(онлайн\\s+)?(бесплатно\\s+)?(аниме|мультфильм|мультсериал|фильм|сериал|дораму|дорама|мультик)?\\s*"), "")
        s = s.replace(Regex("(?i)\\s+(смотреть|онлайн|в хорошем|в hd|бесплатно)(\\s.*)?$"), "")
        s = s.replace(Regex("\\s*[|•].*$"), "")
        return s.trim(' ', '-', '–', '—', ',').ifBlank { raw }
    }

    private fun tmdbByName(raw: String): String? {
        if (raw.isBlank() || !com.kino.app.data.Tmdb.hasKey(app)) return null
        var s = raw
        s = s.replace(Regex("(?i)^\\s*смотреть\\s+(онлайн\\s+)?(бесплатно\\s+)?(аниме|мультфильм|мультсериал|фильм|сериал|дораму|дорама|мультик)?\\s*"), "")
        s = s.replace(Regex("(?i)\\s+(смотреть|онлайн|в хорошем|в hd|бесплатно)\\b.*$"), "")
        s = s.replace(Regex("\\s+[–—-]\\s+\\d+\\s*сезон.*$", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("(?i),?\\s*\\d+\\s*(сезон|серия).*$"), "")
        val (q, year) = com.kino.app.data.Tmdb.cleanName(s)
        if (q.length < 2) return null
        val hit = runCatching { com.kino.app.data.Tmdb.search(app, q, year) }.getOrNull()?.firstOrNull() ?: return null
        return hit.backdrop.ifBlank { hit.poster }.ifBlank { null }
    }

    private fun findFrame(uri: String): String? {
        // кадр из самого видео (локальный файл, content:// или прямой mp4/mkv)
        val isPlainFile = uri.startsWith("/") || uri.startsWith("content:") || uri.startsWith("file:") ||
            (uri.startsWith("http") && Regex("""\.(mp4|m4v|mkv|webm|mov|avi)(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(uri))
        if (!isPlainFile) return null
        return frame(uri)
    }

    private fun frame(uri: String): String? {
        val r = MediaMetadataRetriever()
        try {
            when {
                uri.startsWith("/") -> r.setDataSource(uri)
                uri.startsWith("http") -> r.setDataSource(uri, mapOf("User-Agent" to Play.UA))
                else -> r.setDataSource(app, android.net.Uri.parse(uri))
            }
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val atUs = (if (dur > 0) (dur * 0.12).toLong().coerceAtMost(300_000) else 10_000L) * 1000
            val b = r.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val scaled = if (b.width > 640) Bitmap.createScaledBitmap(b, 640, 640 * b.height / b.width, true) else b
            val f = File(dir, md5(uri) + ".jpg")
            FileOutputStream(f).use { scaled.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            return "file:" + f.absolutePath
        } catch (e: Throwable) {
            return null
        } finally {
            runCatching { r.release() }
        }
    }

    private fun get(url: String, max: Int = 400_000): Pair<String, String>? {
        var u = URL(url)
        repeat(5) {
            val c = u.openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 10000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", Play.UA)
            c.setRequestProperty("Accept-Language", "ru,en;q=0.8")
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location") ?: return null); c.disconnect(); return@repeat }
            if (code !in 200..299) { c.disconnect(); return null }
            val bytes = c.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (out.size() < max) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                out.toByteArray()
            }
            c.disconnect()
            return u.toString() to String(bytes, Charsets.UTF_8)
        }
        return null
    }

    private fun abs(base: String, u: String) = runCatching { URL(URL(base), u.replace("&amp;", "&")).toString() }.getOrNull()

    private fun meta(html: String, vararg names: String): String? {
        for (n in names) {
            val a = Regex("""<meta[^>]+(?:property|name|itemprop)=["']$n["'][^>]*content=["']([^"']+)""", RegexOption.IGNORE_CASE).find(html)
            if (a != null) return a.groupValues[1]
            val b = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]*(?:property|name|itemprop)=["']$n["']""", RegexOption.IGNORE_CASE).find(html)
            if (b != null) return b.groupValues[1]
        }
        return null
    }

    private fun pageImage(page: String): String? {
        val (base, html) = get(page) ?: return null
        val m = meta(html, "og:image", "og:image:url", "twitter:image", "twitter:image:src", "image", "thumbnailUrl")
        if (m != null) return abs(base, m)
        Regex("""<video[^>]+poster=["']([^"']+)""", RegexOption.IGNORE_CASE).find(html)?.let { return abs(base, it.groupValues[1]) }
        Regex("""<link[^>]+rel=["']image_src["'][^>]*href=["']([^"']+)""", RegexOption.IGNORE_CASE).find(html)?.let { return abs(base, it.groupValues[1]) }
        return null
    }

    private fun findSiteIcon(url: String): String? {
        val got = get(url)
        if (got != null) {
            val (base, html) = got
            // самая крупная из объявленных иконок
            val icons = Regex("""<link[^>]+rel=["'][^"']*(apple-touch-icon|icon)[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE).findAll(html)
                .mapNotNull { m ->
                    val tag = m.value
                    val href = Regex("""href=["']([^"']+)""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1) ?: return@mapNotNull null
                    val size = Regex("""sizes=["'](\d+)""").find(tag)?.groupValues?.get(1)?.toIntOrNull()
                        ?: if (tag.contains("apple-touch", true)) 180 else 32
                    if (href.endsWith(".svg", true)) null else abs(base, href)?.let { it to size }
                }.sortedByDescending { it.second }.toList()
            icons.firstOrNull()?.let { return it.first }
            meta(html, "og:image")?.let { return abs(base, it) }
        }
        return abs(url, "/apple-touch-icon.png")?.takeIf { probe(it) } ?: abs(url, "/favicon.ico")?.takeIf { probe(it) }
    }

    private fun probe(u: String) = runCatching {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 5000; c.setRequestProperty("User-Agent", Play.UA)
        val ok = c.responseCode in 200..299 && (c.contentType ?: "").startsWith("image")
        c.disconnect(); ok
    }.getOrDefault(false)

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Забыть «нет картинки», чтобы попробовать снова (например, после смены сети). */
    fun retryMissing() {
        val e = prefs().edit()
        prefs().all.forEach { (k, v) -> if (v == "") e.remove(k) }
        e.apply()
    }

}
