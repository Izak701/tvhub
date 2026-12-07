package com.kino.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.kino.app.data.ListStatus
import com.kino.app.data.Repo
import com.kino.app.data.Source
import com.kino.app.data.Title

object Play {
    const val UA = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    const val UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    /** UA последней страницы во встроенном браузере — с ним же плеер запрашивает видео. */
    @Volatile var currentUa: String = UA

    enum class Mode { AUTO, NATIVE, WEB, EXTERNAL }

    private val videoExt = listOf(".mp4", ".m3u8", ".mkv", ".webm", ".mpd", ".mov", ".avi", ".ts", ".m4v", ".3gp", ".flv")

    fun isDirect(url: String): Boolean {
        val u = url.lowercase()
        if (!u.startsWith("http")) return true // rtsp, rtmp, udp, smb, ftp, файлы, «[1080p]…»
        if (com.kino.app.player.LinkResolver.needsResolve(url)) return true // плеер сам разберётся со ссылкой
        val path = u.substringBefore("?").substringBefore("#")
        val ext = path.substringAfterLast('/').substringAfterLast('.', "")
        return videoExt.any { path.endsWith(it) } || u.contains(".m3u8") || u.contains(".mpd") ||
            ext in com.kino.app.data.Formats.video || ext in com.kino.app.data.Formats.audio
    }

    fun start(ctx: Context, t: Title, src: Source, index: Int, mode: Mode = Mode.AUTO) {
        val ep = src.episodes.getOrNull(index) ?: return
        t.lastWatchedAt = System.currentTimeMillis()
        t.lastEpisodeUrl = ep.url
        t.lastSourceId = src.id
        if (t.status == ListStatus.NONE || t.status == ListStatus.PLANNED) t.status = ListStatus.WATCHING
        Repo.save()

        val m = if (mode == Mode.AUTO) (if (isDirect(ep.url)) Mode.NATIVE else Mode.WEB) else mode
        when (m) {
            Mode.NATIVE -> PlayerActivity.open(ctx, src.episodes.map { it.url }, src.episodes.map { "${t.name} — ${it.name}" },
                index, src.referer, t.id, src.id)
            Mode.WEB -> ctx.startActivity(Intent(ctx, WebPlayerActivity::class.java)
                .putExtra("url", ep.url).putExtra("referer", src.referer))
            else -> try {
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(ep.url), "video/*")
                    .putExtra("title", "${t.name} — ${ep.name}")
                ctx.startActivity(Intent.createChooser(i, "Открыть в…"))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(ctx, "Нет внешнего плеера", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Источник для продолжения: последний открытый или первый с сериями. */
    fun resumeSource(t: Title): Source? =
        t.sources.firstOrNull { it.id == t.lastSourceId && it.episodes.isNotEmpty() }
            ?: t.sources.firstOrNull { s -> s.episodes.any { it.url == t.lastEpisodeUrl } }
            ?: t.sources.firstOrNull { it.episodes.isNotEmpty() }

    /** Следующая серия: последняя открытая (если не досмотрена) или первая непросмотренная. */
    fun resumeIndex(t: Title, s: Source): Int {
        val last = s.episodes.indexOfFirst { it.url == t.lastEpisodeUrl }
        if (last >= 0) return if (Repo.isWatched(s.episodes[last].url) && last < s.episodes.lastIndex) last + 1 else last
        val other = t.sources.firstNotNullOfOrNull { o -> o.episodes.indexOfFirst { it.url == t.lastEpisodeUrl }.takeIf { it >= 0 } }
        if (other != null) return other.coerceAtMost(s.episodes.lastIndex)
        return s.episodes.indexOfFirst { !Repo.isWatched(it.url) }.takeIf { it >= 0 } ?: 0
    }

    /** Сразу продолжить просмотр (с позиции, на которой остановились). @return false — нет ссылок. */
    fun resume(ctx: Context, t: Title): Boolean {
        val s = resumeSource(t) ?: return false
        start(ctx, t, s, resumeIndex(t, s))
        return true
    }
}
