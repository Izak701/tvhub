package com.kino.app.player

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * ВК Видео через официальный API ВК: вход VK ID (OAuth 2.1 + PKCE, без секретного ключа), ролики
 * в тех же Vid/Chan, что у YouTube, — чтобы раздел выглядел и работал так же.
 */
object Vk {
    const val CLIENT_ID = "54959564"
    const val REDIRECT = "https://localhost/vk"
    private const val V = "5.199"

    private lateinit var app: Context
    fun init(ctx: Context) { app = ctx.applicationContext }
    private fun prefs() = app.getSharedPreferences("vk", Context.MODE_PRIVATE)

    fun signedIn() = prefs().getString("token", null) != null
    fun userName(): String = prefs().getString("name", "").orEmpty()
    fun signOut() = prefs().edit().clear().apply()

    // ---------------- вход VK ID ----------------

    private fun rnd(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
        .let { Base64.encodeToString(it, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }

    /** Адрес страницы входа ВК. */
    fun authUrl(): String {
        val verifier = rnd(48); val state = rnd(16)
        prefs().edit().putString("verifier", verifier).putString("state", state).apply()
        val challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "https://id.vk.com/authorize?response_type=code&client_id=$CLIENT_ID" +
            "&redirect_uri=" + enc(REDIRECT) + "&state=$state&code_challenge=$challenge&code_challenge_method=S256" +
            "&scope=" + enc("vkid.personal_info video groups wall")
    }

    /** ВК вернул нас на REDIRECT — обменять код на ключ доступа. */
    fun finishAuth(redirect: String) {
        val u = Uri.parse(redirect)
        // ответ VK ID может прийти и параметрами, и одной строкой payload (JSON)
        val payload = u.getQueryParameter("payload")?.let { runCatching { JSONObject(it) }.getOrNull() }
        fun p(k: String) = u.getQueryParameter(k) ?: payload?.optString(k)?.ifBlank { null }
        u.getQueryParameter("error")?.let { error(u.getQueryParameter("error_description") ?: it) }
        val code = p("code") ?: error("ВК не вернул код входа")
        val state = p("state")
        if (state != prefs().getString("state", null)) error("Вход прерван — попробуйте ещё раз")
        val device = p("device_id").orEmpty()
        val r = post("https://id.vk.com/oauth2/auth", mapOf(
            "grant_type" to "authorization_code", "code" to code, "code_verifier" to prefs().getString("verifier", "").orEmpty(),
            "client_id" to CLIENT_ID, "device_id" to device, "redirect_uri" to REDIRECT, "state" to state.orEmpty()))
        save(r, device)
        runCatching { call("users.get", emptyMap()).optJSONArray("response")?.optJSONObject(0) }.getOrNull()?.let {
            prefs().edit().putString("name", "${it.optString("first_name")} ${it.optString("last_name")}".trim()).putLong("uid", it.optLong("id")).apply()
        }
    }

    private fun save(r: JSONObject, device: String) {
        r.optString("error").takeIf { it.isNotBlank() }?.let { error(r.optString("error_description").ifBlank { it }) }
        prefs().edit().putString("token", r.getString("access_token"))
            .putString("refresh", r.optString("refresh_token", prefs().getString("refresh", "")))
            .putString("device", device.ifBlank { prefs().getString("device", "") })
            .putLong("exp", System.currentTimeMillis() + r.optLong("expires_in", 3600) * 1000 - 60_000)
            .apply()
    }

    @Synchronized private fun token(): String {
        val t = prefs().getString("token", null) ?: error("Войдите через ВК")
        if (System.currentTimeMillis() < prefs().getLong("exp", 0)) return t
        val refresh = prefs().getString("refresh", "").orEmpty()
        if (refresh.isBlank()) return t
        val r = runCatching { post("https://id.vk.com/oauth2/auth", mapOf("grant_type" to "refresh_token", "refresh_token" to refresh,
            "client_id" to CLIENT_ID, "device_id" to prefs().getString("device", "").orEmpty(), "state" to rnd(16))) }.getOrNull()
        if (r != null && r.has("access_token")) save(r, ""); else if (r?.has("error") == true) { signOut(); error("Войдите через ВК снова") }
        return prefs().getString("token", t)!!
    }

    // ---------------- запросы ----------------

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun post(url: String, form: Map<String, String>): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 20_000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(form.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }.toByteArray()) }
        val s = (if (c.responseCode < 400) c.inputStream else c.errorStream).use { it.readBytes().toString(Charsets.UTF_8) }
        return JSONObject(s)
    }

    private fun call(method: String, args: Map<String, String>): JSONObject {
        val r = post("https://api.vk.com/method/$method", args + mapOf("access_token" to token(), "v" to V))
        r.optJSONObject("error")?.let { e ->
            if (e.optInt("error_code") == 5) { signOut(); error("Войдите через ВК снова") }
            error(e.optString("error_msg", "ошибка ВК"))
        }
        return r
    }

    // ---------------- разбор роликов ----------------

    private fun names(resp: JSONObject): Map<Long, Pair<String, String?>> {
        val m = HashMap<Long, Pair<String, String?>>()
        resp.optJSONArray("profiles")?.objects()?.forEach { m[it.optLong("id")] = "${it.optString("first_name")} ${it.optString("last_name")}".trim() to it.optString("photo_100").ifBlank { null } }
        resp.optJSONArray("groups")?.objects()?.forEach { m[-it.optLong("id")] = it.optString("name") to it.optString("photo_100").ifBlank { null } }
        return m
    }

    private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }

    private fun thumb(v: JSONObject): String? =
        (v.optJSONArray("image") ?: v.optJSONArray("first_frame"))?.objects()
            ?.filter { it.optInt("width") <= 800 }?.maxByOrNull { it.optInt("width") }?.optString("url")
            ?: v.optString("photo_320").ifBlank { null }

    /** Ролики из любого ответа (лента, поиск, список) — объекты с owner_id, id и title. */
    private fun collect(x: Any?, out: MutableList<JSONObject>) {
        when (x) {
            is JSONObject -> if (x.has("owner_id") && x.has("id") && x.has("title") && (x.has("duration") || x.has("image") || x.has("player"))) out += x
                else x.keys().forEach { collect(x.opt(it), out) }
            is JSONArray -> for (i in 0 until x.length()) collect(x.opt(i), out)
        }
    }

    private fun vids(resp: JSONObject): List<YouTube.Vid> {
        val r = resp.opt("response")
        val n = (r as? JSONObject)?.let { names(it) }.orEmpty()
        val l = ArrayList<JSONObject>(); collect(r, l)
        return l.distinctBy { "${it.optLong("owner_id")}_${it.optLong("id")}" }.filter { it.optInt("live") == 0 || it.has("files") }.map { v ->
            val owner = v.optLong("owner_id")
            val key = v.optString("access_key")
            val url = "https://vkvideo.ru/video${owner}_${v.optLong("id")}" + (if (key.isNotBlank()) "?access_key=$key" else "")
            VkVideo.remember(url, v.optJSONObject("files"), v.optString("player"))
            val who = n[owner]
            YouTube.Vid(url, v.optString("title"), who?.first.orEmpty(), "vk:$owner", thumb(v),
                v.optLong("duration", -1), v.optLong("views", -1), v.optLong("date") * 1000, "", who?.second)
        }
    }

    // ---------------- разделы ----------------

    /**
     * Главная: новые видео из подписок. Ленту новостей (newsfeed) ВК не даёт входу VK ID,
     * поэтому собираем сами: свежие ролики каналов, на которые вы подписаны, по дате.
     */
    fun feed(): List<YouTube.Vid> {
        val chans = channels()
        val owners = chans.take(24).mapNotNull { it.url.removePrefix("vk:").toLongOrNull() }
        if (owners.isEmpty()) return emptyList()
        // execute — до 25 запросов за один вызов (у ВК лимит ~3 запроса в секунду)
        val code = "return [" + owners.joinToString(",") { "API.video.get({\"owner_id\":$it,\"count\":8,\"extended\":1})" } + "];"
        val one = runCatching { call("execute", mapOf("code" to code)) }.getOrNull()
        val all = if (one != null) vids(one) else owners.flatMap { o ->
            Thread.sleep(350); runCatching { videos(o) }.getOrDefault(emptyList()).take(8) }
        val names = chans.associate { it.url to (it.name to it.avatar) }   // execute не возвращает названия каналов
        return all.map { v -> names[v.channelUrl]?.let { (n, a) -> v.copy(channel = v.channel.ifBlank { n }, avatar = v.avatar ?: a) } ?: v }
            .sortedByDescending { it.date }
    }

    fun search(q: String): List<YouTube.Vid> = vids(call("video.search", mapOf("q" to q, "count" to "100", "extended" to "1", "adult" to "0")))

    /** Ролики канала (сообщество: -id, человек: id), «Мои видео» — ownerId = null. */
    fun videos(ownerId: Long?, albumId: Long? = null): List<YouTube.Vid> = vids(call("video.get", buildMap {
        put("count", "100"); put("extended", "1")
        ownerId?.let { put("owner_id", it.toString()) }; albumId?.let { put("album_id", it.toString()) }
    }))

    /** Плейлисты: «Мои видео» и альбомы. Адрес — vkalbum:владелец:альбом. */
    fun albums(): List<YouTube.Chan> {
        val r = call("video.getAlbums", mapOf("count" to "100", "extended" to "1")).optJSONObject("response")
        return listOf(YouTube.Chan("vkalbum:me:", "Мои видео", null)) + r?.optJSONArray("items")?.objects().orEmpty().map { a ->
            YouTube.Chan("vkalbum:${a.optLong("owner_id")}:${a.optLong("id")}", a.optString("title"), thumb(a), a.optLong("count", -1))
        }
    }

    fun album(url: String): List<YouTube.Vid> {
        val p = url.removePrefix("vkalbum:").split(':')
        return videos(p.getOrNull(0)?.toLongOrNull(), p.getOrNull(1)?.toLongOrNull())
    }

    /** Каналы: сообщества, на которые вы подписаны. Адрес — vk:-id. */
    fun channels(): List<YouTube.Chan> =
        call("groups.get", mapOf("extended" to "1", "count" to "200", "fields" to "members_count")).optJSONObject("response")
            ?.optJSONArray("items")?.objects().orEmpty()
            .map { g -> YouTube.Chan("vk:-${g.optLong("id")}", g.optString("name"), g.optString("photo_200").ifBlank { g.optString("photo_100") }, g.optLong("members_count", -1)) }

    fun channel(url: String): List<YouTube.Vid> = videos(url.removePrefix("vk:").toLongOrNull())

    /** «Похожие» на экране просмотра: другие ролики того же канала. */
    fun related(url: String): List<YouTube.Vid> {
        val owner = VkVideo.videoId(url)?.substringBefore('_')?.toLongOrNull() ?: return emptyList()
        return runCatching { videos(owner) }.getOrDefault(emptyList()).filter { VkVideo.videoId(it.url) != VkVideo.videoId(url) }
    }
}
