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
    fun wrap(url: String, referer: String): String = runCatching {
        "http://127.0.0.1:${ensure()}/s?t=$secret&u=" + enc(url) + "&r=" + enc(referer)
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
        val url = q.getQueryParameter("u")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
        if (q.path == "/y") { serveYoutube(url, headers["range"], out); return }
        val ref = q.getQueryParameter("r").orEmpty()

        var u = url
        var conn: HttpURLConnection? = null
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
            headers["range"]?.let { cn.setRequestProperty("Range", it) }
            val code = cn.responseCode
            if (code in 300..399) {
                val loc = cn.getHeaderField("Location"); cn.disconnect()
                if (loc == null) break
                u = URL(URL(u), loc).toString(); continue
            }
            conn = cn; break
        }
        val cn = conn ?: return
        val code = cn.responseCode
        val ct = cn.contentType.orEmpty().lowercase()
        val body: InputStream = (if (code >= 400) cn.errorStream else cn.inputStream) ?: run { status(out, code, "text/plain", null); return }
        val buf = BufferedInputStream(body, 65536)
        val head = ByteArray(65536)
        var n = 0
        while (n < head.size) { val r = buf.read(head, n, head.size - n); if (r < 0) break; n += r; if (n >= 4096 && !maybePlaylist(head, n, ct, u) && !isImg(head)) break }
        val text = String(head, 0, minOf(n, 64), Charsets.UTF_8)

        if (text.trimStart().startsWith("#EXTM3U")) {
            // плейлист: все адреса внутри — тоже через посредника
            val rest = buf.readBytes()
            val full = String(head, 0, n, Charsets.UTF_8) + String(rest, Charsets.UTF_8)
            val rewritten = rewrite(full, u, ref).toByteArray(Charsets.UTF_8)
            status(out, code, "application/vnd.apple.mpegurl", rewritten.size.toLong())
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
        }
        val b = ByteArray(65536)
        while (true) { val r = buf.read(b); if (r < 0) break; out.write(b, 0, r) }
        out.flush()
        cn.disconnect()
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

    private fun rewrite(m3u: String, base: String, ref: String): String = m3u.lines().joinToString("\n") { line ->
        val t = line.trim()
        when {
            t.isEmpty() -> line
            t.startsWith("#") -> Regex("""URI="([^"]+)"""").replace(line) { m -> "URI=\"" + wrap(abs(base, m.groupValues[1]), ref) + "\"" }
            else -> wrap(abs(base, t), ref)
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
