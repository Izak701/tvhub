package com.kino.app.ht

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Домашний кинотеатр: общий протокол и настройки.
 *
 * Источник (ТВ с Kino) слушает UDP 47830, колонки — UDP 47831. Все числа little-endian.
 *  HTD?                         источник ищет колонки (широковещательно)
 *  HTD! json{id,name,kind}      колонка отвечает
 *  HTP? t1(8)                   колонка/телефон сверяет часы
 *  HTP! t1(8) t2(8)             ответ источника: t2 — его время, мкс
 *  HTA1 seq(4) at(8) n(2) pcm   звук: n отсчётов 48 кГц моно int16, играть в момент at (часы источника)
 *  HTS?  →  HTS! json           телефон спрашивает список колонок
 *  HTT? id  →  HTT! at(8) id    телефон просит тестовый свип на колонке, источник говорит когда
 *  HTK! json  →  HTK+           телефон присылает итоги калибровки
 *  HTC! 0/1                     режим калибровки (тишина, кроме свипов)
 */
/** Домашний кинотеатр работает с Android 6 (вход в раздел закрыт на более старых). */
@android.annotation.TargetApi(23)
object Ht {
    const val SRC_PORT = 47830
    const val SPK_PORT = 47831
    const val FRAME = 480 // 10 мс

    fun now() = System.nanoTime() / 1000

    val ROLES = listOf(
        "FL" to "Фронт левая", "FR" to "Фронт правая", "C" to "Центр", "SL" to "Тыл левая", "SR" to "Тыл правая",
        "SB" to "Тыл (одна)", "SUB" to "Сабвуфер", "M" to "Моно (всё)"
    )
    fun roleName(r: String) = ROLES.firstOrNull { it.first == r }?.second ?: r

    private fun p(c: Context) = c.getSharedPreferences("ht", Context.MODE_PRIVATE)

    /** Настройки одной колонки. */
    class Spk(
        val id: String,
        var name: String,
        var role: String = "M",
        var gainDb: Float = 0f,     // ручная громкость
        var delayMs: Float = 0f,    // ручная задержка
        var calGainDb: Float = 0f,  // из калибровки
        var calDelayMs: Float = 0f,
        var eq: FloatArray = FloatArray(Dsp.BANDS.size),
        var muted: Boolean = false,
        var x: Double = Double.NaN, // место в комнате, м (0,0 — зритель, +y — к экрану)
        var y: Double = Double.NaN
    ) {
        fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("role", role).put("g", gainDb.toDouble())
            .put("d", delayMs.toDouble()).put("cg", calGainDb.toDouble()).put("cd", calDelayMs.toDouble())
            .put("eq", JSONArray(eq.map { it.toDouble() })).put("m", muted)
            .apply { if (!x.isNaN()) put("x", x).put("y", y) }

        companion object {
            fun of(o: JSONObject) = Spk(
                o.getString("id"), o.optString("name"), o.optString("role", "M"), o.optDouble("g", 0.0).toFloat(),
                o.optDouble("d", 0.0).toFloat(), o.optDouble("cg", 0.0).toFloat(), o.optDouble("cd", 0.0).toFloat(),
                o.optJSONArray("eq")?.let { a -> FloatArray(Dsp.BANDS.size) { a.optDouble(it, 0.0).toFloat() } } ?: FloatArray(Dsp.BANDS.size),
                o.optBoolean("m"), o.optDouble("x", Double.NaN), o.optDouble("y", Double.NaN)
            )
        }
    }

    fun load(c: Context, id: String): Spk? = p(c).getString("spk_$id", null)?.let { runCatching { Spk.of(JSONObject(it)) }.getOrNull() }
    fun save(c: Context, s: Spk) { p(c).edit().putString("spk_${s.id}", s.json().toString()).putLong("ver", System.currentTimeMillis()).apply() }
    fun forget(c: Context, id: String) { p(c).edit().remove("spk_$id").putLong("ver", System.currentTimeMillis()).apply() }
    fun version(c: Context) = p(c).getLong("ver", 0)
    fun all(c: Context): List<Spk> = p(c).all.filterKeys { it.startsWith("spk_") }.values.mapNotNull { v ->
        runCatching { Spk.of(JSONObject(v as String)) }.getOrNull()
    }.sortedBy { ROLES.indexOfFirst { r -> r.first == it.role } }

