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
                PlayerActivity.open(this, listOf(r.uri), listOf(r.name), 0, referer = r.page, startAt = if (at > 5000) at else -1L)
                finish(); return
            }
        }
        // результат голосового поиска Android TV
        intent.data?.takeIf { it.scheme == "kino" }?.let { d ->
            val rest = d.toString().substringAfter("kino://title/")
            val id = android.net.Uri.decode(rest.substringAfter('/'))
            when {
                rest.startsWith("t/") -> com.kino.app.data.Repo.titles.firstOrNull { it.id == id }?.let { openTitle(this, it) }
                rest.startsWith("r/") -> com.kino.app.data.Repo.recent.firstOrNull { it.uri == id }?.let { r ->
                    val at = com.kino.app.data.Repo.savedPosition(r.uri, r.name, r.page)?.position ?: 0L
                    PlayerActivity.open(this, listOf(r.uri), listOf(r.name), 0, referer = r.page, startAt = if (at > 5000) at else -1L)
                }
            }
            finish(); return
        }
        val url = (intent.getStringExtra("url") ?: intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT))
            ?.let { Regex("""https?://\S+""").find(it)?.value }
        // ссылка на канал YouTube — раздел YouTube в Kino
        if (url != null && com.kino.app.player.YouTube.isYoutube(url) && Regex("""youtube\.com/(@|channel/|c/|user/)""").containsMatchIn(url)) {
            startActivity(Intent(this, YouTubeActivity::class.java).putExtra("channel", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish(); return
        }
        if (url != null && com.kino.app.player.YouTube.isYoutube(url) && youtubeInPlayer()) {
            // YouTube → наш плеер: сначала узнаём название (заодно разбор ссылок уже готов к старту)
            android.widget.Toast.makeText(this, "YouTube: открываю в плеере Kino…", android.widget.Toast.LENGTH_SHORT).show()
            // окно (прозрачное) не закрываем, пока не откроем плеер: из фона Android 10+ не даёт запускать окна —
            // ссылка, присланная из другого приложения, иначе «ничего не открывала»
            Thread {
                val title = runCatching { com.kino.app.player.YouTube.title(url) }.getOrNull() ?: "YouTube"
                runOnUiThread {
                    if (!isFinishing) PlayerActivity.open(this, listOf(url), listOf(title), 0)
                    finish()
                }
            }.start()
            return
        }
        if (url != null) {
            val media = Regex("""(?i)\.(m3u8|mpd|mp4|mkv|webm|avi|mov|ts|mp3|m4a)(\?|$)""").containsMatchIn(url)
            if (media) PlayerActivity.open(this, listOf(url), listOf(url.substringAfterLast('/').substringBefore('?')), 0)
            else startActivity(Intent(this, WebPlayerActivity::class.java).putExtra("url", url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }

    private fun youtubeInPlayer() = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("yt_player", true)
}
