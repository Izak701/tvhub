package com.kino.app.player

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Маленькая нейросеть «есть ли в звуке речь» (Silero VAD 6, 16 кГц, лицензия MIT; веса — assets/speech.bin, 1,2 МБ).
 * Считается прямо на устройстве обычным кодом, без интернета и сторонних библиотек.
 * Свёртка-спектр → 4 свёртки → LSTM → вероятность речи для каждых 32 мс.
 */
class SpeechNet(weights: ByteBuffer) {
    private val b = weights.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    private fun arr(n: Int) = FloatArray(n).also { b.get(it) }

    private val stft = arr(258 * 256)
    private val c1 = Conv(129, 128, 1); private val c2 = Conv(128, 64, 2); private val c3 = Conv(64, 64, 2); private val c4 = Conv(64, 128, 1)
    private val wih = arr(512 * 128); private val bih = arr(512); private val whh = arr(512 * 128); private val bhh = arr(512)
    private val wf = arr(128); private val bf = arr(1)

    private val h = FloatArray(128); private val c = FloatArray(128); private val g = FloatArray(512)
    private val x = FloatArray(640)

    fun reset() { h.fill(0f); c.fill(0f); x.fill(0f) }

    /** Следующие 512 отсчётов → вероятность речи. */
    fun step(pcm: ShortArray, at: Int): Float {
        // 64 отсчёта прошлого куска + 512 новых + 64 отражённых
        System.arraycopy(x, 512, x, 0, 64)
        for (i in 0 until 512) x[64 + i] = pcm[at + i] / 32768f
        for (i in 0 until 64) x[576 + i] = x[574 - i]
        val sp = FloatArray(4 * 129)   // [кадр][полоса]
        for (t in 0 until 4) for (f in 0 until 129) {
            val re = dot(stft, f * 256, x, t * 128, 256); val im = dot(stft, (f + 129) * 256, x, t * 128, 256)
            sp[t * 129 + f] = sqrt(re * re + im * im)
        }
        val o = c4.run(c3.run(c2.run(c1.run(sp, 4), 4), 2), 1)
        for (k in 0 until 512) g[k] = dot(wih, k * 128, o, 0, 128) + bih[k] + dot(whh, k * 128, h, 0, 128) + bhh[k]
        var s = bf[0]
        for (k in 0 until 128) {
            val i = sig(g[k]); val fg = sig(g[128 + k]); val cc = tanh(g[256 + k]); val og = sig(g[384 + k])
            c[k] = fg * c[k] + i * cc; h[k] = og * tanh(c[k])
            if (h[k] > 0) s += h[k] * wf[k]
        }
        // отражение считалось по новым отсчётам: следующему куску нужны последние 64 из них
        for (i in 0 until 64) x[512 + i] = pcm[at + 448 + i] / 32768f
        return sig(s)
    }

    /** Свёртка с ядром 3 и отступом 1; данные [кадр][канал]. */
    private inner class Conv(val ci: Int, val co: Int, val stride: Int) {
        val w = arr(co * 3 * ci); val bias = arr(co)   // [выход][место в ядре][вход]
        fun run(d: FloatArray, n: Int): FloatArray {
            val m = (n + stride - 1) / stride
            val r = FloatArray(m * co)
            for (t in 0 until m) for (k in 0 until co) {
                var s = bias[k]
                for (j in 0 until 3) { val q = t * stride + j - 1; if (q in 0 until n) s += dot(w, (k * 3 + j) * ci, d, q * ci, ci) }
                r[t * co + k] = if (s > 0) s else 0f
            }
            return r
        }
    }

    private fun sig(v: Float) = 1f / (1f + exp(-v))
    private fun dot(a: FloatArray, ao: Int, d: FloatArray, bo: Int, n: Int): Float {
        var s0 = 0f; var s1 = 0f; var s2 = 0f; var s3 = 0f; var i = 0
        while (i < n - 3) {
            s0 += a[ao + i] * d[bo + i]; s1 += a[ao + i + 1] * d[bo + i + 1]; s2 += a[ao + i + 2] * d[bo + i + 2]; s3 += a[ao + i + 3] * d[bo + i + 3]; i += 4
        }
        while (i < n) { s0 += a[ao + i] * d[bo + i]; i++ }
        return s0 + s1 + s2 + s3
    }
}

