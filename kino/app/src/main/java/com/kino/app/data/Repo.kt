package com.kino.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object Repo {
    private lateinit var dir: File
    // Списки и словари ниже меняют сразу синхронизация, плеер и экраны — поэтому потокобезопасные
    // (обычные падали «ConcurrentModificationException», если два изменения совпадали)
    val titles: MutableList<Title> = java.util.concurrent.CopyOnWriteArrayList()
    /** Прогресс по URL серии. */
    val progress: MutableMap<String, Progress> = java.util.concurrent.ConcurrentHashMap()

    /** История открытых файлов/ссылок (позиция — в progress). */
    /** page — страница сайта, с которой открыто видео (для «Открыть на сайте»). */
    /** [ep] — серия на сайте («2 сезон · 5 серия»), [voice] — озвучка; для «Продолжить просмотр». */
    data class Recent(val uri: String, var name: String, var time: Long, var page: String = "", var ep: String = "", var voice: String = "")

    /** Запомнить серию и озвучку у записи истории (сайты). */
    fun recentMeta(uri: String, ep: String, voice: String) {
        val r = recent.firstOrNull { it.uri == uri } ?: return
        if (r.ep == ep && r.voice == voice) return
        r.ep = ep; r.voice = voice; saveRecent()
    }
    val recent: MutableList<Recent> = java.util.concurrent.CopyOnWriteArrayList()

    /**
     * Одно и то же видео — одна запись в истории. Ссылки на поток с сайтов меняются при каждом открытии
     * (одноразовый токен), поэтому «одно и то же» определяем по странице сайта, а без неё — по ссылке без параметров.
     * У некоторых сайтов каждая серия — своя страница («…/6-sezon/5-seriya», Юпикс): ключ общий на сериал,
     * иначе каждая серия ложилась в историю отдельной карточкой.
     */
    fun recentKey(uri: String, page: String): String =
        if (page.startsWith("http")) "p:" + seriesPage(page) else "u:" + bare(uri)

    private val EP_PATH = Regex("""/(?:\d{1,2}-(?:sezon|season)|(?:sezon|season)-?\d{1,2})/(?:\d{1,4}-(?:seriya|seria|serija|episode)|(?:seriya|seria|serija|episode)-?\d{1,4})$""", RegexOption.IGNORE_CASE)

    /** Адрес страницы сериала: без «сезон/серия» в конце; у остальных страниц — как есть. */
    fun seriesPage(page: String): String {
        val p = page.substringBefore('#').trimEnd('/')
        if (!p.contains("seri", true) && !p.contains("episode", true)) return p   // быстрый выход: ключ считается часто
        return p.substringBefore('?').trimEnd('/').let { b -> EP_PATH.find(b)?.let { b.substring(0, it.range.first) } } ?: p
    }

    // ключ считается для каждой записи истории много раз (синхронизация, избранное, главная) — регулярное выражение
    // собираем один раз и помним последние ответы: на проекторе сотни вызовов подряд вешали экран больше 6 секунд
    private val YT_ID = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/live/|/embed/)([A-Za-z0-9_-]{6,})""")
    private val bareCache = object : LinkedHashMap<String, String>(512, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?) = size > 3000
    }

    /**
     * Ссылка без одноразовых параметров. У YouTube видео задаётся параметром (watch?v=…),
     * его оставляем — иначе все ролики считались бы одним и в истории оставался только последний.
     */
    fun bare(uri: String): String {
        synchronized(bareCache) { bareCache[uri] }?.let { return it }
        val r = run {
            if (com.kino.app.player.YouTube.isYoutube(uri)) {
                val id = YT_ID.find(uri)?.groupValues?.get(1)
                if (id != null) return@run "youtube:$id"
            }
            uri.substringBefore('?').substringBefore('#')
        }
        synchronized(bareCache) { bareCache[uri] = r }
        return r
    }

    fun touchRecent(uri: String, name: String, page: String = "") {
        val old = recent.firstOrNull { it.uri == uri }
        val pg = page.ifBlank { old?.page.orEmpty() }
        val key = recentKey(uri, pg)
        // серия и озвучка — от прежней записи, если это то же видео: иначе номер терялся при каждом запуске
        val same = old ?: recent.firstOrNull { it.name == name && recentKey(it.uri, it.page) == key }
        recent.removeWhere { it.uri == uri || recentKey(it.uri, it.page) == key }
        recent.add(0, Recent(uri, name, System.currentTimeMillis(), pg).apply { if (same != null) { ep = same.ep; voice = same.voice } })
        recent.trimTo(400)   // общая для Kino и YouTube — запас, чтобы YouTube не вытеснял фильмы
        saveRecent()
    }

    /** Сохранённая позиция видео — самая свежая среди всех ключей (ссылка, ссылка без токена, страница+название). */
    fun savedPosition(uri: String, name: String, page: String): Progress? =
        progressKeys(uri, name, page, forRead = true).mapNotNull { progress[it] }.maxByOrNull { it.time }

    /**
     * Ключи позиции. Ссылки на видео у сайтов одноразовые, а название бывает разным
     * («Леди Баг · Сезон 2, Серия 4» из списка серий, «…2 сезон 4 серия» из заголовка страницы) —
     * поэтому ещё ключ «страница + сезон/серия», а если серии в названии нет — последняя позиция на странице.
     */
    fun progressKeys(uri: String, name: String, page: String, forRead: Boolean = false): List<String> {
        val keys = mutableListOf(uri)
        if (uri.startsWith("http")) keys += "url:" + bare(uri)
        if (page.startsWith("http")) {
            val pg = page.substringBefore('#').trimEnd('/')
            keys += "page:" + page.substringBefore('#') + "|" + name
            val ep = epTag(name)
            if (ep != null) keys += "ep:$pg|$ep"
            // без номера серии читаем последнюю позицию страницы; пишем её всегда
            if (!forRead || ep == null) keys += "last:$pg"
        }
        return keys
    }

    /** За сколько до конца серия считается досмотренной (и появляется плашка «Следующая серия»): титры. */
    fun tailMs(dur: Long): Long = when {
        dur < 30_000 -> 0L
        dur >= 15 * 60_000 -> maxOf(120_000L, dur * 8 / 100)
        else -> dur * 13 / 100
    }
    fun seen(pos: Long, dur: Long) = dur > 0 && pos > dur * 0.92 || dur >= 30_000 && pos >= dur - tailMs(dur)

    /** Серия с сайта просмотрена? [page] — страница этой серии. */
    fun epWatched(name: String, page: String): Boolean = epKey(name, page)?.let { progress[it]?.watched } == true

    fun setEpWatched(name: String, page: String, on: Boolean) {
        val k = epKey(name, page) ?: return
        val p = progress.getOrPut(k) { Progress() }
        p.watched = on; p.time = System.currentTimeMillis(); p.position = 0
        saveProgress()
    }

    /** Ключ серии: «страница + сезон/серия»; номера в подписи нет — «страница + подпись». */
    private fun epKey(name: String, page: String): String? {
        if (!page.startsWith("http")) return null
        val tag = epTag(name) ?: return "page:" + page.substringBefore('#') + "|" + name
        return "ep:" + page.substringBefore('#').trimEnd('/') + "|" + tag
    }

    private val SEASON = Regex("""(?:сезон|season)\s*(\d{1,2})|(\d{1,2})\s*-?\s*(?:й\s*)?(?:сезон|season)""")
    /** «1–26 серия» и «серия 1-26» — сколько серий вышло, а не номер: такое не берём. */
    private val EPISODE = Regex("""(?:серия|эпизод|episode)\s*(\d{1,3})(?!\d)(?!\s*[-–—]\s*\d{1,3}(?![\dp]))|""" +
        """(?<!\d)(?<!\d[-–—,])(?<!\d\s?[-–—,]\s)(\d{1,3})\s*-?\s*(?:я\s*)?(?:серия|эпизод)""")

    /** «s2e4» из «Сезон 2, Серия 4», «2 сезон 4 серия», «S02E04»; null — номера серии нет. */
    fun epTag(name: String): String? {
        val t = name.lowercase()
        Regex("""\bs(\d{1,2})\s*e(\d{1,3})\b""").find(t)?.let { return "s${it.groupValues[1].toInt()}e${it.groupValues[2].toInt()}" }
        val m = SEASON.find(t)
        val s = m?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toInt() ?: 0
        // сезон убираем: «Сезон 1, 25 серия» — это не перечисление «1, 25»
        val e = EPISODE.find(if (m == null) t else t.replaceRange(m.range, "|"))
            ?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.toInt() ?: return null
        return "s${s}e$e"
    }

    /**
     * Удалённое из истории (ключ видео → когда удалили; «*» — когда очистили всю историю).
     * Нужно, чтобы синхронизация с другими устройствами и облаком не возвращала удалённое обратно.
     */
    val deleted: MutableMap<String, Long> = java.util.concurrent.ConcurrentHashMap()

    fun isDeleted(uri: String, page: String, time: Long): Boolean =
        (deleted["*"] ?: 0L) >= time || (deleted[recentKey(uri, page)] ?: 0L) >= time ||
            (page.startsWith("http") && (deleted["p:" + page.substringBefore('#').trimEnd('/')] ?: 0L) >= time)   // удалено старой версией — ключ был у серии

    fun removeRecent(uri: String) {
        val now = System.currentTimeMillis()
        val r = recent.firstOrNull { it.uri == uri }
        val key = recentKey(uri, r?.page.orEmpty())
        deleted[key] = now
        recent.removeWhere { it.uri == uri || recentKey(it.uri, it.page) == key }
        saveRecent(); saveDeleted()
    }

    fun clearRecent() {
        deleted.clear(); deleted["*"] = System.currentTimeMillis()
        recent.clear(); saveRecent(); saveDeleted()
    }

    fun saveDeleted() = write("recent_deleted.json", JSONObject().apply { deleted.forEach { (k, v) -> put(k, v) } }.toString())

    /** Пометки об удалении с другого устройства: берём более поздние и убираем удалённое у себя. */
    fun mergeDeleted(o: JSONObject?): Boolean {
        if (o == null) return false
        var ch = false
        o.keys().forEach { k -> val t = o.optLong(k); if (t > (deleted[k] ?: 0L)) { deleted[k] = t; ch = true } }
        if (!ch) return false
        recent.removeWhere { isDeleted(it.uri, it.page, it.time) }
        saveDeleted(); saveRecent()
        return true
    }

    // ---------------- Избранное (то, что смотрю: видео с сайтов, файлы, ссылки) ----------------
    // Ключ — как у истории (страница сайта или ссылка без параметров): у сериала это вся страница, открываем последнюю серию.
    // Хранится отдельно от истории — не пропадает, когда историю чистят или она обрезается.
    class Fav(val r: Recent, val t: Long)
    val favs: MutableMap<String, Fav> = java.util.concurrent.ConcurrentHashMap()
    /** Убранные из избранного: ключ → когда (чтобы синхронизация не вернула). */
    val favDel: MutableMap<String, Long> = java.util.concurrent.ConcurrentHashMap()

    private fun pageOf(uri: String) = recent.firstOrNull { it.uri == uri }?.page.orEmpty()
    fun isFav(uri: String, page: String = pageOf(uri)) = recentKey(uri, page) in favs

    /** Добавить/убрать. @return true — теперь в избранном. */
    fun toggleFav(uri: String, name: String, page: String = pageOf(uri)): Boolean {
        val k = recentKey(uri, page); val now = System.currentTimeMillis()
        val on = if (k in favs) { favs.remove(k); favDel[k] = now; false }
        else {
            val r = recent.firstOrNull { recentKey(it.uri, it.page) == k }
            favs[k] = Fav((r ?: Recent(uri, name, now, page)).copy(), now); favDel.remove(k); true
        }
        saveFavs(); return on
    }

    /** Для полки на главной: свежая запись из истории (последняя серия), иначе сохранённая; недавно смотренное — первым. */
    fun favList(): List<Recent> {
        val byKey = HashMap<String, Recent>()
        recent.forEach { r -> val k = recentKey(r.uri, r.page); if (k !in byKey) byKey[k] = r }
        return favs.map { (k, f) -> byKey[k] ?: f.r }.sortedByDescending { it.time }
    }

    fun favsJson(): JSONObject = JSONObject().put("items", JSONArray().apply {
        favs.values.forEach { f -> val r = f.r
            put(JSONObject().put("u", r.uri).put("n", r.name).put("t", r.time).put("p", r.page).put("e", r.ep).put("v", r.voice).put("a", f.t)) }
    }).put("del", JSONObject().apply { favDel.forEach { (k, v) -> put(k, v) } })

    private fun readFavs(o: JSONObject): Pair<List<Fav>, Map<String, Long>> {
        val items = o.optJSONArray("items").objects().map {
            Fav(Recent(it.optString("u"), it.optString("n"), it.optLong("t"), it.optString("p"), it.optString("e"), it.optString("v")), it.optLong("a")) }
            .filter { it.r.uri.isNotBlank() }
        val d = o.optJSONObject("del")?.let { d -> d.keys().asSequence().associateWith { d.optLong(it) } } ?: emptyMap()
        return items to d
    }

    fun saveFavs() {
        val old = System.currentTimeMillis() - 180L * 24 * 3600 * 1000
        favDel.entries.removeAll { it.value < old }
        write("favs.json", favsJson().toString())
    }

    /** Слияние с другим устройством: что новее — добавление или удаление. @return true, если что-то изменилось */
    fun mergeFavs(o: JSONObject?): Boolean {
        if (o == null) return false
        val (items, del) = readFavs(o)
        var ch = false
        del.forEach { (k, t) ->
            if ((favDel[k] ?: 0L) < t) { favDel[k] = t; ch = true }
            val f = favs[k]; if (f != null && f.t <= t) { favs.remove(k); ch = true }
        }
        items.forEach { f ->
            val k = recentKey(f.r.uri, f.r.page)
            if (k in favs || (favDel[k] ?: 0L) >= f.t) return@forEach
            favs[k] = f; favDel.remove(k); ch = true
        }
        if (ch) saveFavs()
        return ch
    }

    fun saveRecent() = write("recent.json", JSONArray().apply {
        recent.forEach { put(JSONObject().put("u", it.uri).put("n", it.name).put("t", it.time).put("p", it.page).put("e", it.ep).put("v", it.voice)) }
    }.toString())

    fun init(ctx: Context) {
        if (::dir.isInitialized) return
        dir = ctx.filesDir
        load()
    }

    /** Личные файлы (история, прогресс) — у каждого профиля свои; каталог общий. */
    private val personal = setOf("recent.json", "progress.json", "recent_deleted.json", "favs.json")

    private fun file(name: String): File {
        val base = name.removeSuffix(".tmp")
        val pid = Profiles.currentId
        return if (base in personal && pid != "main") File(dir, "p_${pid}_$name") else File(dir, name)
    }

    /** Переключение профиля: загрузить его историю и прогресс. */
    fun reloadPersonal() {
        progress.clear(); recent.clear(); deleted.clear(); favs.clear(); favDel.clear()
        load()
    }

    private fun load() {
        flush(null)
        titles.clear(); progress.clear(); recent.clear(); deleted.clear(); favs.clear(); favDel.clear()
        runCatching {
            val f = file("titles.json")
            if (f.exists()) JSONArray(f.readText()).objects().forEach { titles += Title.from(it) }
        }
        runCatching {
            val f = file("recent.json")
            if (f.exists()) JSONArray(f.readText()).objects().forEach {
                recent += Recent(it.optString("u"), it.optString("n"), it.optLong("t"), it.optString("p"), it.optString("e"), it.optString("v"))
            }
            // старые повторы: оставляем самую свежую запись каждого видео
            val seen = HashSet<String>()
            recent.sortSafe(compareByDescending { it.time })
            recent.removeWhere { !seen.add(recentKey(it.uri, it.page)) }
        }
        runCatching {
            val f = file("favs.json")
            if (f.exists()) { val (items, d) = readFavs(JSONObject(f.readText()))
                items.forEach { favs[recentKey(it.r.uri, it.r.page)] = it }; favDel.putAll(d) }
        }
        runCatching {
            val f = file("recent_deleted.json")
            if (f.exists()) { val o = JSONObject(f.readText()); o.keys().forEach { k -> deleted[k] = o.optLong(k) } }
        }
        runCatching {
            val f = file("progress.json")
            if (f.exists()) {
                val o = JSONObject(f.readText())
                o.keys().forEach { k -> o.optJSONObject(k)?.let { progress[k] = Progress.from(it) } }
            }
        }
    }

    // ---- запись на диск: в фоне, по очереди, только последняя версия каждого файла ----
    // (раньше писали прямо в том потоке, что позвал, часто в главном: на медленной памяти проектора экран подвисал)
    private val pending = LinkedHashMap<File, String>()
    private val writeLock = Any()
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "repo-write") }

    private fun write(name: String, text: String) {
        val f = file(name)   // путь — сейчас: после смены профиля запись уйдёт в файл старого профиля, как и должна
        val queued = synchronized(pending) { pending.put(f, text) != null }
        if (!queued) writer.execute { flush(f) }
    }

    /** Записать ждущее: [only] — один файл, null — все (перед чтением с диска). */
    private fun flush(only: File?) = synchronized(writeLock) {
        while (true) {
            val f = synchronized(pending) { if (only != null) only.takeIf { it in pending } else pending.keys.firstOrNull() } ?: break
            val text = synchronized(pending) { pending.remove(f) } ?: continue
            runCatching { val tmp = File(f.path + ".tmp"); tmp.writeText(text); if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) } }
                .onFailure { android.util.Log.w("KinoRepo", "не записан ${f.name}: $it") }
            if (only != null) break
        }
    }

    /** Убрать подходящие одним действием (Kotlin removeAll по шагам ломался, если список меняли в это время). */
    fun <T> MutableList<T>.removeWhere(p: (T) -> Boolean): Boolean = filter(p).let { it.isNotEmpty() && removeAll(it) }
    fun <T> MutableList<T>.trimTo(n: Int) { while (size > n) runCatching { removeAt(lastIndex) } }
    /** Сортировка списка, которую не ломает Android 5–6 (там она шла через iterator.set — у потокобезопасного списка его нет). */
    fun <T> MutableList<T>.sortSafe(c: Comparator<in T>) {
        if (android.os.Build.VERSION.SDK_INT >= 24) sortWith(c) else { val s = sortedWith(c); clear(); addAll(s) }
    }

    fun save() = write("titles.json", JSONArray().apply { titles.forEach { put(it.toJson()) } }.toString())

    fun saveProgress() = write("progress.json", JSONObject().apply {
        progress.forEach { (k, v) -> put(k, v.toJson()) }
    }.toString())

    fun get(id: String?) = titles.firstOrNull { it.id == id }

    fun upsert(t: Title) {
        val i = titles.indexOfFirst { it.id == t.id }
        if (i >= 0) titles[i] = t else titles.add(0, t)
        save()
    }

    fun delete(id: String) {
        titles.removeWhere { it.id == id }
        save()
    }

    /** Обновить тайтлы из каталога, сохранив статус, избранное и историю просмотра. */
    fun mergeCatalog(list: List<Title>): Int {
        list.forEach { n ->
            val i = titles.indexOfFirst { it.id == n.id }
            if (i >= 0) {
                val o = titles[i]
                n.status = o.status; n.favorite = o.favorite; n.addedAt = o.addedAt
                if (n.poster.isBlank()) n.poster = o.poster
                if (n.description.isBlank()) n.description = o.description
                if (n.genres.isBlank()) n.genres = o.genres
                if (n.year.isBlank()) n.year = o.year
                if (n.rating.isBlank()) n.rating = o.rating
                if (n.backdrop.isBlank()) n.backdrop = o.backdrop
                if (n.tmdbId == 0) n.tmdbId = o.tmdbId
                n.lastWatchedAt = o.lastWatchedAt; n.lastEpisodeUrl = o.lastEpisodeUrl; n.lastSourceId = o.lastSourceId
                titles[i] = n
            } else titles.add(0, n)
        }
        save()
        return list.size
    }

    /** Все жанры каталога, по частоте. */
    fun allGenres(): List<String> =
        titles.flatMap { it.genreList }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    /** Тайтлы «Продолжить просмотр». */
    fun continueList(): List<Title> =
        titles.filter { it.lastWatchedAt > 0 && it.status != ListStatus.COMPLETED && it.status != ListStatus.DROPPED }
            .sortedByDescending { it.lastWatchedAt }

    fun search(q: String): List<Title> {
        val s = q.trim().lowercase()
        if (s.isEmpty()) return emptyList()
        return titles.filter {
            it.name.lowercase().contains(s) || it.originalName.lowercase().contains(s) ||
                it.genres.lowercase().contains(s) || it.year == s
        }
    }

    fun isWatched(url: String) = progress[url]?.watched == true

    fun setWatched(t: Title, src: Source, index: Int, watched: Boolean) {
        val ep = src.episodes.getOrNull(index) ?: return
        val p = progress.getOrPut(ep.url) { Progress() }
        p.watched = watched
        p.time = System.currentTimeMillis()
        if (watched) p.position = 0
        if (watched && index == src.episodes.lastIndex && t.status == ListStatus.WATCHING) {
            t.status = ListStatus.COMPLETED
            save()
        }
        saveProgress()
    }

    /** Сколько серий (по номеру) просмотрено хотя бы в одном источнике. */
    fun watchedCount(t: Title): Int =
        (0 until t.episodeCount).count { i -> t.sources.any { s -> s.episodes.getOrNull(i)?.let { isWatched(it.url) } == true } }

    fun exportJson(): String = JSONObject()
        .put("app", "Kino").put("version", 1)
        .put("titles", JSONArray().apply { titles.forEach { put(it.toJson()) } })
        .put("progress", JSONObject().apply { progress.forEach { (k, v) -> put(k, v.toJson()) } })
        .toString(2)

    /** @return число импортированных тайтлов */
    fun importJson(text: String, merge: Boolean): Int {
        val root = text.trim()
        val arr: JSONArray
        var prog: JSONObject? = null
        if (root.startsWith("[")) arr = JSONArray(root) else {
            val o = JSONObject(root)
            arr = o.optJSONArray("titles") ?: JSONArray()
            prog = o.optJSONObject("progress")
        }
        val imported = arr.objects().map { Title.from(it) }
        if (!merge) { titles.clear(); progress.clear() }
        imported.forEach { t ->
            val i = titles.indexOfFirst { it.id == t.id }
            if (i >= 0) titles[i] = t else titles += t
        }
        prog?.let { o -> o.keys().forEach { k -> o.optJSONObject(k)?.let { progress[k] = Progress.from(it) } } }
        save(); saveProgress()
        return imported.size
    }
}
