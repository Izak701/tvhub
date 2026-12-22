package com.example.tvlauncher.spectrum

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Быстрое преобразование Фурье, radix-2, без выделения памяти в работе. */
class Fft(private val n: Int) {
    private val cosT = FloatArray(n / 2) { cos(2.0 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { (-sin(2.0 * PI * it / n)).toFloat() }
    private val rev = IntArray(n)

    init {
        require(n > 1 && (n and (n - 1)) == 0) { "n должно быть степенью двойки" }
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in start until start + half) {
                    val l = j + half
                    val wr = cosT[k]
                    val wi = sinT[k]
                    val tr = wr * re[l] - wi * im[l]
                    val ti = wr * im[l] + wi * re[l]
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] = re[j] + tr
                    im[j] = im[j] + ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
    }
}

/**
 * Анализ звука: окно Ханна → БПФ → логарифмические полосы → дБ → автоусиление → 0…1.
 * push() вызывается из звукового потока, read*() — из потока рисования.
 */
class Analyzer(val sampleRate: Int, val fftSize: Int, private val cfg: Cfg) {
    private val fft = Fft(fftSize)
    private val window = FloatArray(fftSize) { (0.5 - 0.5 * cos(2.0 * PI * it / (fftSize - 1))).toFloat() }
    private val ampScale = 2f / window.sum()
    private val ring = FloatArray(fftSize)
    private var ringPos = 0
    private var sinceHop = 0
    /** шаг анализа: 4 раза на окно (≈90 раз в секунду при 2048 / 48 кГц) */
    var hop = fftSize / 4
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)
    private val mags = FloatArray(fftSize / 2)

    // ---- полосы ----
    private var nBands = 0
    private var bandsKey = ""
    private var bLo = IntArray(0)
    private var bHi = IntArray(0)
    private var bCenter = FloatArray(0)
    private var bTilt = FloatArray(0)
    private var bBass = 0
    private var dbs = FloatArray(0)

    // ---- результат (под lock) ----
    private val lock = Any()
    private val levels = FloatArray(MAX_BANDS)
    private var levelCount = 0

    // ---- осциллограф ----
    private val wave = FloatArray(WAVE_LEN)
    private var wavePos = 0

    // ---- автоусиление и ритм ----
    private var ref = -40f
    private var bassAvg = 0f
    private var sinceBeat = 1f
    @Volatile var beats = 0; private set
    @Volatile var bass = 0f; private set
    @Volatile var energy = 0f; private set
    @Volatile var updates = 0L; private set

    fun push(buf: FloatArray, n: Int) {
        synchronized(lock) {
            for (i in 0 until n) {
                wave[wavePos] = buf[i]
                wavePos = (wavePos + 1) % WAVE_LEN
            }
        }
        for (i in 0 until n) {
            ring[ringPos] = buf[i]
            ringPos = (ringPos + 1) % fftSize
            if (++sinceHop >= hop) { sinceHop = 0; analyze() }
        }
    }

    private fun setupBands() {
        val n = cfg.bars.coerceIn(4, MAX_BANDS)
        val nyq = sampleRate / 2f
        val f0 = cfg.fMin.toFloat().coerceIn(10f, nyq * 0.5f)
        val f1 = cfg.fMax.toFloat().coerceIn(f0 * 2f, nyq * 0.98f)
        val key = "$n/$f0/$f1/${cfg.tilt}"
        if (key == bandsKey) return
        bandsKey = key
        nBands = n
        bLo = IntArray(n); bHi = IntArray(n); bCenter = FloatArray(n); bTilt = FloatArray(n); dbs = FloatArray(n)
        val binHz = sampleRate.toFloat() / fftSize
        val ratio = f1 / f0
        bBass = 0
        for (i in 0 until n) {
            val lo = f0 * ratio.pow(i.toFloat() / n)
            val hi = f0 * ratio.pow((i + 1).toFloat() / n)
            val fc = sqrt(lo * hi)
            bLo[i] = floor(lo / binHz).toInt().coerceIn(1, mags.size - 2)
            bHi[i] = floor(hi / binHz).toInt().coerceIn(bLo[i], mags.size - 2)
            bCenter[i] = (fc / binHz).coerceIn(1f, mags.size - 2f)
            // компенсация «розового» спада громкости к высоким частотам
            bTilt[i] = (cfg.tilt * (ln(fc / 1000f) / ln(2f))).toFloat()
            if (fc <= 160f) bBass = i + 1
        }
        if (bBass == 0) bBass = 1
    }

