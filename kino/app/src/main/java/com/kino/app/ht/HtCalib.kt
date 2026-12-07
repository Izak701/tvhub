package com.kino.app.ht

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Калибровка с телефона: телефон — измерительный микрофон на месте зрителя.
 * Каждая колонка по очереди играет свип, телефон слушает и узнаёт задержку, громкость, АЧХ и гулкость комнаты.
 * Замер в 4 точках (место, 50 см влево, вправо, вперёд) дополнительно даёт план: где стоят колонки.
 */
/** Домашний кинотеатр работает с Android 6 (вход в раздел закрыт на более старых). */
@android.annotation.TargetApi(23)
class HtCalib(private val ctx: Context, private val ui: Ui) {

    interface Ui {
        fun step(text: String)
        /** Попросить пользователя переставить телефон: ok() — замерить, skip() — закончить без плана. */
        fun move(text: String, ok: () -> Unit, skip: () -> Unit)
        fun done(report: String)
        fun fail(text: String)
    }

    class Speaker(val id: String, val name: String, val role: String)

    @Volatile private var cancelled = false
    private var sock: DatagramSocket? = null
    private var src: InetAddress? = null
    private val clock = Ht.Clock()
    private var speakers = listOf<Speaker>()

    // запись
    private var rec: AudioRecord? = null
    private val ring = ShortArray(Dsp.FS * 8)
    @Volatile private var total = 0L          // сколько отсчётов записано всего
    @Volatile private var tsFrame = -1L       // привязка отсчёта ко времени
    @Volatile private var tsTime = 0L

    // итоги: id → [точка] → (задержка с, Hit)
    private val hits = HashMap<String, Array<Pair<Double, Dsp.Hit>?>>()

    fun cancel() { cancelled = true }

    fun run() = Thread {
        try {
            work()
        } catch (e: Throwable) {
            if (!cancelled) ui.fail(e.message ?: e.javaClass.simpleName)
        } finally {
            src?.let { s -> sock?.let { Ht.send(it, s, Ht.SRC_PORT, byteArrayOf('H'.code.toByte(), 'T'.code.toByte(), 'C'.code.toByte(), '!'.code.toByte(), 0)) } }
            runCatching { rec?.stop(); rec?.release() }
            runCatching { sock?.close() }
        }
    }.start()

    private fun work() {
        sock = DatagramSocket().apply { broadcast = true; soTimeout = 1000 }
        ui.step("Ищу источник звука (Kino на ТВ с включённым кинотеатром)…")
        find()
        ui.step("Сверяю часы…")
        repeat(25) { Ht.send(sock!!, src!!, Ht.SRC_PORT, clock.ping()); answer("HTP!", 600)?.let { (b, l) -> clock.onPong(b, l) }; Thread.sleep(40) }
        if (!clock.synced) error("ТВ не отвечает")
        Ht.send(sock!!, src!!, Ht.SRC_PORT, byteArrayOf('H'.code.toByte(), 'T'.code.toByte(), 'C'.code.toByte(), '!'.code.toByte(), 1))
        startRecorder()
        val names = listOf("на месте зрителя", "на 50 см левее", "на 50 см правее", "на 50 см ближе к экрану")
        for (point in 0 until 4) {
            if (point > 0) {
                val lock = Object(); var go = false; var skip = false
                ui.move("Переставьте телефон ${names[point]} (держите на той же высоте, микрофоном вверх).\n\nЭти замеры нужны для плана комнаты. Можно пропустить.",
                    { synchronized(lock) { go = true; lock.notifyAll() } },
                    { synchronized(lock) { skip = true; lock.notifyAll() } })
                synchronized(lock) { while (!go && !skip && !cancelled) lock.wait(500) }
                if (cancelled) return
                if (skip) break
            }
            for ((k, s) in speakers.withIndex()) {
                if (cancelled) return
                ui.step("Точка ${point + 1} из 4 · ${s.name} (${Ht.roleName(s.role)}) · ${k + 1}/${speakers.size}\nНе шумите…")
                measure(s, point)
            }
            if (point == 0) send(final = false)  // уже сейчас применить задержки и громкость
        }
        send(final = true)
    }

