package com.kino.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Аккаунты для списков «Буду смотреть», избранного и истории:
 *  • TMDB — списки на themoviedb.org (нужен ключ TMDB, он уже есть в настройках);
 *  • Trakt — история просмотров со всех площадок + «Буду смотреть». Kino сам отмечает просмотренное.
 * Ряды на главной кешируются в файл и обновляются раз в 30 минут.
 */
object Accounts {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var shelves: List<News.Shelf> = emptyList()
    @Volatile private var loading = false
    private const val TTL = 30L * 60 * 1000

    private fun file(ctx: Context) = File(ctx.filesDir, "accounts.json")

    fun shelves(ctx: Context): List<News.Shelf> {
        if (shelves.isEmpty()) shelves = read(ctx).second
        return shelves
    }

    private fun read(ctx: Context): Pair<Long, List<News.Shelf>> = runCatching {
        val o = JSONObject(file(ctx).readText())
        val arr = o.getJSONArray("s")
        o.optLong("t") to (0 until arr.length()).map { i ->
            val s = arr.getJSONObject(i); val it = s.getJSONArray("i")
            News.Shelf(s.optString("n"), (0 until it.length()).map { k -> News.Item.from(it.getJSONObject(k)) }, "accounts")
        }
    }.getOrDefault(0L to emptyList())

    fun invalidate(ctx: Context) { runCatching { file(ctx).delete() }; shelves = emptyList() }

    fun load(ctx: Context, force: Boolean = false, onDone: () -> Unit) {
        if (loading || (!TmdbAccount.signedIn(ctx) && !Trakt.signedIn(ctx))) {
            if (!TmdbAccount.signedIn(ctx) && !Trakt.signedIn(ctx)) shelves = emptyList()
            return
        }
        val (t, cached) = read(ctx)
        if (shelves.isEmpty()) shelves = cached
        if (!force && System.currentTimeMillis() - t < TTL && cached.isNotEmpty()) return
        loading = true
        val app = ctx.applicationContext
        Thread {
            val got = mutableListOf<News.Shelf>()
            if (Trakt.signedIn(app)) runCatching { got += Trakt.shelves(app) }
            if (TmdbAccount.signedIn(app)) runCatching { got += TmdbAccount.shelves(app) }
            loading = false
            val list = got.filter { it.items.isNotEmpty() }
            shelves = list
            runCatching {
                file(app).writeText(JSONObject().put("t", System.currentTimeMillis()).put("s", JSONArray().apply {
                    list.forEach { s -> put(JSONObject().put("n", s.title).put("i", JSONArray().apply { s.items.forEach { put(it.toJson()) } })) }
                }).toString())
            }
            main.post(onDone)
        }.apply { isDaemon = true }.start()
    }

    /** Фильм/сериал TMDB → карточка для главной. */
    internal fun itemFromTmdb(ctx: Context, o: JSONObject, movie: Boolean): News.Item? {
        val name = o.optString(if (movie) "title" else "name").ifBlank { return null }
        return News.Item(name, o.optString(if (movie) "release_date" else "first_air_date").take(4),
            Tmdb.imageUrl(ctx, o.optString("poster_path"), "w342"), Tmdb.imageUrl(ctx, o.optString("backdrop_path"), "w780"),
            o.optString("overview"), movie, o.optInt("id"),
            o.optDouble("vote_average", 0.0).takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f", it) } ?: "")
    }

    /** Карточка по id TMDB (для Trakt — у него нет картинок). */
    internal fun itemById(ctx: Context, id: Int, movie: Boolean): News.Item? = runCatching {
        itemFromTmdb(ctx, Tmdb.raw(ctx, if (movie) "/movie/$id" else "/tv/$id", emptyMap()), movie)
    }.getOrNull()
}

// =====================================================================
//  TMDB: «Буду смотреть» и избранное
// =====================================================================

object TmdbAccount {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tmdb_account", Context.MODE_PRIVATE)
    fun session(ctx: Context) = prefs(ctx).getString("session", "").orEmpty()
    fun accountId(ctx: Context) = prefs(ctx).getInt("id", 0)
    fun user(ctx: Context) = prefs(ctx).getString("user", "").orEmpty()
    fun signedIn(ctx: Context) = session(ctx).isNotBlank() && Tmdb.hasKey(ctx)

