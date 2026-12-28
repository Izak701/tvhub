package com.example.tvlauncher

import android.content.Context
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Телепрограмма IPTV (формат XMLTV, можно .gz). Файл бывает на сотни мегабайт, поэтому читаем его потоком
 * и оставляем только каналы из плейлиста на ближайшие часы — на проекторе с 1 ГБ памяти этого хватает.
 */
object Epg {
    /** Если в плейлисте своей программы нет. Адрес можно заменить в настройках IPTV. */
    const val DEFAULT = "https://iptvx.one/epg/epg_noarch.xml.gz"
    private const val FRESH = 12 * 3600_000L

    class Show(val start: Long, val stop: Long, val title: String)

    @Volatile private var data: Map<String, List<Show>> = emptyMap()
    @Volatile var status = ""; private set
    @Volatile private var token = 0

    private val tech = Regex("(^|\\s)(hd|fhd|uhd|sd|4k|8k|orig)(?=\\s|$)")

    /** «Первый канал HD» и «ПЕРВЫЙ КАНАЛ» — один ключ; «+2» остаётся: у него другое время. */
    fun key(name: String) = tech.replace(name.lowercase().replace('ё', 'е'), " ").filter { it.isLetterOrDigit() }

    fun tvgUrl(playlist: String): String? =
        Regex("(?:x-tvg-url|url-tvg)=\"([^\"]+)\"").find(playlist.take(4000))?.groupValues?.get(1)?.split(',')?.map { it.trim() }?.firstOrNull { it.startsWith("http") }

    fun shows(channel: String): List<Show> = data[key(channel)].orEmpty().filter { it.stop > System.currentTimeMillis() }
    fun now(channel: String): Show? = shows(channel).firstOrNull()?.takeIf { it.start <= System.currentTimeMillis() }

    fun clear() { token++; data = emptyMap(); status = "" }

