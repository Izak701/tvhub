package com.kino.app.player

import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Ваш аккаунт YouTube — тот, под которым вы вошли на youtube.com во встроенном браузере Kino.
 * Через него: рекомендации «Главная», ваши подписки, подписаться / отписаться так, что YouTube это учтёт.
 * Пароль Kino не видит: работает сессия браузера (как в приложении YouTube на сайте).
 */
object YtAccount {
    private const val ORIGIN = "https://www.youtube.com"
    private const val CLIENT_VERSION = "2.20251201.01.00"

    // ---------- выбор аккаунта (несколько аккаунтов Google / каналы бренда) ----------

    /** Какой из вошедших аккаунтов Google (authuser) и какой канал бренда (pageId) сейчас выбран. */
    @Volatile var authUser = "0"; private set
    @Volatile var pageId: String? = null; private set
    private var prefs: android.content.SharedPreferences? = null

    fun init(ctx: android.content.Context) {
        val p = ctx.getSharedPreferences("yt_acc", android.content.Context.MODE_PRIVATE); prefs = p
        authUser = p.getString("authuser", "0") ?: "0"; pageId = p.getString("pageid", null)
        store = ctx.getSharedPreferences("yt_saved_acc", android.content.Context.MODE_PRIVATE)
    }

    private fun setActive(u: String, page: String?) {
        authUser = u; pageId = page
        prefs?.edit()?.putString("authuser", u)?.putString("pageid", page)?.apply()
    }

    /** Аккаунт в списке «Сменить аккаунт». [signin] — адрес, по которому youtube.com сам переключает аккаунт. */
    class Acc(val name: String, val handle: String, val photo: String?, val selected: Boolean,
              val group: String, val authUser: String, val pageId: String?, val signin: String?,
              /** аккаунт, вход которого Kino сохранил у себя (переключение — без Google) */ val local: String? = null) {
        val key get() = handle.ifBlank { name }
    }

    // ---------- аккаунты, сохранённые в Kino ----------
    // Google в браузере часто держит только один вход. Поэтому Kino сам помнит вход каждого аккаунта,
    // в который вы входили, и переключается между ними подменой входа youtube.com. Хранится только на этом устройстве.

    private var store: android.content.SharedPreferences? = null

    private fun savedJson(): JSONArray = runCatching { JSONArray(store?.getString("list", "[]") ?: "[]") }.getOrDefault(JSONArray())

    /** Сохранённые в Kino аккаунты (без входа — только имена и аватарки для списка). */
    fun savedAccounts(): List<Acc> {
        val j = savedJson()
        return (0 until j.length()).mapNotNull { j.optJSONObject(it) }.map {
            Acc(it.optString("name"), it.optString("handle"), it.optString("photo").ifBlank { null }, false,
                "Другие аккаунты", "0", null, null, it.optString("key"))
        }
    }

    /** Запомнить вход текущего аккаунта (вызывать, когда [a] — тот, под которым сейчас вошли). */
    fun remember(a: Acc) {
        if (!signedIn()) return
        val c = cookies().takeIf { it.contains("SAPISID") } ?: return
        val j = savedJson(); val out = JSONArray()
        for (i in 0 until j.length()) j.optJSONObject(i)?.takeIf { it.optString("key") != a.key }?.let { out.put(it) }
        out.put(JSONObject().put("key", a.key).put("name", a.name).put("handle", a.handle).put("photo", a.photo ?: "").put("c", c)
            .put("u", a.authUser).put("p", a.pageId ?: ""))
        store?.edit()?.putString("list", out.toString())?.apply()
    }

    /** Запомнить текущий аккаунт (после входа). */
    fun rememberCurrent() {
        if (!signedIn()) return
        val l = accounts()
        (l.firstOrNull { it.selected } ?: l.firstOrNull { it.authUser == authUser && it.pageId == pageId })?.let { remember(it) }
    }

    fun forget(key: String) {
        val j = savedJson(); val out = JSONArray()
        for (i in 0 until j.length()) j.optJSONObject(i)?.takeIf { it.optString("key") != key }?.let { out.put(it) }
        store?.edit()?.putString("list", out.toString())?.apply()
    }

    /** Переключиться на сохранённый в Kino аккаунт: вход youtube.com подменяется его входом. */
    fun restore(key: String): Boolean {
        val j = savedJson()
        val o = (0 until j.length()).mapNotNull { j.optJSONObject(it) }.firstOrNull { it.optString("key") == key } ?: return false
        clearSite(listOf(ORIGIN, "https://m.youtube.com"))
        applyCookies(o.optString("c"))
        setActive(o.optString("u", "0").ifBlank { "0" }, o.optString("p").ifBlank { null })
        return signedIn()
    }

    private fun applyCookies(c: String): Int {
        val cm = CookieManager.getInstance()
        var n = 0
        c.split(';').map { it.trim() }.filter { '=' in it }.forEach { kv ->
            val name = kv.substringBefore('=')
            val attrs = if (name.startsWith("__Host-")) "; Path=/; Secure" else "; Domain=.youtube.com; Path=/; Secure"
            cm.setCookie(ORIGIN, "$kv$attrs; Max-Age=31536000"); n++
        }
        cm.flush()
        return n
    }

