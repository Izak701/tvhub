package com.example.pult

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Обычные TCP-соединения Пульта поверх одного USB-кабеля.
 * Управляющий телефон принимает соединения на своём 127.0.0.1 и отдаёт их в провод, вторая сторона открывает такие же
 * к своему ServerService — остальной код Пульта про провод не знает.
 *
 * Кадр = одна USB-передача: 'P' 'W' [тип][номер][длина 2 байта][данные] + возможный байт-добивка.
 * Добивка нужна, чтобы длина не была кратна 64/512: такая передача для USB «не закончена», и приёмник ждал бы следующую.
 */
class WireMux(
    private val read: (ByteArray) -> Int,          // одна передача; меньше 0 — провода больше нет, 0 — пусто
    private val write: (ByteArray, Int) -> Boolean, // одна передача целиком; false — на той стороне не читают
    private val targetPort: Int = 0,               // кем управляют: куда открывать соединения; 0 — это управляющий
    private val log: (String) -> Unit = {}
) {
    @Volatile var alive = true; private set
    var onClose: () -> Unit = {}
    /** Телефон: порт на 127.0.0.1, куда подключаться вместо Wi‑Fi. */
    val localPort: Int get() = server?.localPort ?: 0

    private val loop = InetAddress.getByName("127.0.0.1")
    private val server: ServerSocket? = if (targetPort == 0) ServerSocket(0, 8, loop) else null
    private val socks = ConcurrentHashMap<Int, Socket>()
    private val wlock = Any()
    private var nextId = 0

    fun start() {
        thread(isDaemon = true, name = "wire-read") { readLoop() }
        if (server != null) {
            send(RESET, 0, EMPTY, 0)   // на приставке могли остаться соединения прошлого запуска
            thread(isDaemon = true, name = "wire-accept") {
                try {
                    while (alive) {
                        val s = server.accept()
                        val id = synchronized(this) { do { nextId = (nextId + 1) and 0xFF } while (socks.containsKey(nextId)); nextId }
                        socks[id] = s
                        if (send(OPEN, id, EMPTY, 0)) pump(id, s) else drop(id)
                    }
                } catch (e: IOException) {
                }
            }
        }
    }

    /** Из соединения — в провод. */
    private fun pump(id: Int, s: Socket) = thread(isDaemon = true, name = "wire-$id") {
        try {
            s.tcpNoDelay = true
            val ins = s.getInputStream()
            val b = ByteArray(MAX)
            while (alive) {
                val n = ins.read(b)
                if (n < 0) break
                if (n > 0 && !send(DATA, id, b, n)) break
            }
        } catch (e: IOException) {
        }
        if (socks.remove(id, s)) send(CLOSE, id, EMPTY, 0)
        runCatching { s.close() }
    }

    private fun send(type: Int, id: Int, data: ByteArray, n: Int): Boolean {
        if (!alive) return false
        var total = HEAD + n
        if (total % 64 == 0) total++
        val f = ByteArray(total)
        f[0] = 'P'.code.toByte(); f[1] = 'W'.code.toByte()
        f[2] = type.toByte(); f[3] = id.toByte(); f[4] = (n shr 8).toByte(); f[5] = n.toByte()
        System.arraycopy(data, 0, f, HEAD, n)
        val ok = synchronized(wlock) { alive && write(f, total) }
        if (!ok && alive) log("USB: другая сторона не читает")
        return ok
    }

    private fun readLoop() {
        val b = ByteArray(TRANSFER)
        while (alive) {
            val n = try { read(b) } catch (e: IOException) { -1 }
            if (n < 0) break
            if (n < HEAD || b[0] != 'P'.code.toByte() || b[1] != 'W'.code.toByte()) continue
            val id = b[3].toInt() and 0xFF
            val len = ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF)
            if (HEAD + len > n) { drop(id); send(CLOSE, id, EMPTY, 0); continue }   // передача оборвана — поток уже не восстановить
            when (b[2].toInt()) {
                OPEN -> if (targetPort != 0) {
                    drop(id)
                    val s = Socket()
                    try {
                        s.connect(InetSocketAddress(loop, targetPort), 2000)
                        socks[id] = s
                        pump(id, s)
                    } catch (e: IOException) {
                        log("USB: приём управления не запущен")
                        runCatching { s.close() }
                        send(CLOSE, id, EMPTY, 0)
                    }
                }
                DATA -> socks[id]?.let { s ->
                    try { s.getOutputStream().write(b, HEAD, len) } catch (e: IOException) { drop(id); send(CLOSE, id, EMPTY, 0) }
                }
                CLOSE -> drop(id)
                RESET -> socks.keys.toList().forEach { drop(it) }
            }
        }
        close()
    }

    private fun drop(id: Int) { socks.remove(id)?.let { runCatching { it.close() } } }

    fun close() {
        synchronized(this) { if (!alive) return; alive = false }
        runCatching { server?.close() }
        socks.keys.toList().forEach { drop(it) }
        onClose()
    }

    companion object {
        const val TRANSFER = 16384
        private const val HEAD = 6
        private const val MAX = 16000
        private const val OPEN = 1
        private const val DATA = 2
        private const val CLOSE = 3
        private const val RESET = 4
        private val EMPTY = ByteArray(0)
    }
}