    /** Загрузить (или взять сохранённое) в фоне. [done] — не в главном потоке. */
    fun load(c: Context, url: String, channels: Collection<String>, force: Boolean, done: () -> Unit) {
        val my = ++token
        val app = c.applicationContext
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val want = channels.mapTo(HashSet()) { key(it) }.apply { remove("") }
            val f = File(app.filesDir, "epg.tsv")
            val id = "$url|${want.sorted().hashCode()}"
            val cached = if (!force && f.exists() && System.currentTimeMillis() - f.lastModified() < FRESH) read(f, id) else null
            if (cached != null) { if (my == token) { data = cached; status = "" }; done(); return@Thread }
            status = L.t("загружаю…"); done()
            val r = runCatching { open(url).use { parse(it, want, if (Health.weak(app)) 12 else 26) { my != token } } }
            if (my != token) return@Thread
            r.onSuccess { m ->
                data = m
                status = if (m.isEmpty()) L.t("для этих каналов программы нет") else ""
                runCatching { write(f, id, m) }
            }.onFailure { e ->
                android.util.Log.w("Epg", "load", e)
                read(f, id)?.let { data = it }   // старая программа лучше, чем никакой
                status = L.f("не загрузилась: {}", e.message ?: e.javaClass.simpleName)
            }
            done()
        }.apply { name = "epg" }.start()
    }

    private fun open(start: String): InputStream {
        var u = start
        repeat(7) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "VLC/3.0.18 LibVLC/3.0.18")
            c.setRequestProperty("Accept-Encoding", "identity")
            val code = c.responseCode
            if (code in 300..399) { u = URL(URL(u), c.getHeaderField("Location") ?: error("redirect")).toString(); c.disconnect(); return@repeat }
            if (code != 200) { c.disconnect(); error("HTTP $code") }
            val b = BufferedInputStream(c.inputStream, 1 shl 16)
            b.mark(4)
            val gz = b.read() == 0x1f && b.read() == 0x8b
            b.reset()
            return if (gz) GZIPInputStream(b, 1 shl 16) else b
        }
        error(L.t("слишком много перенаправлений"))
    }

    private fun parse(s: InputStream, want: Set<String>, hours: Int, stop: () -> Boolean): Map<String, List<Show>> {
        val x = Xml.newPullParser().apply { setInput(s, null) }
        val ids = HashMap<String, List<String>>()          // id канала → ключи каналов плейлиста
        val out = HashMap<String, ArrayList<Show>>()
        val from = System.currentTimeMillis(); val to = from + hours * 3600_000L
        var id = ""; val names = ArrayList<String>()
        var show: LongArray? = null; var keys: List<String>? = null
        var n = 0
        while (true) {
            val e = x.next()
            if (e == XmlPullParser.END_DOCUMENT) break
            if (e == XmlPullParser.START_TAG) when (x.name) {
                "channel" -> { id = x.getAttributeValue(null, "id").orEmpty(); names.clear() }
                "display-name" -> if (id.isNotEmpty()) names += key(x.nextText())
                "programme" -> {
                    if (++n % 500 == 0 && stop()) error("stop")
                    keys = ids[x.getAttributeValue(null, "channel").orEmpty()]; show = null
                    if (keys != null) {
                        val a = time(x.getAttributeValue(null, "start")); val b = time(x.getAttributeValue(null, "stop"))
                        if (b > from && a in 1 until to) show = longArrayOf(a, b)
                    }
                }
                "title" -> { val t = show; if (t != null) { val name = x.nextText().trim().replace('\t', ' ').replace('\n', ' ').take(120); show = null
                    keys?.forEach { k -> out.getOrPut(k) { ArrayList() } += Show(t[0], t[1], name) } } }
            } else if (e == XmlPullParser.END_TAG && x.name == "channel") {
                val hit = names.filter { it in want }.distinct()
                if (hit.isNotEmpty()) ids[id] = hit
                id = ""
            }
        }
        // один канал бывает под двумя id — берём один ряд передач, без повторов
        return out.mapValues { (_, l) -> l.sortedBy { it.start }.fold(ArrayList<Show>()) { r, s2 -> if (r.isEmpty() || s2.start >= r.last().stop - 60_000) r += s2; r } }
    }

    /** «20261228213000 +0300» → мс. Свой разбор: SimpleDateFormat на сотнях тысяч строк слишком медленный. */
    fun time(s: String?): Long {
        if (s == null || s.length < 12) return 0
        fun n(a: Int, b: Int): Int { var v = 0; for (i in a until b) { val d = s[i] - '0'; if (d !in 0..9) return -1; v = v * 10 + d }; return v }
        val y0 = n(0, 4); val m = n(4, 6); val d = n(6, 8); val h = n(8, 10); val mi = n(10, 12)
        if (y0 < 0 || m < 1 || d < 1 || h < 0 || mi < 0) return 0
        val y = if (m <= 2) y0 - 1 else y0
        val era = y / 400; val yoe = y - era * 400
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1
        val days = era * 146097L + (yoe * 365 + yoe / 4 - yoe / 100 + doy) - 719468
        var min = days * 1440 + h * 60 + mi
        val z = s.indexOfAny(charArrayOf('+', '-'), 12)
        if (z > 0 && s.length >= z + 5) min -= (if (s[z] == '-') -1 else 1) * (n(z + 1, z + 3) * 60 + n(z + 3, z + 5))
        return min * 60_000
    }

    private fun write(f: File, id: String, m: Map<String, List<Show>>) {
        val t = File(f.path + ".tmp")
        t.bufferedWriter().use { w -> w.write(id); w.newLine()
            for ((k, l) in m) for (s in l) { w.write("$k\t${s.start}\t${s.stop}\t${s.title}"); w.newLine() } }
        t.renameTo(f)
    }

    private fun read(f: File, id: String): Map<String, List<Show>>? = runCatching {
        val l = f.readLines()
        if (l.firstOrNull() != id) null else {
            val m = HashMap<String, ArrayList<Show>>()
            for (s in l) { val p = s.split('\t', limit = 4); if (p.size == 4) m.getOrPut(p[0]) { ArrayList() } += Show(p[1].toLong(), p[2].toLong(), p[3]) }
            m
        }
    }.getOrNull()
}
