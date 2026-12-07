package com.kino.app.data

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Метаданные из TMDB (themoviedb.org): постер, фон, описание, год, жанры, рейтинг.
 * Ключ: «Ещё» → TMDB. Подходит и API Key (v3), и Read Access Token (v4, начинается с «eyJ»).
 * Если api.themoviedb.org недоступен — можно указать свой адрес-зеркало.
 */
object Tmdb {
    const val DEFAULT_API = "https://api.themoviedb.org/3"
    const val DEFAULT_IMG = "https://image.tmdb.org/t/p"

    data class Hit(
        val id: Int, val isMovie: Boolean, val name: String, val original: String,
        val year: String, val poster: String, val overview: String, val backdrop: String = ""
    ) {
        override fun toString() = buildString {
            append(name)
            if (year.isNotBlank()) append(" ($year)")
            append(if (isMovie) " — фильм" else " — сериал")
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun key(ctx: Context) = prefs(ctx).getString("tmdb_key", "")!!.trim()
    fun api(ctx: Context) = prefs(ctx).getString("tmdb_api", "")!!.trim().trimEnd('/').ifEmpty { DEFAULT_API }
    fun img(ctx: Context) = prefs(ctx).getString("tmdb_img", "")!!.trim().trimEnd('/').ifEmpty { DEFAULT_IMG }
    fun lang(ctx: Context) = prefs(ctx).getString("tmdb_lang", "ru-RU")!!.ifBlank { "ru-RU" }
    fun autoOnSave(ctx: Context) = prefs(ctx).getBoolean("tmdb_auto", true)
    fun hasKey(ctx: Context) = key(ctx).isNotEmpty()

    fun save(ctx: Context, key: String, api: String, img: String, auto: Boolean) =
        prefs(ctx).edit().putString("tmdb_key", key.trim()).putString("tmdb_api", api.trim())
            .putString("tmdb_img", img.trim()).putBoolean("tmdb_auto", auto).apply()

    // ---------------- имя файла → запрос ----------------

    private val junk = Regex(
        "(?i)\\b(2160p|1080p|720p|480p|4k|uhd|hdr10?|dv|web[- .]?dl|webrip|bdrip|bluray|blu-ray|hdrip|dvdrip|hdtv|" +
            "x264|x265|h\\.?264|h\\.?265|hevc|avc|aac\\d?(\\.\\d)?|ac3|dts|ddp?5\\.1|5\\.1|proper|repack|extended|remux|" +
            "rus|eng|ukr|sub|subs|lostfilm|newstudio|anilibria|jaskier|hdrezka|kubik|coldfilm)\\b"
    )

    /** «Interstellar.2014.1080p.BluRay.mkv» → («Interstellar», «2014»). */
    fun cleanName(raw: String): Pair<String, String?> {
        var s = raw.substringAfterLast('/').substringBefore('?')
        s = s.replace(Regex("\\.(mkv|mp4|avi|mov|m4v|webm|ts|m3u8|mpd|flv|wmv)$", RegexOption.IGNORE_CASE), "")
        val year = Regex("(?<!\\d)(19[2-9]\\d|20[0-4]\\d)(?!\\d)").findAll(s).lastOrNull()?.value
        s = s.replace(Regex("[\\[(].*?[\\])]"), " ")
        s = s.replace(Regex("(?i)\\bs\\d{1,2}\\s*e\\d{1,3}.*$"), " ")       // S01E02 и всё после
        s = s.replace(Regex("(?i)\\b(сезон|season|серия|episode)\\b.*$"), " ")
        if (year != null) s = s.substringBefore(year)
        s = s.replace('.', ' ').replace('_', ' ')
        s = junk.replace(s, " ")
        s = s.replace(Regex("\\s+"), " ").trim(' ', '-', '—', '|')
        return (s.ifBlank { raw }) to year
    }

    // ---------------- HTTP ----------------

    private fun get(ctx: Context, path: String, params: Map<String, String>): JSONObject {
        val k = key(ctx)
        require(k.isNotEmpty()) { "Не задан ключ TMDB (Ещё → Постеры и описания)" }
        val bearer = k.startsWith("eyJ")
        val q = (params + ("language" to lang(ctx)) + (if (bearer) emptyMap() else mapOf("api_key" to k)))
            .entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val c = URL("${api(ctx)}$path?$q").openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/json")
        if (bearer) c.setRequestProperty("Authorization", "Bearer $k")
        try {
            val code = c.responseCode
            if (code == 401) error("Неверный ключ TMDB")
            if (code !in 200..299) error("TMDB: HTTP $code")
            return JSONObject(c.inputStream.use { it.readBytes().decodeToString() })
        } finally { c.disconnect() }
    }

    /** Запрос с методом и телом (для аккаунта: сессия, списки). */
    fun send(ctx: Context, method: String, path: String, params: Map<String, String> = emptyMap(), body: JSONObject? = null): JSONObject {
        val k = key(ctx)
        require(k.isNotEmpty()) { "Не задан ключ TMDB (Ещё → Постеры и описания)" }
        val bearer = k.startsWith("eyJ")
        val q = (params + ("language" to lang(ctx)) + (if (bearer) emptyMap() else mapOf("api_key" to k)))
            .entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val c = URL("${api(ctx)}$path?$q").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/json")
        if (bearer) c.setRequestProperty("Authorization", "Bearer $k")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json;charset=utf-8")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        try {
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) error("TMDB: " + runCatching { JSONObject(text).optString("status_message") }.getOrNull().orEmpty().ifBlank { "HTTP $code" })
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally { c.disconnect() }
    }

    /** Прямой запрос к API (для новинок). */
    fun raw(ctx: Context, path: String, params: Map<String, String>): JSONObject = get(ctx, path, params)
    fun imageUrl(ctx: Context, path: String?, size: String) = image(ctx, path, size)

    private fun image(ctx: Context, path: String?, size: String) =
        if (path.isNullOrBlank() || path == "null") "" else "${img(ctx)}/$size$path"

    /** @param isMovie null — искать и фильмы, и сериалы. */
    fun search(ctx: Context, query: String, year: String? = null, isMovie: Boolean? = null): List<Hit> {
        val params = mutableMapOf("query" to query, "include_adult" to "false")
        val path = when (isMovie) {
            true -> { year?.let { params["year"] = it }; "/search/movie" }
            false -> { year?.let { params["first_air_date_year"] = it }; "/search/tv" }
            null -> "/search/multi"
        }
        val arr = get(ctx, path, params).optJSONArray("results").objects()
        return arr.mapNotNull { o ->
            val type = o.optString("media_type").ifEmpty { if (isMovie == false) "tv" else "movie" }
            if (type != "movie" && type != "tv") return@mapNotNull null
            val movie = type == "movie"
            Hit(
                id = o.optInt("id"), isMovie = movie,
                name = o.optString(if (movie) "title" else "name"),
                original = o.optString(if (movie) "original_title" else "original_name"),
                year = o.optString(if (movie) "release_date" else "first_air_date").take(4),
                poster = image(ctx, o.optString("poster_path"), "w342"),
                overview = o.optString("overview"),
                backdrop = image(ctx, o.optString("backdrop_path"), "w780")
            )
        }
    }

    /** Заполнить тайтл данными TMDB (сетевой вызов — не из UI-потока). */
    fun apply(ctx: Context, t: Title, hit: Hit, overwrite: Boolean = true) {
        val d = get(ctx, if (hit.isMovie) "/movie/${hit.id}" else "/tv/${hit.id}", emptyMap())
        fun set(cur: String, new: String) = if (new.isBlank() || (!overwrite && cur.isNotBlank())) cur else new
        val genres = d.optJSONArray("genres").objects().joinToString(", ") { it.optString("name") }
        val vote = d.optDouble("vote_average", 0.0)
        t.tmdbId = hit.id
        t.isMovie = hit.isMovie
        if (overwrite || t.name.isBlank()) t.name = d.optString(if (hit.isMovie) "title" else "name").ifBlank { t.name }
        t.originalName = set(t.originalName, d.optString(if (hit.isMovie) "original_title" else "original_name"))
        t.description = set(t.description, d.optString("overview"))
        t.year = set(t.year, d.optString(if (hit.isMovie) "release_date" else "first_air_date").take(4))
        t.genres = set(t.genres, genres)
        t.poster = set(t.poster, image(ctx, d.optString("poster_path"), "w500"))
        t.backdrop = set(t.backdrop, image(ctx, d.optString("backdrop_path"), "w1280"))
        if (vote > 0) t.rating = set(t.rating, "%.1f".format(java.util.Locale.US, vote))
    }

    /** Автоматически найти и заполнить по названию. @return true, если нашлось. */
    fun autoFill(ctx: Context, t: Title, overwrite: Boolean = false): Boolean {
        val (q, y) = cleanName(t.originalName.ifBlank { t.name })
        val year = t.year.ifBlank { y ?: "" }.ifBlank { null }
        val type: Boolean? = if (t.sources.isEmpty() && t.tmdbId == 0) null else t.isMovie
        var hits = search(ctx, q, year, type)
        if (hits.isEmpty() && year != null) hits = search(ctx, q, null, type)
        if (hits.isEmpty() && type != null) hits = search(ctx, q, year, null)
        if (hits.isEmpty() && t.originalName.isNotBlank()) hits = search(ctx, cleanName(t.name).first, year, type)
        val hit = hits.firstOrNull() ?: return false
        apply(ctx, t, hit, overwrite)
        return true
    }
}
