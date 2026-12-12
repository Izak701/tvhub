package com.kino.app.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Поиск как в приложении YouTube: выдача по порядку (ролики, канал, полка Shorts, плейлисты,
 * «Люди также смотрят», «Люди также ищут»), фильтры (тип, дата, длительность, трансляции, сортировка),
 * бесконечная подгрузка и история запросов.
 */
object YtSearch {
    sealed class Item {
        class Video(val v: YouTube.Vid) : Item()
        class Channel(val c: YouTube.Chan, val handle: String, val meta: String) : Item()
        class Shorts(val title: String, val items: List<YouTube.Vid>) : Item()
        class Playlist(val id: String, val title: String, val thumb: String?, val count: String, val owner: String) : Item()
        class Shelf(val title: String, val items: List<YouTube.Vid>) : Item()
        class Related(val queries: List<String>) : Item()
    }
    class Page(val items: List<Item>, val next: String?)

    /** Фильтры — как в окне «Фильтры поиска» YouTube. */
    data class Filters(
        val sort: Int = 0,      // 0 релевантность, 3 популярность (просмотры), 2 дата загрузки
        val type: Int = 0,      // 0 все, 1 видео, 2 каналы, 3 плейлисты, 4 фильмы, 9 Shorts
        val date: Int = 0,      // 0 всё время, 1 час, 2 сегодня, 3 неделя, 4 месяц, 5 год
        val duration: Int = 0,  // 0 любая, 1 до 4 мин, 3 4–20 мин, 2 более 20 мин
        val live: Boolean = false
    ) {
        val empty get() = this == Filters()
        /** параметр «sp» YouTube (protobuf → base64) */
        fun param(): String? {
            if (empty) return null
            val f = ArrayList<Int>()
            if (date > 0) { f += 0x08; f += date }
            if (type > 0) { f += 0x10; f += type }
            if (duration > 0) { f += 0x18; f += duration }
            if (live) { f += 0x40; f += 1 }
            val b = ArrayList<Int>()
            if (sort > 0) { b += 0x08; b += sort }
            if (f.isNotEmpty()) { b += 0x12; b += f.size; b += f }
            return android.util.Base64.encodeToString(ByteArray(b.size) { b[it].toByte() }, android.util.Base64.NO_WRAP)
        }
    }

    fun search(q: String, f: Filters): Page {
        val body = JSONObject().put("query", q)
        f.param()?.let { body.put("params", it) }
        return parse(YtAccount.api("search", body))
    }

    fun more(token: String): Page = parse(YtAccount.api("search", JSONObject().put("continuation", token)))