    /** Шаг 1: токен, который пользователь подтверждает на сайте TMDB. @return (токен, адрес страницы подтверждения) */
    fun begin(ctx: Context): Pair<String, String> {
        val t = Tmdb.send(ctx, "GET", "/authentication/token/new").getString("request_token")
        prefs(ctx).edit().putString("pending", t).apply()
        return t to "https://www.themoviedb.org/authenticate/$t"
    }

    /** Шаг 2: после «Разрешить» на сайте — получить сессию. @return имя пользователя */
    fun finish(ctx: Context): String {
        val t = prefs(ctx).getString("pending", "").orEmpty()
        require(t.isNotBlank()) { "Сначала нажмите «Войти»" }
        val s = Tmdb.send(ctx, "POST", "/authentication/session/new", body = JSONObject().put("request_token", t)).getString("session_id")
        val acc = Tmdb.send(ctx, "GET", "/account", mapOf("session_id" to s))
        val name = acc.optString("username").ifBlank { acc.optString("name") }
        prefs(ctx).edit().putString("session", s).putInt("id", acc.optInt("id")).putString("user", name).remove("pending").apply()
        Accounts.invalidate(ctx)
        return name
    }

    fun signOut(ctx: Context) {
        runCatching { Thread { runCatching { Tmdb.send(ctx, "DELETE", "/authentication/session", body = JSONObject().put("session_id", session(ctx))) } }.start() }
        prefs(ctx).edit().clear().apply()
        Accounts.invalidate(ctx)
    }

    private fun list(ctx: Context, path: String, movie: Boolean): List<News.Item> {
        val o = Tmdb.send(ctx, "GET", "/account/${accountId(ctx)}/$path", mapOf("session_id" to session(ctx), "sort_by" to "created_at.desc"))
        return o.optJSONArray("results").objects().mapNotNull { Accounts.itemFromTmdb(ctx, it, movie) }
    }

    fun shelves(ctx: Context): List<News.Shelf> = listOf(
        News.Shelf("Буду смотреть · TMDB", list(ctx, "watchlist/movies", true) + list(ctx, "watchlist/tv", false), "accounts"),
        News.Shelf("Избранное · TMDB", list(ctx, "favorite/movies", true) + list(ctx, "favorite/tv", false), "accounts")
    )

    /** Добавить/убрать из «Буду смотреть» (what = "watchlist") или избранного ("favorite"). */
    fun mark(ctx: Context, what: String, id: Int, movie: Boolean, on: Boolean = true) {
        Tmdb.send(ctx, "POST", "/account/${accountId(ctx)}/$what", mapOf("session_id" to session(ctx)),
            JSONObject().put("media_type", if (movie) "movie" else "tv").put("media_id", id).put(what, on))
        Accounts.invalidate(ctx)
    }
}

// =====================================================================
//  Trakt: история и «Буду смотреть» со всех площадок
// =====================================================================

object Trakt {
    private const val API = "https://api.trakt.tv"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("trakt", Context.MODE_PRIVATE)
    fun clientId(ctx: Context) = prefs(ctx).getString("cid", "").orEmpty()
    fun clientSecret(ctx: Context) = prefs(ctx).getString("secret", "").orEmpty()
    fun user(ctx: Context) = prefs(ctx).getString("user", "").orEmpty()
    fun signedIn(ctx: Context) = prefs(ctx).getString("access", "").orEmpty().isNotBlank()
    fun scrobble(ctx: Context) = prefs(ctx).getBoolean("scrobble", true)
    fun setScrobble(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("scrobble", on).apply()

    fun setApp(ctx: Context, id: String, secret: String) = prefs(ctx).edit().putString("cid", id.trim()).putString("secret", secret.trim()).apply()

    fun signOut(ctx: Context) {
        prefs(ctx).edit().remove("access").remove("refresh").remove("expires").remove("user").apply()
        Accounts.invalidate(ctx)
    }

    private fun http(ctx: Context, method: String, path: String, body: JSONObject? = null, auth: Boolean = true): Pair<Int, String> {
        val c = URL(API + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10000; c.readTimeout = 20000
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("trakt-api-version", "2")
        c.setRequestProperty("trakt-api-key", clientId(ctx))
        c.setRequestProperty("User-Agent", "Kino/3")
        if (auth) c.setRequestProperty("Authorization", "Bearer " + prefs(ctx).getString("access", ""))
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toString().toByteArray()) } }
        try {
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            return code to text
        } finally { c.disconnect() }
    }