    private fun find() {
        repeat(3) {
            Ht.broadcast(sock!!, Ht.SRC_PORT, "HTS?".toByteArray())
            val r = answer("HTS!", 1500) ?: return@repeat
            src = lastFrom
            val o = Ht.json(r.first, r.second) ?: return@repeat
            val a = o.optJSONArray("speakers") ?: JSONArray()
            speakers = (0 until a.length()).map { a.getJSONObject(it).let { j -> Speaker(j.getString("id"), j.optString("name"), j.optString("role")) } }
            if (speakers.isEmpty()) error("На ТВ нет ни одной колонки на связи")
            return
        }
        error("Не нашёл ТВ. Включите там «Домашний кинотеатр» и проверьте, что телефон в той же сети Wi‑Fi")
    }

    private var lastFrom: InetAddress? = null

    private fun answer(tag: String, timeoutMs: Int): Pair<ByteArray, Int>? {
        val buf = ByteArray(8192)
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val p = DatagramPacket(buf, buf.size)
            try { sock!!.receive(p) } catch (e: SocketTimeoutException) { continue }
            if (Ht.tag(buf, p.length) == tag) { lastFrom = p.address; return buf.copyOf(p.length) to p.length }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun startRecorder() {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val raw = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val source = if (raw && Build.VERSION.SDK_INT >= 24) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val min = AudioRecord.getMinBufferSize(Dsp.FS, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(source, Dsp.FS, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, Dsp.FS))
        if (r.state != AudioRecord.STATE_INITIALIZED) error("Нет доступа к микрофону")
        rec = r
        r.startRecording()
        Thread {
            val b = ShortArray(960)
            val ts = AudioTimestamp()
            while (rec === r && r.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                val n = r.read(b, 0, b.size)
                if (n <= 0) continue
                for (i in 0 until n) ring[((total + i) % ring.size).toInt()] = b[i]
                total += n
                if (Build.VERSION.SDK_INT >= 24 && r.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    tsFrame = ts.framePosition; tsTime = ts.nanoTime / 1000
                } else { tsFrame = total; tsTime = Ht.now() }
            }
        }.apply { priority = Thread.MAX_PRIORITY }.start()
        Thread.sleep(300)
    }

    private fun frameAt(timeUs: Long) = tsFrame + (timeUs - tsTime) * Dsp.FS / 1_000_000L
    private fun timeAt(frame: Long) = tsTime + (frame - tsFrame) * 1_000_000L / Dsp.FS

    private fun measure(s: Speaker, point: Int) {
        var lastErr = "колонка не ответила"
        repeat(3) { attempt ->
            Ht.send(sock!!, src!!, Ht.SRC_PORT, "HTT?".toByteArray() + s.id.toByteArray())
            val r = answer("HTT!", 1500) ?: return@repeat
            val at = Ht.wrap(r.first, r.second).getLong(4) - clock.offset   // наши часы
            val from = at - 250_000                                          // запас до
            val len = (Dsp.FS * (Dsp.SWEEP_SEC + 0.9)).toInt()               // и после (отражения, задержка колонки)
            while (Ht.now() < from + len * 1_000_000L / Dsp.FS + 150_000) { if (cancelled) return; Thread.sleep(20) }
            val f0 = frameAt(from)
            if (total - f0 > ring.size || f0 < 0) { lastErr = "запись отстала"; return@repeat }
            val chunk = ShortArray(len) { ring[((f0 + it) % ring.size).toInt()] }
            val hit = Dsp.analyze(chunk)
            if (hit == null) { lastErr = "не слышно сигнала (сделайте громче)"; Thread.sleep(300); return@repeat }
            val arrive = timeAt(f0 + hit.index)
            val arr = hits.getOrPut(s.id) { arrayOfNulls(4) }
            arr[point] = (arrive - at) / 1e6 to hit
            return
        }
        if (point == 0) ui.step("${s.name}: $lastErr")
    }

    /** Посчитать поправки и отправить на ТВ. */
    private fun send(final: Boolean) {
        val base = hits.filterValues { it[0] != null }
        if (base.isEmpty()) { if (final) ui.fail("Ни одна колонка не была услышана. Сделайте звук громче и повторите."); return }
        val roles = speakers.associate { it.id to it.role }
        val maxDelay = base.values.maxOf { it[0]!!.first }
        val levels = base.filter { roles[it.key] != "SUB" }.mapValues { it.value[0]!!.second.levelDb }
        val target = levels.values.minOrNull() ?: 0.0
        val out = JSONObject()
        val report = StringBuilder()
        var rt = 0.0; var rtN = 0
        for ((id, arr) in base) {
            val (d, h) = arr[0]!!
            val sub = roles[id] == "SUB"
            val cd = (maxDelay - d) * 1000
            val cg = if (sub) 0.0 else (target - h.levelDb).coerceIn(-15.0, 0.0)
            val eq = Dsp.eqFor(h.bands, sub)
            val o = JSONObject().put("cd", cd).put("cg", cg).put("eq", JSONArray(eq.map { it.toDouble() }))
            if (h.rt60 > 0) { rt += h.rt60; rtN++ }
            // план: если есть замеры минимум в 3 точках
            val pts = arr.indices.filter { arr[it] != null }
            if (final && pts.size >= 3 && pts.contains(0)) {
                val t = pts.map { arr[it]!!.first }.toDoubleArray()
                val sel = pts.map { Dsp.POINTS[it] }
                val pos = locateSubset(t, sel)
                if (pos != null) o.put("x", pos[0]).put("y", pos[1])
            }
            out.put(id, o)
            val nm = speakers.firstOrNull { it.id == id }?.name ?: id
            report.append("• $nm: задержка +${"%.1f".format(cd)} мс, громкость ${"%.1f".format(cg)} дБ, сигнал ${"%.0f".format(h.snr)} дБ над шумом\n")
        }
        val missing = speakers.filter { it.id !in base }.map { it.name }
        val msg = JSONObject().put("spk", out).put("final", final)
        if (rtN > 0) msg.put("rt60", rt / rtN)
        for (i in 0 until 3) {
            Ht.send(sock!!, src!!, Ht.SRC_PORT, Ht.msg("HTK!", msg))
            if (answer("HTK+", 800) != null) break
        }
        if (final) {
            if (rtN > 0) report.append("\nГулкость комнаты (RT60): ${"%.2f".format(rt / rtN)} с — ${when { rt / rtN < 0.3 -> "сухая, хорошо для кино"; rt / rtN < 0.6 -> "обычная"; else -> "гулкая: помогут ковёр, шторы, мягкая мебель" }}")
            if (missing.isNotEmpty()) report.append("\nНе услышаны: ${missing.joinToString()}")
            ui.done(report.toString())
        }
    }

    private fun locateSubset(t: DoubleArray, pts: List<DoubleArray>): DoubleArray? {
        if (pts.size == Dsp.POINTS.size) return Dsp.locate(t)
        // те же расчёты для части точек
        var bx = 0.0; var by = 0.0; var be = Double.MAX_VALUE
        var x = -6.0
        while (x <= 6.0) {
            var y = -6.0
            while (y <= 8.0) {
                val d = DoubleArray(t.size) { j -> Math.hypot(x - pts[j][0], y - pts[j][1]) / Dsp.SOUND }
                val mean = t.indices.sumOf { t[it] - d[it] } / t.size
                val err = t.indices.sumOf { val r = t[it] - d[it] - mean; r * r }
                if (err < be) { be = err; bx = x; by = y }
                y += 0.05
            }
            x += 0.05
        }
        return doubleArrayOf(bx, by)
    }
}