    private fun parse(r: JSONObject): Page {
        val out = ArrayList<Item>()
        var next: String? = null
        val seen = HashSet<String>()
        fun scan(x: Any?) {
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) scan(x.opt(i))
                is JSONObject -> {
                    x.optJSONObject("videoRenderer")?.let { v ->
                        YtAccount.videos(JSONObject().put("x", JSONObject().put("videoRenderer", v))).firstOrNull()
                            ?.takeIf { seen.add(it.url) && "/shorts/" !in it.url }?.let { out += Item.Video(it) }
                        return
                    }
                    x.optJSONObject("channelRenderer")?.let { c -> channel(c)?.let { out += it }; return }
                    for (k in listOf("reelShelfRenderer", "gridShelfViewModel")) x.optJSONObject(k)?.let { s ->
                        val l = YtAccount.shortsOf(JSONObject().put("x", s))
                        if (l.size >= 2) out += Item.Shorts(YtAccount.text(s.optJSONObject("title")).ifBlank { "Shorts" }, l)
                        return
                    }
                    x.optJSONObject("shelfRenderer")?.let { s ->
                        val l = YtAccount.videos(s).filter { "/shorts/" !in it.url && seen.add(it.url) }
                        if (l.isNotEmpty()) out += Item.Shelf(YtAccount.text(s.optJSONObject("title")), l)
                        return
                    }
                    x.optJSONObject("horizontalCardListRenderer")?.let { h ->
                        val qs = ArrayList<String>()
                        YtAccount.walk(h) { k, o -> if (k == "searchRefinementCardRenderer") YtAccount.text(o.optJSONObject("query")).takeIf { it.isNotBlank() }?.let { qs += it } }
                        if (qs.isNotEmpty()) out += Item.Related(qs)
                        return
                    }
                    x.optJSONObject("lockupViewModel")?.let { l -> playlist(l)?.let { out += it }; return }
                    x.optJSONObject("playlistRenderer")?.let { p ->
                        val id = p.optString("playlistId")
                        if (id.isNotBlank()) out += Item.Playlist(id, YtAccount.text(p.optJSONObject("title")),
                            p.optJSONArray("thumbnails")?.optJSONObject(0)?.let { YtAccount.thumb(it) }?.let { YtAccount.fix(it) },
                            p.optString("videoCount"), YtAccount.text(p.optJSONObject("longBylineText")))
                        return
                    }
                    x.optJSONObject("continuationItemRenderer")?.let { c ->
                        c.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }?.let { next = it }
                        return
                    }
                    for (k in x.keys()) scan(x.opt(k))
                }
            }
        }
        scan(r.optJSONObject("contents") ?: r.optJSONArray("onResponseReceivedCommands") ?: r)
        if (r.has("onResponseReceivedCommands") && r.has("contents")) scan(r.optJSONArray("onResponseReceivedCommands"))
        return Page(out, next)
    }

    private fun channel(c: JSONObject): Item? {
        val id = c.optString("channelId").takeIf { it.startsWith("UC") } ?: return null
        val name = YtAccount.text(c.optJSONObject("title"))
        val avatar = c.optJSONObject("thumbnail")?.let { YtAccount.thumb(it) }?.let { YtAccount.fix(it) }
        // новая разметка: в subscriberCountText — @имя, в videoCountText — подписчики
        val a = YtAccount.text(c.optJSONObject("subscriberCountText")); val b = YtAccount.text(c.optJSONObject("videoCountText"))
        val handle = listOf(a, b).firstOrNull { it.startsWith("@") }.orEmpty()
        val meta = listOf(a, b).filter { it.isNotBlank() && !it.startsWith("@") }.joinToString(" • ")
        return Item.Channel(YouTube.Chan("https://www.youtube.com/channel/$id", name, avatar), handle, meta)
    }

    private fun playlist(l: JSONObject): Item? {
        if (l.optString("contentType") != "LOCKUP_CONTENT_TYPE_PLAYLIST") return null
        val id = l.optString("contentId").takeIf { it.isNotBlank() } ?: return null
        val md = l.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
        val title = md?.optJSONObject("title")?.optString("content").orEmpty()
        var img: String? = null; var count = ""; var owner = ""
        YtAccount.walk(l.optJSONObject("contentImage") ?: JSONObject()) { k, o ->
            o.optJSONArray("sources")?.optJSONObject(0)?.optString("url")?.let { if (img == null) img = it }
            if (k == "thumbnailBadgeViewModel" && count.isEmpty()) count = o.optString("text")
        }
        md?.optJSONObject("metadata")?.let { m -> YtAccount.walk(m) { _, o -> o.optJSONObject("text")?.optString("content")?.takeIf { it.isNotBlank() }?.let { if (owner.isEmpty()) owner = it } } }
        return Item.Playlist(id, title, img?.let { YtAccount.fix(it) }, count, owner)
    }

    // ---------- история запросов (на устройстве, как «Недавние» в YouTube) ----------
    private fun sp(c: Context) = c.getSharedPreferences("yt_search", Context.MODE_PRIVATE)
    fun history(c: Context): List<String> = runCatching {
        val a = JSONArray(sp(c).getString("hist", "[]")); (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())
    fun remember(c: Context, q: String) {
        val l = listOf(q) + history(c).filter { !it.equals(q, true) }
        sp(c).edit().putString("hist", JSONArray(l.take(60)).toString()).apply()
    }
    fun forget(c: Context, q: String) { sp(c).edit().putString("hist", JSONArray(history(c).filter { it != q }).toString()).apply() }
    fun clear(c: Context) { sp(c).edit().remove("hist").apply() }
}
