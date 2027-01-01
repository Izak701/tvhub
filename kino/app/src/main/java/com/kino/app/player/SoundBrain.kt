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

/**
 * Нейросеть «где в серии заставка или титры» (assets/theme.bin). Обучена для Kino на собранных «сериях»: речь, шумы,
 * музыка под речью и без неё, заставки с песнями и без, пересказы и анонсы, рекламные вставки. Слушает весь отрезок сразу и для каждой секунды
 * выдаёт вероятности: речь, музыка, заставка/титры, нарезка («в предыдущих сериях», «в следующей серии»), реклама. Чем учили — tools/soundnet. Считается на устройстве.
 * Спектр 25 раз в секунду × 48 полос → 4 свёртки внутри секунды → 10 свёрток вдоль времени (видит ±2 минуты).
 */
class ThemeNet(weights: ByteBuffer) {
    private val b = weights.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    private fun arr(n: Int) = FloatArray(n).also { b.get(it) }

    /** Свёртка 3×3, данные [время][полоса][канал], веса [выход][время][полоса][вход]. */
    private inner class C2(val ci: Int, val co: Int, val st: Int, val sf: Int) {
        val w = arr(co * 9 * ci); val bias = arr(co)
        fun run(x: FloatArray, t: Int, f: Int): FloatArray {
            val nt = (t + st - 1) / st; val nf = (f + sf - 1) / sf; val r = FloatArray(nt * nf * co)
            for (a in 0 until nt) for (q in 0 until nf) for (k in 0 until co) {
                var s = bias[k]
                for (i in 0 until 3) { val y = a * st + i - 1; if (y !in 0 until t) continue
                    val z0 = q * sf - 1
                    for (j in 0 until 3) { val z = z0 + j; if (z in 0 until f) s += dot(w, ((k * 3 + i) * 3 + j) * ci, x, (y * f + z) * ci, ci) } }
                if (s > 0) r[(a * nf + q) * co + k] = s
            }
            return r
        }
    }
    /** Свёртка вдоль времени, данные [секунда][канал], веса [выход][место][вход]. */
    private inner class C1(val ci: Int, val co: Int, val ker: Int, val dil: Int) {
        val w = arr(co * ker * ci); val bias = arr(co)
        fun run(x: FloatArray, n: Int): FloatArray {
            val r = FloatArray(n * co)
            for (t in 0 until n) for (k in 0 until co) {
                var s = bias[k]
                for (j in 0 until ker) { val y = t + (j - ker / 2) * dil; if (y in 0 until n) s += dot(w, (k * ker + j) * ci, x, y * ci, ci) }
                r[t * co + k] = s
            }
            return r
        }
    }
    private val c = listOf(C2(1, 16, 1, 2), C2(16, 32, 2, 2), C2(32, 48, 2, 2), C2(48, 64, 1, 2))
    private val fc = C1(384, D, 1, 1)
    private val tc = listOf(1, 2, 4, 8, 16, 32, 64, 1, 4, 16).map { C1(D, D, 3, it) to C1(D, D, 1, 1) }
    private val out = C1(D + 2, OUT, 1, 1)
    /** Признаки последнего прогона, sec × (D + 2): по ним учится [SoundSchool]. */
    var feats = FloatArray(0); private set