    // ---------- вход по коду (удобно на ТВ) ----------

    data class Code(val device: String, val user: String, val url: String, val interval: Int, val expires: Int)

    fun deviceCode(ctx: Context): Code {
        require(clientId(ctx).isNotBlank() && clientSecret(ctx).isNotBlank()) { "Сначала впишите Client ID и Client Secret" }
        val (code, text) = http(ctx, "POST", "/oauth/device/code", JSONObject().put("client_id", clientId(ctx)), auth = false)
        if (code !in 200..299) error("Trakt: HTTP $code — проверьте Client ID")
        val o = JSONObject(text)
        return Code(o.getString("device_code"), o.getString("user_code"), o.optString("verification_url", "https://trakt.tv/activate"),
            o.optInt("interval", 5), o.optInt("expires_in", 600))
    }

    /** Опрос, пока пользователь вводит код. @return true — вошли, false — ещё ждём; ошибка — код истёк/отклонён. */
    fun poll(ctx: Context, c: Code): Boolean {
        val (code, text) = http(ctx, "POST", "/oauth/device/token",
            JSONObject().put("code", c.device).put("client_id", clientId(ctx)).put("client_secret", clientSecret(ctx)), auth = false)
        when (code) {
            200 -> { saveTokens(ctx, JSONObject(text)); loadUser(ctx); Accounts.invalidate(ctx); return true }
            400, 429 -> return false // ещё не ввели / слишком часто
            404 -> error("Неверный код")
            409 -> error("Код уже использован")
            410 -> error("Код истёк — начните заново")
            418 -> error("Вход отклонён")
            else -> error("Trakt: HTTP $code")
        }
    }

    private fun saveTokens(ctx: Context, o: JSONObject) {
        prefs(ctx).edit().putString("access", o.getString("access_token")).putString("refresh", o.optString("refresh_token"))
            .putLong("expires", System.currentTimeMillis() + o.optLong("expires_in", 86400) * 1000).apply()
    }

    private fun loadUser(ctx: Context) = runCatching {
        val (c, t) = http(ctx, "GET", "/users/settings")
        if (c == 200) prefs(ctx).edit().putString("user", JSONObject(t).optJSONObject("user")?.optString("username").orEmpty()).apply()
    }

    /** Обновить токен, если скоро истечёт. */
    private fun fresh(ctx: Context) {
        val exp = prefs(ctx).getLong("expires", 0)
        if (exp - System.currentTimeMillis() > 3600_000) return
        val (code, text) = http(ctx, "POST", "/oauth/token", JSONObject()
            .put("refresh_token", prefs(ctx).getString("refresh", "")).put("client_id", clientId(ctx))
            .put("client_secret", clientSecret(ctx)).put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
            .put("grant_type", "refresh_token"), auth = false)
        if (code == 200) saveTokens(ctx, JSONObject(text)) else if (code == 401) signOut(ctx)
    }

    // ---------- списки ----------