/** Отпечаток куска серии: по нему узнаём одинаковый звук в разных сериях и места без речи. */
class SoundPrint(val fromMs: Long, val fp: IntArray, val db: ByteArray, val speech: ByteArray) {
    val lenMs: Long get() = fp.size * SoundBrain.HOP_MS

    fun write(o: java.io.DataOutputStream) {
        o.writeInt(1); o.writeLong(fromMs); o.writeInt(fp.size)
        val bb = ByteBuffer.allocate(fp.size * 4); bb.asIntBuffer().put(fp); o.write(bb.array()); o.write(db)
        o.writeInt(speech.size); o.write(speech)
    }

    companion object {
        fun read(i: java.io.DataInputStream): SoundPrint {
            require(i.readInt() == 1)
            val from = i.readLong(); val n = i.readInt(); require(n in 0..200_000)
            val b = ByteArray(n * 4); i.readFully(b)
            val fp = IntArray(n); ByteBuffer.wrap(b).asIntBuffer().get(fp)
            val db = ByteArray(n); i.readFully(db)
            val s = ByteArray(i.readInt().also { require(it in 0..20_000) }); i.readFully(s)
            return SoundPrint(from, fp, db, s)
        }
    }
}

object SoundBrain {
    const val RATE = 16000
    private const val WIN = 4096
    private const val HOP = 1024
    const val HOP_MS = 64L
    private const val QUIET = -52      // дБ: тише — тишина, в сравнении не участвует
    private const val SAME = 0.34f     // доля различающихся бит, ниже которой звук считаем тем же (случайный — 0,5)

    /** Найденный отрезок; [sure] — подтверждён другой серией, иначе это догадка нейросети. */
    data class Span(val start: Long, val end: Long, val sure: Boolean)

    // ---------------- отпечаток ----------------

    /** @param stop проверяется время от времени: true — бросить. */
    fun print(pcm: ShortArray, n: Int, fromMs: Long, net: SpeechNet?, stop: () -> Boolean = { false }): SoundPrint? {
        val frames = if (n < WIN) 0 else (n - WIN) / HOP + 1
        val hann = FloatArray(WIN) { (0.5 - 0.5 * cos(2 * PI * it / (WIN - 1))).toFloat() }
        val edges = IntArray(34) { (200.0 * (4000.0 / 200).pow(it / 33.0) * WIN / RATE).toInt() }
        for (i in 1..33) if (edges[i] <= edges[i - 1]) edges[i] = edges[i - 1] + 1
        val fft = Fft(WIN); val re = FloatArray(WIN); val im = FloatArray(WIN)
        val fp = IntArray(frames); val db = ByteArray(frames)
        var prev = FloatArray(33); var cur = FloatArray(33)
        for (f in 0 until frames) {
            if (f and 255 == 0 && stop()) return null
            val at = f * HOP
            var e = 0f
            for (i in 0 until WIN) { val v = pcm[at + i] / 32768f; e += v * v; re[i] = v * hann[i]; im[i] = 0f }
            db[f] = max(-100.0, 10 * log10(e / WIN + 1e-10)).toInt().toByte()
            fft.run(re, im)
            for (b in 0 until 33) { var s = 0f; for (k in edges[b] until edges[b + 1]) s += re[k] * re[k] + im[k] * im[k]; cur[b] = ln(s + 1e-9f) }
            var bits = 0
            for (b in 0 until 32) if (cur[b] - cur[b + 1] - (prev[b] - prev[b + 1]) > 0) bits = bits or (1 shl b)
            fp[f] = bits
            val t = prev; prev = cur; cur = t
        }
        // речь: доля «говорящих» кусочков в каждой секунде, 0…100
        val sec = n / RATE
        val speech = ByteArray(sec)
        if (net != null) {
            net.reset()
            val hit = IntArray(sec + 1); val all = IntArray(sec + 1)
            var i = 0
            while (i + 512 <= n) {
                if (i and 0x3FFFF == 0 && stop()) return null
                val s = i / RATE; all[s]++; if (net.step(pcm, i) > 0.5f) hit[s]++
                i += 512
            }
            for (s in 0 until sec) speech[s] = (hit[s] * 100 / max(1, all[s])).toByte()
        } else speech.fill(-1)
        return SoundPrint(fromMs, fp, db, speech)
    }

