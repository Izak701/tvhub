package com.kino.app.player

import android.content.Context
import android.net.Uri

/**
 * Сайты, чей поток понимает только их собственный плеер: вместо плейлиста сервер отдаёт зашифрованный текст
 * (так делает, например, плеер на Юпиксе). Защиту не взламываем — такое видео смотрим на самом сайте во встроенном
 * браузере, а Kino помогает: сразу открывает страницу серии, помнит место и держит видео в истории.
 * Запоминается сервер видео (не сайт: у одного сайта бывает несколько плееров), на две недели — вдруг откроют.
 */
object SiteOnly {
    /** Сервер отдал не плейлист, а зашифрованный текст. */
    class Encrypted : Exception("Видео открывается только в плеере сайта")

    private const val TTL = 14 * 24 * 3600_000L
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("site_only", Context.MODE_PRIVATE)
    private fun key(url: String) = Uri.parse(url).host?.lowercase()?.split(".")?.takeLast(2)?.joinToString(".").orEmpty()

    fun known(c: Context, url: String?): Boolean {
        if (url == null || !url.startsWith("http") || !url.lowercase().contains(".m3u8")) return false
        return knownHost(c, url)
    }

    /** Адрес того же сервиса (страница его плеера или поток). */
    fun knownHost(c: Context, url: String): Boolean {
        return System.currentTimeMillis() - prefs(c).getLong(key(url), 0L) < TTL
    }

    fun mark(c: Context, url: String) = prefs(c).edit().putLong(key(url), System.currentTimeMillis()).apply()
    /** Этот сервер отдал обычный поток — отметка устарела. */
    fun unmark(c: Context, url: String) = prefs(c).edit().remove(key(url)).apply()

    /** Как [check], но «нет ответа» отличаем от «обычный поток»: null — не узнали. Не из главного потока. */
    fun probe(url: String, referer: String): Boolean? =
        runCatching { com.kino.app.data.Fetcher.get(url, referer) }.getOrNull()?.let { t ->
            if (isEncrypted(t)) true else if (t.contains("#EXTM3U")) false else null
        }

    /** Ответ на запрос плейлиста .m3u8 — JSON вместо «#EXTM3U». */
    fun isEncrypted(text: String): Boolean = text.trimStart().startsWith("{") && !text.contains("#EXTM3U")

    /** Проверить поток по сети (не из главного потока). Нет ответа — считаем обычным: разберётся плеер. */
    fun check(url: String, referer: String): Boolean =
        runCatching { isEncrypted(com.kino.app.data.Fetcher.get(url, referer)) }.getOrDefault(false)
}
