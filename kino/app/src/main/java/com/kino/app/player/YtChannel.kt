package com.kino.app.player

import org.json.JSONArray
import org.json.JSONObject

/**
 * Страница канала как в приложении YouTube: шапка (баннер, аватар, имя, @handle, подписчики, видео, описание, ссылки),
 * вкладки (Главная · Видео · Shorts · Трансляции · Плейлисты · Записи), фильтры-чипы (Новые · Популярные · Старые),
 * продолжение списка. Всё — из того же ответа YouTube, что видит youtube.com (InnerTube «browse»), со входом или без.
 */
object YtChannel {
    data class Header(
        val id: String, val name: String, val handle: String, val avatar: String?, val banner: String?,
        val subs: String, val videos: String, val description: String, val links: String, val verified: Boolean
    )
    data class Tab(val title: String, val params: String, val kind: Kind)
    enum class Kind { HOME, VIDEOS, SHORTS, LIVE, PLAYLISTS, POSTS, OTHER }
    data class Chip(val text: String, val token: String, val selected: Boolean)

    sealed class Item {
        data class Featured(val v: YouTube.Vid, val views: String, val when_: String) : Item()
        data class Video(val v: YouTube.Vid) : Item()
        data class Short(val id: String, val title: String, val views: String, val thumb: String?) : Item()
        data class Playlist(val id: String, val title: String, val thumb: String?, val count: String, val line1: String, val line2: String) : Item()
        data class Post(val p: YtAccount.Post) : Item()
        data class Shelf(val title: String, val items: List<Item>) : Item()
    }

    data class Page(val items: List<Item>, val chips: List<Chip>, val next: String?)
    data class Opened(val header: Header, val tabs: List<Tab>, val home: Page)