    private fun clearSite(sites: List<String>) {
        val cm = CookieManager.getInstance()
        for (site in sites) {
            val host = android.net.Uri.parse(site).host ?: continue
            val root = "." + host.split('.').takeLast(2).joinToString(".")
            cm.getCookie(site).orEmpty().split(';').map { it.trim().substringBefore('=') }.filter { it.isNotBlank() }.forEach { n ->
                if (n.startsWith("__Host-")) cm.setCookie(site, "$n=; Max-Age=0; Path=/; Secure")
                else { cm.setCookie(site, "$n=; Max-Age=0; Path=/"); cm.setCookie(site, "$n=; Max-Age=0; Path=/; Domain=$root"); cm.setCookie(site, "$n=; Max-Age=0; Path=/; Domain=$host") }
            }
        }
        cm.flush()
    }

    /** Все аккаунты и каналы, в которые вы вошли (как список «Сменить аккаунт» в YouTube). */
    fun accounts(): List<Acc> {
        // список «Сменить аккаунт» сайта: ВСЕ вошедшие аккаунты Google, у каждого — его каналы
        val sw = runCatching { switcher() }.getOrNull()
        // запасной: каналы текущего аккаунта Google
        val r = sw ?: runCatching { call("account/accounts_list", JSONObject()
            .put("requestType", "ACCOUNTS_LIST_REQUEST_TYPE_CHANNEL_SWITCHER").put("callCircumstance", "SWITCHING_USERS_FULL")) }
            .getOrElse { call("account/accounts_list", JSONObject()) }
        val out = ArrayList<Acc>()
        fun items(o: Any?, group: String) = walk(o) { ik, a ->
            if (ik != "accountItem" && ik != "accountItemRenderer") return@walk
            val tokens = a.optJSONObject("serviceEndpoint")?.optJSONObject("selectActiveIdentityEndpoint")?.optJSONArray("supportedTokens")
            var signin: String? = null; var page: String? = null
            if (tokens != null) for (i in 0 until tokens.length()) {
                val t = tokens.optJSONObject(i) ?: continue
                t.optJSONObject("accountSigninToken")?.optString("signinUrl")?.takeIf { it.isNotBlank() }?.let { signin = it }
                t.optJSONObject("pageIdToken")?.optString("pageId")?.takeIf { it.isNotBlank() }?.let { page = it }
            }
            val full = signin?.let { if (it.startsWith("/")) ORIGIN + it else it }
            val q = full?.let { android.net.Uri.parse(it) }
            val u = q?.getQueryParameter("authuser") ?: authUser
            page = page ?: q?.getQueryParameter("pageid")
            val name = text(a.optJSONObject("accountName"))
            if (name.isNotBlank() && out.none { it.name == name && it.authUser == u && it.pageId == page })
                out += Acc(name, text(a.optJSONObject("channelHandle")).ifBlank { text(a.optJSONObject("accountByline")) },
                    a.optJSONObject("accountPhoto")?.let { thumb(it) }?.let { fix(it) }, a.optBoolean("isSelected"), group, u, page, full)
        }
        // разделы — по аккаунту Google (в заголовке почта), в каждом — его каналы
        walk(r) { k, sec ->
            if (k != "accountSectionListRenderer") return@walk
            val h = sec.optJSONArray("header")?.optJSONObject(0) ?: sec.optJSONObject("header")
            val g = h?.optJSONObject("googleAccountHeaderRenderer")
            val group = text(g?.optJSONObject("email")).ifBlank { text(g?.optJSONObject("name")) }
            items(sec.opt("contents"), group)
        }
        if (out.isEmpty()) items(r, "")
        android.util.Log.i("KinoYT", "accounts: ${out.size} (switcher=${sw != null}), google=${out.map { it.authUser }.distinct().size}")
        return out
    }

    /** То же, что открывает сайт по «Сменить аккаунт»: /getAccountSwitcherEndpoint (ответ с защитным префиксом )]}'). */
    private fun switcher(): JSONObject {
        val a = auth() ?: throw IllegalStateException("нет входа")
        val c = URL("$ORIGIN/getAccountSwitcherEndpoint").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("Authorization", a); c.setRequestProperty("Cookie", cookies())
        c.setRequestProperty("X-Origin", ORIGIN); c.setRequestProperty("X-Goog-AuthUser", authUser)
        pageId?.let { c.setRequestProperty("X-Goog-PageId", it) }
        c.setRequestProperty("X-Youtube-Client-Name", "1"); c.setRequestProperty("X-Youtube-Client-Version", CLIENT_VERSION)
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
        val code = c.responseCode
        val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        if (code >= 400) throw IllegalStateException("switcher $code")
        val j = JSONObject(text.substring(text.indexOf('{')))
        if (!j.toString().contains("accountItem")) throw IllegalStateException("switcher: пусто")
        return j
    }

    /** Выбрать аккаунт: дальше все запросы идут от его имени. */
    fun select(a: Acc) = setActive(a.authUser, a.pageId)

    /** Выйти из YouTube в Kino: стираем вход сайта (и Google — иначе он тут же вернёт тот же аккаунт). */
    fun signOut() {
        setActive("0", null)
        clearSite(listOf(ORIGIN, "https://m.youtube.com", "https://accounts.google.com", "https://www.google.com", "https://google.com", "https://accounts.youtube.com"))
    }

    internal fun cookies(): String = runCatching { CookieManager.getInstance().getCookie(ORIGIN) }.getOrNull().orEmpty()

    private fun cookie(name: String): String? =
        cookies().split(';').map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    // ---------- вход для автотестов (только тестовый аккаунт!) ----------

    private val SNAP_SITES = listOf(ORIGIN, "https://accounts.google.com", "https://www.google.com", "https://accounts.youtube.com")

    /** Сколько аккаунтов Google сейчас вошло в Kino (каналы одного аккаунта — один). */
    fun googleCount(): Int = runCatching { accounts().map { it.authUser }.distinct().size }.getOrDefault(1).coerceAtLeast(1)

