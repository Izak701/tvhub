package com.example.tvlauncher

import android.content.Context
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Спектрометр слушает микрофон телефона по Wi‑Fi (приложение «Спектр» на телефоне → «Раздать микрофон»).
 * Звук превращается в тот же формат, что даёт системный Visualizer, поэтому все эффекты работают как раньше.
 */
class PhoneMicFeed(
    ctx: Context,
    private val spectro: SpectrometerView,
    onStatus: (String) -> Unit
) {
    @Volatile var waveMode = true

    private val N = 512
    private val ring = FloatArray(4096)
    private var pos = 0
    private var since = 0
    private val wave = ByteArray(N)
    private val fftBytes = ByteArray(N)
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    private val win = FloatArray(N) { (0.5 - 0.5 * cos(2.0 * PI * it / (N - 1))).toFloat() }
    private val winSum = win.sum()
    private var env = 0.01f

    private val rx = MicReceiver(ctx, onAudio = { buf, n, rate -> push(buf, n, rate) }, onStatus = onStatus)

    fun start() = rx.start()
    fun stop() = rx.stop()

    private fun push(buf: FloatArray, n: Int, rate: Int) {
        for (i in 0 until n) {
            ring[pos] = buf[i]
            pos = (pos + 1) % ring.size
        }
        since += n
        // ≈50 раз в секунду — как у системного захвата, но плавнее
        if (since >= rate / 50) {
            since = 0
            if (waveMode) emitWave() else emitFft()
        }
    }

    private fun lastSample(i: Int): Float = ring[(pos - N + i + ring.size) % ring.size]

    private fun emitWave() {
        for (i in 0 until N) {
            val v = (lastSample(i) * 128f + 128f).toInt().coerceIn(0, 255)
            wave[i] = v.toByte()
        }
        spectro.feedWave(wave)
    }

    private fun emitFft() {
        for (i in 0 until N) { re[i] = lastSample(i) * win[i]; im[i] = 0f }
        fft(re, im)
        val norm = 2f / winSum
        var mx = 0f
        for (k in 1 until N / 2) {
            val m = sqrt(re[k] * re[k] + im[k] * im[k]) * norm
            if (m > mx) mx = m
        }
        // автоусиление: громко и тихо — одинаково крупно; тишина (ниже ≈ −50 дБ) остаётся тишиной
        env = max(mx, env * 0.992f).coerceAtLeast(0.003f)
        val scale = norm * 110f / env
        fftBytes[0] = 0; fftBytes[1] = 0
        for (k in 1 until N / 2) {
            fftBytes[2 * k] = (re[k] * scale).toInt().coerceIn(-128, 127).toByte()
            fftBytes[2 * k + 1] = (im[k] * scale).toInt().coerceIn(-128, 127).toByte()
        }
        spectro.feedFft(fftBytes)
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] = re[a] + xr; im[a] = im[a] + xi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
