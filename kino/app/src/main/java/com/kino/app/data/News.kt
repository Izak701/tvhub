package com.kino.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Новинки для главной: фильмы, сериалы, мультфильмы, аниме.
 *  • есть ключ TMDB — берём из TMDB (на русском, с фонами и описаниями);
 *  • нет ключа — бесплатные источники без регистрации: топ iTunes (фильмы, сериалы, детское) и Shikimori (аниме).
 * Кеш на 6 часов.
 */
object News {
    data class Item(
        val title: String, val year: String, val poster: String, val backdrop: String,
        val overview: String, val isMovie: Boolean, val tmdbId: Int = 0, val rating: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().put("t", title).put("y", year).put("p", poster).put("b", backdrop)
            .put("o", overview).put("m", isMovie).put("id", tmdbId).put("r", rating)

        companion object {
            fun from(o: JSONObject) = Item(o.optString("t"), o.optString("y"), o.optString("p"), o.optString("b"),
                o.optString("o"), o.optBoolean("m", true), o.optInt("id"), o.optString("r"))
        }
    }

    /** cat: new — новинки, popular — популярное, anime — аниме. */
    data class Shelf(val title: String, val items: List<Item>, val cat: String = "new")

    private const val TTL = 6L * 3600 * 1000
    private const val VER = 3 // формат/набор рядов; при смене кеш сбрасывается
    @Volatile private var shelves: List<Shelf> = emptyList()
    @Volatile private var loading = false
    private val main = Handler(Looper.getMainLooper())

    /** Нужны ли новинки вообще (выбраны в «Что показывать на главной»). */
    fun enabled(ctx: Context) = HomeRows.get(ctx).any { it == "new" || it == "popular" || it == "anime" }

    fun shelves(ctx: Context): List<Shelf> {
        if (!enabled(ctx)) return emptyList()
        if (shelves.isEmpty()) shelves = readCache(ctx).second
        return shelves
    }

    private fun file(ctx: Context) = File(ctx.filesDir, "news.json")

    private fun readCache(ctx: Context): Pair<Long, List<Shelf>> = runCatching {
        val o = JSONObject(file(ctx).readText())
        if (o.optInt("v") != VER) return@runCatching 0L to emptyList<Shelf>()
        val arr = o.getJSONArray("s")
        o.optLong("t") to (0 until arr.length()).map { i ->
            val s = arr.getJSONObject(i)
            val it = s.getJSONArray("i")
            Shelf(s.optString("n"), (0 until it.length()).map { k -> Item.from(it.getJSONObject(k)) }, s.optString("c", "new"))
        }
    }.getOrDefault(0L to emptyList())

