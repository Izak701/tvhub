package com.kino.app.player

import android.content.Context
import android.util.Base64
import java.io.File
import java.nio.ByteBuffer
import org.json.JSONArray
import org.json.JSONObject

/**
 * Отметки зрителя «здесь реклама / заставка / титры» — свой SponsorBlock для сайтов и своих файлов.
 * Вместе с местом хранится отпечаток звука, поэтому отмеченное один раз узнаётся в любой серии любого сериала ([SoundBrain.find]).
 * Отметки расходятся по устройствам вместе с историей (Sync, Cloud). Сам звук не хранится и никуда не уходит.
 * [M.auto] — реклама, которую услышала нейросеть: если тот же звук есть в другом сериале, догадка подтвердилась. Только на этом устройстве.
 */
object Marks {
    class M(val id: String, val cat: String, val series: String, val ep: String, val start: Long, val end: Long, val t: Long,
            val fp: IntArray? = null, val gone: Boolean = false, val auto: Boolean = false)

    private const val MAX = 300; private const val AUTO = 80
    private var list: ArrayList<M>? = null

    @Synchronized private fun get(c: Context): ArrayList<M> = list ?: ArrayList<M>().also { l ->
        runCatching { val a = JSONArray(file(c).readText()); for (i in 0 until a.length()) from(a.getJSONObject(i))?.let { l += it } }
        list = l
    }
    private fun file(c: Context) = File(c.filesDir, "marks.json")

    /** Действующие отметки; [auto] — вместе с догадками нейросети. */
    @Synchronized fun all(c: Context, auto: Boolean = false): List<M> = get(c).filter { !it.gone && (auto || !it.auto) }

    @Synchronized fun put(c: Context, m: M) {
        val l = get(c); l.removeAll { it.id == m.id }; l += m
        if (m.auto) { val a = l.filter { it.auto }; if (a.size > AUTO) l -= a.sortedBy { it.t }.take(a.size - AUTO).toSet() }
        tidy(l); save(c)
    }

    /** Удалить: от своей отметки остаётся след, чтобы она не вернулась с другого устройства. */
    @Synchronized fun remove(c: Context, id: String) {
        val l = get(c); val m = l.firstOrNull { it.id == id } ?: return
        l -= m; if (!m.auto) l += M(m.id, m.cat, m.series, m.ep, m.start, m.end, System.currentTimeMillis(), null, true)
        save(c)
    }

    /** Для других устройств. Порядок постоянный: иначе копия в облаке считалась бы изменившейся. */
    @Synchronized fun json(c: Context): JSONArray = JSONArray().also { a -> get(c).filter { !it.auto }.sortedBy { it.id }.forEach { a.put(to(it)) } }

    @Synchronized fun merge(c: Context, o: JSONArray?): Boolean {
        if (o == null) return false
        val l = get(c); var changed = false
        for (i in 0 until o.length()) {
            val m = o.optJSONObject(i)?.let { from(it) } ?: continue
            val cur = l.firstOrNull { it.id == m.id }
            if (cur != null && cur.t >= m.t) continue
            if (cur != null) l -= cur
            l += m; changed = true
        }
        if (changed) { tidy(l); save(c) }
        return changed
    }

    private fun tidy(l: ArrayList<M>) {
        val old = System.currentTimeMillis() - 120 * 86_400_000L
        l.removeAll { it.gone && it.t < old }
        val own = l.filter { !it.auto }; if (own.size > MAX) l -= own.sortedBy { it.t }.take(own.size - MAX).toSet()
    }

    private fun save(c: Context) { runCatching {
        val tmp = File(c.filesDir, "marks.tmp"); tmp.writeText(JSONArray().also { a -> get(c).forEach { a.put(to(it)) } }.toString()); tmp.renameTo(file(c)) } }

    private fun to(m: M) = JSONObject().put("id", m.id).put("c", m.cat).put("s", m.series).put("e", m.ep).put("a", m.start).put("b", m.end).put("t", m.t).apply {
        if (m.gone) put("x", true); if (m.auto) put("auto", true)
        m.fp?.let { f -> put("f", Base64.encodeToString(ByteBuffer.allocate(f.size * 4).apply { asIntBuffer().put(f) }.array(), Base64.NO_WRAP)) }
    }
    private fun from(o: JSONObject): M? = runCatching {
        val fp = o.optString("f").takeIf { it.isNotEmpty() }?.let { s -> val b = ByteBuffer.wrap(Base64.decode(s, Base64.NO_WRAP)).asIntBuffer(); IntArray(b.remaining()).also { b.get(it) } }
        M(o.getString("id"), o.getString("c"), o.optString("s"), o.optString("e"), o.getLong("a"), o.getLong("b"), o.optLong("t"), fp, o.optBoolean("x"), o.optBoolean("auto"))
            .takeIf { it.end - it.start in 1_000..900_000 }
    }.getOrNull()
}
