package com.kino.app.data

import android.content.Context
import com.kino.app.player.YouTube
import org.json.JSONArray
import org.json.JSONObject

/**
 * YouTube без аккаунта: подписки и «Смотреть позже» храним сами (синхронизируются между
 * устройствами вместе с настройками), ленту подписок кэшируем, чтобы экран открывался сразу.
 */
object YtStore {
    private fun sp(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // ---------- подписки ----------

    /** Настоящая ссылка на канал (в выгрузке Google бывают чужие строки — их отбрасываем). */
    fun isChannelUrl(u: String) =
        Regex("""^https?://(www\.|m\.)?youtube\.com/(channel/UC[\w-]{20,24}|@[^/?#\s]{2,}|c/[^/?#\s]+|user/[^/?#\s]+)/?$""").matches(u.trim())

    // список подписок разбираем один раз и держим в памяти (раньше — на каждую карточку и проверку)
    @Volatile private var cacheRaw: String? = null
    @Volatile private var cache: List<YouTube.Chan> = emptyList()
    @Volatile private var cacheKeys: Set<String> = emptySet()

    @Synchronized fun subs(c: Context): List<YouTube.Chan> {
        val raw = sp(c).getString("yt_subs", "[]") ?: "[]"
        if (raw == cacheRaw) return cache
        val l = runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { val o = a.getJSONObject(it); YouTube.Chan(o.getString("u"), o.optString("n"), o.optString("a").ifEmpty { null }) }
                .filter { isChannelUrl(it.url) }
        }.getOrDefault(emptyList())
        cache = l; cacheKeys = l.mapTo(HashSet()) { key(it.url) }; cacheRaw = raw
        return l
    }

    /** Аватар канала узнали позже — запоминаем. */
    fun setAvatar(c: Context, url: String, avatar: String) {
        val k = key(url)
        saveSubs(c, subs(c).map { if (key(it.url) == k) it.copy(avatar = avatar) else it })
    }

    /** Подписки из аккаунта YouTube: добавляем к своим (каналы, подписанные только в Kino, не теряются). */
    fun replaceSubs(c: Context, l: List<YouTube.Chan>) {
        val acc = l.associateBy { key(it.url) }
        // у известных каналов обновляем имя и аватар из аккаунта (поиск по таблице, а не перебором — список бывает большим)
        val mine = subs(c).map { m -> acc[key(m.url)]?.let { a -> m.copy(name = a.name.ifBlank { m.name }, avatar = a.avatar ?: m.avatar) } ?: m }
        val have = mine.mapTo(HashSet()) { key(it.url) }
        saveSubs(c, mine + l.filter { key(it.url) !in have })
        feedDirty = true
    }

    private fun saveSubs(c: Context, l: List<YouTube.Chan>) {
        val a = JSONArray()
        l.distinctBy { key(it.url) }.forEach { a.put(JSONObject().put("u", it.url).put("n", it.name).put("a", it.avatar ?: "")) }
        sp(c).edit().putString("yt_subs", a.toString()).apply()
    }

    /** Ссылки на канал бывают разные (/channel/UC…, /@имя) — сравниваем по хвосту. */
    private fun key(u: String) = u.trimEnd('/').substringAfterLast("/").lowercase()

    fun subscribed(c: Context, url: String): Boolean { subs(c); return key(url) in cacheKeys }
    fun subscribe(c: Context, ch: YouTube.Chan) { saveSubs(c, subs(c) + ch); feedDirty = true }
    fun unsubscribe(c: Context, url: String) { saveSubs(c, subs(c).filter { key(it.url) != key(url) }); feedDirty = true }

    /**
     * Импорт из Google Takeout: «YouTube и YouTube Music» → subscriptions.csv
     * (Channel Id, Channel Url, Channel Title). Возвращает число добавленных.
     */
    fun importTakeout(c: Context, text: String): Int {
        val have = subs(c)
        val seen = have.mapTo(HashSet()) { key(it.url) }
        val add = ArrayList<YouTube.Chan>()
        for (line in text.lines().drop(1)) {
            if (line.isBlank()) continue
            val cols = csv(line)
            val url = cols.getOrNull(1)?.replace("http://", "https://")?.takeIf { isChannelUrl(it) }
                ?: cols.getOrNull(0)?.takeIf { Regex("^UC[\\w-]{20,24}$").matches(it) }?.let { "https://www.youtube.com/channel/$it" } ?: continue
            val ch = YouTube.Chan(url, cols.getOrNull(2).orEmpty(), null)
            if (seen.add(key(ch.url))) add += ch
        }
        if (add.isNotEmpty()) { saveSubs(c, have + add); feedDirty = true }
        return add.size
    }