    /** Обновить, если кеш устарел. onDone — в главном потоке, если что-то загрузилось. */
    fun load(ctx: Context, force: Boolean = false, onDone: () -> Unit) {
        if (!enabled(ctx) || loading || com.kino.app.SafeMode.on) return
        val (t, cached) = readCache(ctx)
        if (shelves.isEmpty()) shelves = cached
        if (!force && System.currentTimeMillis() - t < TTL && cached.isNotEmpty()) return
        loading = true
        val app = ctx.applicationContext
        Thread {
            val got = runCatching { fetch(app) }.getOrDefault(emptyList()).filter { it.items.isNotEmpty() }
            loading = false
            if (got.isNotEmpty()) {
                shelves = got
                runCatching {
                    file(app).writeText(JSONObject().put("v", VER).put("t", System.currentTimeMillis()).put("s", JSONArray().apply {
                        got.forEach { s -> put(JSONObject().put("n", s.title).put("c", s.cat).put("i", JSONArray().apply { s.items.forEach { put(it.toJson()) } })) }
                    }).toString())
                }
                main.post(onDone)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun fetch(ctx: Context): List<Shelf> =
        if (Tmdb.hasKey(ctx)) fromTmdb(ctx).ifEmpty { free() } else free()

    // ---------------- TMDB ----------------

    private fun fromTmdb(ctx: Context): List<Shelf> {
        val since = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().apply { add(Calendar.MONTH, -10) }.time)
        fun list(path: String, params: Map<String, String>, movie: Boolean) = runCatching {
            Tmdb.raw(ctx, path, params).optJSONArray("results").objects().mapNotNull { o ->
                val name = o.optString(if (movie) "title" else "name").ifBlank { return@mapNotNull null }
                val poster = o.optString("poster_path").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
                Item(name, o.optString(if (movie) "release_date" else "first_air_date").take(4),
                    Tmdb.imageUrl(ctx, poster, "w342"), Tmdb.imageUrl(ctx, o.optString("backdrop_path"), "w780"),
                    o.optString("overview"), movie, o.optInt("id"),
                    o.optDouble("vote_average", 0.0).takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f", it) } ?: "")
            }
        }.getOrDefault(emptyList())
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val today = df.format(Calendar.getInstance().time)
        val m4 = df.format(Calendar.getInstance().apply { add(Calendar.MONTH, -4) }.time)
        val m8 = df.format(Calendar.getInstance().apply { add(Calendar.MONTH, -8) }.time)
        return listOf(
            // новинки — только вышедшее за последние месяцы
            Shelf("Новинки кино", list("/discover/movie", mapOf("primary_release_date.gte" to m4, "primary_release_date.lte" to today,
                "sort_by" to "popularity.desc", "vote_count.gte" to "10", "include_adult" to "false"), true)),
            Shelf("Новые сериалы", list("/discover/tv", mapOf("first_air_date.gte" to m8, "first_air_date.lte" to today,
                "sort_by" to "popularity.desc", "vote_count.gte" to "5"), false)),
            Shelf("Новые мультфильмы", list("/discover/movie", mapOf("with_genres" to "16", "sort_by" to "popularity.desc",
                "primary_release_date.gte" to since, "primary_release_date.lte" to today, "include_adult" to "false"), true)),
            // популярное — что смотрят сейчас, любого года
            Shelf("Фильмы в тренде", list("/trending/movie/week", emptyMap(), true), "popular"),
            Shelf("Сериалы в тренде", list("/trending/tv/week", emptyMap(), false), "popular"),
            Shelf("Мультсериалы и аниме", list("/discover/tv", mapOf("with_genres" to "16", "sort_by" to "popularity.desc",
                "first_air_date.gte" to since), false), "anime")
        )
    }

    // ---------------- без ключа ----------------

    private fun free(): List<Shelf> {
        val year = Calendar.getInstance().get(Calendar.YEAR)
        fun fresh(i: Item) = (i.year.toIntOrNull() ?: 0) >= year - 1
        // Новинки: российский магазин iTunes давно не обновляется (там только старые фильмы),
        // поэтому свежий топ берём из казахстанского, а если и там мало нового — из американского (названия могут быть на английском).
        fun freshFeed(feed: String, genre: String?, movie: Boolean): List<Item> {
            var best = emptyList<Item>()
            for (cc in listOf("kz", "us")) {
                val l = itunes(cc, feed, genre, movie).filter(::fresh)
                if (l.size >= 6) return l
                if (l.size > best.size) best = l
            }
            return best
        }
        val ruMovies = itunes("ru", "topmovies", null, true)
        val ruTv = itunes("ru", "toptvseasons", null, false)
        return listOf(
            Shelf("Новинки кино", freshFeed("topmovies", null, true)),
            Shelf("Новые сериалы", freshFeed("toptvseasons", null, false)),
            Shelf("Новые мультфильмы", freshFeed("topmovies", "4410", true)),
            Shelf("Популярные фильмы", ruMovies.filterNot(::fresh), "popular"),
            Shelf("Популярные сериалы", ruTv.filterNot(::fresh), "popular"),
            Shelf("Аниме сейчас", shikimori(), "anime")
        )
    }

    private fun http(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "Kino/3 (Android)")
        c.setRequestProperty("Accept", "application/json")
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return c.inputStream.use { it.readBytes().decodeToString() }
        } finally { c.disconnect() }
    }

    private fun itunes(cc: String, feed: String, genre: String?, movie: Boolean): List<Item> = runCatching {
        val g = genre?.let { "/genre=$it" } ?: ""
        val o = JSONObject(http("https://itunes.apple.com/$cc/rss/$feed/limit=100$g/json?l=ru"))
        val entries = o.getJSONObject("feed").optJSONArray("entry") ?: return@runCatching emptyList<Item>()
        (0 until entries.length()).mapNotNull { i ->
            val e = entries.getJSONObject(i)
            val name = e.optJSONObject("im:name")?.optString("label").orEmpty().ifBlank { return@mapNotNull null }
            val imgs = e.optJSONArray("im:image")
            val img = imgs?.optJSONObject(imgs.length() - 1)?.optString("label").orEmpty()
                .replace(Regex("""/\d+x\d+[a-z]*\.(jpg|png)$"""), "/400x600bb.jpg")
            val year = e.optJSONObject("im:releaseDate")?.optString("label").orEmpty().take(4)
            val sum = e.optJSONObject("summary")?.optString("label").orEmpty()
            // у сезонов сериалов название вида «Сериал, Сезон 2»
            Item(name, year, img, "", sum, movie)
        }.distinctBy { it.title.substringBefore(", Сезон").substringBefore(", Season") }
    }.getOrDefault(emptyList())

    private fun shikimori(): List<Item> = runCatching {
        val arr = JSONArray(http("https://shikimori.one/api/animes?order=popularity&status=ongoing&limit=30&censored=true"))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            val name = o.optString("russian").ifBlank { o.optString("name") }.ifBlank { return@mapNotNull null }
            val img = o.optJSONObject("image")?.optString("original").orEmpty()
            if (img.isBlank() || img.contains("missing")) return@mapNotNull null
            Item(name, o.optString("aired_on").take(4), "https://shikimori.one$img", "",
                "", o.optString("kind") == "movie", rating = o.optString("score").takeIf { it != "0.0" }.orEmpty())
        }
    }.getOrDefault(emptyList())

