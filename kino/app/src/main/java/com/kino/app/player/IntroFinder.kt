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
 *  • пока серия одна — решает нейросеть [ThemeNet];
 *  • короткие куски из других серий подряд — пересказ «в предыдущих сериях» или анонс следующей ([SoundBrain.clips]).
 *  • отмеченное зрителем ([Marks]) узнаём по звуку в любой серии любого сериала; рекламу ищет и сама нейросеть.
 * Начало и конец слушаем сразу, середину — потом, по частям ([rest]): реклама бывает где угодно.
 * Музыка внутри сцены (клуб, концерт) по одной серии похожа на заставку, поэтому догадку, которой нет в других сериях, не показываем.
 * Заставка ищется где угодно в первых 8–10 минутах: до неё бывают пересказ и целая сцена.
 * Всё считается на устройстве; хранятся только отпечатки (десятки КБ на серию), сам звук сразу удаляется.
 */
object IntroFinder {
    /** @param url видео (как у плеера); @param ref откуда его отдаёт сайт; @param durMs 0 — ещё неизвестно (серия готовится заранее); @param about — примерная длина: как у соседней серии */
    class Req(val series: String, val ep: String, val url: String, val ref: String, val durMs: Long, val about: Long = 0, /** фильм, а не серия: ищем только рекламу и отмеченное */ val film: Boolean = false)
    class Found(val segs: List<Segments.Seg>, val note: String, val failed: Boolean = false)

    private const val HEAD = 480   // сколько секунд слушаем в начале (у длинных серий — LONG: первая сцена там бывает на 8 минут)
    private const val LONG = 600
    private const val DEEP = 960   // общего не нашлось: заставка бывает и на 12-й минуте, причём в каждой серии в своём месте
    private const val TAIL = 300   // в конце
    private const val SOON = 100   // первая проба: начало серии, пока скачивается остальное
    private const val METERED = 30_000_000L   // столько тратим на серию через мобильный интернет, если видео — один файл
    // отпечатки прежних версий считала старая сеть — не читаем, trim их уберёт
    private const val I = ".i4"
    private const val O = ".o4"
    private const val M = ".m4"    // куски середины: «серия.номер.m4»
    private const val STEP = 450   // кусок середины; слушаем на 30 с больше, чтобы вставка на стыке не потерялась
    private const val BIG = 3_000_000_000L   // файл крупнее ради рекламы второй раз не качаем
    private const val F = ".f"     // рядом с отпечатком: признаки для обучения (хранятся недолго)
    private const val NO = ".no"   // отрезки, про которые зритель сказал «это не заставка»
    private val h = Handler(Looper.getMainLooper())
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread({
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "kino-sound") }
    @Volatile private var net: ThemeNet? = null
    @Volatile private var school: SoundSchool? = null
    @Volatile private var adSchool: SoundSchool? = null

    fun on(c: Context) = intros(c) || ads(c)
    /** Искать ли заставки: только ради них слушаем ещё и соседние серии. */
    fun intros(c: Context) = Segments.introMode(c) != Segments.OFF && prefs(c).getBoolean("ai_intro", true)
    fun ads(c: Context) = Segments.adMode(c) != Segments.OFF
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun log(s: String) = android.util.Log.i("KinoSound", s)

    /** Найти заставку и титры. [done] — на главном потоке; может прийти дважды: сначала по тому, что уже известно. */
    fun want(ctx: Context, r: Req, done: (Found) -> Unit) {
        val c = ctx.applicationContext
        pool.execute {
            fun say(f: Found) { h.post { done(f) } }
            val res = runCatching {
                val dir = File(File(c.filesDir, "sound"), hash(r.series)).apply { mkdirs(); setLastModified(System.currentTimeMillis()) }
                val head = File(dir, hash(r.ep) + I); val tail = File(dir, hash(r.ep) + O)
                if (r.film) { val segs = result(c, dir, r); log("«${r.series}» ${r.ep}: ${list(segs)}"); h.post { done(Found(segs, if (segs.isEmpty()) "Пока ничего не нашлось" else found(segs))) }; return@execute }
                if (head.exists() && r.durMs > 0 && !tail.exists()) say(Found(result(c, dir, r), "Слушаю конец серии…"))
                var why = ""
                if (!head.exists() || (r.durMs > 0 && !tail.exists())) why = listen(c, r, head, tail, { p -> early(c, dir, r, p).takeIf { it.isNotEmpty() }?.let { say(Found(it, "Слушаю серию…")) } }) { say(Found(result(c, dir, r), "Слушаю конец серии…")) }
                runCatching { deeper(c, dir, r, head) }.onFailure { log("дальше не послушал: $it") }
                study(c, dir, r)
                trim(c, dir)
                val segs = result(c, dir, r)
                log("«${r.series}» ${r.ep}: ${list(segs)} $why")
                Found(segs, when {
                    segs.isNotEmpty() -> found(segs)
                    why.isNotEmpty() -> why
                    (dir.listFiles { f -> f.name.endsWith(I) }?.size ?: 0) < 2 -> "В этой серии не нашлось. Сравню с соседней серией"
                    else -> "Общей заставки нет"
                })
            }.getOrElse { e -> android.util.Log.w("KinoSound", "не вышло", e); Found(emptyList(), "Не получилось послушать серию", true) }
            h.post { done(res) }
        }
    }

