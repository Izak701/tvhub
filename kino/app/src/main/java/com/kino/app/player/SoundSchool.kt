package com.kino.app.player

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Обучение во время просмотра. Сеть из приложения не меняется; здесь — поправка к её последнему слою, своя на каждом устройстве.
 * Примеры дают сами серии: звук, общий для двух серий, — точно заставка; место, на которое сеть подумала зря, — точно нет.
 * Плюс нажатия зрителя: «Пропустить» и «Это не заставка».
 * Поправка включается, только если на сериалах, которых она не видела, с ней находится больше заставок; сильно сдвинуть ответ не может.
 */
class SoundSchool(private val file: File, private val net: Long, /** учимся узнавать рекламу, а не заставки */ private val forAds: Boolean = false) {
    private val Feats.own get() = if (forAds) ad else base
    /** Урок одной серии: признаки всех секунд и ответы [y]: 1 — заставка, 0 — нет, 2 — неизвестно. [full] — известно про всю запись. */
    private class Lesson(val key: String, val series: String, val f: Feats, val y: ByteArray, val full: Boolean) { val x by lazy { Array(f.sec) { f.row(it) } } }
    private val book = ArrayList<Lesson>()
    @Volatile private var fix: FloatArray? = null
    val lessons: Int get() = book.size
    val active: Boolean get() = fix != null

    init {
        runCatching { DataInputStream(file.inputStream().buffered()).use { i ->
            require(i.readInt() == VER && i.readLong() == net)
            repeat(i.readInt().also { require(it in 0..MAX) }) {
                val k = i.readUTF(); val s = i.readUTF(); val full = i.readBoolean(); val f = Feats.read(i); val y = ByteArray(f.sec); i.readFully(y)
                book += Lesson(k, s, f, y, full)
            }
            if (i.readBoolean()) fix = FloatArray(DIM + 1) { i.readFloat() }.takeIf { f -> f.all { it.isFinite() } }
        } }.onFailure { book.clear(); fix = null }
    }

    /** Поправка к ответу сети в одной секунде: [x] — признаки с места [at]. */
    fun shift(x: FloatArray, at: Int): Float { val f = fix ?: return 0f; return dot(f, x, at) }

    /**
     * Урок по серии: [yes] — секунды заставки, [no] — где её точно нет, остальное неизвестно.
     * Серия, которую уже проходили, заменяется: позже ответ точнее.
     */
    @Synchronized fun learn(key: String, series: String, f: Feats, yes: List<IntRange>, no: List<IntRange>, full: Boolean = true) {
        val y = ByteArray(f.sec) { 2 }
        for (r in no) for (t in r) if (t in y.indices) y[t] = 0
        for (r in yes) for (t in r) if (t in y.indices) y[t] = 1
        if (y.all { it == 2.toByte() }) return
        book.removeAll { it.key == key }
        book += Lesson(key, series, f, y, full)
        // один сериал не должен вытеснить остальные
        while (book.count { it.series == series } > 5) book.remove(book.first { it.series == series })
        while (book.size > MAX) book.removeAt(0)
        fix = study()
        save()
    }

    /**
     * Поправка по всем урокам — или null. Экзамен честный: каждый сериал проверяется поправкой, которая его не видела,
     * и считаются не секунды, а найденные заставки. Нет уверенной прибавки — остаётся исходная сеть.
     */
    private fun study(): FloatArray? {
        val test = book.filter { it.full }.groupBy { it.series }; val names = test.keys.toList(); if (names.size < 8) return null
        fun mark(one: (String) -> FloatArray?) = names.map { n -> val f = one(n); test[n]!!.sumOf { score(it, f) } / test[n]!!.size }
        val base = mark { null }; val folds = 5; var best: FloatArray? = null; var top = 0.0
        for (simple in listOf(true, false)) {   // сначала осторожный вариант: только порог
            if (!simple && names.size < 12) break
            val part = List(folds) { k -> val out = names.filterIndexed { i, _ -> i % folds == k }.toSet(); fit(book.filter { it.series !in out }, simple) }
            val d = mark { part[names.indexOf(it) % folds] }.zip(base) { a, b -> a - b }; val g = d.sum()
            // случайная удача на нескольких сериалах не считается: прибавка должна быть заметно больше разброса
            if (g >= 1.5 && g > 1.7 * sqrt(d.sumOf { it * it }) && g > top) { top = g + 0.5; best = fit(book, simple) }
        }
        return best
    }

