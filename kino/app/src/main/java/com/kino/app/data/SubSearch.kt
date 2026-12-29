package com.kino.app.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Поиск субтитров в интернете, без ключей и входа: фильм находим в открытом каталоге Cinemeta (понимает и русские названия),
 * субтитры — в базе OpenSubtitles через открытый каталог Stremio. Все вызовы — не из главного потока.
 */
object SubSearch {
    class Film(val id: String, val name: String, val year: String, val series: Boolean)
    class Sub(val url: String, val lang: String, val file: String)
    /** Что ищем: название без мусора и, если это серия, её номер. */
    class Query(val title: String, val season: Int, val episode: Int)

    fun query(raw: String): Query {
        val s = raw.replace('_', ' ')
        val se = Regex("(?i)\\bs(\\d{1,2})[ .]*e(\\d{1,3})").find(s)
        fun num(vararg r: String) = r.firstNotNullOfOrNull { Regex("(?i)$it").find(s)?.groupValues?.get(1)?.toIntOrNull() } ?: 0
        val season = se?.groupValues?.get(1)?.toInt() ?: num("(\\d{1,2})[ -]*(?:й |ый )?сезон", "сезон[ :№]*(\\d{1,2})")
        val ep = se?.groupValues?.get(2)?.toInt() ?: num("(\\d{1,4})[ -]*(?:я |ая )?(?:серия|эпизод)", "(?:серия|эпизод)[ :№]*(\\d{1,4})")
        // «Матрица / The Matrix» — хватает первой половины; номер серии и сезон в названии только мешают
        var title = Tmdb.cleanName(s).first.substringBefore(" / ")
        if (season > 0 || ep > 0) title = title.replace(Regex("(?i)\\s\\d+[ -]*(?:й|ый|я|ая)?\\s*$"), "")   // «Кухня 1 [сезон]», но не «Терминатор 2»
        title = title.trim(' ', '-', '—', ',', '.', '·', '|')
        return Query(title.ifBlank { Tmdb.cleanName(s).first }, if (ep > 0 && season == 0) 1 else season, ep)
    }

    fun films(q: String, seriesFirst: Boolean): List<Film> {
        fun one(type: String) = runCatching {
            val a = json("https://v3-cinemeta.strem.io/catalog/$type/top/search=${URLEncoder.encode(q, "UTF-8").replace("+", "%20")}.json").optJSONArray("metas") ?: return@runCatching emptyList()
            (0 until minOf(a.length(), 8)).map { a.getJSONObject(it) }.filter { it.optString("id").startsWith("tt") }
                .map { Film(it.getString("id"), it.optString("name"), it.optString("releaseInfo"), type == "series") }
        }
        val m = one("movie"); val s = one("series")
        if (m.isFailure && s.isFailure) throw m.exceptionOrNull()!!
        return if (seriesFirst) s.getOrDefault(emptyList()) + m.getOrDefault(emptyList()) else m.getOrDefault(emptyList()) + s.getOrDefault(emptyList())
    }

    /** Русские — первыми, дальше английские и остальные. */
    fun subs(f: Film, season: Int, episode: Int): List<Sub> {
        val a = json("https://opensubtitles-v3.strem.io/subtitles/" + (if (f.series) "series/${f.id}:$season:$episode" else "movie/${f.id}") + ".json").optJSONArray("subtitles") ?: return emptyList()
        val order = listOf("rus", "ukr", "kaz", "eng")
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("url").startsWith("https://") }
            .map { Sub(it.getString("url"), it.optString("lang"), it.optString("subtitleFileName").ifBlank { "№" + it.optString("id") }) }
            .sortedBy { s -> order.indexOf(s.lang).let { if (it < 0) 99 else it } }
    }

    fun langName(code: String): String = when (code) {
        "rus" -> "Русские"; "eng" -> "Английские"; "ukr" -> "Украинские"; "kaz" -> "Казахские"
        else -> runCatching { java.util.Locale(code).getDisplayLanguage(java.util.Locale("ru")) }.getOrDefault(code).replaceFirstChar { it.uppercase() }
    }

    private fun json(u: String): JSONObject {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "Kino")
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return JSONObject(c.inputStream.use { it.readBytes().decodeToString() })
        } finally { c.disconnect() }
    }
}
