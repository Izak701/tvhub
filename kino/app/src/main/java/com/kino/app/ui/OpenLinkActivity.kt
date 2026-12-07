package com.kino.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Открыть присланную ссылку (например, из «Передачи»: «Поделиться → на ТВ»).
 * Прямая ссылка на видео — сразу в плеер, страница сайта — во встроенный браузер.
 */
class OpenLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // «Продолжить» из лаунчера: сразу с сохранённого места
        intent.getStringExtra("resume")?.let { u ->
            val r = com.kino.app.data.Repo.recent.firstOrNull { it.uri == u }
            if (r != null) {
                val at = com.kino.app.data.Repo.savedPosition(r.uri, r.name, r.page)?.position ?: 0L
                PlayerActivity.open(this, listOf(r.uri), listOf(r.name), 0, referer = r.page, startAt = at)
                finish(); return
            }
        }
        val url = (intent.getStringExtra("url") ?: intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT))
            ?.let { Regex("""https?://\S+""").find(it)?.value }
        if (url != null) {
            val media = Regex("""(?i)\.(m3u8|mpd|mp4|mkv|webm|avi|mov|ts|mp3|m4a)(\?|$)""").containsMatchIn(url)
            if (media) PlayerActivity.open(this, listOf(url), listOf(url.substringAfterLast('/').substringBefore('?')), 0)
            else startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