    /** Отложить весь вход (все аккаунты) — чтобы потом вернуть его без паролей. */
    fun saveSnapshot() {
        val o = JSONObject().put("u", authUser).put("p", pageId ?: "")
        val cm = CookieManager.getInstance()
        for (s in SNAP_SITES) o.put(s, cm.getCookie(s).orEmpty())
        store?.edit()?.putString("snapshot", o.toString())?.commit()
    }

    fun hasSnapshot() = store?.contains("snapshot") == true

    /** Вернуть отложенный вход всех аккаунтов. */
    fun restoreSnapshot() {
        val o = runCatching { JSONObject(store?.getString("snapshot", null) ?: return) }.getOrNull() ?: return
        clearSite(SNAP_SITES + listOf("https://m.youtube.com", "https://google.com"))
        val cm = CookieManager.getInstance()
        for (s in SNAP_SITES) {
            val host = android.net.Uri.parse(s).host ?: continue
            val root = "." + host.split('.').takeLast(2).joinToString(".")
            o.optString(s).split(';').map { it.trim() }.filter { '=' in it }.forEach { kv ->
                val n = kv.substringBefore('=')
                cm.setCookie(s, if (n.startsWith("__Host-")) "$kv; Path=/; Secure; Max-Age=31536000" else "$kv; Domain=$root; Path=/; Secure; Max-Age=31536000")
            }
        }
        cm.flush()
        setActive(o.optString("u", "0").ifBlank { "0" }, o.optString("p").ifBlank { null })
        store?.edit()?.remove("snapshot")?.commit()
    }

    /** Строка входа YouTube (куки youtube.com) — для секрета GitHub, чтобы тесты на эмуляторе шли со входом. */
    fun exportLogin(): String {
        val c = cookies()
        require(c.contains("SAPISID")) { "Сначала войдите в YouTube" }
        return "KINO1:" + android.util.Base64.encodeToString(c.toByteArray(), android.util.Base64.NO_WRAP)
    }

    /** Подставить вход из строки exportLogin() (только отладочная сборка на эмуляторе). */
    fun importLogin(s: String): Boolean {
        val raw = s.trim().removePrefix("KINO1:")
        val c = runCatching { String(android.util.Base64.decode(raw, android.util.Base64.DEFAULT)) }.getOrNull() ?: return false
        val n = applyCookies(c)
        android.util.Log.i("KinoYT", "test login: $n cookies, signedIn=${signedIn()}")
        return signedIn()
    }

    fun signedIn(): Boolean = (cookie("SAPISID") ?: cookie("__Secure-3PAPISID")) != null

    /** Заголовок, которым сайт YouTube подписывает свои запросы: SAPISIDHASH время_sha1(время SAPISID origin). */
    internal fun auth(): String? {
        val sid = cookie("SAPISID") ?: cookie("__Secure-3PAPISID") ?: return null
        val t = System.currentTimeMillis() / 1000
        fun h(v: String) = "${t}_" + MessageDigest.getInstance("SHA-1").digest("$t $v $ORIGIN".toByteArray()).joinToString("") { "%02x".format(it) }
        // как сейчас подписывает сам youtube.com: без 1P/3P-подписей часть действий (лайк, история) молча не засчитывается
        return listOfNotNull("SAPISIDHASH " + h(sid),
            cookie("__Secure-1PAPISID")?.let { "SAPISID1PHASH " + h(it) },
            cookie("__Secure-3PAPISID")?.let { "SAPISID3PHASH " + h(it) }).joinToString(" ")
    }

    private fun call(endpoint: String, body: JSONObject): JSONObject =
        call(endpoint, body, auth() ?: throw IllegalStateException("Войдите в YouTube во встроенном браузере Kino"))

    /** Запрос к YouTube: со входом, если вошли, иначе — как гость (каналы, поиск, похожие работают и так). */
    internal fun api(endpoint: String, body: JSONObject): JSONObject = call(endpoint, body, auth())

    /** Страница ленты: ролики + метка «показать ещё» (null — дальше нет). */
    class Page(val items: List<YouTube.Vid>, val next: String?)

    /** Похожие ролики со страницы просмотра (работает и без входа); cont — продолжение списка. */
    fun relatedPage(videoId: String, cont: String?): Page {
        val r = call("next", if (cont == null) JSONObject().put("videoId", videoId) else JSONObject().put("continuation", cont), auth())
        val sec = if (cont == null) r.optJSONObject("contents")?.optJSONObject("twoColumnWatchNextResults")?.optJSONObject("secondaryResults") ?: r else r
        return Page(videos(sec).filter { !it.url.endsWith(videoId) }, token(sec))
    }

    fun related(videoId: String): List<YouTube.Vid> = relatedPage(videoId, null).items

