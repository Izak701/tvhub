package com.example.pult

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Один TCP-канал на всё: команды, картинка туда и обратно.
 * Кадр: [тип 1 байт][длина 4 байта][данные].
 */
object P {
    const val PORT = 47474

    const val HELLO = 1        // json: role, name, pin, token | probe
    const val WELCOME = 2      // json: ok, why, token, name, os, w, h, caps
    const val VIDEO_REQ = 3    // json: on, w, h, fps, kbps — попросить устройство слать свой экран
    const val VIDEO = 4        // [флаги][H.264 Annex-B] — экран устройства → телефон
    const val VIDEO_INFO = 5   // json: w, h
    const val PUSH_REQ = 6     // json: on, w, h — телефон хочет показать свой экран на устройстве
    const val PUSH = 7         // [флаги][H.264] — экран телефона → устройство
    const val KEYFRAME = 8     // просьба прислать ключевой кадр: байт 0 — экран устройства, 1 — экран телефона
    const val NOTICE = 9       // utf8: сообщение для пользователя

    const val MOVE = 10        // i16 dx, i16 dy
    const val BTN = 11         // u8 кнопка (0 левая, 1 правая, 2 средняя), u8 нажата(1)/отпущена(0)
    const val SCROLL = 12      // i16 dx, i16 dy
    const val ABS = 13         // f32 x, f32 y (0..1), u8 действие (0 движение, 1 нажали, 2 отпустили)
    const val TEXT = 14        // utf8 — напечатать
    const val KEY = 15         // utf8 — имя клавиши или кнопки
    const val OPEN = 17        // utf8 — «открыть скопированное»: ссылка → Kino/браузер на ТВ, текст → в буфер обмена ТВ и напечатать
    const val VOICE = 16       // utf8 — голосовая команда («открой YouTube», «найди Интерстеллар») → лаунчер на ТВ
    const val AUDIO = 18       // PCM 48 кГц, стерео, 16 бит — звук игры с телефона на устройство
    const val P2P = 19         // json: телефон → ssid, pass своей группы Wi‑Fi Direct; устройство → ip в этой группе ("" — не вышло)

    const val STAT = 23        // json {"enc": мс} — телефон сообщает, сколько кодирует кадр (для замера задержки)
    const val LOG = 22         // utf8: строка журнала устройства → в журнал управляющего телефона
    const val FIND = 24        // пусто: устройство ищет телефон — телефон звонит
    const val SCENE = 25       // json {"vol": 0…100 или -1, "light": bool} — сценарий «Кино»: громкость, подсветка, открыть Kino
    const val PING = 20
    const val PONG = 21
    const val BYE = 30

    val EMPTY = ByteArray(0)
}

class Link(val sock: Socket) {
    private val din = DataInputStream(BufferedInputStream(sock.getInputStream(), 65536))
    private val dout = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 65536))
    private val q = LinkedBlockingQueue<ByteArray>()

    @Volatile
    var alive = true
    var onMsg: (Int, ByteArray) -> Unit = { _, _ -> }
    var onClose: () -> Unit = {}
    val peer: String get() = sock.inetAddress?.hostAddress ?: "?"

    init {
        try {
            sock.tcpNoDelay = true
            sock.sendBufferSize = 256 * 1024
            sock.receiveBufferSize = 256 * 1024
        } catch (e: Throwable) {
        }
    }

    private fun frame(type: Int, payload: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(5 + payload.size)
        b.put(type.toByte())
        b.putInt(payload.size)
        b.put(payload)
        return b.array()
    }

    /** Для рукопожатия, пока читающий и пишущий потоки ещё не запущены. */
    fun sendDirect(type: Int, payload: ByteArray) {
        synchronized(dout) {
            dout.write(frame(type, payload))
            dout.flush()
        }
    }

    fun readFrame(): Pair<Int, ByteArray> {
        val t = din.readUnsignedByte()
        val n = din.readInt()
        if (n < 0 || n > 32_000_000) throw IOException(L.t("Неверный пакет"))
        val b = ByteArray(n)
        din.readFully(b)
        return t to b
    }

    fun start() {
        thread(isDaemon = true) {
            try {
                while (alive) {
                    val (t, b) = readFrame()
                    onMsg(t, b)
                }
            } catch (e: Throwable) {
            }
            close()
        }
        thread(isDaemon = true) {
            try {
                while (alive) {
                    val f = q.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    synchronized(dout) {
                        dout.write(f)
                        if (q.isEmpty()) dout.flush()
                    }
                }
            } catch (e: Throwable) {
            }
            close()
        }
    }

    fun send(type: Int, payload: ByteArray = P.EMPTY) {
        if (alive) q.offer(frame(type, payload))
    }

    fun send(type: Int, text: String) = send(type, text.toByteArray(Charsets.UTF_8))

    /** Видео: если очередь забита, обычные кадры отбрасываем (сеть не успевает) — так задержка не копится. */
    fun sendVideo(type: Int, key: Boolean, data: ByteArray, maxBacklog: Int = 6): Boolean {
        if (!alive) return false
        if (!key && q.size > maxBacklog) return false
        val p = ByteArray(1 + data.size)
        p[0] = if (key) 1 else 0
        System.arraycopy(data, 0, p, 1, data.size)
        q.offer(frame(type, p))
        return true
    }

    /** Звук и прочее, что можно потерять: если очередь забита, пакет выбрасываем — задержка не копится. */
    fun sendLossy(type: Int, data: ByteArray, maxBacklog: Int): Boolean {
        if (!alive || q.size > maxBacklog) return false
        q.offer(frame(type, data))
        return true
    }

    fun close() {
        if (!alive) return
        alive = false
        try {
            sock.close()
        } catch (e: Throwable) {
        }
        try {
            onClose()
        } catch (e: Throwable) {
        }
    }
}

/** Общие для приложения объекты: текущие соединения и захват экрана. */
object Session {
    /** Соединение, где этот телефон управляет другим устройством. */
    @Volatile
    var out: Link? = null

    /** Соединение, где это устройство принимает управление. */
    @Volatile
    var inc: Link? = null

    @Volatile
    var capture: Capture? = null

    /** Когда в последний раз сами запросили разрешение на показ экрана (для авто-подтверждения). */
    @Volatile
    var askAt = 0L

    var outInfo: org.json.JSONObject? = null
    var outCaps: Caps? = null
}
