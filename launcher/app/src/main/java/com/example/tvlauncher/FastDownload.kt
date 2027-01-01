package com.example.tvlauncher

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Общий код семейства: common/FastDownload.kt.tpl → tools/sync-common.sh (не править копии в приложениях).
 *
 * Скачивание обновлений в несколько соединений: GitHub отдаёт одному соединению медленно (~0,1 МБ/с у некоторых провайдеров),
 * а восемь сразу — в разы быстрее. Файл делится на маленькие куски, и свободное соединение берёт следующий:
 * одно медленное не задерживает остальные. Оборвался кусок — докачивается он, а не весь файл.
 * Не умеет сервер куски — обычная загрузка одним потоком.
 */
object FastDownload {
    private const val LINES = 8
    private const val PIECE = 512 * 1024L

    private class Http(val code: Int) : IOException(if (code == 404) "файл не найден (HTTP 404)" else "HTTP $code")
    private class Target(val url: URL, val total: Long, val ranges: Boolean)

    /** Куда ведёт ссылка (GitHub перенаправляет на хранилище) и какого размера файл. */
    private fun resolve(url0: String, ua: String): Target {
        var u = URL(url0)
        repeat(9) {
            val c = open(u, ua).apply { setRequestProperty("Range", "bytes=0-0") }
            try {
                val code = c.responseCode
                if (code in 300..399) { u = URL(u, c.getHeaderField("Location") ?: throw Http(code)); return@repeat }
                if (code == 206) c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull()?.let { return Target(u, it, true) }
                if (code == 200) return Target(u, c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1, false)
                throw Http(code)
            } finally { c.disconnect() }
        }
        throw IOException("слишком много переадресаций")
    }

    fun run(url0: String, f: File, ua: String, cancelled: () -> Boolean = { false }, progress: (Long, Long) -> Unit) {
        val at = AtomicReference(stubborn { resolve(url0, ua) })
        val total = at.get().total
        f.parentFile?.mkdirs()
        val free = f.parentFile?.usableSpace ?: Long.MAX_VALUE
        if (total > 0 && free < total + 8_000_000) throw IOException("мало места на устройстве: свободно ${free / 1048576} МБ, нужно ${total / 1048576 + 8} МБ")
        if (!at.get().ranges || total < PIECE) { stubborn { single(at.get().url, f, ua, cancelled, progress) }; return }
        RandomAccessFile(f, "rw").use { it.setLength(total) }
        val got = AtomicLong(0)
        val next = AtomicInteger(0)
        val count = ((total + PIECE - 1) / PIECE).toInt()
        val err = AtomicReference<Throwable?>(null)

        fun piece(k: Int, file: RandomAccessFile, b: ByteArray) {
            var pos = k * PIECE
            val end = minOf(total, pos + PIECE)
            var tries = 0
            while (pos < end) {
                if (err.get() != null) return
                if (cancelled()) throw IOException("отменено")
                val was = pos
                try {
                    val c = open(at.get().url, ua).apply { setRequestProperty("Range", "bytes=$pos-${end - 1}") }
                    if (c.responseCode != 206) { c.disconnect(); throw Http(c.responseCode) }
                    c.inputStream.use { inp ->
                        file.seek(pos)
                        while (pos < end) {
                            if (cancelled()) throw IOException("отменено")
                            val n = inp.read(b, 0, minOf(b.size.toLong(), end - pos).toInt())
                            if (n < 0) throw IOException("связь оборвалась")
                            file.write(b, 0, n); pos += n; got.addAndGet(n.toLong())
                        }
                    }
                } catch (e: IOException) {
                    if (cancelled()) throw e
                    if (pos > was) tries = 0
                    if (++tries > 8) throw e
                    Thread.sleep(minOf(500L * tries, 4000))
                    // ссылка на хранилище живёт недолго: берём свежую
                    if (e is Http && e.code in 400..499) runCatching { at.set(resolve(url0, ua)) }
                }
            }
        }

        val lines = List(minOf(LINES, count)) {
            Thread {
                try {
                    RandomAccessFile(f, "rw").use { file ->
                        val b = ByteArray(64 * 1024)
                        while (err.get() == null) { val k = next.getAndIncrement(); if (k >= count) break; piece(k, file, b) }
                    }
                } catch (e: Throwable) { err.compareAndSet(null, e) }
            }.apply { start() }
        }
        var last = -1L
        while (lines.any { it.isAlive }) {
            Thread.sleep(200)
            val g = got.get(); if (g != last) { last = g; progress(g, total) }
        }
        err.get()?.let { throw it }
        progress(got.get(), total)
        if (f.length() != total || got.get() != total) throw IOException("файл скачался не полностью (${got.get()} из $total байт)")
    }

    private fun <T> stubborn(go: () -> T): T { var n = 0; while (true) try { return go() } catch (e: IOException) { if (e is Http || e.message == "отменено" || ++n >= 4) throw e; Thread.sleep(700L * n) } }

    private fun single(u: URL, f: File, ua: String, cancelled: () -> Boolean, progress: (Long, Long) -> Unit) {
        val c = open(u, ua)
        if (c.responseCode !in 200..299) { c.disconnect(); throw Http(c.responseCode) }
        val total = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
        var got = 0L; var last = 0L
        c.inputStream.use { inp -> f.outputStream().use { o ->
            val b = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) throw IOException("отменено")
                val n = inp.read(b); if (n < 0) break
                o.write(b, 0, n); got += n
                val now = System.currentTimeMillis(); if (now - last > 200) { last = now; progress(got, total) }
            }
        } }
        progress(got, total)
        if (total > 0 && got != total) throw IOException("файл скачался не полностью ($got из $total байт)")
    }

    private fun open(u: URL, ua: String) = (u.openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false; connectTimeout = 12000; readTimeout = 15000; useCaches = false
        setRequestProperty("User-Agent", ua); setRequestProperty("Accept-Encoding", "identity")
    }
}