    fun shelves(ctx: Context): List<News.Shelf> {
        fresh(ctx)
        val canImg = Tmdb.hasKey(ctx)
        fun toItem(o: JSONObject): News.Item? {
            val movie = o.has("movie")
            val m = o.optJSONObject(if (movie) "movie" else "show") ?: return null
            val tmdb = m.optJSONObject("ids")?.optInt("tmdb") ?: 0
            if (canImg && tmdb > 0) Accounts.itemById(ctx, tmdb, movie)?.let { return it }
            return News.Item(m.optString("title"), m.optString("year"), "", "", "", movie, tmdb)
        }
        val wl = runCatching { JSONArray(http(ctx, "GET", "/sync/watchlist?sort_by=added&sort_how=desc").second) }.getOrDefault(JSONArray())
        val watch = (0 until minOf(wl.length(), 30)).mapNotNull { toItem(wl.getJSONObject(it)) }
        val hi = runCatching { JSONArray(http(ctx, "GET", "/sync/history?limit=60").second) }.getOrDefault(JSONArray())
        // история: серии одного сериала сводим в одну карточку
        val seen = LinkedHashMap<String, JSONObject>()
        for (i in 0 until hi.length()) {
            val o = hi.getJSONObject(i)
            val key = o.optJSONObject("show")?.optJSONObject("ids")?.optInt("trakt")?.let { "s$it" }
                ?: o.optJSONObject("movie")?.optJSONObject("ids")?.optInt("trakt")?.let { "m$it" } ?: continue
            if (key !in seen) seen[key] = if (o.has("show")) JSONObject().put("show", o.getJSONObject("show")) else JSONObject().put("movie", o.getJSONObject("movie"))
            if (seen.size >= 25) break
        }
        val history = seen.values.mapNotNull { toItem(it) }
        return listOf(
            News.Shelf("Буду смотреть · Trakt", watch, "accounts"),
            News.Shelf("Недавно смотрели · Trakt", history, "accounts")
        )
    }

    fun addToWatchlist(ctx: Context, tmdbId: Int, movie: Boolean) {
        fresh(ctx)
        val body = JSONObject().put(if (movie) "movies" else "shows", JSONArray().put(JSONObject().put("ids", JSONObject().put("tmdb", tmdbId))))
        val (c, _) = http(ctx, "POST", "/sync/watchlist", body)
        if (c !in 200..299) error("Trakt: HTTP $c")
        Accounts.invalidate(ctx)
    }

    // ---------- отметка просмотренного ----------

    private val episodeRe = listOf(
        Regex("(?i)s(\\d{1,2})\\s*e(\\d{1,3})"),
        Regex("(?i)(\\d{1,2})\\s*сезон\\D{0,12}?(\\d{1,3})\\s*сери"),
        Regex("(?i)сезон\\s*(\\d{1,2})\\D{0,12}?сери[яи]\\s*(\\d{1,3})")
    )

    /**
     * Видео досмотрено (≥ 80 %) — отметить в Trakt. Если известен id TMDB (фильм из каталога) — по нему,
     * иначе ищем по названию. Сезон/серию берём из названия («7 сезон, 6 серия», «S07E06»).
     * Вызывать не из главного потока.
     */
    fun markWatched(ctx: Context, rawName: String, tmdbId: Int = 0, isMovie: Boolean? = null) {
        if (!signedIn(ctx) || !scrobble(ctx)) return
        val done = ctx.getSharedPreferences("trakt_done", Context.MODE_PRIVATE)
        if (done.contains(rawName)) return
        val ep = episodeRe.firstNotNullOfOrNull { r -> r.find(rawName)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() } }
        var id = tmdbId
        var movie = isMovie ?: (ep == null)
        if (id <= 0) {
            if (!Tmdb.hasKey(ctx)) return
            val cleaned = com.kino.app.ui.home.Covers.cleanTitle(rawName)
                .replace(Regex("(?i)[–—-]\\s*\\d+\\s*сезон.*$"), "").replace(Regex("(?i),?\\s*\\d+\\s*(сезон|серия).*$"), "")
            val (q, year) = Tmdb.cleanName(cleaned)
            val hit = runCatching { Tmdb.search(ctx, q, year, if (ep != null) false else null) }.getOrNull()?.firstOrNull() ?: return
            id = hit.id; movie = hit.isMovie
        }
        if (!movie && ep == null) return // у сериала без номера серии отмечать нечего
        fresh(ctx)
        val now = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date())
        val body = if (movie || ep == null) {
            JSONObject().put("movies", JSONArray().put(JSONObject().put("ids", JSONObject().put("tmdb", id)).put("watched_at", now)))
        } else {
            JSONObject().put("shows", JSONArray().put(JSONObject().put("ids", JSONObject().put("tmdb", id))
                .put("seasons", JSONArray().put(JSONObject().put("number", ep.first)
                    .put("episodes", JSONArray().put(JSONObject().put("number", ep.second).put("watched_at", now)))))))
        }
        val (c, _) = http(ctx, "POST", "/sync/history", body)
        if (c in 200..299) {
            done.edit().putLong(rawName, System.currentTimeMillis()).apply()
            Accounts.invalidate(ctx)
        }
    }
}
