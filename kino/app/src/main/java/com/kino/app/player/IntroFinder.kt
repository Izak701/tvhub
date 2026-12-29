package com.kino.app.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * Заставки и титры сериалов без ручных отметок. В фоне слушаем начало и конец серии:
 *  • одинаковый звук в двух сериях — точно заставка/титры ([SoundBrain.common]);
 *  • пока серия одна — догадка нейросети [SpeechNet]: музыка без речи.
 * Всё считается на устройстве; хранятся только отпечатки (десятки КБ на серию), сам звук сразу удаляется.
 */
object IntroFinder {
    /** @param url видео (как у плеера); @param ref откуда его отдаёт сайт; @param durMs 0 — ещё неизвестно (серия готовится заранее) */
    class Req(val series: String, val ep: String, val url: String, val ref: String, val durMs: Long)
    class Found(val segs: List<Segments.Seg>, val note: String)

    private const val HEAD = 480   // сколько секунд слушаем в начале и
    private const val TAIL = 300   // в конце
    private val h = Handler(Looper.getMainLooper())
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread({
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "kino-sound") }
    @Volatile private var net: SpeechNet? = null

    fun on(c: Context) = Segments.introMode(c) != Segments.OFF && prefs(c).getBoolean("ai_intro", true)
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun log(s: String) = android.util.Log.i("KinoSound", s)

    /** Найти заставку и титры. [done] — на главном потоке; может прийти дважды: сначала по тому, что уже известно. */
    fun want(ctx: Context, r: Req, done: (Found) -> Unit) {
        val c = ctx.applicationContext
        pool.execute {
            fun say(f: Found) { h.post { done(f) } }
            val res = runCatching {
                val dir = File(File(c.filesDir, "sound"), hash(r.series)).apply { mkdirs(); setLastModified(System.currentTimeMillis()) }
                val head = File(dir, hash(r.ep) + ".i"); val tail = File(dir, hash(r.ep) + ".o")
                if (head.exists() && r.durMs > 0 && !tail.exists()) say(Found(result(dir, r), "Слушаю конец серии…"))
                var why = ""
                if (!head.exists() || (r.durMs > 0 && !tail.exists())) why = listen(c, r, head, tail)
                trim(c, dir)
                val segs = result(dir, r)
                log("«${r.series}» ${r.ep}: ${segs.joinToString { "${it.cat} ${it.start / 1000}–${it.end / 1000}${if (it.sure) "" else "?"}" }} $why")
                Found(segs, when {
                    segs.isNotEmpty() -> segs.joinToString(", ") { (if (it.cat == "intro") "заставка " else "титры ") + time(it.start) + "–" + time(it.end) + if (it.sure) "" else " (догадка)" }
                    why.isNotEmpty() -> why
                    (dir.listFiles { f -> f.name.endsWith(".i") }?.size ?: 0) < 2 -> "В этой серии не слышно. После второй серии сравню"
                    else -> "Общей заставки нет"
                })
            }.getOrElse { e -> android.util.Log.w("KinoSound", "не вышло", e); Found(emptyList(), "Не получилось послушать серию") }
            h.post { done(res) }
        }
    }

