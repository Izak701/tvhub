package com.example.tvlauncher

import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

/**
 * Скачивание обновлений в несколько соединений (как «качалки»): GitHub отдаёт файл одному соединению
 * медленно (~0,1 МБ/с у некоторых провайдеров), а четыре куска параллельно — в разы быстрее.
 * Не умеет сервер куски — обычная загрузка одним потоком. Каждый кусок докачивается при обрыве.
 */
object FastDownload {
    private const val PARTS = 4

    fun run(url0: String, f: File, ua: String, cancelled: () -> Boolean = { false }, progress: (Long, Long) -> Unit) {
        // куда ведёт ссылка (GitHub перенаправляет на хранилище) и какого размера файл
        var u = URL(url0)
        var total = -1L
        var ranges = false
        var hops = 0
        while (true) {
            val c = open(u, ua).apply { setRequestProperty("Range", "bytes=0-0") }
            val code = c.responseCode
            if (code in 300..399 && hops++ < 8) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); continue }
            when (code) {
                206 -> { total = c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1; ranges = total > 0 }
                200 -> total = c.contentLength.toLong()
                404 -> { c.disconnect(); throw java.io.IOException("файл не найден (HTTP 404)") }
                else -> { c.disconnect(); throw java.io.IOException("HTTP $code") }
            }
            c.disconnect(); break
        }
        f.parentFile?.mkdirs()
        if (!ranges || total < 3_000_000) { single(u, f, ua, cancelled, progress); return }
        RandomAccessFile(f, "rw").use { it.setLength(total) }
        val got = AtomicLong(0)
        val size = (total + PARTS - 1) / PARTS
        var err: Throwable? = null
        val threads = (0 until PARTS).map { i ->
            Thread {
                val from = i * size
                val to = minOf(total, from + size) - 1
                var pos = from
                var tries = 0
                while (pos <= to && err == null) {
                    if (cancelled()) { err = java.io.IOException("отменено"); break }
                    try {
                        val c = open(u, ua).apply { setRequestProperty("Range", "bytes=$pos-$to") }
                        if (c.responseCode != 206) { c.disconnect(); throw java.io.IOException("HTTP ${c.responseCode}") }
                        RandomAccessFile(f, "rw").use { raf ->
                            raf.seek(pos)
                            c.inputStream.use { inp ->
                                val b = ByteArray(64 * 1024)
                                while (pos <= to) {
                                    if (cancelled()) throw java.io.IOException("отменено")
                                    val n = inp.read(b, 0, minOf(b.size.toLong(), to - pos + 1).toInt()); if (n < 0) break
                                    raf.write(b, 0, n); pos += n; got.addAndGet(n.toLong())
                                }
                            }
                        }
                        c.disconnect()
                    } catch (e: Throwable) {
                        if (e.message == "отменено" || ++tries > 4) { err = e; break }
                        Thread.sleep(800L * tries) // обрыв — докачиваем кусок с того же места
                    }
                }
            }.apply { start() }
        }
        var last = 0L
        while (threads.any { it.isAlive }) {
            Thread.sleep(200)
            val g = got.get(); if (g != last) { last = g; progress(g, total) }
        }
        err?.let { throw it }
        progress(got.get(), total)
        if (f.length() != total || got.get() != total) throw java.io.IOException("файл скачался не полностью (${got.get()} из $total байт)")
    }

    private fun single(u: URL, f: File, ua: String, cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        val c = open(u, ua)
        if (c.responseCode !in 200..299) { c.disconnect(); throw java.io.IOException("HTTP ${c.responseCode}") }
        val total = c.contentLength.toLong()
        var got = 0L; var last = 0L
        c.inputStream.use { inp -> f.outputStream().use { o ->
            val b = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) throw java.io.IOException("отменено")
                val n = inp.read(b); if (n < 0) break
                o.write(b, 0, n); got += n
                val now = System.currentTimeMillis(); if (now - last > 200) { last = now; progress(got, total) }
            }
        } }
        c.disconnect()
        progress(got, total)
        if (total > 0 && got != total) throw java.io.IOException("файл скачался не полностью ($got из $total байт)")
    }

    private fun open(u: URL, ua: String) = (u.openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false; connectTimeout = 15000; readTimeout = 30000
        setRequestProperty("User-Agent", ua); setRequestProperty("Accept-Encoding", "identity")
    }
}
