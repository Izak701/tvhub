package com.kino.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class ListStatus(val label: String) {
    NONE("Не в списке"),
    WATCHING("Смотрю"),
    PLANNED("В планах"),
    COMPLETED("Просмотрено"),
    ON_HOLD("Отложено"),
    DROPPED("Брошено");

    companion object {
        fun of(s: String?) = values().firstOrNull { it.name == s } ?: NONE
    }
}

data class Episode(var name: String, var url: String) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("url", url)

    companion object {
        fun from(o: JSONObject) = Episode(o.optString("name"), o.optString("url"))
    }
}

/** Источник / озвучка: набор серий с одного сайта или от одной студии. */
data class Source(
    var id: String = UUID.randomUUID().toString(),
    var name: String = "",
    var referer: String = "",
    var episodes: MutableList<Episode> = mutableListOf(),
    /** Общая ссылка (плейлист/страница/JSON), из которой серии подгружаются автоматически. */
    var autoUrl: String = "",
    var updatedAt: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("referer", referer)
        .put("autoUrl", autoUrl).put("updatedAt", updatedAt)
        .put("episodes", JSONArray().apply { episodes.forEach { put(it.toJson()) } })

    companion object {
        fun from(o: JSONObject) = Source(
            id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
            name = o.optString("name"),
            referer = o.optString("referer"),
            autoUrl = o.optString("autoUrl"),
            updatedAt = o.optLong("updatedAt"),
            episodes = o.optJSONArray("episodes").objects().map { Episode.from(it) }.toMutableList()
        )
    }
}

data class Title(
    var id: String = UUID.randomUUID().toString(),
    var name: String = "",
    var originalName: String = "",
    var poster: String = "",
    var description: String = "",
    var year: String = "",
    var genres: String = "",
    /** Рейтинг TMDB, напр. "7.8" */
    var rating: String = "",
    /** Широкий кадр-фон (для ТВ) */
    var backdrop: String = "",
    var tmdbId: Int = 0,
    var isMovie: Boolean = false,
    var status: ListStatus = ListStatus.NONE,
    var favorite: Boolean = false,
    var addedAt: Long = System.currentTimeMillis(),
    var lastWatchedAt: Long = 0L,
    var lastEpisodeUrl: String = "",
    var lastSourceId: String = "",
    var sources: MutableList<Source> = mutableListOf()
) {
    val episodeCount: Int get() = sources.maxOfOrNull { it.episodes.size } ?: 0

    /** Список жанров без пробелов и пустых. */
    val genreList: List<String> get() =
        genres.split(',', '/', ';').map { it.trim().replaceFirstChar { c -> c.uppercase() } }.filter { it.isNotEmpty() }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("originalName", originalName)
        .put("poster", poster).put("description", description).put("year", year)
        .put("genres", genres).put("rating", rating).put("backdrop", backdrop).put("tmdbId", tmdbId)
        .put("isMovie", isMovie).put("status", status.name)
        .put("favorite", favorite).put("addedAt", addedAt).put("lastWatchedAt", lastWatchedAt)
        .put("lastEpisodeUrl", lastEpisodeUrl).put("lastSourceId", lastSourceId)
        .put("sources", JSONArray().apply { sources.forEach { put(it.toJson()) } })

    companion object {
        fun from(o: JSONObject) = Title(
            id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
            name = o.optString("name"),
            originalName = o.optString("originalName"),
            poster = o.optString("poster"),
            description = o.optString("description"),
            year = o.optString("year"),
            genres = o.optString("genres"),
            rating = o.optString("rating"),
            backdrop = o.optString("backdrop"),
            tmdbId = o.optInt("tmdbId"),
            isMovie = o.optBoolean("isMovie"),
            status = ListStatus.of(o.optString("status")),
            favorite = o.optBoolean("favorite"),
            addedAt = o.optLong("addedAt", System.currentTimeMillis()),
            lastWatchedAt = o.optLong("lastWatchedAt"),
            lastEpisodeUrl = o.optString("lastEpisodeUrl"),
            lastSourceId = o.optString("lastSourceId"),
            sources = o.optJSONArray("sources").objects().map { Source.from(it) }.toMutableList()
        )
    }
}

/** time — когда менялось (для синхронизации между устройствами). */
data class Progress(var position: Long = 0, var duration: Long = 0, var watched: Boolean = false, var time: Long = 0) {
    fun toJson(): JSONObject = JSONObject().put("p", position).put("d", duration).put("w", watched).put("u", time)

    companion object {
        fun from(o: JSONObject) = Progress(o.optLong("p"), o.optLong("d"), o.optBoolean("w"), o.optLong("u"))
    }
}

fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/**
 * Разбор текста со ссылками. Каждая строка — одна серия:
 *   https://site/ep1.m3u8
 *   Серия 1 | https://site/ep1.mp4
 * Также понимает плейлисты M3U (#EXTINF:-1,Название).
 */
fun parseEpisodes(text: String, isMovie: Boolean): MutableList<Episode> {
    val res = mutableListOf<Episode>()
    var pending: String? = null
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.isEmpty() || line.equals("#EXTM3U", true)) continue
        if (line.startsWith("#EXTINF", true)) {
            pending = line.substringAfter(",", "").trim().ifEmpty { null }
            continue
        }
        if (line.startsWith("#")) continue
        val name: String
        val url: String
        if (line.contains("|")) {
            name = line.substringBefore("|").trim()
            url = line.substringAfter("|").trim()
        } else {
            name = pending ?: ""
            url = line
        }
        pending = null
        if (url.isBlank()) continue
        val n = res.size + 1
        res += Episode(name.ifBlank { if (isMovie) (if (n == 1) "Фильм" else "Часть $n") else "Серия $n" }, url)
    }
    return res
}

fun episodesToText(list: List<Episode>) = list.joinToString("\n") { "${it.name} | ${it.url}" }