    private fun analyze() {
        setupBands()
        // окно
        var p = ringPos
        for (i in 0 until fftSize) {
            re[i] = ring[p] * window[i]; im[i] = 0f
            p++; if (p == fftSize) p = 0
        }
        fft.transform(re, im)
        for (k in mags.indices) mags[k] = sqrt(re[k] * re[k] + im[k] * im[k]) * ampScale

        val dt = hop.toFloat() / sampleRate
        val gain = cfg.gain.toFloat()
        val silence = cfg.silence.toFloat()
        val range = cfg.range.toFloat().coerceAtLeast(10f)
        var frameMax = -200f
        for (i in 0 until nBands) {
            val amp: Float = if (bHi[i] - bLo[i] < 1) {
                // узкая полоса (басы) — интерполяция между соседними бинами
                val c = bCenter[i]
                val i0 = c.toInt()
                val fr = c - i0
                mags[i0] * (1f - fr) + mags[i0 + 1] * fr
            } else {
                var m = 0f
                for (k in bLo[i]..bHi[i]) if (mags[k] > m) m = mags[k]
                m
            }
            val raw = 20f * log10(amp + 1e-9f) + bTilt[i]
            dbs[i] = raw
            if (raw > frameMax) frameMax = raw
        }

        // автоусиление: быстро догоняет громкий звук, медленно (6 дБ/с) отпускает
        if (cfg.agc) {
            if (frameMax > ref) ref += (frameMax - ref) * min(1f, dt * 10f) else ref -= 6f * dt
            ref = max(ref, silence + 25f)
        }
        val top = if (cfg.agc) ref + 2f - gain * 0.5f else -gain
        val bottom = top - range

        var bassSum = 0f
        var sum = 0f
        synchronized(lock) {
            levelCount = nBands
            for (i in 0 until nBands) {
                val raw = dbs[i]
                var v = ((raw - bottom) / range).coerceIn(0f, 1f)
                // мягкий порог тишины
                val g = ((raw - silence) / 6f).coerceIn(0f, 1f)
                v *= g
                levels[i] = v
                sum += v
                if (i < bBass) bassSum += v
            }
        }
        val b = bassSum / bBass
        energy = sum / max(1, nBands)
        bass = b
        // удар: бас заметно выше своего среднего
        bassAvg += (b - bassAvg) * min(1f, dt * 2.5f)
        sinceBeat += dt
        if (b > bassAvg * 1.3f + 0.05f && b > 0.25f && sinceBeat > 0.18f) { beats++; sinceBeat = 0f }
        updates++
    }

    /** Копия уровней полос (0…1). @return число полос */
    fun readLevels(dst: FloatArray): Int = synchronized(lock) {
        System.arraycopy(levels, 0, dst, 0, levelCount)
        levelCount
    }

    /** Последние n отсчётов волны (n ≤ WAVE_LEN). */
    fun readWave(dst: FloatArray, n: Int) = synchronized(lock) {
        var p = (wavePos - n + WAVE_LEN) % WAVE_LEN
        for (i in 0 until n) { dst[i] = wave[p]; p++; if (p == WAVE_LEN) p = 0 }
    }

    companion object {
        const val MAX_BANDS = 128
        const val WAVE_LEN = 8192

        fun fftFor(detail: Int) = when (detail) { 0 -> 1024; 2 -> 4096; else -> 2048 }
    }
}