    data class Imported(val subs: Int, val later: Int, val files: Int)

    /**
     * Весь Google Takeout сразу (распакованная папка или сам .zip): находим подписки и «Смотреть позже»,
     * как бы файлы ни назывались (по-русски или по-английски) и где бы ни лежали.
     */
    fun importFiles(c: Context, files: List<Pair<String, String>>): Imported {
        var subs = 0; var later = 0; var used = 0
        for ((path, text) in files) {
            val p = path.lowercase()
            val name = p.substringAfterLast('/')
            if (!name.endsWith(".csv")) continue
            when {
                name.contains("subscription") || name.contains("подписк") -> { subs += importTakeout(c, text); used++ }
                name.contains("watch later") || name.contains("смотреть позже") || name.contains("watch_later") -> { later += importIds(c, text); used++ }
            }
        }
        return Imported(subs, later, used)
    }

    /** Плейлист Takeout: в строках — ID роликов (11 знаков). Названия подтянем позже, при показе. */
    private fun importIds(c: Context, text: String): Int {
        val have = later(c).map { Repo.bare(it.url) }.toHashSet()
        val ids = text.lines().mapNotNull { l -> csv(l).firstOrNull()?.takeIf { Regex("^[A-Za-z0-9_-]{11}$").matches(it) } }
        val add = ids.map { "https://www.youtube.com/watch?v=$it" }.filter { Repo.bare(it) !in have }.distinct()
        if (add.isEmpty()) return 0
        val a = JSONArray()
        (add.map { YouTube.Vid(it, "", "", "", null, -1, -1, 0, "") } + later(c)).take(300).forEach { a.put(toJson(it)) }
        sp(c).edit().putString("yt_later", a.toString()).apply()
        return add.size
    }

    /** Ролики без названия (из Takeout) — дописываем названия и каналы по одному, в фоне. */
    fun fillTitles(c: Context, done: () -> Unit) {
        val blank = later(c).filter { it.title.isBlank() }.take(60)
        if (blank.isEmpty()) return
        Thread {
            for (v in blank) {
                val i = runCatching { YouTube.info(v.url) }.getOrNull() ?: continue
                val l = later(c).map { if (it.url == v.url) it.copy(title = i.name, channel = i.uploaderName.orEmpty(),
                    channelUrl = i.uploaderUrl.orEmpty(), duration = i.duration) else it }
                val a = JSONArray(); l.forEach { a.put(toJson(it)) }
                sp(c).edit().putString("yt_later", a.toString()).apply()
            }
            done()
        }.start()
    }

    private fun csv(line: String): List<String> {
        val out = ArrayList<String>(); val b = StringBuilder(); var q = false
        for (ch in line) when {
            ch == '"' -> q = !q
            ch == ',' && !q -> { out += b.toString().trim(); b.clear() }
            else -> b.append(ch)
        }
        out += b.toString().trim()
        return out
    }

    // ---------- смотреть позже ----------

