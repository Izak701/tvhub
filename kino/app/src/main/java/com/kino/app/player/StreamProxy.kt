package com.kino.app.player

import android.net.Uri
import android.webkit.CookieManager
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLEncoder

/**
 * Посредник между плеером и сервером видео сайта (только на этом устройстве, 127.0.0.1).
 * Серверы пиратских плееров отдают видео лишь «своему» браузеру: нужны куки сайта, Origin и Referer
 * плеера, а куски видео часто замаскированы под картинки (в начале — PNG/JPEG). VLC так не умеет —
 * посредник добавляет куки и заголовки, переписывает плейлисты на себя и срезает маскировку.
 */
object StreamProxy {
    @Volatile private var server: ServerSocket? = null
    private var port = 0
    /** Секрет в каждой ссылке: другие приложения на устройстве не смогут ходить через посредника с нашими куки. */
    private val secret: String = java.security.SecureRandom().let { r -> ByteArray(16).also { r.nextBytes(it) } }
        .joinToString("") { "%02x".format(it) }

    @Synchronized private fun ensure(): Int {
        server?.takeIf { !it.isClosed }?.let { return port }
        val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = ss; port = ss.localPort
        Thread {
            while (!ss.isClosed) {
                val c = runCatching { ss.accept() }.getOrNull() ?: break
                Thread { runCatching { serve(c) }; runCatching { c.close() } }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; name = "kino-proxy" }.start()
        return port
    }

    /** Ссылка через посредника. */
    fun wrap(url: String, referer: String, quiet: Boolean = false): String = runCatching {
        "http://127.0.0.1:${ensure()}/s?t=$secret&u=" + enc(url) + "&r=" + enc(referer) + if (quiet) "&b=1" else ""
    }.getOrDefault(url)

    /**
     * Ролик YouTube через посредника. Целиком (или «с N-го байта до конца») YouTube отдаёт файл медленно,
     * со скоростью просмотра или ниже, — плеер то и дело встаёт на загрузку. Кусками до 10 МБ — на полной скорости,
     * так делают NewPipe и SmartTube. Посредник берёт у YouTube куски подряд и отдаёт плееру одним потоком.
     */
    fun wrapYoutube(url: String): String = runCatching {
        "http://127.0.0.1:${ensure()}/y?t=$secret&u=" + enc(url)
    }.getOrDefault(url)

    private const val CHUNK = 10L * 1024 * 1024

    private fun total(url: String): Long {
        Uri.parse(url).getQueryParameter("clen")?.toLongOrNull()?.let { if (it > 0) return it }
        val cn = URL(url).openConnection() as HttpURLConnection
        cn.connectTimeout = 15000; cn.readTimeout = 20000
        cn.setRequestProperty("Range", "bytes=0-0")
        cn.setRequestProperty("User-Agent", YT_UA)
        val cr = cn.getHeaderField("Content-Range"); cn.disconnect()
        return cr?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1
    }

    private const val YT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"

    private fun serveYoutube(url: String, range: String?, out: OutputStream) {
        val size = runCatching { total(url) }.getOrDefault(-1L)
        if (size <= 0) { status(out, 502, "text/plain", 0); return }
        var start = 0L; var end = size - 1
        val m = range?.let { Regex("""bytes=(\d*)-(\d*)""").find(it) }
        if (m != null) {
            val a = m.groupValues[1]; val b = m.groupValues[2]
            if (a.isNotEmpty()) { start = a.toLong(); if (b.isNotEmpty()) end = minOf(b.toLong(), size - 1) }
            else if (b.isNotEmpty()) start = maxOf(0, size - b.toLong())
        }
        if (start >= size) { status(out, 416, "text/plain", 0, "Content-Range: bytes */$size\r\n"); return }
        val type = Uri.parse(url).getQueryParameter("mime") ?: "application/octet-stream"
        if (m != null) status(out, 206, type, end - start + 1, "Accept-Ranges: bytes\r\nContent-Range: bytes $start-$end/$size\r\n")
        else status(out, 200, type, size, "Accept-Ranges: bytes\r\n")
        val b = ByteArray(65536)
        var pos = start
        while (pos <= end) {
            val to = minOf(end, pos + CHUNK - 1)
            var tries = 0
            while (true) {
                try {
                    val cn = URL(url).openConnection() as HttpURLConnection
                    cn.connectTimeout = 15000; cn.readTimeout = 30000
                    cn.setRequestProperty("User-Agent", YT_UA)
                    cn.setRequestProperty("Range", "bytes=$pos-$to")
                    if (cn.responseCode >= 400) { cn.disconnect(); throw java.io.IOException("HTTP ${cn.responseCode}") }
                    cn.inputStream.use { i ->
                        while (pos <= to) {
                            val r = i.read(b, 0, minOf(b.size.toLong(), to - pos + 1).toInt())
                            if (r < 0) break
                            out.write(b, 0, r)   // плеер закрыл соединение — тут вылетит исключение, и мы выйдем
                            pos += r
                        }
                    }
                    cn.disconnect()
                    break
                } catch (e: java.net.SocketException) {
                    if (e.message?.contains("Broken pipe") == true || e.message?.contains("reset") == true) return
                    if (++tries >= 4) return
                    Thread.sleep(300L * tries)   // отказ часто мгновенный: сразу повторять бесполезно
                } catch (e: java.io.IOException) {
                    if (++tries >= 4) return
                    Thread.sleep(300L * tries)   // отказ часто мгновенный: сразу повторять бесполезно
                }
            }
            if (pos <= to) return // кусок не дочитали и за четыре попытки
        }
        out.flush()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun serve(c: Socket) {
        c.soTimeout = 30000
        val inp = BufferedInputStream(c.getInputStream())
        val first = readLine(inp) ?: return
        val headers = HashMap<String, String>()
        while (true) {
            val l = readLine(inp) ?: break
            if (l.isEmpty()) break
            val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val path = first.split(' ').getOrNull(1) ?: return
        val q = Uri.parse("http://x$path")
        val out = c.getOutputStream()
        if (q.getQueryParameter("t") != secret) { status(out, 403, "text/plain", 0); return }
        if (q.path == "/p.m3u8") {
            val b = parts[q.getQueryParameter("id")]?.toByteArray() ?: run { status(out, 404, "text/plain", 0); return }
            status(out, 200, "application/vnd.apple.mpegurl", b.size.toLong()); out.write(b); out.flush(); return
        }
        val url = q.getQueryParameter("u")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
        if (q.getQueryParameter("b") == "1") hush.set(true)
        if (q.path == "/y") { serveYoutube(url, headers["range"], out); return }
        val ref = q.getQueryParameter("r").orEmpty()

        // связь моргнула, пока открывали, — ещё две попытки, прежде чем плеер увидит ошибку
        var opened: Up? = null
        for (k in 0..2) {
            try { opened = net { if (k > 0) Thread.sleep(1000L * k); open(url, ref, headers["range"]) }; break }
            catch (e: java.io.IOException) { trouble = NET }
        }
        val up = opened ?: return
        val cn = up.cn; val code = up.code; val ct = up.ct; val buf = up.buf ?: run { status(out, code, "text/plain", null); return }
        val head = up.head; val n = up.n; val u = up.u

        if (up.playlist != null) {
            // плейлист: все адреса внутри — тоже через посредника
            val rewritten = rewrite(up.playlist, u, ref, hush.get() == true).toByteArray(Charsets.UTF_8)
            // сервер мог ответить 206 (часть файла), но плейлист отдаём целиком: 206 без Content-Range плеер отвергает — видео не начиналось
            status(out, if (code == 206) 200 else code, "application/vnd.apple.mpegurl", rewritten.size.toLong())
            out.write(rewritten); out.flush(); return
        }

        // кусок видео: срезаем «картинку» в начале, если за ней — поток MPEG‑TS
        val skip = disguise(head, n)
        if (skip > 0) {
            status(out, if (code == 206) 200 else code, "video/mp2t", null)
            out.write(head, skip, n - skip)
        } else {
            val len = cn.getHeaderField("Content-Length")?.toLongOrNull()
            val extra = StringBuilder()
            cn.getHeaderField("Content-Range")?.let { extra.append("Content-Range: $it\r\n") }
            cn.getHeaderField("Accept-Ranges")?.let { extra.append("Accept-Ranges: $it\r\n") }
            status(out, code, ct.ifBlank { "application/octet-stream" }, len, extra.toString())
            out.write(head, 0, n)
            if (len != null && (code == 200 || code == 206)) { pump(up, ref, len, out); return }
        }
        val b = ByteArray(65536)
        while (true) {
            val r = try { net { buf.read(b) } } catch (e: java.io.IOException) { trouble = NET; throw e }
            if (r < 0) break
            out.write(b, 0, r)
        }
        out.flush()
        cn.disconnect()
    }

    // ---------------- медленный и рвущийся интернет ----------------

    const val NET = 1      // связь: обрыв, нет ответа, сервер перегружен — та же ссылка ещё годится
    const val DENIED = 2   // сервер отказал: ссылка устарела
    /** Что в последний раз пошло не так с сервером видео (0 — всё в порядке). */
    @Volatile var trouble = 0
        set(v) { if (hush.get() != true) field = v }
    /** Этот поток слушает серию для поиска заставки: его беды с сетью просмотра не касаются. */
    private val hush = ThreadLocal<Boolean>()

    /** Размер файла на сервере; 0 — неизвестен. */
    fun size(url: String, ref: String): Long {
        hush.set(true)
        return try { val up = open(url, ref, "bytes=0-1"); val r = up.cn.getHeaderField("Content-Range"); up.cn.disconnect(); r?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: 0 }
        catch (e: java.io.IOException) { 0 } finally { hush.set(false) }
    }

    // ---------------- кусок плейлиста (поиск заставок) ----------------

    class Playlist(val text: String, val url: String, val ref: String, val total: Double)
    private val parts = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val DUR = Regex("""#EXTINF:\s*([\d.]+)""")

    /** Плейлист HLS целиком (из мастера — отдельный звук или самое лёгкое качество); null — это не HLS или прямой эфир. */
    fun playlist(url: String, ref: String): Playlist? {
        hush.set(true)
        try {
            var u = url
            for (k in 0..2) {
                val up = open(u, ref, null); up.cn.disconnect()
                val t = up.playlist ?: return null
                if (!t.contains("#EXT-X-STREAM-INF")) {
                    if (!t.contains("#EXT-X-ENDLIST")) return null
                    return Playlist(t, up.u, ref, DUR.findAll(t).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 })
                }
                val lines = t.lines().map { it.trim() }
                val sound = lines.filter { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO") && it.contains("URI=\"") }
                    .let { l -> l.firstOrNull { it.contains("DEFAULT=YES") } ?: l.firstOrNull() }?.let { Regex("URI=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
                val next = sound ?: lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }
                    .minByOrNull { Regex("[:,]BANDWIDTH=(\\d+)").find(lines[it])?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE }
                    ?.let { i -> lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } } ?: return null
                u = abs(up.u, next)
            }
            return null
        } finally { hush.set(false) }
    }

    /** Только куски, попадающие в [from]…[to] секунд. Возвращает адрес для плеера и настоящее начало первого куска. */
    fun part(p: Playlist, from: Double, to: Double): Pair<String, Double> {
        val head = ArrayList<String>(); val body = ArrayList<String>(); var pend = ArrayList<String>()
        var key: String? = null; var map: String? = null
        var t = 0.0; var d = 0.0; var start = -1.0; var skipped = 0L; var seq = 0L
        for (l0 in p.text.lines()) {
            val l = l0.trim()
            when {
                l.isEmpty() || l == "#EXTM3U" || l == "#EXT-X-ENDLIST" -> {}
                l.startsWith("#EXT-X-MEDIA-SEQUENCE") -> seq = l.substringAfter(':').trim().toLongOrNull() ?: 0
                l.startsWith("#EXT-X-VERSION") || l.startsWith("#EXT-X-TARGETDURATION") -> head += l
                l.startsWith("#EXT-X-KEY") -> { key = l; if (start >= 0) pend.add(l) }
                l.startsWith("#EXT-X-MAP") -> { map = l; if (start >= 0) pend.add(l) }
                l.startsWith("#EXTINF") -> { d = DUR.find(l)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0; pend.add(l) }
                l.startsWith("#EXT-X-BYTERANGE") || l.startsWith("#EXT-X-DISCONTINUITY") -> pend.add(l)
                l.startsWith("#") -> {}
                else -> {
                    if (t + d > from && t < to) {
                        if (start < 0) { start = t; key?.let { body += it }; map?.let { body += it } }
                        body += pend; body += l
                    } else if (start < 0) skipped++
                    pend = ArrayList(); t += d
                }
            }
        }
        val text = rewrite((listOf("#EXTM3U") + head + "#EXT-X-MEDIA-SEQUENCE:${seq + skipped}" + "#EXT-X-PLAYLIST-TYPE:VOD" + body + "#EXT-X-ENDLIST").joinToString("\n"), p.url, p.ref, true)
        val id = java.util.UUID.randomUUID().toString()
        if (parts.size > 6) parts.clear()
        parts[id] = text
        return "http://127.0.0.1:${ensure()}/p.m3u8?t=$secret&id=$id" to start.coerceAtLeast(0.0)
    }

    private val waiting = java.util.concurrent.atomic.AtomicInteger(0)
    /** Прямо сейчас ждём данные из сети: видео стоит из-за интернета, а не из-за плеера. */
    val waitingNet: Boolean get() = waiting.get() > 0
    private inline fun <T> net(block: () -> T): T { if (hush.get() == true) return block(); waiting.incrementAndGet(); try { return block() } finally { waiting.decrementAndGet() } }

    private class Up(val cn: HttpURLConnection, val u: String, val code: Int, val ct: String, val buf: BufferedInputStream?,
                     val head: ByteArray, val n: Int, val playlist: String?)

    /** Запрос к серверу видео (с перенаправлениями) и начало ответа; плейлист читается целиком. */
    private fun open(url: String, ref: String, range: String?): Up {
        var u = url
        for (hop in 0..5) {
            val cn = URL(u).openConnection() as HttpURLConnection
            cn.instanceFollowRedirects = false
            cn.connectTimeout = 15000; cn.readTimeout = 30000
            cn.setRequestProperty("User-Agent", com.kino.app.ui.Play.currentUa)
            if (ref.isNotBlank()) {
                cn.setRequestProperty("Referer", ref)
                Uri.parse(ref).let { r -> if (r.scheme != null && r.host != null) cn.setRequestProperty("Origin", "${r.scheme}://${r.host}") }
            }
            runCatching { CookieManager.getInstance().getCookie(u) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { cn.setRequestProperty("Cookie", it) }
            range?.let { cn.setRequestProperty("Range", it) }
            val code = cn.responseCode
            if (code in 300..399) {
                val loc = cn.getHeaderField("Location"); cn.disconnect()
                u = URL(URL(u), loc ?: break).toString(); continue
            }
            trouble = when { code < 400 || code == 416 -> 0; code == 408 || code == 429 || code >= 500 -> NET; else -> DENIED }
            val ct = cn.contentType.orEmpty().lowercase()
            val head = ByteArray(65536)
            val body: InputStream = (if (code >= 400) cn.errorStream else cn.inputStream) ?: return Up(cn, u, code, ct, null, head, 0, null)
            val buf = BufferedInputStream(body, 65536)
            var n = 0
            while (n < head.size) { val r = buf.read(head, n, head.size - n); if (r < 0) break; n += r; if (n >= 4096 && !maybePlaylist(head, n, ct, u) && !isImg(head)) break }
            val list = if (String(head, 0, minOf(n, 64), Charsets.UTF_8).trimStart().startsWith("#EXTM3U"))
                (head.copyOf(n) + buf.readBytes()).toString(Charsets.UTF_8) else null
            return Up(cn, u, code, ct, buf, head, n, list)
        }
        throw java.io.IOException("перенаправления")
    }

    /**
     * Остаток файла плееру. Сервер или интернет оборвали передачу — продолжаем с того же байта новым запросом:
     * плеер видит только паузу, а не «видео закончилось».
     */
    private fun pump(first: Up, ref: String, len: Long, out: OutputStream) {
        var cn = first.cn; var inp: InputStream = first.buf!!
        val from = cn.getHeaderField("Content-Range")?.let { Regex("""bytes (\d+)-""").find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0L
        val b = ByteArray(65536)
        var sent = first.n.toLong(); var tries = 0
        while (sent < len) {
            val r = try { net { inp.read(b) } } catch (e: java.io.IOException) { -1 }
            if (r > 0) { out.write(b, 0, r); sent += r; tries = 0; continue }   // плеер закрыл соединение — исключение, и мы выйдем
            cn.disconnect(); trouble = NET
            var next: Up? = null
            while (next == null) {
                if (++tries > 5) return
                val pause = 1000L shl (tries - 1).coerceAtMost(3)
                next = try { net { Thread.sleep(pause); open(first.u, ref, "bytes=${from + sent}-${from + len - 1}") } } catch (e: java.io.IOException) { trouble = NET; null }
            }
            // продолжение годится, только если сервер отдал ровно с нужного места
            if (next.code != 206 || next.buf == null || next.cn.getHeaderField("Content-Range")?.startsWith("bytes ${from + sent}-") != true) { next.cn.disconnect(); return }
            com.kino.app.Trail.add("сеть", "обрыв — продолжаю с ${(from + sent) / 1048576} МБ")
            cn = next.cn; inp = next.buf
            out.write(next.head, 0, next.n); sent += next.n
        }
        out.flush(); cn.disconnect()
    }

    private fun maybePlaylist(h: ByteArray, n: Int, ct: String, u: String): Boolean =
        ct.contains("mpegurl") || u.lowercase().contains(".m3u8") || String(h, 0, minOf(n, 64), Charsets.UTF_8).trimStart().startsWith("#EXTM3U")

    private fun isImg(h: ByteArray) = (h[0] == 0x89.toByte() && h[1] == 'P'.code.toByte()) || (h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte()) ||
        (h[0] == 'G'.code.toByte() && h[1] == 'I'.code.toByte()) || (h[0] == 'B'.code.toByte() && h[1] == 'M'.code.toByte())

    /** Смещение начала MPEG‑TS после поддельной картинки (PNG/JPEG/GIF/BMP), иначе 0. */
    internal fun disguise(h: ByteArray, n: Int): Int {
        if (n < 400) return 0
        val img = (h[0] == 0x89.toByte() && h[1] == 'P'.code.toByte()) || (h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte()) ||
            (h[0] == 'G'.code.toByte() && h[1] == 'I'.code.toByte()) || (h[0] == 'B'.code.toByte() && h[1] == 'M'.code.toByte())
        if (!img) return 0
        for (k in 1 until n - 376) if (h[k] == 0x47.toByte() && h[k + 188] == 0x47.toByte() && h[k + 376] == 0x47.toByte()) return k
        return 0
    }

    private fun rewrite(m3u: String, base: String, ref: String, quiet: Boolean): String = m3u.lines().joinToString("\n") { line ->
        val t = line.trim()
        when {
            t.isEmpty() -> line
            t.startsWith("#") -> Regex("""URI="([^"]+)"""").replace(line) { m -> "URI=\"" + wrap(abs(base, m.groupValues[1]), ref, quiet) + "\"" }
            else -> wrap(abs(base, t), ref, quiet)
        }
    }

    private fun abs(base: String, u: String) = runCatching { URL(URL(base), u).toString() }.getOrDefault(u)

    private fun status(out: OutputStream, code: Int, type: String, len: Long?, extra: String = "") {
        val msg = when (code) { 200 -> "OK"; 206 -> "Partial Content"; 403 -> "Forbidden"; 404 -> "Not Found"; 416 -> "Range Not Satisfiable"; else -> "Status" }
        val h = StringBuilder("HTTP/1.1 $code $msg\r\nContent-Type: $type\r\nConnection: close\r\n")
        if (len != null && len >= 0) h.append("Content-Length: $len\r\n")
        h.append(extra).append("\r\n")
        out.write(h.toString().toByteArray())
    }

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }
}
