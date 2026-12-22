package com.example.tvlauncher.spectrum

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * «Спектр» → цветомузыка на ESP32 (лента WS2812) по Wi‑Fi.
 * ~60 раз в секунду шлёт UDP на порт 47810:
 *   "CM1" · N (16) · N уровней полос 0…255 (от низких к высоким) · бас 0…255 · громкость 0…255 · счётчик ударов 0…255
 * Всего 23 байта. Если IP не указан — широковещательно всем в сети.
 */
class LedLink(private val cfg: Cfg, private val analyzer: () -> Analyzer?) {
    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile var sent = 0L; private set

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "led-link").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        thread?.let { runCatching { it.join(300) } }
        thread = null
    }

    private fun loop() {
        val levels = FloatArray(Analyzer.MAX_BANDS)
        val pkt = ByteArray(7 + N)
        pkt[0] = 'C'.code.toByte(); pkt[1] = 'M'.code.toByte(); pkt[2] = '1'.code.toByte(); pkt[3] = N.toByte()
        var sock: DatagramSocket? = null
        var addr: InetAddress? = null
        var host = "\u0000"
        try {
            sock = DatagramSocket().apply { broadcast = true }
            while (running) {
                val t0 = System.nanoTime()
                if (cfg.ledHost != host) {
                    host = cfg.ledHost
                    addr = runCatching { InetAddress.getByName(host.ifBlank { "255.255.255.255" }) }.getOrNull()
                }
                val an = analyzer()
                val a = addr
                if (an != null && a != null) {
                    val n = an.readLevels(levels)
                    val g = cfg.ledGain / 100f
                    for (i in 0 until N) {
                        // полосы анализатора сводим в 16: берём максимум в своей доле
                        val lo = i * n / N
                        val hi = ((i + 1) * n / N).coerceAtLeast(lo + 1).coerceAtMost(n)
                        var m = 0f
                        for (k in lo until hi) if (levels[k] > m) m = levels[k]
                        pkt[4 + i] = b(m * g)
                    }
                    pkt[4 + N] = b(an.bass * g)
                    pkt[5 + N] = b(an.energy * g)
                    // счётчик ударов: прошивка сравнивает с прошлым значением
                    pkt[6 + N] = (an.beats and 0xFF).toByte()
                    runCatching { sock.send(DatagramPacket(pkt, pkt.size, a, PORT)); sent++ }
                }
                val dt = (System.nanoTime() - t0) / 1_000_000
                Thread.sleep((16 - dt).coerceIn(1, 16))
            }
        } catch (e: Throwable) {
        } finally {
            runCatching { sock?.close() }
        }
    }

    private fun b(v: Float): Byte = (v.coerceIn(0f, 1f) * 255f).toInt().toByte()

    companion object {
        const val PORT = 47810
        const val N = 16
    }
}