    /** [db] — спектр в дБ, sec × 25 × 48; [part] — какой это кусок серии: [HEAD], [TAIL], [MID]. Возвращает sec × 5 вероятностей: речь, музыка, тема, нарезка, реклама. */
    fun run(db: FloatArray, sec: Int, part: Int, stop: () -> Boolean = { false }): FloatArray? {
        // громкость записи не важна: считаем относительно её собственной середины
        val e = FloatArray(sec * 25) { f -> var s = 0f; for (k in 0 until MEL) s += db[f * MEL + k]; s / MEL }.sorted()
        val n = e.size; val mid = (e[(n - 1) / 2] + e[n / 2]) / 2
        val h = FloatArray(sec * 384); val x = FloatArray(25 * MEL)
        for (s in 0 until sec) {
            if (s and 15 == 0 && stop()) return null
            for (i in x.indices) x[i] = ((db[s * 25 * MEL + i] - mid) / 12f).coerceIn(-5f, 5f)
            var d = c[0].run(x, 25, 48); d = c[1].run(d, 25, 24); d = c[2].run(d, 13, 12); d = c[3].run(d, 7, 6)   // [7][3][64]
            for (k in 0 until 64) for (q in 0 until 3) {
                var sum = 0f; var mx = 0f
                for (t in 0 until 7) { val v = d[(t * 3 + q) * 64 + k]; sum += v; if (v > mx) mx = v }
                h[s * 384 + k * 3 + q] = sum / 7; h[s * 384 + 192 + k * 3 + q] = mx
            }
        }
        val y = fc.run(h, sec); relu(y)
        for ((a, m) in tc) { val z = a.run(y, sec); relu(z); val q = m.run(z, sec); for (i in y.indices) y[i] += q[i] }
        val o = FloatArray(sec * (D + 2))
        for (s in 0 until sec) {
            for (k in 0 until D) o[s * (D + 2) + k] = max(0f, y[s * D + k])
            o[s * (D + 2) + D] = if (part == TAIL) 1f else 0f; o[s * (D + 2) + D + 1] = if (part == MID) 2f else (if (part == TAIL) sec - s else s) / 480f
        }
        feats = o
        return out.run(o, sec).also { for (i in it.indices) it[i] = 1f / (1f + exp(-it[i])) }
    }

    private fun relu(x: FloatArray) { for (i in x.indices) if (x[i] < 0) x[i] = 0f }
    private fun dot(a: FloatArray, ao: Int, d: FloatArray, bo: Int, n: Int): Float {
        var s0 = 0f; var s1 = 0f; var s2 = 0f; var s3 = 0f; var i = 0
        while (i < n - 3) {
            s0 += a[ao + i] * d[bo + i]; s1 += a[ao + i + 1] * d[bo + i + 1]; s2 += a[ao + i + 2] * d[bo + i + 2]; s3 += a[ao + i + 3] * d[bo + i + 3]; i += 4
        }
        while (i < n) { s0 += a[ao + i] * d[bo + i]; i++ }
        return s0 + s1 + s2 + s3
    }

    companion object { const val MEL = 48; const val OUT = 5; private const val D = 80; const val HEAD = 0; const val TAIL = 1; const val MID = 2 }
}

/** Отпечаток куска серии: по нему узнаём одинаковый звук в разных сериях. [theme], [mont], [ad] — что сеть думает о каждой секунде: заставка/титры, нарезка сцен, реклама, 0…100. */
class SoundPrint(val fromMs: Long, val fp: IntArray, val db: ByteArray, val theme: ByteArray, val mont: ByteArray, val ad: ByteArray, val feats: SoundSchool.Feats? = null) {
    val lenMs: Long get() = fp.size * SoundBrain.HOP_MS

    /** Продолжение записи [q]: стык подгоняем по времени, пропуск — тишина. Мнение сети остаётся только о первой части. */
    fun plus(q: SoundPrint): SoundPrint {
        val at = ((q.fromMs - fromMs) / SoundBrain.HOP_MS).toInt().coerceAtLeast(0); val n = at + q.fp.size
        if (n <= fp.size) return this
        val a = IntArray(n); val d = ByteArray(n) { -100 }
        q.fp.copyInto(a, at); q.db.copyInto(d, at); fp.copyInto(a); db.copyInto(d)
        return SoundPrint(fromMs, a, d, theme, mont, ad)
    }

    fun write(o: java.io.DataOutputStream) {
        o.writeInt(3); o.writeLong(fromMs); o.writeInt(fp.size)
        val bb = ByteBuffer.allocate(fp.size * 4); bb.asIntBuffer().put(fp); o.write(bb.array()); o.write(db)
        o.writeInt(theme.size); o.write(theme); o.write(mont); o.write(ad)
    }

