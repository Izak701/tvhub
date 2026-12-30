package com.kino.app.player

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Обучение во время просмотра. Сеть из приложения не меняется; здесь — поправка к её последнему слою, своя на каждом устройстве.
 * Примеры дают сами серии: звук, общий для двух серий, — точно заставка; место, на которое сеть подумала зря, — точно нет.
 * Плюс нажатия зрителя: «Пропустить» и «Это не заставка».
 * Поправка включается, только если на сериалах, которых она не видела, с ней выходит лучше, чем без неё, и сильно сдвинуть ответ не может.
 */
class SoundSchool(private val file: File, private val net: Long) {
    /** Урок одной серии: секунды (признаки сети), правильные ответы и что сеть ответила сама. */
    private class Lesson(val key: String, val series: String, val x: Array<FloatArray>, val y: BooleanArray, val base: FloatArray)
    private val book = ArrayList<Lesson>()
    @Volatile private var fix: FloatArray? = null
    val lessons: Int get() = book.size
    val active: Boolean get() = fix != null

    init {
        runCatching { DataInputStream(file.inputStream().buffered()).use { i ->
            require(i.readInt() == VER && i.readLong() == net)
            repeat(i.readInt().also { require(it in 0..MAX) }) {
                val k = i.readUTF(); val s = i.readUTF(); val n = i.readInt(); require(n in 1..PER * 2)
                val sc = i.readFloat(); val b = ByteArray(n * DIM); i.readFully(b)
                val y = BooleanArray(n) { i.readBoolean() }; val o = FloatArray(n) { i.readFloat() }
                book += Lesson(k, s, unpack(b, sc), y, o)
            }
            if (i.readBoolean()) fix = FloatArray(DIM + 1) { i.readFloat() }.takeIf { f -> f.all { it.isFinite() } }
        } }.onFailure { book.clear(); fix = null }
    }

    /** Поправка к ответу сети в одной секунде: [x] — признаки с места [at]. */
    fun shift(x: FloatArray, at: Int): Float { val f = fix ?: return 0f; return dot(f, x, at) }

    /**
     * Урок по серии. [f] — признаки всех секунд, [theme] — ответы сети; [yes] — секунды заставки, [no] — где её точно нет.
     * Серия, которую уже проходили, заменяется: позже ответ точнее.
     */
    @Synchronized fun learn(key: String, series: String, f: Feats, yes: List<IntRange>, no: List<IntRange>) {
        fun pick(l: List<IntRange>, hard: Boolean): List<Int> {
            val all = l.flatten().filter { it in 0 until f.sec }.distinct()
            // среди «нет» важнее всего места, где сеть была близка к ошибке
            val top = if (hard) all.sortedByDescending { f.base[it] }.take(PER / 2) else emptyList()
            val rest = all - top.toSet(); val need = PER - top.size
            return top + if (rest.size <= need) rest else List(need) { rest[(it.toLong() * rest.size / need).toInt()] }
        }
        val a = pick(yes, false); val b = pick(no, true); if (a.isEmpty() && b.isEmpty()) return
        val t = a + b
        book.removeAll { it.key == key }
        book += Lesson(key, series, Array(t.size) { f.row(t[it]) }, BooleanArray(t.size) { it < a.size }, FloatArray(t.size) { f.base[t[it]] })
        // один сериал не должен вытеснить остальные
        while (book.count { it.series == series } > 8) book.remove(book.first { it.series == series })
        while (book.size > MAX) book.removeAt(0)
        fix = study()
        save()
    }

    /** Поправка по всем урокам — или null, если на незнакомых сериалах она не помогает. */
    private fun study(): FloatArray? {
        val names = book.map { it.series }.distinct(); if (names.size < 3) return null
        val folds = minOf(names.size, 5); var with = 0.0; var without = 0.0
        for (k in 0 until folds) {
            val test = names.filterIndexed { i, _ -> i % folds == k }.toSet()
            val f = fit(book.filter { it.series !in test })
            for (l in book) if (l.series in test) { with += loss(l, f); without += loss(l, null) }
        }
        return if (with < without * 0.97) fit(book) else null
    }

    private fun loss(l: Lesson, f: FloatArray?): Double {
        var s = 0.0; val w = weights(l)
        for (i in l.y.indices) { val z = l.base[i] + if (f == null) 0f else dot(f, l.x[i], 0); val p = 1 / (1 + exp(-z.toDouble())); s -= w[i] * ln((if (l.y[i]) p else 1 - p) + 1e-6) }
        return s
    }

    /** «Да» и «нет» внутри урока весят поровну. */
    private fun weights(l: Lesson): FloatArray { val a = l.y.count { it }; val b = l.y.size - a; val h = if (a > 0 && b > 0) 0.5f else 0.35f
        return FloatArray(l.y.size) { h / (if (l.y[it]) a else b) } }