    /** Адрес поиска на сайте (движок DLE — большинство русских киносайтов) или в Яндексе. */
    fun searchUrl(siteUrl: String?, query: String): String {
        val q = URLEncoder.encode(query, "UTF-8")
        if (siteUrl == null) return "https://yandex.ru/search/?text=" + URLEncoder.encode("$query смотреть онлайн", "UTF-8")
        val u = URL(siteUrl)
        return "${u.protocol}://${u.host}/index.php?do=search&subaction=search&story=$q"
    }
}

/** Что показывать на главной (Ещё → «Что показывать на главной»). */
object HomeRows {
    val ALL = listOf(
        "continue" to "Продолжить просмотр",
        "favs" to "Избранное (⭐ видео и фильмы)",
        "accounts" to "Мои списки (TMDB, Trakt)",
        "new" to "Новинки (кино, сериалы, мультфильмы)",
        "popular" to "Популярное и в тренде",
        "anime" to "Аниме",
        "history" to "История",
        "sites" to "Сайты и закреплённые страницы",
        "quick" to "Быстрый доступ (ссылка, файлы)",
        "catalog" to "Мой каталог (избранное, фильмы, жанры)"
    )
    private val DEFAULT = setOf("continue", "favs", "accounts", "new", "popular", "anime", "history", "sites", "catalog")

    // ряды, появившиеся позже: у тех, кто уже настраивал главную, включаем их один раз (потом — как выберут)
    private val ADDED = listOf("favs")

    fun get(ctx: Context): Set<String> {
        val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val stored = sp.getStringSet("home_rows", null) ?: return DEFAULT
        val known = sp.getStringSet("home_rows_known", emptySet()).orEmpty()
        return stored + ADDED.filter { it !in known }
    }

    fun set(ctx: Context, v: Set<String>) =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putStringSet("home_rows", v)
            .putStringSet("home_rows_known", ADDED.toSet()).apply()

    /** Свой порядок рядов главной (по названиям). Пусто — как задумано. */
    fun order(ctx: Context): List<String> =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("home_order", "").orEmpty().split('\n').filter { it.isNotBlank() }

    fun setOrder(ctx: Context, v: List<String>) =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("home_order", v.joinToString("\n")).apply()

    /** Ряды в выбранном порядке; новых рядов, которых ещё нет в списке, — в конце, как были. */
    fun <T> sort(ctx: Context, rows: List<T>, title: (T) -> String): List<T> {
        val o = order(ctx)
        if (o.isEmpty()) return rows
        return rows.withIndex().sortedBy { (i, r) -> o.indexOf(title(r)).let { k -> if (k >= 0) k else o.size + i } }.map { it.value }
    }
}
