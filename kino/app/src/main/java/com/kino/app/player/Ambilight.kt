package com.kino.app.player

import android.content.Context
import android.graphics.Bitmap
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

/**
 * Подсветка за телевизором (Ambilight) на ленте ESP32 (прошивка ColorMusic, режим «Подсветка»).
 * ~12 раз в секунду берёт уменьшенный кадр, считает цвета по краям и шлёт UDP на порт 47811:
 *   "AM1" · N · N×(R,G,B) — зоны по часовой стрелке, начиная с левого нижнего угла.
 */
object Ambilight {
    const val PORT = 47811
    const val TOP = 10; const val SIDE = 6
    const val N = TOP * 2 + SIDE * 2
    private val io = Executors.newSingleThreadExecutor()
    private var sock: DatagramSocket? = null
    private var addr: InetAddress? = null
    private var host = "\u0000"

    fun enabled(ctx: Context) = !com.kino.app.SafeMode.on && ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("ambi_on", false)
    private fun hostPref(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("ambi_host", "") ?: ""

    fun findTexture(v: View): TextureView? {
        if (v is TextureView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findTexture(v.getChildAt(i))?.let { return it }
        return null
    }

    /** Снять цвета с кадра и отправить на ленту. */
    fun send(ctx: Context, tv: TextureView) {
        val b: Bitmap = tv.getBitmap(64, 36) ?: return
        val pkt = ByteArray(4 + N * 3)
        pkt[0] = 'A'.code.toByte(); pkt[1] = 'M'.code.toByte(); pkt[2] = '1'.code.toByte(); pkt[3] = N.toByte()
        var k = 0
        fun put(x0: Int, y0: Int, x1: Int, y1: Int) {
            var r = 0L; var g = 0L; var bl = 0L; var n = 0
            for (y in y0 until y1) for (x in x0 until x1) {
                val c = b.getPixel(x, y); r += (c shr 16) and 255; g += (c shr 8) and 255; bl += c and 255; n++
            }
            if (n == 0) n = 1
            pkt[4 + k * 3] = (r / n).toByte(); pkt[5 + k * 3] = (g / n).toByte(); pkt[6 + k * 3] = (bl / n).toByte(); k++
        }
        val w = b.width; val h = b.height; val d = 6 // глубина полосы у края
        for (i in SIDE - 1 downTo 0) put(0, i * h / SIDE, d, (i + 1) * h / SIDE)          // левый край снизу вверх
        for (i in 0 until TOP) put(i * w / TOP, 0, (i + 1) * w / TOP, d)                   // верх слева направо
        for (i in 0 until SIDE) put(w - d, i * h / SIDE, w, (i + 1) * h / SIDE)             // правый сверху вниз
        for (i in TOP - 1 downTo 0) put(i * w / TOP, h - d, (i + 1) * w / TOP, h)           // низ справа налево
        b.recycle()
        val hp = hostPref(ctx)
        io.execute {
            runCatching {
                if (sock == null) sock = DatagramSocket().apply { broadcast = true }
                if (hp != host) { host = hp; addr = InetAddress.getByName(hp.ifBlank { "255.255.255.255" }) }
                addr?.let { sock?.send(DatagramPacket(pkt, pkt.size, it, PORT)) }
            }
        }
    }

    /** Погасить ленту (видео закрыто). */
    fun off(ctx: Context) {
        val pkt = ByteArray(4 + N * 3).also { it[0] = 'A'.code.toByte(); it[1] = 'M'.code.toByte(); it[2] = '1'.code.toByte(); it[3] = N.toByte() }
        io.execute { runCatching { addr?.let { sock?.send(DatagramPacket(pkt, pkt.size, it, PORT)) } } }
    }
}