    /** Буфер Wi‑Fi: на сколько звук на колонках позже, чем снят с ТВ (мс). */
    fun latencyMs(c: Context) = p(c).getInt("lat", 150)
    fun setLatency(c: Context, ms: Int) = p(c).edit().putInt("lat", ms).apply()
    /** Ручной сдвиг звука относительно картинки (мс). */
    fun lipMs(c: Context) = p(c).getInt("lip", 0)
    fun setLip(c: Context, ms: Int) = p(c).edit().putInt("lip", ms).apply()
    fun night(c: Context) = p(c).getBoolean("night", false)
    fun setNight(c: Context, v: Boolean) = p(c).edit().putBoolean("night", v).putLong("ver", System.currentTimeMillis()).apply()
    fun dialog(c: Context) = p(c).getBoolean("dialog", false)
    fun setDialog(c: Context, v: Boolean) = p(c).edit().putBoolean("dialog", v).putLong("ver", System.currentTimeMillis()).apply()
    fun rt60(c: Context) = p(c).getFloat("rt60", 0f)
    fun setRt60(c: Context, v: Float) = p(c).edit().putFloat("rt60", v).apply()
    fun room(c: Context) = p(c).getFloat("room_w", 0f) to p(c).getFloat("room_l", 0f)
    fun setRoom(c: Context, w: Float, l: Float) = p(c).edit().putFloat("room_w", w).putFloat("room_l", l).apply()

    /** Насколько раньше плеер Kino должен выдавать звук, чтобы с колонок он совпал с картинкой (мкс). */
    fun lipSyncUs(c: Context): Long {
        val maxCal = all(c).filter { !it.muted }.maxOfOrNull { it.calDelayMs + it.delayMs } ?: 0f
        return ((latencyMs(c) + maxCal + 30 + lipMs(c)) * 1000).toLong()  // 30 мс — запись звука системой
    }

    // ---------------- сеть ----------------

    fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    fun wrap(b: ByteArray, len: Int) = ByteBuffer.wrap(b, 0, len).order(ByteOrder.LITTLE_ENDIAN)
    fun tag(b: ByteArray, len: Int) = if (len >= 4) String(b, 0, 4, Charsets.US_ASCII) else ""

    fun send(s: DatagramSocket, to: InetAddress, port: Int, data: ByteArray) {
        runCatching { s.send(DatagramPacket(data, data.size, to, port)) }
    }

    fun broadcast(s: DatagramSocket, port: Int, data: ByteArray) {
        runCatching { s.broadcast = true; s.send(DatagramPacket(data, data.size, InetAddress.getByName("255.255.255.255"), port)) }
    }

    fun msg(tag: String, json: JSONObject) = (tag + json.toString()).toByteArray(Charsets.UTF_8)
    fun json(b: ByteArray, len: Int) = runCatching { JSONObject(String(b, 4, len - 4, Charsets.UTF_8)) }.getOrNull()

    /** Сверка часов с источником: лучший из замеров (по самому быстрому ответу). */
    class Clock {
        private val samples = ArrayDeque<Pair<Long, Long>>() // rtt, offset
        @Volatile var offset = 0L; private set   // время источника − наше
        @Volatile var synced = false; private set

        fun ping(): ByteArray = le(12).put("HTP?".toByteArray()).putLong(now()).array()

        fun onPong(b: ByteArray, len: Int) {
            if (len < 20) return
            val bb = wrap(b, len); bb.position(4)
            val t1 = bb.long; val t2 = bb.long; val t3 = now()
            val rtt = t3 - t1
            if (rtt < 0 || rtt > 500_000) return
            synchronized(samples) {
                samples.addLast(rtt to t2 - (t1 + t3) / 2)
                while (samples.size > 16) samples.removeFirst()
                offset = samples.minByOrNull { it.first }!!.second
            }
            synced = true
        }

        fun reset() = synchronized(samples) { samples.clear(); synced = false }
    }
}