    // ---------------- одинаковый звук в двух сериях ----------------

    /** Отрезки [a], которые слово в слово звучат и в [b]. Пусто — общего нет; null — это одна и та же серия. */
    fun common(a: SoundPrint, b: SoundPrint, minMs: Long = 12_000): List<Span>? {
        val n = a.fp.size; val m = b.fp.size
        val win = 80          // ≈5 с
        if (n < win || m < win) return emptyList()
        class Run(val from: Int, val to: Int, val lag: Int)
        val runs = ArrayList<Run>()
        val okA = BooleanArray(n) { a.db[it] > QUIET }; val okB = BooleanArray(m) { b.db[it] > QUIET }
        for (lag in -(n - win)..(m - win)) {        // кадр i в a ↔ i + lag в b
            val lo = max(0, -lag); val hi = min(n, m - lag)
            var i = lo + win / 2; var from = -1; var last = -1
            while (i < hi) {
                // быстрый взгляд: каждый четвёртый кадр из окна вокруг i
                var bits = 0; var cnt = 0; var k = max(lo, i - win / 2); val end = min(hi, i + win / 2)
                while (k < end) { bits += if (okA[k] && okB[k + lag]) Integer.bitCount(a.fp[k] xor b.fp[k + lag]) else 16; cnt++; k += 4 }
                if (bits < SAME * 32 * cnt) { if (from < 0) from = i; last = i }
                else if (from >= 0 && i - last > 47) { runs += Run(from, last, lag); from = -1 }   // разрыв до 3 с прощаем
                i += win / 5
            }
            if (from >= 0) runs += Run(from, last, lag)
        }
        // от длинных к коротким, без наложений в a; у каждого уточняем края
        val out = ArrayList<Span>(); val used = BooleanArray(n)
        for (r in runs.sortedByDescending { it.to - it.from }) {
            if (out.size >= 6) break
            var s = r.from; var e = r.to
            if (used[(s + e) / 2]) continue
            val same = { k: Int -> // около секунды вокруг кадра
                var bits = 0; var c = 0
                for (q in max(0, k - 8)..min(n - 1, k + 8)) { val w = q + r.lag; if (w in 0 until m) { bits += if (okA[q] && okB[w]) Integer.bitCount(a.fp[q] xor b.fp[w]) else 14; c++ } }
                c > 0 && bits < 0.42f * 32 * c
            }
            while (s > 0 && s + r.lag > 0 && !used[s - 1] && same(s - 1)) s--
            while (e < n - 1 && e + r.lag < m - 1 && !used[e + 1] && same(e + 1)) e++
            while (s < e && !same(s)) s++
            while (e > s && !same(e)) e--
            if ((e - s) * HOP_MS < minMs) continue
            for (k in s..e) used[k] = true
            out += Span(a.fromMs + s * HOP_MS, a.fromMs + e * HOP_MS + WIN * 1000L / RATE, true)
        }
        if (out.sumOf { it.end - it.start } > a.lenMs * 6 / 10 && out.sumOf { it.end - it.start } > 200_000) return null
        return out.sortedBy { it.start }
    }

    /** Сводим совпадения с несколькими сериями: берём то, что подтвердилось, соседние куски склеиваем. */
    fun vote(all: List<List<Span>>, maxMs: Long): List<Span> {
        val list = all.flatten().sortedBy { it.start }
        val groups = ArrayList<MutableList<Span>>()
        for (s in list) {
            val g = groups.lastOrNull()?.takeIf { g -> min(s.end, g.maxOf { it.end }) - s.start > (s.end - s.start) / 2 }
            if (g != null) g += s else groups += mutableListOf(s)
        }
        val med = groups.map { g -> Span(g.map { it.start }.sorted()[g.size / 2], g.map { it.end }.sorted()[g.size / 2], true) }
        val out = ArrayList<Span>()
        for (s in med) { val l = out.lastOrNull(); if (l != null && s.start - l.end < 4000) out[out.size - 1] = Span(l.start, max(l.end, s.end), true) else out += s }
        return out.filter { it.end - it.start <= maxMs }
    }