    /** Рекомендации аккаунта постранично — как бесконечная лента на YouTube. */
    fun homePage(cont: String?): Page {
        val r = call("browse", if (cont == null) JSONObject().put("browseId", "FEwhat_to_watch") else JSONObject().put("continuation", cont))
        // записи сообщества, которые YouTube сам кладёт на «Главную»
        runCatching { postsOf(r) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { homePosts = (it + homePosts).distinctBy { p -> p.channelUrl + p.text.take(60) }.take(40) }
        // чипы тем «Главной» (как в YouTube: «Все», «Музыка», «Игры»…) и полка Shorts
        if (cont == null) runCatching { YtChannel.chips(r) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { homeChips = it }
        homeShorts = runCatching { shortsOf(r) }.getOrDefault(emptyList())
        return Page(videos(r), token(r))
    }

    @Volatile var homeChips: List<YtChannel.Chip> = emptyList()
    /** Shorts из последней загруженной страницы «Главной» / «Подписок» */
    @Volatile var homeShorts: List<YouTube.Vid> = emptyList()
    @Volatile var subsShorts: List<YouTube.Vid> = emptyList()

    @Volatile var homePosts: List<Post> = emptyList()

    internal fun token(o: Any?): String? {
        var t: String? = null
        walk(o) { k, x ->
            if (k == "continuationItemRenderer") x.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand")
                ?.optString("token")?.takeIf { it.isNotBlank() }?.let { t = it }
        }
        return t
    }

    private fun call(endpoint: String, body: JSONObject, a: String?): JSONObject {
        body.put("context", JSONObject().put("client", JSONObject()
            .put("clientName", "WEB").put("clientVersion", CLIENT_VERSION).put("hl", "ru").put("gl", "RU")))
        val c = URL("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        if (a != null) { c.setRequestProperty("Authorization", a); c.setRequestProperty("Cookie", cookies()) }
        c.setRequestProperty("Origin", ORIGIN)
        c.setRequestProperty("X-Origin", ORIGIN)
        c.setRequestProperty("X-Goog-AuthUser", if (a != null) authUser else "0")
        if (a != null) pageId?.let { c.setRequestProperty("X-Goog-PageId", it) }
        c.setRequestProperty("X-Youtube-Client-Name", "1")
        c.setRequestProperty("X-Youtube-Client-Version", CLIENT_VERSION)
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        if (a != null && (code == 401 || code == 403)) throw IllegalStateException("YouTube не принял вход — откройте youtube.com в браузере Kino и войдите заново")
        if (code >= 400) throw IllegalStateException("YouTube ответил $code")
        return JSONObject(text)
    }

    // ---------- рекомендации и подписки ----------

    /** Ваша «Главная» на YouTube — те самые рекомендации. */
    fun home(): List<YouTube.Vid> = homePage(null).items

    /** Новое в подписках прямо с YouTube. */
    fun subsFeed(): List<YouTube.Vid> {
        val r = call("browse", JSONObject().put("browseId", "FEsubscriptions"))
        subsShorts = runCatching { shortsOf(r) }.getOrDefault(emptyList())
        return videos(r)
    }

    /** Список каналов, на которые вы подписаны в аккаунте. */
    fun channels(): List<YouTube.Chan> {
        val out = LinkedHashMap<String, YouTube.Chan>()
        walk(call("browse", JSONObject().put("browseId", "FEchannels"))) { k, o ->
            if (k == "channelRenderer") {
                val id = o.optString("channelId")
                if (id.startsWith("UC")) out[id] = YouTube.Chan("https://www.youtube.com/channel/$id",
                    text(o.optJSONObject("title")), thumb(o.optJSONObject("thumbnail"))?.let { fix(it) })
            }
        }
        return out.values.toList()
    }

    /** Плейлисты аккаунта (свои и сохранённые) + «Понравившиеся». */
    fun playlists(): List<YouTube.Chan> {
        val out = LinkedHashMap<String, YouTube.Chan>()
        out["LL"] = YouTube.Chan("https://www.youtube.com/playlist?list=LL", "Понравившиеся", null)
        for (b in listOf("FEplaylist_aggregation", "FElibrary")) {
            val r = runCatching { call("browse", JSONObject().put("browseId", b)) }.getOrNull() ?: continue
            walk(r) { k, o ->
                when (k) {
                    "gridPlaylistRenderer", "playlistRenderer" -> {
                        val id = o.optString("playlistId").takeIf { it.isNotBlank() } ?: return@walk
                        out.getOrPut(id) { YouTube.Chan("https://www.youtube.com/playlist?list=$id", text(o.optJSONObject("title")),
                            (o.optJSONObject("thumbnail") ?: o.optJSONArray("thumbnails")?.optJSONObject(0))?.let { t -> thumb(t) }?.let { fix(it) }) }
                    }
                    "lockupViewModel" -> {
                        if (o.optString("contentType") != "LOCKUP_CONTENT_TYPE_PLAYLIST") return@walk
                        val id = o.optString("contentId").takeIf { it.isNotBlank() } ?: return@walk
                        val title = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")?.optJSONObject("title")?.optString("content").orEmpty()
                        var img: String? = null
                        walk(o.optJSONObject("contentImage") ?: JSONObject()) { _, oo -> oo.optJSONArray("sources")?.optJSONObject(0)?.optString("url")?.let { if (img == null) img = it } }
                        if (title.isNotBlank()) out.getOrPut(id) { YouTube.Chan("https://www.youtube.com/playlist?list=$id", title, img?.let { fix(it) }) }
                    }
                }
            }
            if (out.size > 1) break
        }
        val now = System.currentTimeMillis()
        deleted.entries.removeIf { now - it.value > 15 * 60_000L }
        deleted.keys.forEach { out.remove(it) }
        android.util.Log.i("KinoYT", "playlists: ${out.size}")
        return out.values.toList()
    }

    /** Ролики плейлиста от имени аккаунта (работает и для закрытых, и для «Понравившихся»). */
    fun playlist(id: String): List<YouTube.Vid> = videos(call("browse", JSONObject().put("browseId", "VL$id")))

    /** 👍 / 👎 / убрать оценку. kind: like, dislike, removelike */
    /** Отметка аккаунта на ролике: 1 / -1 / 0, null — не удалось узнать. */
    fun likeStatus(videoId: String): Int? {
        val r = call("next", JSONObject().put("videoId", videoId), auth())
        var st: String? = null
        walk(r) { k, x -> if (k == "likeStatusEntity" && st == null) st = x.optString("likeStatus").takeIf { it.isNotBlank() } }
        return when (st) { "LIKE" -> 1; "DISLIKE" -> -1; "INDIFFERENT" -> 0; else -> null }
    }

    // ---------- свой комментарий под видео ----------

    /** Ключ «написать комментарий» для видео (из ленты комментариев). null — комментарии отключены. */
    fun commentParams(videoId: String): String? {
        val r = call("next", JSONObject().put("videoId", videoId))
        var token: String? = null
        walk(r) { k, o ->
            if (token == null && k == "itemSectionRenderer" && o.optString("sectionIdentifier") == "comment-item-section")
                walk(o) { k2, o2 -> if (token == null && k2 == "continuationCommand") token = o2.optString("token").takeIf { it.isNotBlank() } }
        }
        val t = token ?: return null
        val c = call("next", JSONObject().put("continuation", t))
        var params: String? = null
        walk(c) { k, o -> if (params == null && k == "createCommentEndpoint") params = o.optString("createCommentParams").takeIf { it.isNotBlank() } }
        android.util.Log.i("KinoYT", "comment params: ${params != null}")
        return params
    }

    /** Опубликовать комментарий от имени аккаунта (виден всем). */
    fun postComment(params: String, text: String) {
        val r = call("comment/create_comment", JSONObject().put("createCommentParams", params).put("commentText", text))
        val st = r.optJSONObject("actionResult")?.optString("status").orEmpty()
        android.util.Log.i("KinoYT", "comment create → $st")
        if (st.isNotBlank() && st != "STATUS_SUCCEEDED") error("YouTube не принял комментарий")
    }

    fun rate(videoId: String, kind: String) {
        val r = call("like/$kind", JSONObject().put("target", JSONObject().put("videoId", videoId)))
        android.util.Log.i("KinoYT", "rate $kind $videoId → " + r.toString().take(200))
    }

    /** «Смотреть позже» в аккаунте YouTube (плейлист WL): добавить или убрать. */
    fun watchLater(videoId: String, add: Boolean) {
        val a = if (add) JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", videoId)
            else JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", videoId)
        val r = call("browse/edit_playlist", JSONObject().put("playlistId", "WL").put("actions", JSONArray().put(a)))
        if (r.optString("status").let { it.isNotBlank() && it != "STATUS_SUCCEEDED" }) error("YouTube: ${r.optString("status")}")
    }

    /**
     * Отметить ролик просмотренным в аккаунте — он появится в истории YouTube (как делает SmartTube).
     * Берём из ответа плеера адрес статистики просмотра и «стучимся» в него от имени аккаунта.
     */
    fun markWatched(videoId: String) {
        val pr = call("player", JSONObject().put("videoId", videoId))
        val tr = pr.optJSONObject("playbackTracking")
            ?: error("нет адреса истории (" + pr.optJSONObject("playabilityStatus")?.optString("status") + ")")
        val abc = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
        val rnd = java.security.SecureRandom()
        val cpn = (1..16).map { abc[rnd.nextInt(abc.length)] }.joinToString("")
        // как yt-dlp: «начал смотреть» (playback) и «посмотрел» (watchtime); el=detailpage — иначе YouTube считает это Shorts
        for ((full, key) in listOf(false to "videostatsPlaybackUrl", true to "videostatsWatchtimeUrl")) {
            val base = tr.optJSONObject(key)?.optString("baseUrl")?.takeIf { it.startsWith("http") } ?: error("нет адреса $key")
            val u = android.net.Uri.parse(base)
            val len = ((u.getQueryParameter("len")?.toDoubleOrNull() ?: 1.5) - 1).toString()
            val b = u.buildUpon().clearQuery()
            u.queryParameterNames.filter { it !in setOf("ver", "cpn", "cmt", "el", "st", "et") }
                .forEach { k -> u.getQueryParameters(k).forEach { v -> b.appendQueryParameter(k, v) } }
            b.appendQueryParameter("ver", "2").appendQueryParameter("cpn", cpn)
                .appendQueryParameter("cmt", len).appendQueryParameter("el", "detailpage")
            if (full) b.appendQueryParameter("st", "0").appendQueryParameter("et", len)
            val c = URL(b.build().toString()).openConnection() as HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 10000
            c.setRequestProperty("Cookie", cookies())
            c.setRequestProperty("Origin", ORIGIN); c.setRequestProperty("Referer", "$ORIGIN/watch?v=$videoId")
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36")
            val code = c.responseCode; c.disconnect()
            android.util.Log.i("KinoYT", "history $key $videoId → $code")
            if (code >= 400) error("YouTube ответил $code")
        }
    }

    /** История просмотра аккаунта (как «Вы → История» на YouTube), постранично; у роликов — сколько досмотрено. */
    fun historyPage(cont: String?): Page {
        val r = call("browse", if (cont == null) JSONObject().put("browseId", "FEhistory") else JSONObject().put("continuation", cont))
        return Page(videos(r), token(r))
    }

    /** Есть ли ролик в начале истории аккаунта — проверка, что запись действительно прошла. */
    fun inHistory(videoId: String): Boolean = historyPage(null).items.take(30).any { it.url.endsWith("v=$videoId") }

    /** Сохранить чужой плейлист в библиотеку аккаунта (🔖 на странице плейлиста) или убрать. */
    fun savePlaylist(id: String, save: Boolean) {
        call(if (save) "like/like" else "like/removelike", JSONObject().put("target", JSONObject().put("playlistId", id)))
    }

    /** Убрать ролик из своего плейлиста (LL — снять 👍, как делает YouTube для «Понравившихся»). */
    fun removeFromPlaylist(playlistId: String, videoId: String) {
        if (playlistId == "LL") { rate(videoId, "removelike"); return }
        val r = call("browse/edit_playlist", JSONObject().put("playlistId", playlistId).put("actions", JSONArray().put(
            JSONObject().put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID").put("removedVideoId", videoId))))
        if (r.optString("status").let { it.isNotBlank() && it != "STATUS_SUCCEEDED" }) error("YouTube: ${r.optString("status")}")
    }

    /** Новый плейлист в аккаунте (сразу с роликом), как «Создать плейлист» в YouTube. */
    fun createPlaylist(title: String, videoId: String?, privacy: String = "PRIVATE"): String {
        val r = call("playlist/create", JSONObject().put("title", title).put("privacyStatus", privacy)
            .apply { if (videoId != null) put("videoIds", JSONArray().put(videoId)) })
        val id = r.optString("playlistId")
        android.util.Log.i("KinoYT", "playlist/create → id=${id.isNotBlank()} keys=${r.keys().asSequence().toList()}")
        if (id.isBlank()) error("YouTube не вернул плейлист")
        return id
    }

    /** Удалить свой плейлист из аккаунта. */
    fun deletePlaylist(id: String) {
        val r = call("playlist/delete", JSONObject().put("playlistId", id))
        android.util.Log.i("KinoYT", "playlist/delete → status=${r.optString("status")} cmd=${r.optJSONObject("command")?.toString()?.take(400)}")
        if (r.optString("status").let { it.isNotBlank() && it != "STATUS_SUCCEEDED" }) error("YouTube: ${r.optString("status")}")
        deleted[id] = System.currentTimeMillis()
    }

    /** Только что удалённые плейлисты: YouTube ещё несколько минут отдаёт их в библиотеке — не показываем. */
    private val deleted = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Добавить ролик в плейлист аккаунта (WL — «Смотреть позже» YouTube). */
    fun addToPlaylist(playlistId: String, videoId: String) {
        call("browse/edit_playlist", JSONObject().put("playlistId", playlistId)
            .put("actions", JSONArray().put(JSONObject().put("action", "ACTION_ADD_VIDEO").put("addedVideoId", videoId))))
    }

    fun subscribe(channelId: String) { call("subscription/subscribe", JSONObject().put("channelIds", JSONArray().put(channelId))) }
    fun unsubscribe(channelId: String) { call("subscription/unsubscribe", JSONObject().put("channelIds", JSONArray().put(channelId))) }

    /** ID канала (UC…) по любой ссылке на него. */
    fun channelId(url: String): String? {
        Regex("""/channel/(UC[\w-]{20,24})""").find(url)?.let { return it.groupValues[1] }
        return runCatching { YouTube.channelInfoId(url) }.getOrNull()
    }

    // ---------- разбор ответа сайта (две разметки: старая videoRenderer и новая lockupViewModel) ----------

    internal fun videos(root: JSONObject): List<YouTube.Vid> {
        val out = LinkedHashMap<String, YouTube.Vid>()
        walk(root) { k, o ->
            when (k) {
                "videoRenderer", "gridVideoRenderer", "compactVideoRenderer", "playlistVideoRenderer" -> {
                    val id = o.optString("videoId").takeIf { it.length == 11 } ?: return@walk
                    val owner = o.optJSONObject("ownerText") ?: o.optJSONObject("shortBylineText")
                    val chId = owner?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
                    val avatar = o.optJSONObject("channelThumbnailSupportedRenderers")?.optJSONObject("channelThumbnailWithLinkRenderer")
                        ?.optJSONObject("thumbnail")?.let { thumb(it) }
                    var pct = -1
                    walk(o.optJSONArray("thumbnailOverlays") ?: JSONArray()) { kk, oo ->
                        if (kk == "thumbnailOverlayResumePlaybackRenderer") pct = oo.optInt("percentDurationWatched", -1)
                    }
                    out[id] = YouTube.Vid("https://www.youtube.com/watch?v=$id", text(o.optJSONObject("title")), text(owner),
                        if (chId.startsWith("UC")) "https://www.youtube.com/channel/$chId" else "",
                        "https://i.ytimg.com/vi/$id/hqdefault.jpg", dur(text(o.optJSONObject("lengthText"))),
                        -1, 0, (listOf(text(o.optJSONObject("shortViewCountText")), text(o.optJSONObject("publishedTimeText")))
                            .filter { it.isNotBlank() }.joinToString(" · ")
                            // в плейлисте: «6,2 тыс. просмотров • 3 года назад»
                            .ifBlank { text(o.optJSONObject("videoInfo")).replace(" • ", " · ") }), avatar?.let { fix(it) }, pct)
                }
                "lockupViewModel" -> {
                    if (o.optString("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return@walk
                    val id = o.optString("contentId").takeIf { it.length == 11 } ?: return@walk
                    val meta = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                    val title = meta?.optJSONObject("title")?.optString("content").orEmpty()
                    var chId = ""
                    walk(meta ?: JSONObject()) { _, oo ->
                        oo.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("UC") }?.let { if (chId.isEmpty()) chId = it }
                    }
                    val rows = meta?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
                    val texts = ArrayList<String>()
                    if (rows != null) for (r in 0 until rows.length()) {
                        val ps = rows.optJSONObject(r)?.optJSONArray("metadataParts") ?: continue
                        for (p in 0 until ps.length()) ps.optJSONObject(p)?.optJSONObject("text")?.optString("content")?.takeIf { it.isNotBlank() }?.let { texts += it }
                    }
                    var duration = -1L
                    var pct = -1
                    walk(o.optJSONObject("contentImage") ?: JSONObject()) { kk, oo ->
                        if (kk == "thumbnailBadgeViewModel") dur(oo.optString("text")).takeIf { it > 0 }?.let { duration = it }
                        if (kk == "thumbnailOverlayProgressBarViewModel") pct = oo.optInt("startPercent", -1)
                    }
                    val avatar = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")?.optJSONObject("image")
                        ?.let { im -> var u: String? = null; walk(im) { _, oo -> oo.optJSONArray("sources")?.optJSONObject(0)?.optString("url")?.let { if (u == null) u = it } }; u }
                    // на странице канала строк с именем канала нет — первая строка уже «264 тыс. просмотров · 4 часа назад»
                    val statLike = Regex("просмотр|зрител|назад|трансляц|views?\\b|ago\\b|watching|Streamed|Premiere|Премьера", RegexOption.IGNORE_CASE)
                    val noChannel = texts.firstOrNull()?.let { statLike.containsMatchIn(it) } == true
                    out[id] = YouTube.Vid("https://www.youtube.com/watch?v=$id", title, if (noChannel) "" else texts.firstOrNull().orEmpty(),
                        if (chId.isNotEmpty()) "https://www.youtube.com/channel/$chId" else "",
                        "https://i.ytimg.com/vi/$id/hqdefault.jpg", duration, -1, 0, (if (noChannel) texts else texts.drop(1)).joinToString(" · "), avatar?.let { fix(it) }, pct)
                }
            }
        }
        return out.values.filter { it.title.isNotBlank() }
    }

    // ---------------- Shorts ----------------

    /** Шортсы из ответа YouTube (reelItemRenderer / shortsLockupViewModel). */
    internal fun shortsOf(root: JSONObject): List<YouTube.Vid> {
        val out = LinkedHashMap<String, YouTube.Vid>()
        walk(root) { k, o ->
            when (k) {
                "reelItemRenderer" -> {
                    val id = o.optString("videoId").takeIf { it.length == 11 } ?: return@walk
                    out[id] = YouTube.Vid("https://www.youtube.com/shorts/$id", text(o.optJSONObject("headline")), "", "",
                        "https://i.ytimg.com/vi/$id/oardefault.jpg", -1, -1, 0, text(o.optJSONObject("viewCountText")))
                }
                "shortsLockupViewModel" -> {
                    var id = ""
                    walk(o.optJSONObject("onTap") ?: JSONObject()) { kk, oo -> if (kk == "reelWatchEndpoint") oo.optString("videoId").takeIf { it.length == 11 }?.let { id = it } }
                    if (id.isEmpty()) id = o.optString("entityId").substringAfterLast('-').takeIf { it.length == 11 } ?: ""
                    if (id.isEmpty()) return@walk
                    val ov = o.optJSONObject("overlayMetadata")
                    out[id] = YouTube.Vid("https://www.youtube.com/shorts/$id", ov?.optJSONObject("primaryText")?.optString("content").orEmpty(), "", "",
                        "https://i.ytimg.com/vi/$id/oardefault.jpg", -1, -1, 0, ov?.optJSONObject("secondaryText")?.optString("content").orEmpty())
                }
            }
        }
        return out.values.toList()
    }

    /**
     * Лента Shorts: из рекомендаций аккаунта (если вошли) + поиск с фильтром «Shorts».
     * cont — продолжение поиска (бесконечная лента).
     */
    fun shortsPage(cont: String?, query: String = "shorts"): Page {
        val out = LinkedHashMap<String, YouTube.Vid>()
        var next: String? = null
        if (cont == null && signedIn()) runCatching {
            val r = call("browse", JSONObject().put("browseId", "FEwhat_to_watch"))
            shortsOf(r).forEach { out[it.url] = it }
            val c = token(r)
            if (c != null) runCatching { shortsOf(call("browse", JSONObject().put("continuation", c))).forEach { out[it.url] = it } }
        }
        runCatching {
            val r = call("search", if (cont != null) JSONObject().put("continuation", cont)
                else JSONObject().put("query", query).put("params", "EgIQCQ%3D%3D".replace("%3D", "=")), auth())
            shortsOf(r).forEach { out.putIfAbsent(it.url, it) }
            // поиск отдаёт шортсы и обычными videoRenderer — берём короткие
            videos(r).filter { it.duration in 1..180_000 }.forEach { v ->
                val id = YouTube.videoId(v.url) ?: return@forEach
                out.putIfAbsent("https://www.youtube.com/shorts/$id", v.copy(url = "https://www.youtube.com/shorts/$id"))
            }
            next = token(r)
        }
        return Page(out.values.toList(), next)
    }

    /** Шортсы канала (вкладка «Shorts»). */
    fun channelShorts(channelId: String): List<YouTube.Vid> = runCatching {
        shortsOf(call("browse", JSONObject().put("browseId", channelId).put("params", "EgZzaG9ydHPyBgUKA5oBAA=="), auth()))
    }.getOrDefault(emptyList())

    // ---------------- Сообщество (посты каналов) ----------------

    data class Post(val channel: String, val channelUrl: String, val avatar: String?, val time: String, val text: String,
                    val images: List<String>, val videoUrl: String?, val videoTitle: String?, val poll: List<String>, val likes: String,
                    val postId: String = "", val comments: String = "",
                    /** 👍/👎 записи в аккаунте YouTube: текущее состояние и «команды» сайта, чтобы поставить/снять */
                    val liked: Boolean = false, val disliked: Boolean = false,
                    val likeOn: String = "", val likeOff: String = "", val dislikeOn: String = "", val dislikeOff: String = "")

    private val POST_TABS = listOf("Egljb21tdW5pdHnyBgQKAkoA", "EgVwb3N0c_IGBAoCSgA=", "Egljb21tdW5pdHk=")

    /** Посты канала (раздел «Сообщество»/«Записи»). */
    fun channelPosts(channelId: String): List<Post> {
        for (p in POST_TABS) {
            val r = runCatching { call("browse", JSONObject().put("browseId", channelId).put("params", p), auth()) }.getOrNull() ?: continue
            val l = postsOf(r)
            if (l.isNotEmpty()) return l
        }
        return emptyList()
    }

    internal fun postsOf(root: JSONObject): List<Post> {
        val out = ArrayList<Post>()
        val seen = HashSet<String>()
        walk(root) { k, o ->
            if (k != "backstagePostRenderer" && k != "postRenderer") return@walk
            val id = o.optString("postId")
            if (id.isNotEmpty() && !seen.add(id)) return@walk
            val author = o.optJSONObject("authorText")
            val chId = author?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
            val avatar = o.optJSONObject("authorThumbnail")?.let { thumb(it) }?.let { fix(it) }
            val att = o.optJSONObject("backstageAttachment")
            val imgs = ArrayList<String>()
            var vUrl: String? = null; var vTitle: String? = null
            val poll = ArrayList<String>()
            if (att != null) walk(att) { kk, oo ->
                when (kk) {
                    "backstageImageRenderer" -> oo.optJSONObject("image")?.let { thumb(it) }?.let { imgs += fix(it) }
                    "videoRenderer" -> oo.optString("videoId").takeIf { it.length == 11 }?.let { vUrl = "https://www.youtube.com/watch?v=$it"; vTitle = text(oo.optJSONObject("title")) }
                    "pollRenderer" -> oo.optJSONArray("choices")?.let { ch -> for (i in 0 until ch.length()) text(ch.optJSONObject(i)?.optJSONObject("text")).takeIf { it.isNotBlank() }?.let { poll += it } }
                }
            }
            out += Post(text(author), if (chId.startsWith("UC")) "https://www.youtube.com/channel/$chId" else "", avatar,
                text(o.optJSONObject("publishedTimeText")), text(o.optJSONObject("contentText")), imgs, vUrl, vTitle, poll,
                text(o.optJSONObject("voteCount")), id, commentsOf(o)).let { p ->
                    val lk = voteOf(o, "likeButton"); val dl = voteOf(o, "dislikeButton")
                    p.copy(liked = lk.third, likeOn = lk.first, likeOff = lk.second, disliked = dl.third, dislikeOn = dl.first, dislikeOff = dl.second)
                }
        }
        return out
    }

    /** кнопка 👍/👎 записи: (команда «поставить», команда «снять», уже нажата) */
    private fun voteOf(o: JSONObject, key: String): Triple<String, String, Boolean> {
        var btn: JSONObject? = null
        walk(o.optJSONObject("actionButtons") ?: JSONObject()) { k, x -> if (btn == null && k == key) btn = x }
        val t = btn?.optJSONObject("toggleButtonRenderer") ?: return Triple("", "", false)
        fun act(ep: JSONObject?): String {
            var a = ""
            walk(ep ?: JSONObject()) { k, x -> if (a.isEmpty() && k == "performCommentActionEndpoint") a = x.optString("action") }
            return a
        }
        return Triple(act(t.optJSONObject("defaultServiceEndpoint")), act(t.optJSONObject("toggledServiceEndpoint")), t.optBoolean("isToggled"))
    }

    /** 👍/👎 записи от имени аккаунта (то же, что нажать на YouTube) */
    fun postVote(action: String) {
        val r = call("comment/perform_comment_action", JSONObject().put("actions", JSONArray().put(action)))
        val st = r.optJSONArray("actionResults")?.optJSONObject(0)?.optString("status").orEmpty()
        android.util.Log.i("KinoYT", "post vote → $st")
        if (st.isNotBlank() && st != "STATUS_SUCCEEDED") error("YouTube: $st")
    }

    /** число комментариев записи — на кнопке 💬 («76», «2 тыс.») */
    private fun commentsOf(o: JSONObject): String {
        var c = ""
        walk(o.optJSONObject("actionButtons") ?: JSONObject()) { k, x ->
            if (c.isEmpty() && k == "replyButton") x.optJSONObject("buttonRenderer")?.let { b -> c = text(b.optJSONObject("text")).trim() }
        }
        return c.takeIf { it.any { ch -> ch.isDigit() } }.orEmpty()
    }

    /** Обойти весь JSON: для каждого объекта — (ключ, объект). */
    internal fun walk(o: Any?, key: String = "", f: (String, JSONObject) -> Unit) {
        when (o) {
            is JSONObject -> { f(key, o); for (k in o.keys()) walk(o.opt(k), k, f) }
            is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i), key, f)
        }
    }

    internal fun text(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val runs = o.optJSONArray("runs") ?: return ""
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
    }

    internal fun thumb(o: JSONObject): String? {
        val a = o.optJSONArray("thumbnails") ?: return null
        return a.optJSONObject(a.length() - 1)?.optString("url")
    }

    internal fun fix(u: String) = if (u.startsWith("//")) "https:$u" else u

    internal fun dur(t: String): Long {
        val p = t.trim().split(':').mapNotNull { it.toLongOrNull() }
        if (p.isEmpty() || p.size != t.trim().split(':').size) return -1
        return p.fold(0L) { acc, v -> acc * 60 + v }
    }
}
