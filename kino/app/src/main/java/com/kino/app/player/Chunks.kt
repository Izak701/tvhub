package com.kino.app.player

import java.io.IOException
import java.io.InputStream

/** Ролик кусками подряд одним потоком. Обрыв связи — ждём и продолжаем с того же байта: плеер видит только паузу. */
class Chunks(
    private val open: (Long, Long) -> InputStream, private val write: (ByteArray, Int) -> Unit,
    private val sleep: (Long) -> Unit = Thread::sleep, private val now: () -> Long = System::currentTimeMillis
) {
    /** Сервер отказал (ссылка устарела или выдана другому адресу): повторять её бесполезно. */
    class Denied(val code: Int) : IOException("HTTP $code")
    enum class End { DONE, DENIED, NET }

    /** [net] — обёртка вокруг ожидания сети, [trouble] — связь пропала (true) или вернулась (false). */
    fun run(from: Long, end: Long, size: Long, patience: Long, net: (() -> Int) -> Int, trouble: (Boolean) -> Unit): End {
        val b = ByteArray(65536)
        var pos = from
        var inp: InputStream? = null
        var to = -1L
        var since = 0L // с какого времени нет ни байта
        var tries = 0; var denied = 0
        try {
            while (pos <= end) {
                val r = try {
                    net { if (inp == null) { to = minOf(end, pos + size - 1); inp = open(pos, to) }; inp!!.read(b, 0, minOf(b.size.toLong(), to - pos + 1).toInt()) }
                } catch (e: Denied) { if (++denied >= 2) return End.DENIED; -1 } catch (e: IOException) { -1 }
                if (r > 0) {
                    if (tries > 0) trouble(false)
                    tries = 0; denied = 0
                    write(b, r)
                    pos += r
                    if (pos > to) { runCatching { inp?.close() }; inp = null }
                    continue
                }
                runCatching { inp?.close() }; inp = null
                if (tries++ == 0) since = now() else if (now() - since > patience) return End.NET
                if (tries == 3) trouble(true)
                net { sleep(minOf(300L shl (tries - 1).coerceAtMost(4), 4000L)); 0 }
            }
            return End.DONE
        } finally { runCatching { inp?.close() } }
    }
}