    private fun fit(ls: List<Lesson>): FloatArray {
        val sc = FloatArray(DIM); var n = 0
        for (l in ls) for (x in l.x) { n++; for (k in 0 until DIM) sc[k] += x[k] * x[k] }
        for (k in 0 until DIM) sc[k] = 1f / (sqrt(sc[k] / maxOf(1, n)) + 0.05f)
        val per = ls.groupingBy { it.series }.eachCount(); val ws = ls.map { l -> weights(l).also { w -> for (i in w.indices) w[i] = w[i] / sqrt(per[l.series]!!.toFloat()) } }
        val total = ws.sumOf { it.sum().toDouble() }.toFloat().coerceAtLeast(1e-6f)
        val v = FloatArray(DIM + 1); val m = FloatArray(DIM + 1)   // в масштабе признаков
        val pull = 0.02f + 0.3f / total                              // мало уроков — держимся ближе к исходной сети
        repeat(250) {
            val g = FloatArray(DIM + 1)
            ls.forEachIndexed { j, l -> for (i in l.y.indices) {
                val x = l.x[i]; var z = v[DIM]; for (k in 0 until DIM) z += v[k] * x[k] * sc[k]
                val e = (1f / (1f + exp(-(l.base[i] + z.coerceIn(-LIM, LIM)))) - if (l.y[i]) 1f else 0f) * ws[j][i] / total
                for (k in 0 until DIM) g[k] += e * x[k] * sc[k]; g[DIM] += e
            } }
            for (k in 0..DIM) { m[k] = 0.9f * m[k] + g[k] + pull * v[k]; v[k] -= 0.05f * m[k] }
        }
        return FloatArray(DIM + 1) { if (it < DIM) v[it] * sc[it] else v[it] }
    }

    private fun dot(f: FloatArray, x: FloatArray, at: Int): Float { var z = f[DIM]; for (k in 0 until DIM) z += f[k] * x[at + k]; return z.coerceIn(-LIM, LIM) }

    private fun save() = runCatching {
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { o ->
            o.writeInt(VER); o.writeLong(net); o.writeInt(book.size)
            for (l in book) { o.writeUTF(l.key); o.writeUTF(l.series); o.writeInt(l.x.size)
                val sc = scale(l.x); o.writeFloat(sc); o.write(ByteArray(l.x.size * DIM) { pack(l.x[it / DIM][it % DIM], sc) })
                l.y.forEach { o.writeBoolean(it) }; l.base.forEach { o.writeFloat(it) } }
            val f = fix; o.writeBoolean(f != null); f?.forEach { o.writeFloat(it) }
        }
        tmp.renameTo(file)
    }

    /** Что сеть «видела» в каждой секунде: [DIM] признаков и её собственный ответ (логит). Хранится по байту на признак. */
    class Feats(val sec: Int, private val b: ByteArray, private val sc: Float, val base: FloatArray) {
        fun row(t: Int) = FloatArray(DIM) { unpack1(b[t * DIM + it], sc) }
        fun write(o: DataOutputStream) { o.writeInt(sec); o.writeFloat(sc); o.write(b); base.forEach { o.writeFloat(it) } }
        companion object {
            fun of(x: FloatArray, base: FloatArray): Feats { var m = 1e-3f; for (v in x) if (v > m) m = v; return Feats(base.size, ByteArray(x.size) { pack(x[it], m) }, m, base) }
            fun read(i: DataInputStream): Feats { val n = i.readInt(); require(n in 1..2000); val sc = i.readFloat(); val b = ByteArray(n * DIM); i.readFully(b); return Feats(n, b, sc, FloatArray(n) { i.readFloat() }) }
        }
    }

    companion object {
        const val DIM = 82
        private const val VER = 1; private const val MAX = 120; private const val PER = 40
        private const val LIM = 3f   // дальше этого поправка ответ не сдвинет
        // признаки неотрицательные, большинство мелкие: корень бережёт мелочь
        private fun pack(v: Float, sc: Float) = (sqrt((v / sc).coerceIn(0f, 1f)) * 255f + 0.5f).toInt().toByte()
        private fun unpack1(b: Byte, sc: Float): Float { val q = (b.toInt() and 255) / 255f; return q * q * sc }
        private fun scale(x: Array<FloatArray>): Float { var m = 1e-3f; for (r in x) for (v in r) if (v > m) m = v; return m }
        private fun unpack(b: ByteArray, sc: Float) = Array(b.size / DIM) { r -> FloatArray(DIM) { unpack1(b[r * DIM + it], sc) } }
    }
}