    fun later(c: Context): List<YouTube.Vid> = runCatching {
        val a = JSONArray(sp(c).getString("yt_later", "[]"))
        (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun isLater(c: Context, url: String) = later(c).any { Repo.bare(it.url) == Repo.bare(url) }

    fun toggleLater(c: Context, v: YouTube.Vid): Boolean {
        val l = later(c)
        val on = l.none { Repo.bare(it.url) == Repo.bare(v.url) }
        val n = if (on) listOf(v) + l else l.filter { Repo.bare(it.url) != Repo.bare(v.url) }
        val a = JSONArray(); n.take(300).forEach { a.put(toJson(it)) }
        sp(c).edit().putString("yt_later", a.toString()).apply()
        // и в «Смотреть позже» аккаунта YouTube — отовсюду, где есть эта кнопка
        com.kino.app.player.YouTube.videoId(v.url)?.takeIf { com.kino.app.player.YtAccount.signedIn() }?.let { id ->
            val app = c.applicationContext
            Thread { runCatching { com.kino.app.player.YtAccount.watchLater(id, on) }.onFailure { e ->
                android.util.Log.w("KinoYT", "later failed", e)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(app, "«Смотреть позже» не сохранилось в YouTube: ${e.message}", android.widget.Toast.LENGTH_LONG).show() }
            } }.start()
        }
        return on
    }

    // ---------- свои плейлисты (без аккаунта — хранятся в Kino) ----------

    // ---- отметки 👍/👎: Kino помнит сам (и сверяет с аккаунтом, если вы вошли) ----
    private fun rates(c: Context) = c.getSharedPreferences("yt_rate", Context.MODE_PRIVATE)
    /** 1 — нравится, -1 — не нравится, 0 — нет отметки. */
    fun rating(c: Context, url: String): Int = YouTube.videoId(url)?.let { rates(c).getInt(it, 0) } ?: 0
    fun setRating(c: Context, url: String, r: Int) {
        val id = YouTube.videoId(url) ?: return
        rates(c).edit().apply { if (r == 0) remove(id) else putInt(id, r) }.apply()
    }
    /** 🔖 — ролик в «Смотреть позже» или в любом своём плейлисте. */
    fun saved(c: Context, url: String) = isLater(c, url) || lists(c).any { inList(it, url) }

    data class Plist(val id: String, val name: String, val vids: List<YouTube.Vid>)

    fun lists(c: Context): List<Plist> = runCatching {
        val a = JSONArray(sp(c).getString("yt_lists", "[]"))
        (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            val v = o.optJSONArray("v") ?: JSONArray()
            Plist(o.getString("id"), o.optString("n"), (0 until v.length()).map { fromJson(v.getJSONObject(it)) })
        } }
    }.getOrDefault(emptyList())

    private fun saveLists(c: Context, l: List<Plist>) {
        val a = JSONArray()
        l.forEach { p -> a.put(JSONObject().put("id", p.id).put("n", p.name).put("v", JSONArray().apply { p.vids.take(500).forEach { put(toJson(it)) } })) }
        sp(c).edit().putString("yt_lists", a.toString()).apply()
    }

    fun createList(c: Context, name: String, first: YouTube.Vid?): Plist {
        val p = Plist("l" + System.currentTimeMillis(), name.trim().ifBlank { "Плейлист" }, listOfNotNull(first))
        saveLists(c, lists(c) + p); return p
    }

    fun inList(p: Plist, url: String) = p.vids.any { Repo.bare(it.url) == Repo.bare(url) }

    /** Добавить/убрать ролик в своём плейлисте; true — теперь в плейлисте. */
    fun toggleInList(c: Context, id: String, v: YouTube.Vid): Boolean {
        var on = false
        saveLists(c, lists(c).map { p ->
            if (p.id != id) p else {
                on = !inList(p, v.url)
                p.copy(vids = if (on) listOf(v) + p.vids else p.vids.filter { Repo.bare(it.url) != Repo.bare(v.url) })
            }
        })
        return on
    }

    fun deleteList(c: Context, id: String) = saveLists(c, lists(c).filter { it.id != id })

    // ---------- кэш ленты ----------

    @Volatile var feedDirty = false

    fun cachedFeed(c: Context): List<YouTube.Vid> = runCatching {
        val a = JSONArray(c.getSharedPreferences("yt_cache", Context.MODE_PRIVATE).getString("feed", "[]"))
        (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun feedAge(c: Context) = System.currentTimeMillis() - c.getSharedPreferences("yt_cache", Context.MODE_PRIVATE).getLong("at", 0L)

    fun saveFeed(c: Context, l: List<YouTube.Vid>) {
        val a = JSONArray(); l.take(200).forEach { a.put(toJson(it)) }
        c.getSharedPreferences("yt_cache", Context.MODE_PRIVATE).edit().putString("feed", a.toString()).putLong("at", System.currentTimeMillis()).apply()
        feedDirty = false
    }

    private fun toJson(v: YouTube.Vid) = JSONObject().put("u", v.url).put("t", v.title).put("c", v.channel).put("cu", v.channelUrl)
        .put("i", v.thumb ?: "").put("d", v.duration).put("v", v.views).put("dt", v.date).put("dx", v.dateText).put("av", v.avatar ?: "")

    private fun fromJson(o: JSONObject) = YouTube.Vid(o.getString("u"), o.optString("t"), o.optString("c"), o.optString("cu"),
        o.optString("i").ifEmpty { null }, o.optLong("d", -1), o.optLong("v", -1), o.optLong("dt"), o.optString("dx"),
        o.optString("av").ifEmpty { null })
}
