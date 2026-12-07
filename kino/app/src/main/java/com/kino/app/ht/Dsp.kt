package com.kino.app.ht

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Обработка звука для домашнего кинотеатра: фильтры, тестовый сигнал, поиск задержки, план комнаты. */
/** Домашний кинотеатр работает с Android 6 (вход в раздел закрыт на более старых). */
@android.annotation.TargetApi(23)
object Dsp {
    const val FS = 48000

    // ---------------- фильтры ----------------

    /** Двухполюсный фильтр (biquad, формулы RBJ). */
    class Biquad(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
        fun run(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }

        companion object {
            fun peak(f: Double, q: Double, db: Double): Biquad {
                val a = 10.0.pow(db / 40); val w = 2 * PI * f / FS; val al = sin(w) / (2 * q)
                val a0 = 1 + al / a
                return Biquad((1 + al * a) / a0, -2 * cos(w) / a0, (1 - al * a) / a0, -2 * cos(w) / a0, (1 - al / a) / a0)
            }
            fun lowpass(f: Double, q: Double = 0.707): Biquad {
                val w = 2 * PI * f / FS; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al
                return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
            }
            fun highpass(f: Double, q: Double = 0.707): Biquad {
                val w = 2 * PI * f / FS; val al = sin(w) / (2 * q); val c = cos(w); val a0 = 1 + al
                return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - al) / a0)
            }
        }
    }

    /** «Ночной режим»: компрессор (порог −30 дБ, 4:1, подъём +12 дБ) и мягкий ограничитель. */
    class Compressor {
        private var env = 0.0
        private val att = Math.exp(-1.0 / (0.005 * FS)); private val rel = Math.exp(-1.0 / (0.25 * FS))
        fun run(x: Double): Double {
            val a = abs(x)
            env = if (a > env) att * env + (1 - att) * a else rel * env + (1 - rel) * a
            val db = 20 * log10(env + 1e-9)
            val over = db + 30
            val gainDb = (if (over > 0) -over * 0.75 else 0.0) + 12
            val y = x * 10.0.pow(gainDb / 20)
            return if (abs(y) > 0.9) Math.signum(y) * (0.9 + 0.1 * Math.tanh((abs(y) - 0.9) / 0.1)) else y
        }
    }

    /** Полосы эквалайзера (Гц). */
    val BANDS = doubleArrayOf(31.0, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)

    fun eqChain(gains: FloatArray): List<Biquad> = BANDS.indices.filter { abs(gains.getOrElse(it) { 0f }) > 0.3f }
        .map { Biquad.peak(BANDS[it], 1.41, gains[it].toDouble()) }

    // ---------------- тестовый сигнал ----------------

    const val SWEEP_SEC = 0.8
    /** Линейный свип 50 Гц → 16 кГц, одинаковый на всех устройствах (колонка играет, телефон ищет его в записи). */
    val sweep: FloatArray by lazy {
        val n = (SWEEP_SEC * FS).toInt(); val f0 = 50.0; val f1 = 16000.0; val k = (f1 - f0) / SWEEP_SEC
        val fade = FS / 100
        FloatArray(n) { i ->
            val t = i.toDouble() / FS
            val env = min(1.0, min(i.toDouble() / fade, (n - 1 - i).toDouble() / fade))
            (0.6 * env * sin(2 * PI * (f0 * t + k * t * t / 2))).toFloat()
        }
    }

    // ---------------- БПФ ----------------

    fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * if (inverse) 1 else -1
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] /= n; im[i] /= n }
    }

    private fun pow2(n: Int): Int { var p = 1; while (p < n) p = p shl 1; return p }

    // ---------------- измерение ----------------

    /** Результат одного замера колонки. */
    class Hit(
        val index: Int,        // где в записи начался свип (отсчёт)
        val levelDb: Double,   // громкость (условные дБ)
        val bands: DoubleArray, // АЧХ по полосам, дБ
        val rt60: Double,      // время реверберации, с (0 — не измерено)
        val snr: Double        // насколько пик выше шума, дБ
    )

    /** Найти свип в записи (согласованный фильтр через БПФ) и снять АЧХ, громкость и гулкость. */
    fun analyze(rec: ShortArray): Hit? {
        val s = sweep
        val n = pow2(rec.size + s.size)
        val ar = DoubleArray(n); val ai = DoubleArray(n)
        for (i in rec.indices) ar[i] = rec[i] / 32768.0
        val br = DoubleArray(n); val bi = DoubleArray(n)
        for (i in s.indices) br[i] = s[i].toDouble()
        fft(ar, ai, false); fft(br, bi, false)
        for (i in 0 until n) { // A · conj(B)
            val r = ar[i] * br[i] + ai[i] * bi[i]; val im = ai[i] * br[i] - ar[i] * bi[i]
            ar[i] = r; ai[i] = im
        }
        fft(ar, ai, true)
        val m = rec.size - s.size / 2
        if (m <= 0) return null
        var best = 0; var bv = 0.0
        for (i in 0 until m) { val v = abs(ar[i]); if (v > bv) { bv = v; best = i } }
        // уровень шума — медиана модуля корреляции
        val sample = (0 until m step max(1, m / 2000)).map { abs(ar[it]) }.sorted()
        val noise = sample[sample.size / 2].coerceAtLeast(1e-9)
        val snr = 20 * log10(bv / noise)
        if (snr < 12) return null
        // импульсный отклик комнаты ≈ корреляция вокруг пика (свип с ровным спектром)
        val irLen = 8192
        val ir = DoubleArray(irLen) { k -> val i = best - 64 + k; if (i in 0 until n) ar[i] else 0.0 }
        // АЧХ: окно 4096 вокруг пика (прямой звук + ранние отражения)
        val w = 4096
        val fr = DoubleArray(w) { k -> ir[k] * (0.5 - 0.5 * cos(2 * PI * k / (w - 1))) }
        val fi = DoubleArray(w)
        fft(fr, fi, false)
        val bands = DoubleArray(BANDS.size) { b ->
            val lo = (BANDS[b] / sqrt(2.0) * w / FS).toInt().coerceAtLeast(1)
            val hi = (BANDS[b] * sqrt(2.0) * w / FS).toInt().coerceIn(lo + 1, w / 2)
            var e = 0.0
            for (k in lo until hi) e += fr[k] * fr[k] + fi[k] * fi[k]
            10 * log10(e / (hi - lo) + 1e-20)
        }
        return Hit(best, 20 * log10(bv), bands, rt60(ir), snr)
    }

    /** Время реверберации по спаду Шрёдера (−5…−25 дБ, T20×3). */
    private fun rt60(ir: DoubleArray): Double {
        val e = DoubleArray(ir.size)
        var acc = 0.0
        for (i in ir.indices.reversed()) { acc += ir[i] * ir[i]; e[i] = acc }
        if (e[0] <= 0) return 0.0
        fun db(i: Int) = 10 * log10(e[i] / e[0] + 1e-30)
        val i5 = ir.indices.firstOrNull { db(it) <= -5 } ?: return 0.0
        val i25 = ir.indices.firstOrNull { db(it) <= -25 } ?: return 0.0
        return ((i25 - i5).toDouble() / FS * 3).takeIf { it in 0.05..3.0 } ?: 0.0
    }

    /** Поправка эквалайзера: выровнять полосы к среднему 500 Гц – 4 кГц, больше режем, чем поднимаем. */
    fun eqFor(bands: DoubleArray, sub: Boolean): FloatArray {
        val ref = (4..7).map { bands[it] }.average()
        return FloatArray(BANDS.size) { b ->
            when {
                sub && b > 2 -> 0f
                !sub && b == 0 -> 0f                 // 31 Гц — микрофон телефона его почти не слышит
                b == BANDS.lastIndex -> 0f           // 16 кГц — тоже
                b <= 2 -> (-(bands[b] - ref)).coerceIn(-9.0, 0.0).toFloat()  // бас микрофон телефона мерит неточно — только убавляем
                else -> (-(bands[b] - ref)).coerceIn(-9.0, 3.0).toFloat()
            }
        }
    }

    // ---------------- план комнаты ----------------

    /** Точки замера (м): место зрителя, 50 см влево, вправо и вперёд (к экрану). */
    val POINTS = arrayOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(-0.5, 0.0), doubleArrayOf(0.5, 0.0), doubleArrayOf(0.0, 0.5))
    const val SOUND = 343.0

    /**
     * Где стоит колонка, по разнице прихода звука в 4 точки (с).
     * Неизвестные x, y и общая задержка устройства — перебор по сетке 5 см.
     */
    fun locate(t: DoubleArray): DoubleArray? {
        if (t.size < 3) return null
        var bx = 0.0; var by = 0.0; var be = Double.MAX_VALUE
        var x = -6.0
        while (x <= 6.0) {
            var y = -6.0
            while (y <= 8.0) {
                var mean = 0.0
                val d = DoubleArray(t.size) { j -> hypot(x - POINTS[j][0], y - POINTS[j][1]) / SOUND }
                for (j in t.indices) mean += t[j] - d[j]
                mean /= t.size
                var err = 0.0
                for (j in t.indices) { val r = t[j] - d[j] - mean; err += r * r }
                if (err < be) { be = err; bx = x; by = y }
                y += 0.05
            }
            x += 0.05
        }
        return doubleArrayOf(bx, by)
    }
}