    companion object {
        fun read(i: java.io.DataInputStream): SoundPrint {
            require(i.readInt() == 3)
            val from = i.readLong(); val n = i.readInt(); require(n in 0..200_000)
            val b = ByteArray(n * 4); i.readFully(b)
            val fp = IntArray(n); ByteBuffer.wrap(b).asIntBuffer().get(fp)
            val db = ByteArray(n); i.readFully(db)
            val s = ByteArray(i.readInt().also { require(it in 0..20_000) }); i.readFully(s)
            val m = ByteArray(s.size); i.readFully(m); val a = ByteArray(s.size); i.readFully(a)
            return SoundPrint(from, fp, db, s, m, a)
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

    /** Найденный отрезок; [sure] — подтверждён другой серией, иначе это догадка нейросети; [times] — в скольких сериях нашёлся. */
    data class Span(val start: Long, val end: Long, val sure: Boolean, val times: Int = 1)

    // ---------------- отпечаток ----------------

    /** @param stop проверяется время от времени: true — бросить. */
    fun print(pcm: ShortArray, n: Int, fromMs: Long, part: Int, net: ThemeNet?, school: SoundSchool? = null, ads: SoundSchool? = null, stop: () -> Boolean = { false }): SoundPrint? {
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
        val sec = min(n / RATE, 700)
        val theme = ByteArray(sec); val mont = ByteArray(sec); val ad = ByteArray(sec); var feats: SoundSchool.Feats? = null
        if (net != null && sec > 0) {
            val p = net.run(mel(pcm, n, sec), sec, part, stop) ?: return null
            fun raw(k: Int) = FloatArray(sec) { t -> p[t * ThemeNet.OUT + k].let { q -> ln((q + 1e-6f) / (1 - q + 1e-6f)) } }
            fun pct(z: Float) = (100f / (1f + exp(-z))).toInt().toByte()
            val own = raw(2); val adv = raw(4)
            feats = SoundSchool.Feats.of(net.feats, own, adv)
            for (t in 0 until sec) { theme[t] = pct(own[t] + (school?.shift(net.feats, t * SoundSchool.DIM) ?: 0f)); ad[t] = pct(adv[t] + (ads?.shift(net.feats, t * SoundSchool.DIM) ?: 0f)); mont[t] = (p[t * ThemeNet.OUT + 3] * 100).toInt().toByte() }
        }
        return SoundPrint(fromMs, fp, db, theme, mont, ad, feats)
    }

    /** Спектр для сети: 25 кадров в секунду, 48 полос 50…7600 Гц (шкала мел), дБ. */
    fun mel(pcm: ShortArray, n: Int, sec: Int): FloatArray {
        val w = 1024; val m = ThemeNet.MEL
        fun hz(v: Double) = 700 * (10.0.pow(v / 2595) - 1)
        fun ml(v: Double) = 2595 * log10(1 + v / 700)
        val p = DoubleArray(m + 2) { hz(ml(50.0) + (ml(7600.0) - ml(50.0)) * it / (m + 1)) }
        val lo = IntArray(m); val wt = Array(m) { i ->
            val a = FloatArray(w / 2 + 1) { k -> val f = k * RATE.toDouble() / w; max(0.0, min((f - p[i]) / (p[i + 1] - p[i]), (p[i + 2] - f) / (p[i + 2] - p[i + 1]))).toFloat() }
            if (a.sum() <= 0f) a[Math.rint(p[i + 1] * w / RATE).toInt()] = 1f
            val s = a.sum(); lo[i] = a.indexOfFirst { it > 0 }; val hi = a.indexOfLast { it > 0 }
            FloatArray(hi - lo[i] + 1) { a[lo[i] + it] / s }
        }
        val hann = FloatArray(w) { (0.5 - 0.5 * cos(2 * PI * it / w)).toFloat() }
        val fft = Fft(w); val re = FloatArray(w); val im = FloatArray(w); val out = FloatArray(sec * 25 * m)
        for (f in 0 until sec * 25) {
            val at = f * 640
            for (i in 0 until w) { re[i] = if (at + i < n) pcm[at + i] / 32768f * hann[i] else 0f; im[i] = 0f }
            fft.run(re, im)
            for (b in 0 until m) { var s = 0f; val q = wt[b]; for (k in q.indices) { val z = lo[b] + k; s += q[k] * (re[z] * re[z] + im[z] * im[z]) }; out[f * m + b] = 10 * log10(s + 1e-9f) }
        }
        return out
    }

    // ---------------- одинаковый звук в двух сериях ----------------

    /** Отрезки [a], которые слово в слово звучат и в [b]. Пусто — общего нет; null — это одна и та же серия. */
    fun common(a: SoundPrint, b: SoundPrint, minMs: Long = 8_000): List<Span>? {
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
        // поверх заставки заговорил диктор («озвучено студией…») — куски с тем же сдвигом по обе стороны это одна заставка
        val glued = ArrayList<Run>()
        for (r in runs) {
            val l = glued.lastOrNull()
            if (l != null && l.lag == r.lag && r.from - l.to < 200 && min(l.to - l.from, r.to - r.from) >= 32) glued[glued.size - 1] = Run(l.from, r.to, r.lag) else glued += r
        }
        // от длинных к коротким, без наложений в a; у каждого уточняем края
        val out = ArrayList<Span>(); val used = BooleanArray(n)
        for (r in glued.sortedByDescending { it.to - it.from }) {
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
            val len = (e - s) * HOP_MS
            if (len < minMs) continue
            if (len < 14_000) {   // короткое совпадение должно быть почти дословным
                var bits = 0; for (k in s..e) bits += if (okA[k] && okB[k + r.lag]) Integer.bitCount(a.fp[k] xor b.fp[k + r.lag]) else 16
                if (bits > (if (len < 8_000) 0.24f else 0.28f) * 32 * (e - s + 1)) continue
            }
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
        val med = groups.map { g -> Span(g.map { it.start }.sorted()[g.size / 2], g.map { it.end }.sorted()[g.size / 2], true, g.size) }
        val out = ArrayList<Span>()
        for (s in med) { val l = out.lastOrNull(); if (l != null && s.start - l.end < 4000) out[out.size - 1] = Span(l.start, max(l.end, s.end), true, max(l.times, s.times)) else out += s }
        return out.filter { it.end - it.start <= maxMs }
    }

    // ---------------- пересказ прошлых серий, анонс следующей ----------------

    /**
     * Нарезка из других серий: в [a] подряд идут короткие куски, которые звучат и в [from], но в разных местах.
     * [skip] — уже найденная заставка: у повторяющейся мелодии кусочки похожи друг на друга, там не ищем. Возвращает края нарезки.
     */
    fun clips(a: SoundPrint, from: List<SoundPrint>, skip: List<Span> = emptyList(), limitMs: Long = 240_000): Span? {
        val n = min(a.fp.size.toLong(), limitMs / HOP_MS).toInt(); val win = 36   // ≈2,3 с
        if (n < win) return null
        class Hit(val s: Int, val e: Int, val src: Int, val lag: Int)
        val hits = ArrayList<Hit>()
        val okA = BooleanArray(n) { f -> a.db[f] > QUIET && (a.fromMs + f * HOP_MS).let { t -> skip.none { t in it.start - 2000..it.end + 2000 } } &&
            a.theme.getOrElse((f * HOP_MS / 1000).toInt()) { 0 } < 60 }
        from.forEachIndexed { src, b ->
            val m = b.fp.size; val okB = BooleanArray(m) { b.db[it] > QUIET }
            for (lag in -(n - win)..(m - win)) {
                val lo = max(0, -lag); val hi = min(n, m - lag); var i = lo; var s = -1; var e = -1
                while (i + win <= hi) {
                    var bits = 0; var k = i; var c = 0
                    while (k < i + win) { bits += if (okA[k] && okB[k + lag]) Integer.bitCount(a.fp[k] xor b.fp[k + lag]) else 16; c++; k += 3 }
                    var hit = bits < 0.28f * 32 * c
                    if (hit) { bits = 0; for (q in i until i + win) bits += if (okA[q] && okB[q + lag]) Integer.bitCount(a.fp[q] xor b.fp[q + lag]) else 16; hit = bits < 0.25f * 32 * win }
                    if (hit) { if (s < 0) s = i; e = i + win } else if (s >= 0 && i > e) { hits += Hit(s, e, src, lag); s = -1 }
                    i += 9
                }
                if (s >= 0) hits += Hit(s, e, src, lag)
            }
        }
        // один и тот же кусок находится на соседних сдвигах — оставляем самый длинный
        val best = ArrayList<Hit>()
        for (x in hits.sortedByDescending { it.e - it.s }) if (best.none { min(it.e, x.e) - max(it.s, x.s) > (x.e - x.s) / 3 }) best += x
        best.removeAll { (it.e - it.s) * HOP_MS > 20_000 }   // длинное — это заставка или повтор сцены
        best.sortBy { it.s }
        // куски рядом (до 25 с) складываются в нарезку
        var out: Span? = null; var g = ArrayList<Hit>()
        fun close() {
            val places = ArrayList<Hit>(); for (x in g) if (places.none { it.src == x.src && kotlin.math.abs(it.lag - x.lag) < 24 }) places += x
            if (places.size >= 3) {
                val s = g.minOf { it.s }; val e = g.maxOf { it.e }; val heard = g.sumOf { it.e - it.s }
                if ((e - s) * HOP_MS >= 10_000 && heard > (e - s) * 0.35f) {
                    val x = Span(a.fromMs + s * HOP_MS, a.fromMs + e * HOP_MS, true); if (out.let { it == null || x.end - x.start > it.end - it.start }) out = x
                }
            }
            g = ArrayList()
        }
        for (x in best) { if (g.isNotEmpty() && x.s - g.maxOf { it.e } > 25_000 / HOP_MS) close(); g += x }
        close()
        return out
    }

    /** Нарезка по мнению сети. */
    fun guessMontage(p: SoundPrint, open: Boolean = false): Span? = guess(p.mont, 10, 150, open)?.let { (a, b) -> Span(p.fromMs + a * 1000L, p.fromMs + b * 1000L, false) }

    /** Последние кадры пересказа часто не из тех минут, что мы слышали: продлеваем конец (до 40 с), пока сеть ещё видит нарезку и не началась заставка. */
    fun stretch(p: SoundPrint, end: Long): Long {
        val at = ((end - p.fromMs) / 1000).toInt(); var t = at
        while (t + 5 <= p.mont.size && t < at + 40 && (t until t + 5).sumOf { p.mont[it].toInt() } >= 125 && (t until t + 5).sumOf { p.theme[it].toInt() } < 200) t++
        return if (t == at) end else p.fromMs + (t + 2) * 1000L
    }

    /** Средняя уверенность сети на отрезке, 0…100. */
    fun mean(p: SoundPrint, v: ByteArray, s: Span): Int {
        val a = ((s.start - p.fromMs) / 1000).toInt().coerceIn(0, v.size); val b = ((s.end - p.fromMs) / 1000).toInt().coerceIn(a, v.size)
        return if (b <= a) 0 else (a until b).sumOf { v[it].toInt() } / (b - a)
    }

    // ---------------- отмеченный звук ----------------

    private const val CUT = 234      // от отметки храним первые 30 с, через кадр

    /** Отпечаток отмеченного места для [find]: каждый второй кадр, 0 — тишина. null — этого места в записи нет. */
    fun cut(p: SoundPrint, start: Long, end: Long): IntArray? {
        val a = ((start - p.fromMs) / HOP_MS).toInt(); val b = ((end - p.fromMs) / HOP_MS).toInt()
        if (a < 0 || b > p.fp.size || b - a < 2) return null
        return IntArray(min(CUT, (b - a) / 2)) { val k = a + it * 2; if (p.db[k] > QUIET) p.fp[k] else 0 }
    }

    /** Все места в [a], где звучит отмеченный кусок [m], длиной [lenMs]. Края отметки ставили рукой, поэтому сверяем середину. */
    fun find(a: SoundPrint, m: IntArray, lenMs: Long): List<Span> {
        val edge = m.size / 10; val idx = (edge until m.size - edge).filter { m[it] != 0 }.toIntArray()
        if (idx.size < 20) return emptyList()
        val n = a.fp.size; val lim = (if (idx.size < 60) 0.27f else 0.31f) * 32 * idx.size
        class Hit(val lag: Int, val bits: Int)
        val hits = ArrayList<Hit>()
        for (lag in -2 * idx.first()..n - 1 - 2 * idx.last()) {
            var bits = 0; var c = 0; var k = 0
            while (k < idx.size) { val f = lag + 2 * idx[k]; bits += if (a.db[f] > QUIET) Integer.bitCount(a.fp[f] xor m[idx[k]]) else 16; c++; k += 5 }
            if (bits > 0.4f * 32 * c) continue
            bits = 0; for (q in idx) { val f = lag + 2 * q; bits += if (a.db[f] > QUIET) Integer.bitCount(a.fp[f] xor m[q]) else 16 }
            if (bits < lim) hits += Hit(lag, bits)
        }
        val out = ArrayList<Hit>()
        for (x in hits.sortedBy { it.bits }) if (out.none { kotlin.math.abs(it.lag - x.lag) * HOP_MS < lenMs }) out += x
        return out.map { val s = max(0L, a.fromMs + it.lag * HOP_MS); Span(s, s + lenMs, true) }.sortedBy { it.start }
    }

    /** Рекламные вставки по мнению сети: их может быть несколько. Провал до 4 с внутри — та же вставка. */
    fun guessAds(p: SoundPrint): List<Span> {
        val out = ArrayList<Span>(); val n = p.ad.size; var i = 0
        while (i < n) {
            if (p.ad[i] < 50) { i++; continue }
            var b = i + 1; var j = i + 1
            while (j < n && j - b < 4) { if (p.ad[j] >= 50) b = j + 1; j++ }
            if (b - i in 6..200 && (i until b).sumOf { p.ad[it].toInt() } / (b - i) >= ADS) out += Span(p.fromMs + i * 1000L, p.fromMs + b * 1000L, false)
            i = j
        }
        return out
    }
    private const val ADS = 70

    // ---------------- догадка по одной серии ----------------

    /** Заставка, если сравнить ещё не с чем: самый убедительный отрезок по мнению сети. [open] — запись обрывается, край не настоящий. */
    fun guessIntro(p: SoundPrint, open: Boolean = false): Span? = guess(p.theme, 6, 170, open)?.let { (a, b) -> Span(p.fromMs + a * 1000L, p.fromMs + b * 1000L, false) }

    /** Титры по мнению сети; дошли почти до конца записи — значит, до конца серии. */
    fun guessOutro(p: SoundPrint): Span? = guess(p.theme, 12, 280, false)?.let { (a, b) ->
        Span(p.fromMs + a * 1000L, if (b >= p.theme.size - 6) p.fromMs + p.lenMs else p.fromMs + b * 1000L, false) }

    /** Отрезок с наибольшей суммой уверенности; короткие провалы внутри (голос поверх музыки) прощаются. */
    fun guess(v: ByteArray, lo: Int, hi: Int, open: Boolean): Pair<Int, Int>? {
        val n = v.size
        val s = FloatArray(n) { val q = v[it] / 100f; ln((q + 1e-4f) / (1 - q + 1e-4f)).coerceIn(-3f, 4f) + 0.7f }
        var best = 0f; var a = 0; var b = 0; var c = 0f; var st = 0
        for (i in 0 until n) { if (c <= 0) { c = 0f; st = i }; c += s[i]; if (c > best) { best = c; a = st; b = i + 1 } }
        if (b - a !in lo..hi || (open && b > n - 6)) return null
        val sure = (a until b).sumOf { v[it].toInt() } / (b - a)
        return if (sure >= GUESS) a to b else null
    }
    private const val GUESS = 30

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