    // ---------------- догадка по одной серии ----------------

    /**
     * Заставка, если другой серии ещё нет: в начале 25–150 с звучит музыка и никто не говорит.
     * Поющий голос сеть часто принимает за речь — такую заставку найдёт только сравнение серий.
     */
    fun guessIntro(p: SoundPrint): Span? {
        val best = silentTalk(p).filter { (a, b) -> b - a in 25..150 && a < 420 && b < p.speech.size - 2 && steady(p, a, b) }.maxByOrNull { (a, b) -> b - a } ?: return null
        return Span(p.fromMs + best.first * 1000L, p.fromMs + best.second * 1000L, false)
    }

    /** Титры: после последней реплики до самого конца только музыка. */
    fun guessOutro(p: SoundPrint): Span? {
        val n = p.speech.size
        val last = silentTalk(p).lastOrNull() ?: return null
        val (a, b) = last
        if (b < n - 4 || b - a !in 20..290 || a == 0 || !steady(p, a, min(b, n - 6))) return null
        return Span(p.fromMs + a * 1000L, p.fromMs + p.lenMs, false)
    }

    /** Промежутки без речи, секунды [от, до). Одиночные ложные срабатывания внутри не в счёт. */
    private fun silentTalk(p: SoundPrint): List<Pair<Int, Int>> {
        val n = p.speech.size
        if (n == 0 || p.speech[0] < 0) return emptyList()
        val talk = BooleanArray(n) { p.speech[it] >= 20 }
        for (i in 0 until n) if (talk[i]) {   // «говорит» не дольше 1 с посреди тишины речи — вскрик или шум
            var a = i; while (a > 0 && talk[a - 1]) a--
            var b = i; while (b < n - 1 && talk[b + 1]) b++
            val calm = { r: IntRange -> r.none { it in 0 until n && talk[it] } }
            if (b == a && calm(a - 6 until a) && calm(b + 1..b + 6)) talk[i] = false
        }
        val out = ArrayList<Pair<Int, Int>>(); var from = -1
        for (i in 0..n) { val q = i < n && !talk[i]; if (q && from < 0) from = i; if (!q && from >= 0) { out += from to i; from = -1 } }
        return out
    }

    /** Звук идёт сплошной и не тише обычного для этой серии — музыка, а не молчаливая сцена. */
    private fun steady(p: SoundPrint, a: Int, b: Int): Boolean {
        fun fr(s: Int) = (s * 1000L / HOP_MS).toInt().coerceIn(0, p.db.size)
        val part = (fr(a) until fr(b)).map { p.db[it].toInt() }
        if (part.size < 50) return false
        val loud = p.db.filter { it > QUIET }.map { it.toInt() }.sorted()
        val med = if (loud.isEmpty()) return false else loud[loud.size / 2]
        val quiet = part.count { it < med - 18 }.toFloat() / part.size
        return quiet < 0.08f && part.average() > med - 6
    }

    // ---------------- быстрое преобразование Фурье ----------------

    private class Fft(private val n: Int) {
        private val cs = FloatArray(n / 2) { cos(2 * PI * it / n).toFloat() }
        private val sn = FloatArray(n / 2) { -sin(2 * PI * it / n).toFloat() }
        private val rev = IntArray(n).also { r -> val bits = Integer.numberOfTrailingZeros(n); for (i in 0 until n) r[i] = Integer.reverse(i) ushr (32 - bits) }
        fun run(re: FloatArray, im: FloatArray) {
            for (i in 0 until n) { val j = rev[i]; if (j > i) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t } }
            var len = 2
            while (len <= n) {
                val half = len / 2; val st = n / len
                var i = 0
                while (i < n) {
                    var k = 0
                    for (j in i until i + half) {
                        val c = cs[k]; val s = sn[k]; val x = re[j + half]; val y = im[j + half]
                        val tr = x * c - y * s; val ti = x * s + y * c
                        re[j + half] = re[j] - tr; im[j + half] = im[j] - ti; re[j] += tr; im[j] += ti
                        k += st
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}
