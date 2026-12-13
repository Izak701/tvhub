package com.kino.app.player

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Return YouTube Dislike (returnyoutubedislikeapi.com): число дизлайков, которое YouTube скрыл.
 * Отправляется только id видео — без аккаунта и куки. Оценка по данным расширения, не точное число YouTube.
 */
object Ryd {
    class Votes(val likes: Long, val dislikes: Long)
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Votes>()

    fun votes(videoId: String): Votes? {
        cache[videoId]?.let { return it }
        return runCatching {
            val c = URL("https://returnyoutubedislikeapi.com/votes?videoId=$videoId").openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "Kino")
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() }); c.disconnect()
            Votes(o.optLong("likes", -1), o.optLong("dislikes", -1)).also { cache[videoId] = it }
        }.getOrNull()
    }
}