    /** Можно ли слушать соседнюю серию прямо сейчас: на мобильном интернете — только если это разрешено. */
    fun freeNet(c: Context) = prefs(c).getBoolean("ai_mobile", false) ||
        !(c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered

    private fun list(l: List<Segments.Seg>) = l.joinToString { "${it.cat} ${it.start / 1000}–${it.end / 1000}${if (it.sure) "" else "?"}${if (it.mark.isEmpty()) "" else "*"}" }
    private fun found(l: List<Segments.Seg>) = l.joinToString(", ") { when (it.cat) { "intro" -> "заставка "; "outro" -> "титры "; Segments.RECAP -> "пересказ "; Segments.AD -> "реклама "; Segments.ENDING -> "концовка "; Segments.OTHER -> "отмеченное "; else -> "анонс " } + time(it.start) + "–" + time(it.end) + if (it.sure) "" else " (догадка)" }
    private fun time(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
    private fun hash(s: String) = java.security.MessageDigest.getInstance("SHA-1").digest(s.lowercase().toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    // ---------------- выводы ----------------

    private fun load(f: File): SoundPrint? = runCatching { java.io.DataInputStream(f.inputStream().buffered()).use { SoundPrint.read(it) } }.getOrNull()

    private fun result(c: Context, dir: File, r: Req): List<Segments.Seg> {
        val me = hash(r.ep); val out = ArrayList<Segments.Seg>()
        val all = ArrayList<SoundPrint>()
        for (ext in listOf(I, O)) {
            val p = load(File(dir, me + ext)) ?: continue
            all += p
            val (same, heard) = compare(p, others(dir, me, ext), if (ext == I) 240_000 else 300_000)
            if (ext == I) out += head(dir, me, p, same, false, heard && !loose(r))
            else {
                val end = p.fromMs + p.lenMs; val last = if (r.durMs > 0) minOf(end, r.durMs) else end
                fun fin(t: Long) = if (r.durMs > 0 && t > last - 12_000) r.durMs else t
                // анонс — куски серии, которую уже послушали заранее, или нарезка по мнению сети: у самого конца либо вплотную к титрам
                val l = own(p, same).ifEmpty { listOfNotNull(SoundBrain.guessOutro(p)) }
                val cut = SoundBrain.clips(p, prints(dir, me, listOf(I)), own(p, same), Long.MAX_VALUE); val net = SoundBrain.guessMontage(p)
                fun near(x: SoundBrain.Span) = x.end > last - 15_000 || l.any { o -> kotlin.math.abs(o.start - x.end) < 15_000 || kotlin.math.abs(x.start - o.end) < 15_000 }
                val t = join(cut, net)?.takeIf(::near) ?: net?.takeIf(::near)
                out += l.mapNotNull { o -> trimBy(o, t) }.map { Segments.Seg(it.start, fin(it.end), "outro", it.sure) }
                if (t != null) out += Segments.Seg(t.start, fin(t.end), Segments.TEASER, t.sure)
            }
        }
        // короткая серия: начало и конец перекрываются — титры не считаем ещё и заставкой
        val no = wrong(dir, me)
        out.removeAll { a -> no.any { n -> minOf(a.end, n.last) - maxOf(a.start, n.first) > (a.end - a.start) / 2 } }
        all += middle(dir, me).mapNotNull { load(it) }
        return join(out.filterNot { a -> (a.cat == "intro" || a.cat == Segments.RECAP) && out.any { b -> (b.cat == "outro" || b.cat == Segments.TEASER) && a.end > b.start } }, adverts(c, dir.name, me, all, no))
    }

    /** Найденное по звуку серии и отмеченное/реклама вместе: отметка зрителя важнее всего, догадка про рекламу — слабее всего. */
    private fun join(segs: List<Segments.Seg>, ads: List<Segments.Seg>): List<Segments.Seg> {
        fun over(a: Segments.Seg, b: Segments.Seg) = minOf(a.end, b.end) - maxOf(a.start, b.start) > minOf(a.end - a.start, b.end - b.start) / 3
        val strong = ads.filter { it.sure }; val base = segs.filter { a -> strong.none { over(a, it) } }
        return (base + strong + ads.filter { g -> !g.sure && base.none { over(g, it) } }).sortedBy { it.start }
    }

    private fun middle(dir: File, me: String) = dir.listFiles { f -> f.name.startsWith("$me.") && f.name.endsWith(M) }.orEmpty().toList()

    /** Отмеченное зрителем и рекламные вставки в прослушанных кусках [ps]. */
    private fun adverts(c: Context, series: String, me: String, ps: List<SoundPrint>, no: List<LongRange>): List<Segments.Seg> {
        val out = ArrayList<Segments.Seg>()
        fun free(s: Long, e: Long) = out.none { minOf(it.end, e) - maxOf(it.start, s) > (e - s) / 3 } && no.none { n -> minOf(e, n.last) - maxOf(s, n.first) > (e - s) / 2 }
        val marks = Marks.all(c, auto = true)
        for (m in marks.filter { !it.auto }.sortedByDescending { it.t }) {
            val hit = m.fp?.let { f -> ps.flatMap { SoundBrain.find(it, f, m.end - m.start) } }.orEmpty()
            for (s in hit) if (free(s.start, s.end)) out += Segments.Seg(s.start, s.end, m.cat, true, m.id)
            // серия, где отметили: место известно и без звука (на другом сайте сдвиг другой — там решает звук)
            if (hit.isEmpty() && m.series == series && m.ep == me && free(m.start, m.end)) out += Segments.Seg(m.start, m.end, m.cat, true, m.id)
        }
        if (!ads(c)) return out.filter { it.cat != Segments.AD }
        // нейросеть слышала такую же рекламу в другом сериале — это уже не догадка
        for (m in marks.filter { it.auto && it.series != series }) for (p in ps) for (s in SoundBrain.find(p, m.fp ?: continue, m.end - m.start)) if (free(s.start, s.end)) out += Segments.Seg(s.start, s.end, Segments.AD, true)
        for (g in ps.flatMap { SoundBrain.guessAds(it) }.sortedByDescending { it.end - it.start }) if (free(g.start, g.end)) out += Segments.Seg(g.start, g.end, Segments.AD, false)
        return out
    }

    /** Общее с другими сериями и было ли с чем сравнить (хотя бы одна другая серия этого же сериала). */
    private fun compare(p: SoundPrint, l: List<Pair<SoundPrint, Boolean>>, maxMs: Long): Pair<List<SoundBrain.Span>, Boolean> {
        var heard = false
        val all = l.mapNotNull { (o, far) -> SoundBrain.common(p, o, if (far) 20_000 else 5_000)?.also { if (!far) heard = true } }
        return SoundBrain.vote(all, maxMs) to heard
    }

    /** Номера серии нет, сериал опознан только по заголовку страницы: под ним могли оказаться разные сериалы. */
    private fun loose(r: Req) = Regex("\\|\\d+$").containsMatchIn(r.ep)

    /** Начало серии: пересказ (если есть) и заставка, где бы она ни стояла. [heard] — есть другая серия: чего в ней нет, то не заставка. */
    private fun head(dir: File, me: String, p: SoundPrint, same: List<SoundBrain.Span>, open: Boolean, heard: Boolean): List<Segments.Seg> {
        val cut = SoundBrain.clips(p, prints(dir, me, listOf(I, O)), own(p, same)); val net = SoundBrain.guessMontage(p, open)
        var rec = join(cut, net)?.takeIf { it.start < 90_000 } ?: net?.takeIf { it.start < 45_000 }   // без подтверждения верим только у самого начала
        rec = rec?.let { it.copy(end = SoundBrain.stretch(p, it.end)) }
        val edge = if (open) p.fromMs + p.lenMs - 6000 else Long.MAX_VALUE
        val list = own(p, same).filter { it.end < edge }.sortedByDescending { it.end - it.start }.take(3).ifEmpty { if (heard) emptyList() else listOfNotNull(SoundBrain.guessIntro(p, open)) }
            .mapNotNull { trimBy(it, rec) }
        // одинаковая в каждой серии подложка пересказа — это пересказ, а не заставка
        val (re, intro) = list.partition { SoundBrain.mean(p, p.mont, it) >= 60 && SoundBrain.mean(p, p.theme, it) < 30 }
        if (rec == null) rec = re.firstOrNull { it.start < 45_000 }
        // пересказ кончается ровно там, где началась заставка
        rec?.let { x -> intro.firstOrNull { it.start in x.end - 5000..x.end + 5000 }?.let { rec = x.copy(end = it.start) } }
        return intro.map { Segments.Seg(it.start, it.end, "intro", it.sure) } + listOfNotNull(rec?.let { Segments.Seg(it.start, it.end, Segments.RECAP, it.sure) })
    }

    /** Куски прошлых серий нашлись — нарезка есть точно; края берём у сети, если она видит её же. */
    private fun join(cut: SoundBrain.Span?, net: SoundBrain.Span?): SoundBrain.Span? = when {
        cut == null -> null
        net == null || minOf(cut.end, net.end) <= maxOf(cut.start, net.start) -> cut
        else -> SoundBrain.Span(minOf(cut.start, net.start), maxOf(cut.end, net.end), true)
    }

    /** Совпадения, похожие на заставку: короткое и не музыкальное — скорее повтор сцены из прошлой серии, если оно не повторяется в каждой. */
    private fun own(p: SoundPrint, l: List<SoundBrain.Span>) = l.filter { it.end - it.start >= 20_000 || SoundBrain.mean(p, p.theme, it) >= 25 || (it.times >= 2 && SoundBrain.mean(p, p.mont, it) < 40) }

    /** Отрезок без части, занятой нарезкой; null — ничего не осталось. */
    private fun trimBy(s: SoundBrain.Span, m: SoundBrain.Span?): SoundBrain.Span? {
        if (m == null || s.end <= m.start || s.start >= m.end) return s
        val a = SoundBrain.Span(s.start, m.start, s.sure); val b = SoundBrain.Span(m.end, s.end, s.sure)
        return (if (a.end - a.start > b.end - b.start) a else b).takeIf { it.end - it.start >= 8000 }
    }

    /** Отпечатки трёх последних других серий этого сериала. */
    private fun prints(dir: File, me: String, ext: List<String>) = ext.flatMap { x ->
        dir.listFiles { f -> f.name.endsWith(x) && !f.name.startsWith(me) }.orEmpty().sortedByDescending { it.lastModified() }.take(3).mapNotNull { load(it) } }

    /**
     * С кем сравнивать: другие серии этого сериала. Их нет — недавно просмотренное под другими именами (true):
     * сайты подписывают серии по-разному, и один сериал мог разойтись по двум папкам.
     */
    private fun others(dir: File, me: String, ext: String): List<Pair<SoundPrint, Boolean>> {
        fun last(l: List<File>, n: Int) = l.sortedByDescending { it.lastModified() }.take(n).mapNotNull { load(it) }
        val near = last(dir.listFiles { f -> f.name.endsWith(ext) && !f.name.startsWith(me) }.orEmpty().toList(), 5)
        if (near.isNotEmpty()) return near.map { it to false }
        val far = dir.parentFile?.listFiles().orEmpty().filter { it != dir }.sortedByDescending { it.lastModified() }.take(8)
            .mapNotNull { d -> d.listFiles { f -> f.name.endsWith(ext) }?.maxByOrNull { it.lastModified() } }
        return last(far, 8).map { it to true }
    }

    /** Готово только самое начало: пересказ и заставка, которые в нём целиком уместились. */
    private fun early(c: Context, dir: File, r: Req, p: SoundPrint): List<Segments.Seg> {
        val (same, heard) = compare(p, others(dir, hash(r.ep), I), 240_000)
        val no = wrong(dir, hash(r.ep))
        return join(head(dir, hash(r.ep), p, same, true, heard && !loose(r)).filterNot { a -> no.any { n -> minOf(a.end, n.last) - maxOf(a.start, n.first) > (a.end - a.start) / 2 } }, adverts(c, dir.name, hash(r.ep), listOf(p), no))
    }

    // ---------------- обучение во время просмотра ----------------

    private fun school(c: Context): SoundSchool { brain(c); return school!! }
    private fun adSchool(c: Context): SoundSchool { brain(c); return adSchool!! }

    /** Запись, в которую отрезок попал целиком. */
    private fun cover(dir: File, me: String, start: Long, end: Long): Pair<File, SoundPrint>? = (listOf(File(dir, me + I), File(dir, me + O)) + middle(dir, me))
        .firstNotNullOfOrNull { f -> load(f)?.takeIf { it.fromMs <= start && it.fromMs + it.lenMs >= end }?.let { f to it } }

    /** Урок про рекламу: [yes] — вставки, остальное в этой записи — не реклама. */
    private fun adLesson(c: Context, dir: File, f: File, p: SoundPrint, yes: List<Segments.Seg>, no: List<IntRange>? = null) {
        val x = feats(File(f.path + F)) ?: return; val n = p.ad.size
        val y = yes.map { secs(p, it.start, it.end, 0) }
        adSchool(c).learn(f.name, dir.name, x, y.map { it.first + 1..it.last - 1 }, no ?: (0 until n).filter { t -> y.none { t in it.first - 2..it.last + 2 } }.map { it..it }, full = no == null)
    }
    private fun wrong(dir: File, me: String): List<LongRange> = runCatching { File(dir, me + NO).readLines().map { it.split(" ") }.map { it[0].toLong()..it[1].toLong() } }.getOrDefault(emptyList())
    private fun feats(f: File) = runCatching { java.io.DataInputStream(f.inputStream().buffered()).use { SoundSchool.Feats.read(it) } }.getOrNull()
    private fun secs(p: SoundPrint, a: Long, b: Long, pad: Int) = (((a - p.fromMs) / 1000).toInt() + pad)..(((b - p.fromMs) / 1000).toInt() - pad)

    /** Серии сравнились — ответы известны точно: по каждой, у которой ещё лежат признаки, проводим урок. */
    private fun study(c: Context, dir: File, r: Req) {
        if (loose(r)) return
        for (ext in listOf(I, O)) for (f in dir.listFiles { f -> f.name.endsWith(ext) }.orEmpty().sortedByDescending { it.lastModified() }.take(3)) {
            val x = File(f.path + F); if (!x.exists()) continue
            val me = f.name.removeSuffix(ext); val p = load(f) ?: continue
            val (same, heard) = compare(p, others(dir, me, ext), if (ext == I) 240_000 else 300_000)
            if (!heard) continue
            // подтверждённое — заставка; сходство похуже (повтор сцены, пересказ) не берём ни туда, ни сюда
            val yes = own(p, same).filter { it.end - it.start >= 8_000 && SoundBrain.mean(p, p.mont, it) < 50 }
            // титры бывают разными в каждой серии: их отсутствие в другой серии ничего не доказывает
            if (yes.isEmpty() && ext == O) continue
            // первая серия часто без заставки, поэтому «её здесь нет» принимаем, только когда сравнили с двумя
            if (yes.isEmpty() && (dir.listFiles { q -> q.name.endsWith(ext) }?.size ?: 0) < 3) continue
            val n = p.theme.size; val near = same.map { secs(p, it.start, it.end, -4) }
            val no = (0 until n).filter { t -> near.none { t in it } }.let { l -> if (l.isEmpty()) emptyList() else l.map { it..it } }
            val s = school(c); s.learn("$me$ext", dir.name, feats(x) ?: continue, yes.map { secs(p, it.start, it.end, 1) }, no)
            x.delete()
            log("урок: ${dir.name.take(4)} $ext, да ${yes.sumOf { (it.end - it.start) / 1000 }} с; уроков ${s.lessons}, поправка ${if (s.active) "включена" else "пока нет"}")
        }
    }

    /** Зритель ответил сам: [yes] — нажал «Пропустить» на догадке, иначе «это не заставка». */
    fun told(ctx: Context, series: String, ep: String, seg: Segments.Seg, yes: Boolean) {
        val c = ctx.applicationContext
        pool.execute { runCatching {
            val dir = File(File(c.filesDir, "sound"), hash(series)); val me = hash(ep)
            if (seg.cat == Segments.AD) {
                if (!yes) { dir.mkdirs(); File(dir, me + NO).appendText("${seg.start} ${seg.end}\n") }
                val (f, p) = cover(dir, me, seg.start, seg.end) ?: return@runCatching
                if (!yes) Marks.all(c, auto = true).filter { it.auto && it.fp != null && SoundBrain.find(p, it.fp, it.end - it.start).isNotEmpty() }.forEach { Marks.remove(c, it.id) }
                adLesson(c, dir, f, p, if (yes) listOf(seg) else emptyList(), if (yes) emptyList() else listOf(secs(p, seg.start, seg.end, 0)))
                log("зритель: реклама ${if (yes) "да" else "нет"} ${seg.start / 1000}–${seg.end / 1000}"); return@runCatching
            }
            if (!yes) File(dir, me + NO).appendText("${seg.start} ${seg.end}\n")
            val ext = if (seg.cat == "outro") O else I; val p = load(File(dir, me + ext)) ?: return@runCatching
            val x = feats(File(dir, me + ext + F)) ?: return@runCatching
            val at = listOf(secs(p, seg.start, seg.end, 1))
            school(c).learn("$me$ext", dir.name, x, if (yes) at else emptyList(), if (yes) emptyList() else at, full = false)
            log("зритель: ${if (yes) "да" else "нет"} ${seg.start / 1000}–${seg.end / 1000}")
        }.onFailure { android.util.Log.w("KinoSound", "урок не вышел", it) } }
    }

    /** Для окна «Заставка и титры»: сколько серий уже пройдено и помогает ли это. Быстро, без чтения сети. */
    fun progress(): String { val s = school ?: return ""
        return if (s.lessons == 0) "" else "Kino учится на том, что вы смотрите. Пройдено серий: ${s.lessons}. " + if (s.active) "Выученное уже помогает искать." else "Выученное включится, когда станет точнее исходного." }

    /** Храним 6 последних серий сериала и 60 сериалов и фильмов. */
    private fun trim(c: Context, dir: File) {
        dir.listFiles { f -> listOf(".i", ".o", ".i2", ".o2", ".i3", ".o3").any { f.name.endsWith(it) } }.orEmpty().forEach { it.delete() }
        dir.listFiles { f -> f.name.endsWith(F) }.orEmpty().sortedByDescending { it.lastModified() }.drop(10).forEach { it.delete() }
        dir.listFiles { f -> f.name.endsWith(M) }.orEmpty().sortedByDescending { it.lastModified() }.drop(24).forEach { it.delete() }
        for (ext in listOf(I, O)) dir.listFiles { f -> f.name.endsWith(ext) }.orEmpty().sortedByDescending { it.lastModified() }.drop(6).forEach { it.delete() }
        dir.listFiles { f -> f.name.endsWith(".deep") }.orEmpty().filter { !File(it.path.removeSuffix(".deep") + I).exists() }.forEach { it.delete() }
        File(c.filesDir, "sound").listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(60).forEach { it.deleteRecursively() }
    }

    /** Забыть всё об этой серии и послушать заново. */
    fun forget(ctx: Context, series: String, ep: String) {
        val d = File(File(ctx.filesDir, "sound"), hash(series)); pool.execute { File(d, hash(ep) + I).delete(); File(d, hash(ep) + O).delete(); File(d, hash(ep) + NO).delete(); File(d, hash(ep) + ".deep").delete(); middle(d, hash(ep)).forEach { it.delete() } }
    }

    // ---------------- середина серии ----------------

    /**
     * Дослушать то, что между началом и концом (у фильма — всё): рекламу вставляют где угодно. По одному куску, начиная с того,
     * что зритель увидит следующим; между кусками очередь свободна для других серий. [at] — где сейчас просмотр, null — видео сменили.
     */
    fun rest(ctx: Context, r: Req, at: () -> Long?, done: (Found) -> Unit) { if (ads(ctx)) pool.execute { step(ctx.applicationContext, r, at, 0, done) } }

    private fun step(c: Context, r: Req, at: () -> Long?, bad: Int, done: (Found) -> Unit) {
        val dir = File(File(c.filesDir, "sound"), hash(r.series)).apply { mkdirs() }; val me = hash(r.ep); var fails = bad; var more = false
        runCatching {
            val pos = at() ?: return
            val dur = (r.durMs / 1000).toInt(); if (dur < 90) return
            val a = if (r.film) 0 else load(File(dir, me + I))?.let { ((it.fromMs + it.lenMs) / 1000).toInt() - 30 } ?: return
            val b = if (r.film) dur else load(File(dir, me + O))?.let { (it.fromMs / 1000).toInt() + 30 } ?: dur
            val all = (a until b step STEP).filter { b - it > 40 }.map { Triple(it, minOf(b, it + STEP + 30), File(dir, "$me.$it$M")) }
            val left = all.filter { !it.third.exists() }; if (left.isEmpty()) return
            val s = source(r)
            val why = when {
                !s.http -> ""
                !freeNet(c) -> "Остальную серию послушаю через Wi‑Fi"
                s.list == null && StreamProxy.size(s.url, s.ref) > BIG -> "Файл слишком большой, чтобы слушать его целиком"
                else -> ""
            }
            if (why.isNotEmpty()) { val segs = result(c, dir, r); h.post { done(Found(segs, listOf(found(segs), why).filter { it.isNotEmpty() }.joinToString(". "))) }; return }
            val (from, to, f) = left.firstOrNull { it.second * 1000L > pos + 30_000 } ?: left.first()
            runCatching { take(c, s, from, to, f, ThemeNet.MID) }.onFailure { fails++; log("середина ${from}–$to: $it") }
            load(f)?.let { p -> keep(c, dir, me, f, p) }
            trim(c, dir)
            val segs = result(c, dir, r); val n = all.count { it.third.exists() }
            more = n < all.size && fails < 3
            log("«${r.series}» ${r.ep}: ${list(segs)} середина $n/${all.size}")
            val note = (if (segs.isEmpty()) "Рекламы пока не нашлось" else found(segs)) + if (more) ". Слушаю дальше: $n из ${all.size}" else ""
            h.post { done(Found(segs, note)) }
        }.onFailure { android.util.Log.w("KinoSound", "середина не вышла", it) }
        if (more) pool.execute { step(c, r, at, fails, done) }
    }

    /** Реклама, в которой сеть уверена, — в местную память: услышим её в другом сериале — догадка подтвердится. Узнанное по отметкам — урок сети. */
    private fun keep(c: Context, dir: File, me: String, f: File, p: SoundPrint) {
        val known = adverts(c, dir.name, me, listOf(p), wrong(dir, me)).filter { it.cat == Segments.AD }
        for (g in known) if (!g.sure && g.end - g.start in 8_000..120_000 && SoundBrain.mean(p, p.ad, SoundBrain.Span(g.start, g.end, false)) >= 80) SoundBrain.cut(p, g.start, g.end)?.let { fp ->
            Marks.put(c, Marks.M("${dir.name}$me${g.start / 5000}", Segments.AD, dir.name, me, g.start, g.end, System.currentTimeMillis(), fp, auto = true)) }
        if (known.any { it.mark.isNotEmpty() }) runCatching { adLesson(c, dir, f, p, known.filter { it.sure }) }
    }

    /** Зритель отметил отрезок. Отметка действует сразу, отпечаток звука для других серий добавляется следом: [done] — получился ли он. */
    fun mark(ctx: Context, r: Req, start: Long, end: Long, cat: String, done: (Boolean) -> Unit) {
        val c = ctx.applicationContext; val s = hash(r.series); val me = hash(r.ep); val now = System.currentTimeMillis()
        val id = java.util.UUID.randomUUID().toString().take(12)
        Marks.put(c, Marks.M(id, cat, s, me, start, end, now))
        pool.execute {
            val dir = File(File(c.filesDir, "sound"), s).apply { mkdirs() }
            val fp = runCatching {
                val (f, p) = cover(dir, me, start, end) ?: run {
                    val t = File(c.cacheDir, "kino-mark"); t.delete()
                    take(c, source(r), maxOf(0, (start / 1000).toInt() - 4), (end / 1000).toInt() + 5, t, -1); val p = load(t); t.delete(); null to p!! }
                if (f != null && cat == Segments.AD) runCatching { adLesson(c, dir, f, p, adverts(c, s, me, listOf(p), wrong(dir, me)).filter { it.sure && it.cat == cat }) }
                else if (f != null && (cat == "intro" || cat == "outro" || cat == Segments.ENDING)) feats(File(f.path + F))?.let { x -> school(c).learn(f.name, s, x, listOf(secs(p, start, end, 1)), emptyList(), full = false) }
                SoundBrain.cut(p, start, end)
            }.onFailure { android.util.Log.w("KinoSound", "отметка без звука", it) }.getOrNull()
            if (fp != null && Marks.all(c).any { it.id == id }) Marks.put(c, Marks.M(id, cat, s, me, start, end, now + 1, fp))
            log("отметка $cat ${start / 1000}–${end / 1000}: ${fp?.size ?: "звука нет"}")
            h.post { done(fp != null) }
        }
    }

    // ---------------- звук серии ----------------

    private class Source(val key: String, val url: String, val ref: String, val http: Boolean, val list: StreamProxy.Playlist?) { val at = System.currentTimeMillis() }
    private var last: Source? = null
    /** Откуда слушать: самый лёгкий вариант. Ссылки сайтов живут недолго, поэтому помним их 10 минут. */
    private fun source(r: Req): Source {
        last?.let { if (it.key == r.url && System.currentTimeMillis() - it.at < 600_000) return it }
        val (url, ref) = light(r); val http = url.startsWith("http")
        return Source(r.url, url, ref, http, if (http) StreamProxy.playlist(url, ref) else null).also { last = it }
    }

    /** Отпечаток куска [from]…[to] секунд в файл [f]. [part] — место в серии для сети, −1 — сеть не нужна. [soon] — первая проба, пока качается остальное. */
    private fun take(c: Context, s: Source, from: Int, to: Int, f: File, part: Int, soon: ((SoundPrint) -> Unit)? = null) {
        val t0 = System.currentTimeMillis()
        val wav = File(c.cacheDir, "kino-sound.wav")
        try {
            val cut = s.list?.let { StreamProxy.part(it, from.toDouble(), to.toDouble()) }
            val real = cut?.second ?: from.toDouble()
            val src = cut?.first ?: if (s.http && s.ref.startsWith("http")) StreamProxy.wrap(s.url, s.ref, quiet = true) else s.url
            fun print(x: ShortArray) = if (part < 0) SoundBrain.print(x, x.size, (real * 1000).toLong(), 0, null) else SoundBrain.print(x, x.size, (real * 1000).toLong(), part, brain(c), school(c), adSchool(c))
            val enough = SoundBrain.RATE * 2L * minOf(20, (to - from) * 2 / 3)
            // сервер мог оборвать соединение на первом же запросе — до трёх попыток
            for (k in 0..2) {
                record(c, src, if (cut == null) from else 0, to - from, wav, if (soon != null && to - from > SOON + 40) ({
                    val x = read(wav, SOON); if (x.size > SoundBrain.RATE * (SOON - 5)) print(x)?.let(soon)
                }) else null)
                if (wav.length() > enough || !s.http) break
                log("звука ${wav.length()} байт — ещё раз"); Thread.sleep(1500L * (k + 1))
            }
            val pcm = read(wav, to - from + 12)
            val t1 = System.currentTimeMillis()
            if (pcm.size * 2L < enough) throw java.io.IOException("звука нет: ${wav.length()} байт")
            val p = print(pcm)!!
            val tmp = File(f.path + ".tmp"); java.io.DataOutputStream(tmp.outputStream().buffered()).use { p.write(it) }; tmp.renameTo(f)
            p.feats?.let { q -> runCatching { java.io.DataOutputStream(File(f.path + F).outputStream().buffered()).use { q.write(it) } } }
            log("${f.extension}: ${pcm.size / SoundBrain.RATE} с звука с ${real.toInt()} с; получен за ${t1 - t0} мс, разобран за ${System.currentTimeMillis() - t1} мс")
        } finally { wav.delete() }
    }

    /**
     * Сравнили с другой серией, а общей заставки в начале нет: у длинных серий она могла начаться позже, чем мы слушали.
     * Дослушиваем ещё несколько минут (один раз на серию) и приставляем к отпечатку.
     */
    private fun deeper(c: Context, dir: File, r: Req, head: File) {
        val mark = File(dir, hash(r.ep) + ".deep"); if (mark.exists() || loose(r)) return
        val p = load(head) ?: return
        val (same, heard) = compare(p, others(dir, hash(r.ep), I), 240_000)
        if (!heard || own(p, same).isNotEmpty()) return
        val (url, ref) = light(r)
        val list = if (url.startsWith("http")) StreamProxy.playlist(url, ref) else null
        val dur = list?.let { (it.total * 1000).toLong() }?.takeIf { it > 0 } ?: r.durMs.takeIf { it > 0 } ?: r.about
        val from = ((p.fromMs + p.lenMs) / 1000).toInt(); val to = minOf(DEEP.toLong(), dur / 2000).toInt()
        if (dur <= 35 * 60_000 || to - from < 60 || from < HEAD - 30) return
        if (url.startsWith("http") && list == null && !freeNet(c)) return   // файл целиком через мобильный интернет — дождёмся Wi‑Fi
        val wav = File(c.cacheDir, "kino-sound.wav")
        try {
            val cut = list?.let { StreamProxy.part(it, from.toDouble(), to.toDouble()) }
            val src = cut?.first ?: if (url.startsWith("http") && ref.startsWith("http")) StreamProxy.wrap(url, ref, quiet = true) else url
            record(c, src, if (cut == null) from else 0, to - from, wav)
            val pcm = read(wav, to - from + 12)
            if (pcm.size < SoundBrain.RATE * 40) { log("дальше: звука нет"); return }
            val q = SoundBrain.print(pcm, pcm.size, ((cut?.second ?: from.toDouble()) * 1000).toLong(), 0, null)!!
            val tmp = File(head.path + ".tmp"); java.io.DataOutputStream(tmp.outputStream().buffered()).use { p.plus(q).write(it) }; tmp.renameTo(head)
            mark.createNewFile()
            log("дальше: дослушал до ${(q.fromMs + q.lenMs) / 1000} с")
        } finally { wav.delete() }
    }

    /** Ссылка с самым лёгким качеством: звук тот же, трафика меньше. */
    private fun light(r: Req): Pair<String, String> {
        if (!r.url.startsWith("http") || !LinkResolver.needsResolve(r.url)) return r.url to r.ref
        val q = LinkResolver.resolve(r.url, r.ref).filter { it.url != null }.minByOrNull { if (it.height > 0) it.height else 9999 }
        return (q?.let { it.audio ?: it.url!! } ?: r.url) to r.ref
    }

    /** Отпечатки начала и конца в файлы. Возвращает причину, если послушать нельзя. */
    private fun listen(c: Context, r: Req, head: File, tail: File, soon: (SoundPrint) -> Unit, headDone: () -> Unit): String {
        val s = source(r); val url = s.url; val ref = s.ref; val http = s.http; val list = s.list
        var budget = Long.MAX_VALUE   // байт на начало серии
        if (http && list == null) {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            // у файла нет лёгкого варианта: пришлось бы качать начало серии целиком ещё раз
            if (cm.isActiveNetworkMetered && !prefs(c).getBoolean("ai_mobile", false)) budget = METERED
        }
        val dur = list?.let { (it.total * 1000).toLong() }?.takeIf { it > 0 } ?: r.durMs
        if (dur in 1 until 150_000) return "Серия слишком короткая"
        var headSec = if (dur > 0) minOf((if (dur > 35 * 60_000) LONG else HEAD).toLong(), dur / 2000).toInt() else if (r.about > 35 * 60_000) LONG else HEAD
        var tailMax = TAIL
        if (budget < Long.MAX_VALUE) {
            val size = StreamProxy.size(url, ref)
            val fit = if (size > 0 && dur > 0) minOf(budget * (dur / 1000) / size, 100_000L).toInt() else 0   // на сколько секунд хватает
            if (fit < 90) return "Жду Wi‑Fi: видео одним большим файлом"
            headSec = minOf(headSec, fit); tailMax = minOf(TAIL, fit - headSec)
        }
        if (!head.exists()) { take(c, s, 0, headSec, head, ThemeNet.HEAD, soon); headDone() }
        if (tailMax < 60) return "Конец серии послушаю через Wi‑Fi"
        if (dur > 0 && !tail.exists()) { val end = (dur / 1000).toInt(); take(c, s, end - minOf(tailMax, end * 35 / 100), end, tail, ThemeNet.TAIL) }
        return ""
    }

    private fun brain(c: Context) = net ?: c.assets.open("theme.bin").use { it.readBytes() }.let { b ->
        // уроки привязаны к сети: с новой сетью в обновлении признаки другие, учимся заново
        school = SoundSchool(File(c.filesDir, "sound-school.bin"), java.util.zip.CRC32().apply { update(b) }.value)
        adSchool = SoundSchool(File(c.filesDir, "sound-school-ad.bin"), java.util.zip.CRC32().apply { update(b) }.value, forAds = true)
        ThemeNet(ByteBuffer.wrap(b)).also { net = it } }

    /** Второй, немой VLC пишет звук отрезка в файл (16 кГц, один канал) — быстрее, чем он звучит, и любой формат, который играет Kino. */
    private fun record(c: Context, url: String, from: Int, secs: Int, out: File, soon: (() -> Unit)? = null) {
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
            var early = soon
            var last = 0L; var moved = System.currentTimeMillis(); val start = moved
            while (!end.await(250, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                val n = out.length(); val now = System.currentTimeMillis()
                if (n != last) { last = n; moved = now }
                if (n > (SOON + 1L) * SoundBrain.RATE * 2) early?.let { early = null; runCatching { it() } }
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