    /** Ссылка канала (/@имя, /channel/UC…, /c/…, /user/…) → UC-идентификатор. */
    fun resolve(url: String): String {
        Regex("/channel/(UC[\\w-]{22})").find(url)?.let { return it.groupValues[1] }
        if (url.startsWith("UC") && url.length == 24) return url
        val u = if (url.startsWith("http")) url else "https://www.youtube.com/" + url.trimStart('/')
        val r = YtAccount.api("navigation/resolve_url", JSONObject().put("url", u))
        val id = r.optJSONObject("endpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
        if (id.startsWith("UC")) return id
        return YtAccount.channelId(url) ?: error("Не нашёл канал")
    }

    fun open(url: String): Opened {
        val id = resolve(url)
        val r = YtAccount.api("browse", JSONObject().put("browseId", id))
        return Opened(header(id, r), tabs(r), page(r, Kind.HOME))
    }

    fun tab(id: String, t: Tab): Page {
        val r = YtAccount.api("browse", JSONObject().put("browseId", id).put("params", t.params))
        return page(r, t.kind)
    }

    /** Чип (Популярные/Старые) или «ещё» — по метке продолжения. */
    fun more(token: String, kind: Kind): Page = page(YtAccount.api("browse", JSONObject().put("continuation", token)), kind)

    /** Раздел YouTube (Трансляции, Видеоигры, Музыка…) — полки рядами, как на ТВ. */
    fun destination(browseId: String): Page = page(YtAccount.api("browse", JSONObject().put("browseId", browseId)), Kind.HOME)

    /** «Главная» YouTube: ролики + чипы тем (со входом — ваши рекомендации, без — общие). */
    fun home(): Page {
        val r = YtAccount.api("browse", JSONObject().put("browseId", "FEwhat_to_watch"))
        return Page(YtAccount.videos(r).map { Item.Video(it) }, chips(r), YtAccount.token(r))
    }
    fun homeMore(token: String): Page {
        val r = YtAccount.api("browse", JSONObject().put("continuation", token))
        return Page(YtAccount.videos(r).map { Item.Video(it) }, chips(r), YtAccount.token(r))
    }

    /** Поиск по каналу (🔍 в шапке, как в YouTube). */
    fun search(id: String, q: String): Page {
        val r = YtAccount.api("browse", JSONObject().put("browseId", id).put("params", "EgZzZWFyY2jyBgQKAloA").put("query", q))
        return page(r, Kind.VIDEOS)
    }

    // ---------------- разбор ----------------

    private fun content(o: JSONObject?): String = o?.optString("content").orEmpty()

    private fun src(o: Any?): String? {
        var best: String? = null; var bw = -1
        YtAccount.walk(o) { _, x ->
            val a = x.optJSONArray("sources") ?: x.optJSONArray("thumbnails") ?: return@walk
            for (i in 0 until a.length()) {
                val s = a.optJSONObject(i) ?: continue
                val w = s.optInt("width", 0)
                if (w > bw) { bw = w; best = s.optString("url") }
            }
        }
        return best?.let { YtAccount.fix(it) }
    }

    private fun header(id: String, r: JSONObject): Header {
        val h = r.optJSONObject("header")
        val vm = h?.optJSONObject("pageHeaderRenderer")?.optJSONObject("content")?.optJSONObject("pageHeaderViewModel")
        if (vm != null) {
            val name = content(vm.optJSONObject("title")?.optJSONObject("dynamicTextViewModel")?.optJSONObject("text"))
                .ifBlank { h.optJSONObject("pageHeaderRenderer")?.optString("pageTitle").orEmpty() }
            val parts = ArrayList<String>()
            vm.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")?.let { rows ->
                for (i in 0 until rows.length()) {
                    val ps = rows.optJSONObject(i)?.optJSONArray("metadataParts") ?: continue
                    for (j in 0 until ps.length()) content(ps.optJSONObject(j)?.optJSONObject("text")).takeIf { it.isNotBlank() }?.let { parts += it }
                }
            }
            val handle = parts.firstOrNull { it.startsWith("@") }.orEmpty()
            val subs = parts.firstOrNull { it.contains("подписч", true) || it.contains("subscriber", true) }.orEmpty()
            val vids = parts.firstOrNull { (it.contains("видео", true) || it.contains("video", true)) && it != subs }.orEmpty()
            var verified = false
            YtAccount.walk(vm.optJSONObject("title")) { k, _ -> if (k == "attachmentRuns" || k == "leadingIcon") verified = true }
            return Header(id, name, handle,
                src(vm.optJSONObject("image")), src(vm.optJSONObject("banner")),
                subs, vids,
                content(vm.optJSONObject("description")?.optJSONObject("descriptionPreviewViewModel")?.optJSONObject("description")),
                vm.optJSONObject("attribution")?.optJSONObject("attributionViewModel")?.let { a ->
                    listOf(content(a.optJSONObject("text")), content(a.optJSONObject("suffix"))).filter { it.isNotBlank() }.joinToString(" ") }.orEmpty(),
                verified)
        }
        // старая шапка
        val c4 = h?.optJSONObject("c4TabbedHeaderRenderer") ?: JSONObject()
        val md = r.optJSONObject("metadata")?.optJSONObject("channelMetadataRenderer")
        return Header(id, c4.optString("title").ifBlank { md?.optString("title").orEmpty() },
            YtAccount.text(c4.optJSONObject("channelHandleText")),
            c4.optJSONObject("avatar")?.let { YtAccount.thumb(it) }?.let { YtAccount.fix(it) },
            (c4.optJSONObject("mobileBanner") ?: c4.optJSONObject("banner"))?.let { YtAccount.thumb(it) }?.let { YtAccount.fix(it) },
            YtAccount.text(c4.optJSONObject("subscriberCountText")), YtAccount.text(c4.optJSONObject("videosCountText")),
            md?.optString("description").orEmpty(), "", c4.has("badges"))
    }

    private fun kindOf(title: String, params: String, url: String): Kind {
        val t = title.lowercase(); val u = url.lowercase()
        return when {
            u.endsWith("/featured") || t == "главная" || t == "home" -> Kind.HOME
            u.endsWith("/videos") || t == "видео" || t == "videos" -> Kind.VIDEOS
            u.endsWith("/shorts") || t == "shorts" -> Kind.SHORTS
            u.endsWith("/streams") || t.startsWith("трансл") || t == "live" -> Kind.LIVE
            u.endsWith("/playlists") || t.startsWith("плейл") || t == "playlists" -> Kind.PLAYLISTS
            u.endsWith("/posts") || u.endsWith("/community") || t == "записи" || t == "сообщество" || t == "posts" -> Kind.POSTS
            else -> Kind.OTHER
        }
    }

