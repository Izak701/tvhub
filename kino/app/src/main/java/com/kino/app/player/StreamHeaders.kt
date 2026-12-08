package com.kino.app.player

import android.net.Uri

/**
 * С какой страницы плеер сайта на самом деле просил поток. На LordFilm и похожих сайтах видео
 * показывает встроенный плеер с другого адреса (Alloha, Collaps, Kodik…), и сервер отдаёт куски видео,
 * только если «откуда» = адрес этого плеера, а не страница фильма. Плейлист при этом читается —
 * поэтому длительность видна, а картинки нет.
 */
object StreamHeaders {
    private val byHost = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?) = size > 64
    }

    @Synchronized fun note(url: String, referer: String?) {
        val h = Uri.parse(url).host ?: return
        if (!referer.isNullOrBlank()) byHost[h] = referer
    }

    @Synchronized fun referer(url: String, fallback: String): String {
        val h = Uri.parse(url).host ?: return fallback
        return byHost[h] ?: fallback
    }
}