    private fun time(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
    private fun hash(s: String) = java.security.MessageDigest.getInstance("SHA-1").digest(s.lowercase().toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    // ---------------- выводы ----------------

    private fun load(f: File): SoundPrint? = runCatching { java.io.DataInputStream(f.inputStream().buffered()).use { SoundPrint.read(it) } }.getOrNull()

    private fun result(dir: File, r: Req): List<Segments.Seg> {
        val me = hash(r.ep); val out = ArrayList<Segments.Seg>()
        for (ext in listOf(".i", ".o")) {
            val p = load(File(dir, me + ext)) ?: continue
            val others = dir.listFiles { f -> f.name.endsWith(ext) && !f.name.startsWith(me) }.orEmpty().sortedByDescending { it.lastModified() }.take(4)
            val same = SoundBrain.vote(others.mapNotNull { load(it) }.mapNotNull { SoundBrain.common(p, it) }, if (ext == ".i") 240_000 else 300_000)
            if (ext == ".i") {
                val l = same.sortedByDescending { it.end - it.start }.take(3).ifEmpty { listOfNotNull(SoundBrain.guessIntro(p)) }
                out += l.map { Segments.Seg(it.start, it.end, "intro", it.sure) }
            } else {
                val end = p.fromMs + p.lenMs
                val l = same.ifEmpty { listOfNotNull(SoundBrain.guessOutro(p)) }
                out += l.map { Segments.Seg(it.start, if (r.durMs > 0 && it.end > minOf(end, r.durMs) - 12_000) r.durMs else it.end, "outro", it.sure) }
            }
        }
        // короткая серия: начало и конец перекрываются — титры не считаем ещё и заставкой
        return out.filterNot { a -> a.cat == "intro" && out.any { b -> b.cat == "outro" && a.end > b.start } }.sortedBy { it.start }
    }

    /** Храним 6 последних серий сериала и 40 сериалов. */
    private fun trim(c: Context, dir: File) {
        for (ext in listOf(".i", ".o")) dir.listFiles { f -> f.name.endsWith(ext) }.orEmpty().sortedByDescending { it.lastModified() }.drop(6).forEach { it.delete() }
        File(c.filesDir, "sound").listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(40).forEach { it.deleteRecursively() }
    }

    /** Забыть всё об этой серии и послушать заново. */
    fun forget(ctx: Context, series: String, ep: String) {
        val d = File(File(ctx.filesDir, "sound"), hash(series)); pool.execute { File(d, hash(ep) + ".i").delete(); File(d, hash(ep) + ".o").delete() }
    }

    // ---------------- звук серии ----------------

    /** Отпечатки начала и конца в файлы. Возвращает причину, если послушать нельзя. */
    private fun listen(c: Context, r: Req, head: File, tail: File): String {
        var url = r.url; var ref = r.ref
        if (url.startsWith("http") && LinkResolver.needsResolve(url)) {
            // чем ниже качество, тем меньше трафика — звук тот же
            val q = LinkResolver.resolve(url, ref).filter { it.url != null }
            q.minByOrNull { if (it.height > 0) it.height else 9999 }?.let { url = it.audio ?: it.url!! }
        }
        val http = url.startsWith("http")
        val list = if (http) StreamProxy.playlist(url, ref) else null
        if (http && list == null) {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            // у файла нет лёгкого варианта: пришлось бы качать начало серии целиком ещё раз
            if (cm.isActiveNetworkMetered && !prefs(c).getBoolean("ai_mobile", false)) return "Жду Wi‑Fi: это видео — один большой файл"
        }
        val dur = list?.let { (it.total * 1000).toLong() }?.takeIf { it > 0 } ?: r.durMs
        if (dur in 1 until 150_000) return "Серия слишком короткая"
        fun part(from: Int, to: Int, f: File) {
            val t0 = System.currentTimeMillis()
            val wav = File(c.cacheDir, "kino-sound.wav")
            try {
                val cut = list?.let { StreamProxy.part(it, from.toDouble(), to.toDouble()) }
                val real = cut?.second ?: from.toDouble()
                val src = cut?.first ?: if (http && ref.startsWith("http")) StreamProxy.wrap(url, ref, quiet = true) else url
                // сервер мог оборвать соединение на первом же запросе — до трёх попыток
                for (k in 0..2) {
                    record(c, src, if (cut == null) from else 0, to - from, wav)
                    if (wav.length() > SoundBrain.RATE * 40L || !http) break
                    log("звука ${wav.length()} байт — ещё раз"); Thread.sleep(1500L * (k + 1))
                }
                val pcm = read(wav, to - from + 12)
                val t1 = System.currentTimeMillis()
                if (pcm.size < SoundBrain.RATE * 20) throw java.io.IOException("звука нет: ${wav.length()} байт")
                val p = SoundBrain.print(pcm, pcm.size, (real * 1000).toLong(), brain(c))!!
                val tmp = File(f.path + ".tmp"); java.io.DataOutputStream(tmp.outputStream().buffered()).use { p.write(it) }; tmp.renameTo(f)
                log("${f.extension}: ${pcm.size / SoundBrain.RATE} с звука с ${real.toInt()} с; получен за ${t1 - t0} мс, разобран за ${System.currentTimeMillis() - t1} мс")
            } finally { wav.delete() }
        }
        if (!head.exists()) part(0, if (dur > 0) minOf(HEAD.toLong(), dur / 2000).toInt() else HEAD, head)
        if (dur > 0 && !tail.exists()) { val end = (dur / 1000).toInt(); part(end - minOf(TAIL, end * 35 / 100), end, tail) }
        return ""
    }

    private fun brain(c: Context) = net ?: SpeechNet(ByteBuffer.wrap(c.assets.open("speech.bin").use { it.readBytes() })).also { net = it }

    /** Второй, немой VLC пишет звук отрезка в файл (16 кГц, один канал) — быстрее, чем он звучит, и любой формат, который играет Kino. */
    private fun record(c: Context, url: String, from: Int, secs: Int, out: File) {
        out.delete()
        val lib = LibVLC(c, arrayListOf("--no-spdif", "--http-reconnect", "--network-caching=1500", "--no-stats"))
        val mp = MediaPlayer(lib)
        var pfd: android.os.ParcelFileDescriptor? = null
        try {
            val m = when {
                url.startsWith("content://") -> { pfd = c.contentResolver.openFileDescriptor(Uri.parse(url), "r"); Media(lib, pfd!!.fileDescriptor) }
                url.startsWith("/") -> Media(lib, url)
                else -> Media(lib, Uri.parse(url))
            }
            m.setHWDecoderEnabled(false, false)
            m.addOption(":no-video"); m.addOption(":no-spu"); m.addOption(":no-sout-video"); m.addOption(":no-sout-spu")
            m.addOption(":http-user-agent=${com.kino.app.ui.Play.currentUa}")
            if (from > 0) m.addOption(":start-time=$from")
            m.addOption(":stop-time=${from + secs}")
            m.addOption(":sout=#transcode{acodec=s16l,channels=1,samplerate=${SoundBrain.RATE}}:std{access=file,mux=wav,dst='${out.path}'}")
            val end = java.util.concurrent.CountDownLatch(1)
            mp.setEventListener { e -> if (e.type == MediaPlayer.Event.EndReached || e.type == MediaPlayer.Event.EncounteredError || e.type == MediaPlayer.Event.Stopped) end.countDown() }
            mp.media = m; m.release(); mp.play()
            val need = (secs + 3L) * SoundBrain.RATE * 2
            var last = 0L; var moved = System.currentTimeMillis(); val start = moved
            while (!end.await(250, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                val n = out.length(); val now = System.currentTimeMillis()
                if (n != last) { last = n; moved = now }
                if (n >= need || now - moved > 30_000 || now - start > 240_000) break
            }
        } finally {
            runCatching { mp.setEventListener(null); mp.stop() }; runCatching { mp.release() }; runCatching { lib.release() }; runCatching { pfd?.close() }
        }
    }

    private fun read(f: File, maxSec: Int): ShortArray {
        if (f.length() < 1000) return ShortArray(0)
        RandomAccessFile(f, "r").use { r ->
            val hd = ByteArray(512); r.readFully(hd)
            var at = 0
            if (hd[0] == 'R'.code.toByte() && hd[1] == 'I'.code.toByte())
                for (i in 12 until 500) if (hd[i] == 'd'.code.toByte() && hd[i + 1] == 'a'.code.toByte() && hd[i + 2] == 't'.code.toByte() && hd[i + 3] == 'a'.code.toByte()) { at = i + 8; break }
            r.seek(at.toLong())
            val n = minOf((f.length() - at) / 2, maxSec.toLong() * SoundBrain.RATE).toInt()
            val out = ShortArray(n); val b = ByteArray(1 shl 16); var i = 0
            while (i < n) {
                val k = minOf(b.size, (n - i) * 2); r.readFully(b, 0, k)
                ByteBuffer.wrap(b, 0, k).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out, i, k / 2); i += k / 2
            }
            return out
        }
    }
}