    private fun tabs(r: JSONObject): List<Tab> {
        val out = ArrayList<Tab>()
        val arr = r.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")?.optJSONArray("tabs")
            ?: r.optJSONObject("contents")?.optJSONObject("singleColumnBrowseResultsRenderer")?.optJSONArray("tabs") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
            val title = t.optString("title")
            val ep = t.optJSONObject("endpoint")
            val params = ep?.optJSONObject("browseEndpoint")?.optString("params").orEmpty()
            val url = ep?.optJSONObject("commandMetadata")?.optJSONObject("webCommandMetadata")?.optString("url").orEmpty()
            val k = kindOf(title, params, url)
            if (title.isBlank() || k == Kind.OTHER) continue   // «Магазин», «Подкасты», «Релизы», поиск — как в мобильном YouTube не показываем
            out += Tab(title, params, k)
        }
        if (out.none { it.kind == Kind.HOME }) out.add(0, Tab("Главная", "", Kind.HOME))
        return out
    }

    internal fun chips(r: JSONObject): List<Chip> {
        val out = ArrayList<Chip>()
        YtAccount.walk(r) { k, o ->
            if (k != "chipCloudChipRenderer" && k != "chipViewModel") return@walk
            val text = YtAccount.text(o.optJSONObject("text")).ifBlank { o.optString("text") }
            var token = ""
            YtAccount.walk(o) { kk, oo -> if (kk == "continuationCommand" && token.isEmpty()) token = oo.optString("token") }
            if (text.isNotBlank() && token.isNotBlank() && out.none { it.text == text })
                out += Chip(text, token, o.optBoolean("isSelected") || o.optString("selected") == "true")
        }
        // «Новые / Недавно обновленные» у плейлистов — меню сортировки
        if (out.isEmpty()) YtAccount.walk(r) { k, o ->
            if (k != "sortFilterSubMenuRenderer") return@walk
            val items = o.optJSONArray("subMenuItems") ?: return@walk
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                var token = ""
                YtAccount.walk(it) { kk, oo -> if (kk == "continuationCommand" && token.isEmpty()) token = oo.optString("token") }
                val title = it.optString("title")
                if (title.isNotBlank() && token.isNotBlank()) out += Chip(title, token, it.optBoolean("selected"))
            }
        }
        if (out.isNotEmpty() && out.none { it.selected }) out[0] = out[0].copy(selected = true)
        return out
    }

    private fun page(r: JSONObject, kind: Kind): Page {
        val items = ArrayList<Item>()
        val seen = HashSet<String>()
        // выбранная вкладка (или ответ-продолжение целиком)
        var root: Any = r
        r.optJSONObject("contents")?.let { c ->
            val tabs = c.optJSONObject("twoColumnBrowseResultsRenderer")?.optJSONArray("tabs")
            if (tabs != null) for (i in 0 until tabs.length()) {
                val t = tabs.optJSONObject(i)?.let { it.optJSONObject("tabRenderer") ?: it.optJSONObject("expandableTabRenderer") } ?: continue
                if (t.optBoolean("selected")) { root = t.optJSONObject("content") ?: t; break }
            }
        }
        fun add(it: Item, key: String) { if (seen.add(key)) items += it }
        fun walkItems(o: Any?, into: (Item, String) -> Unit) {
            YtAccount.walk(o) { k, x -> runCatching {   // один странный элемент не должен ломать всю страницу
                when (k) {
                    "channelVideoPlayerRenderer" -> {
                        val id = x.optString("videoId").takeIf { it.length == 11 } ?: return@walk
                        val title = YtAccount.text(x.optJSONObject("title"))
                        val v = YouTube.Vid("https://www.youtube.com/watch?v=$id", title, "", "", "https://i.ytimg.com/vi/$id/maxresdefault.jpg",
                            -1, -1, 0, "")
                        into(Item.Featured(v, YtAccount.text(x.optJSONObject("viewCountText")), YtAccount.text(x.optJSONObject("publishedTimeText"))), "f$id")
                    }
                    "shortsLockupViewModel", "reelItemRenderer" -> {
                        val id = (x.optString("entityId").removePrefix("shorts-shelf-item-").takeIf { it.length == 11 }
                            ?: x.optString("videoId").takeIf { it.length == 11 }
                            ?: Regex("shorts/([\\w-]{11})").find(x.toString())?.groupValues?.get(1)) ?: return@walk
                        val ov = x.optJSONObject("overlayMetadata")
                        val title = content(ov?.optJSONObject("primaryText")).ifBlank { YtAccount.text(x.optJSONObject("headline")) }
                        // просмотры: «574 тыс. просмотров»; если отдельной строки нет — из подписи для озвучки («…, 574 тысячи просмотров»)
                        var second = ""
                        ov?.optJSONObject("secondRow")?.optJSONArray("metadataParts")?.let { ps ->
                            second = (0 until ps.length()).mapNotNull { content(ps.optJSONObject(it)?.optJSONObject("text")).takeIf { t -> t.isNotBlank() } }.joinToString(" · ") }
                        val views = second.ifBlank { content(ov?.optJSONObject("secondaryText")) }.ifBlank { YtAccount.text(x.optJSONObject("viewCountText")) }
                            .ifBlank { x.optString("accessibilityText").substringAfterLast(", ", "").removeSuffix("\"").trim()
                                .replace(Regex("тысяч[аи]?"), "тыс.").replace(Regex("миллион(а|ов)?"), "млн").replace(Regex("миллиард(а|ов)?"), "млрд") }
                        // обложка — сама картинка Shorts (oar2), а не первый кадр из onTap
                        val th = (x.optJSONObject("thumbnailViewModel") ?: x.optJSONObject("thumbnail"))?.let { t -> src(JSONObject().put("t", t)) }
                        into(Item.Short(id, title, views, th ?: "https://i.ytimg.com/vi/$id/oar2.jpg"), "s$id")
                    }
                    "lockupViewModel" -> if (x.optString("contentType") == "LOCKUP_CONTENT_TYPE_PLAYLIST" || x.optString("contentType") == "LOCKUP_CONTENT_TYPE_PODCAST") {
                        val id = x.optString("contentId").takeIf { it.isNotBlank() } ?: return@walk
                        val meta = x.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                        val title = content(meta?.optJSONObject("title"))
                        val lines = ArrayList<String>()
                        meta?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")?.let { rows ->
                            for (i in 0 until rows.length()) {
                                val ps = rows.optJSONObject(i)?.optJSONArray("metadataParts") ?: continue
                                val line = (0 until ps.length()).mapNotNull { content(ps.optJSONObject(it)?.optJSONObject("text")).takeIf { s -> s.isNotBlank() } }
                                    .joinToString(" · ")
                                if (line.isNotBlank() && !line.contains("Посмотреть весь", true) && !line.contains("View full", true)) lines += line
                            }
                        }
                        var count = ""
                        YtAccount.walk(x.optJSONObject("contentImage")) { kk, oo -> if (kk == "thumbnailBadgeViewModel" && count.isEmpty()) count = oo.optString("text") }
                        into(Item.Playlist(id, title, src(x.optJSONObject("contentImage")?.let { ci ->
                            ci.optJSONObject("collectionThumbnailViewModel")?.optJSONObject("primaryThumbnail") ?: ci }),
                            count.replace(Regex("\\s*(видео|videos?)$", RegexOption.IGNORE_CASE), ""), lines.getOrNull(0).orEmpty(), lines.getOrNull(1).orEmpty()), "p$id")
                    } else if (x.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO") {
                        YtAccount.videos(JSONObject().put("x", JSONObject().put("lockupViewModel", x))).firstOrNull()?.let { into(Item.Video(it), "v" + it.url) }
                    }
                    "gridPlaylistRenderer", "playlistRenderer" -> {
                        val id = x.optString("playlistId").takeIf { it.isNotBlank() } ?: return@walk
                        into(Item.Playlist(id, YtAccount.text(x.optJSONObject("title")),
                            src(x.optJSONObject("thumbnailRenderer") ?: x.optJSONArray("thumbnails") ?: x.optJSONObject("thumbnail")),
                            YtAccount.text(x.optJSONObject("videoCountShortText")).ifBlank { YtAccount.text(x.optJSONObject("videoCountText")).substringBefore(' ') },
                            YtAccount.text(x.optJSONObject("shortBylineText")), YtAccount.text(x.optJSONObject("publishedTimeText"))), "p$id")
                    }
                    "videoRenderer", "gridVideoRenderer", "compactVideoRenderer" -> {
                        YtAccount.videos(JSONObject().put("x", JSONObject().put(k, x))).firstOrNull()?.let { into(Item.Video(it), "v" + it.url) }
                    }
                    else -> {}
                }
            }.onFailure { e -> android.util.Log.w("KinoYT", "channel item $k: $e") } }
        }
        if (kind == Kind.POSTS) {
            YtAccount.postsOf(if (root is JSONObject) root as JSONObject else r).forEach { items += Item.Post(it) }
        } else if (kind == Kind.HOME) {
            // Главная: видео-трейлер/закреплённое сверху, затем полки («Для вас», «Видео», «Shorts», плейлисты…)
            YtAccount.walk(root) { k, x ->
                when (k) {
                    "channelVideoPlayerRenderer" -> walkItems(JSONObject().put("a", JSONObject().put(k, x))) { it, key -> add(it, key) }
                    "shelfRenderer", "reelShelfRenderer", "richShelfRenderer" -> {
                        val title = YtAccount.text(x.optJSONObject("title")).ifBlank { x.optString("title") }
                        val inner = ArrayList<Item>()
                        walkItems(x.optJSONObject("content") ?: x.optJSONArray("items") ?: x.optJSONArray("contents")) { it, _ -> inner += it }
                        if (inner.isNotEmpty() && seen.add("shelf$title${inner.size}")) items += Item.Shelf(title, inner)
                    }
                }
            }
            if (items.isEmpty()) walkItems(root) { it, key -> add(it, key) }
        } else {
            walkItems(root) { it, key -> add(it, key) }
        }
        val list = if (kind == Kind.SHORTS) items.filterIsInstance<Item.Short>() else items
        return Page(list, chips(if (root is JSONObject) root as JSONObject else r), YtAccount.token(root))
    }
}