    /** Насколько найденный отрезок совпал с настоящим, 0…1; заставки нет — 1, если ничего и не нашлось. */
    private fun score(l: Lesson, f: FloatArray?): Double {
        val v = ByteArray(l.f.sec) { (100f / (1f + exp(-l.f.own[it] - if (f == null) 0f else dot(f, l.x[it], 0)))).toInt().toByte() }
        val g = SoundBrain.guess(v, if (forAds) 6 else 12, if (forAds) 180 else 280, false); val has = l.y.any { it == 1.toByte() }
        if (g == null) return if (has) 0.0 else 1.0
        if (!has) return 0.0
        val a = l.y.indexOfFirst { it == 1.toByte() }; val b = l.y.indexOfLast { it == 1.toByte() } + 1
        val iou = maxOf(0, minOf(b, g.second) - maxOf(a, g.first)).toDouble() / (maxOf(b, g.second) - minOf(a, g.first))
        return ((iou - 0.5) * 2).coerceIn(0.0, 1.0)
    }

    private fun fit(ls: List<Lesson>, simple: Boolean): FloatArray {
        val sc = FloatArray(DIM); var n = 0
        for (l in ls) for (t in 0 until l.f.sec step 4) { n++; for (k in 0 until DIM) sc[k] += l.x[t][k] * l.x[t][k] }
        for (k in 0 until DIM) sc[k] = 1f / (sqrt(sc[k] / maxOf(1, n)) + 0.05f)
        val per = ls.groupingBy { it.series }.eachCount()
        val at = ls.map { l -> l.y.indices.filter { l.y[it] != 2.toByte() && (l.y[it] == 1.toByte() || it % 3 == 0 || l.f.own[it] > -2) } }   // из «нет» берём треть и всё сомнительное
        val v = FloatArray(DIM + 1); val m = FloatArray(DIM + 1); val total = per.size.toFloat()
        val pull = 0.05f + 1.0f / total                              // мало сериалов — держимся ближе к исходной сети
        repeat(120) {
            val g = FloatArray(DIM + 1)
            ls.forEachIndexed { j, l -> val w = 1f / (per[l.series]!! * maxOf(1, at[j].size) * total); for (t in at[j]) {
                val x = l.x[t]; var z = v[DIM]; if (!simple) for (k in 0 until DIM) z += v[k] * x[k] * sc[k]
                val e = (1f / (1f + exp(-(l.f.own[t] + z.coerceIn(-LIM, LIM)))) - l.y[t]) * w
                if (!simple) for (k in 0 until DIM) g[k] += e * x[k] * sc[k]; g[DIM] += e
            } }
            for (k in 0..DIM) { m[k] = 0.9f * m[k] + g[k] + (if (k == DIM) 0.02f else pull) * v[k] * 0.3f; v[k] -= 0.15f * m[k] }
        }
        return FloatArray(DIM + 1) { if (it < DIM) v[it] * sc[it] else v[it] }
    }

    private fun dot(f: FloatArray, x: FloatArray, at: Int): Float { var z = f[DIM]; for (k in 0 until DIM) z += f[k] * x[at + k]; return z.coerceIn(-LIM, LIM) }

    private fun save() = runCatching {
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { o ->
            o.writeInt(VER); o.writeLong(net); o.writeInt(book.size)
            for (l in book) { o.writeUTF(l.key); o.writeUTF(l.series); o.writeBoolean(l.full); l.f.write(o); o.write(l.y) }
            val f = fix; o.writeBoolean(f != null); f?.forEach { o.writeFloat(it) }
        }
        tmp.renameTo(file)
    }

    /** Что сеть «видела» в каждой секунде: [DIM] признаков и её собственный ответ (логит) про заставку и про рекламу. Хранится по байту на признак. */
    class Feats(val sec: Int, private val b: ByteArray, private val sc: Float, val base: FloatArray, val ad: FloatArray) {
        fun row(t: Int) = FloatArray(DIM) { unpack1(b[t * DIM + it], sc) }
        fun write(o: DataOutputStream) { o.writeInt(sec); o.writeFloat(sc); o.write(b); base.forEach { o.writeFloat(it) }; ad.forEach { o.writeFloat(it) } }
        companion object {
            fun of(x: FloatArray, base: FloatArray, ad: FloatArray): Feats { var m = 1e-3f; for (v in x) if (v > m) m = v; return Feats(base.size, ByteArray(x.size) { pack(x[it], m) }, m, base, ad) }
            fun read(i: DataInputStream): Feats { val n = i.readInt(); require(n in 1..2000); val sc = i.readFloat(); val b = ByteArray(n * DIM); i.readFully(b); return Feats(n, b, sc, FloatArray(n) { i.readFloat() }, FloatArray(n) { i.readFloat() }) }
        }
    }

    companion object {
        const val DIM = 82
        private const val VER = 2; private const val MAX = 60
        private const val LIM = 3f   // дальше этого поправка ответ не сдвинет
        // признаки неотрицательные, большинство мелкие: корень бережёт мелочь
        private fun pack(v: Float, sc: Float) = (sqrt((v / sc).coerceIn(0f, 1f)) * 255f + 0.5f).toInt().toByte()
        private fun unpack1(b: Byte, sc: Float): Float { val q = (b.toInt() and 255) / 255f; return q * q * sc }
    }
}