/** Плейлист изнутри — как в приложении YouTube: обложка, название, автор, «Плейлист • 34 видео • 25 877 просмотров», ролики. */
object YtPlaylist {
    data class Header(val id: String, val title: String, val owner: String, val ownerUrl: String, val ownerAvatar: String?,
                      val stats: String, val cover: String?, val description: String)
    /** editable — свой плейлист аккаунта: ролики можно удалять (как «Удалить из плейлиста» в YouTube) */
    data class Opened(val header: Header, val items: List<YouTube.Vid>, val next: String?, val editable: Boolean = false)

    private fun content(o: JSONObject?): String = o?.optString("content").orEmpty()

    fun idOf(url: String): String = Regex("[?&]list=([\\w-]+)").find(url)?.groupValues?.get(1) ?: url.removePrefix("VL")

    fun open(id: String): Opened {
        val r = YtAccount.api("browse", JSONObject().put("browseId", "VL$id"))
        val items = YtAccount.videos(r)
        val editable = YtAccount.signedIn() && (id == "LL" || id == "WL" || r.toString().contains("ACTION_REMOVE_VIDEO"))
        return Opened(header(id, r, items), items, YtAccount.token(r), editable)
    }

    fun more(token: String): Pair<List<YouTube.Vid>, String?> {
        val r = YtAccount.api("browse", JSONObject().put("continuation", token))
        return YtAccount.videos(r) to YtAccount.token(r)
    }

    private fun header(id: String, r: JSONObject, items: List<YouTube.Vid>): Header {
        val h = r.optJSONObject("header")
        val vm = h?.optJSONObject("pageHeaderRenderer")?.optJSONObject("content")?.optJSONObject("pageHeaderViewModel")
        var owner = ""; var ownerUrl = ""; var avatar: String? = null; var cover: String? = null
        val stats = ArrayList<String>()
        if (vm != null) {
            val title = content(vm.optJSONObject("title")?.optJSONObject("dynamicTextViewModel")?.optJSONObject("text"))
                .ifBlank { h.optJSONObject("pageHeaderRenderer")?.optString("pageTitle").orEmpty() }
            vm.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")?.let { rows ->
                for (i in 0 until rows.length()) {
                    val ps = rows.optJSONObject(i)?.optJSONArray("metadataParts") ?: continue
                    for (j in 0 until ps.length()) {
                        val part = ps.optJSONObject(j) ?: continue
                        // автор — в «стопке аватаров»: avatarStack.avatarStackViewModel.text
                        val t = content(part.optJSONObject("text")).ifBlank { content(part.optJSONObject("avatarStack")?.optJSONObject("avatarStackViewModel")?.optJSONObject("text")) }
                        var ch = ""
                        YtAccount.walk(part) { _, x -> x.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("UC") }?.let { if (ch.isEmpty()) ch = it } }
                        part.optJSONObject("avatarStack")?.let { av -> YtAccount.walk(av) { _, x ->
                            x.optJSONArray("sources")?.optJSONObject(0)?.optString("url")?.let { if (avatar == null) avatar = YtAccount.fix(it) } } }
                        when {
                            ch.isNotEmpty() && owner.isEmpty() -> { owner = t.removePrefix("от ").removePrefix("by ").trim(); ownerUrl = "https://www.youtube.com/channel/$ch" }
                            t.isNotBlank() -> stats += t
                        }
                    }
                }
            }
            YtAccount.walk(vm.optJSONObject("heroImage") ?: JSONObject()) { _, x ->
                x.optJSONArray("sources")?.let { a -> a.optJSONObject(a.length() - 1)?.optString("url")?.let { if (cover == null) cover = YtAccount.fix(it) } } }
            // автор не нашёлся в шапке — тот, чьих роликов в плейлисте больше всего
            if (owner.isEmpty()) items.filter { it.channelUrl.isNotBlank() }.groupBy { it.channelUrl }.maxByOrNull { it.value.size }
                ?.takeIf { it.value.size * 2 >= items.size }?.let { owner = it.value[0].channel; ownerUrl = it.key }
            val descr = content(vm.optJSONObject("description")?.optJSONObject("descriptionPreviewViewModel")?.optJSONObject("description"))
            return Header(id, title, owner, ownerUrl, avatar, stats.joinToString(" • "), cover ?: items.firstOrNull()?.thumb, descr)
        }
        val ph = h?.optJSONObject("playlistHeaderRenderer") ?: JSONObject()
        val ot = ph.optJSONObject("ownerText")
        ot?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
            ?.takeIf { it.startsWith("UC") }?.let { ownerUrl = "https://www.youtube.com/channel/$it" }
        YtAccount.walk(ph.optJSONObject("playlistHeaderBanner") ?: JSONObject()) { k, x -> if (k == "thumbnail" && cover == null) cover = YtAccount.thumb(x)?.let { YtAccount.fix(it) } }
        val st = listOf("Плейлист", YtAccount.text(ph.optJSONObject("numVideosText")), YtAccount.text(ph.optJSONObject("viewCountText"))).filter { it.isNotBlank() }
        return Header(id, YtAccount.text(ph.optJSONObject("title")).ifBlank { ph.optString("title") }, YtAccount.text(ot), ownerUrl, null,
            st.joinToString(" • "), cover ?: items.firstOrNull()?.thumb, YtAccount.text(ph.optJSONObject("descriptionText")))
    }
}
