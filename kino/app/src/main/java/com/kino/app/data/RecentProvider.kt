package com.kino.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * «Продолжить просмотр» для лаунчера: только чтение, только для своих приложений семейства.
 * content://com.kino.app.recent/recent → name, uri, page, time, pos, dur, image
 * image — http-адрес картинки или content://com.kino.app.recent/img/<имя файла> (кадр из кэша Kino)
 */
class RecentProvider : ContentProvider() {
    private val family = setOf("com.example.tvlauncher", "com.example.pult", "com.example.peredacha", "com.example.spectrum")

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        if (callingPackage !in family) return null
        val c = MatrixCursor(arrayOf("name", "uri", "page", "time", "pos", "dur", "image"))
        val covers = context!!.getSharedPreferences("covers", android.content.Context.MODE_PRIVATE)
        Repo.recent.asSequence().filter { r -> !com.kino.app.player.YouTube.isYoutube(r.uri) } .filter { r ->
            val p = Repo.savedPosition(r.uri, r.name, r.page)
            p != null && !p.watched && p.position > 5000 && (p.duration <= 0 || p.position < p.duration - 10_000)
        }.take(15).forEach { r ->
            val p = Repo.savedPosition(r.uri, r.name, r.page)!!
            c.addRow(arrayOf<Any>(r.name, r.uri, r.page, r.time, p.position, p.duration, image(covers, r.uri)))
        }
        return c
    }

    /** Картинка для карточки лаунчера: обложка, найденная Kino, или кадр YouTube. */
    private fun image(covers: android.content.SharedPreferences, uri: String): String {
        val v = covers.getString("v:" + uri, null).orEmpty()
        if (v.startsWith("http")) return v
        if (v.startsWith("file:")) return "content://com.kino.app.recent/img/" + java.io.File(v.removePrefix("file:")).name
        com.kino.app.player.YouTube.videoId(uri)?.takeIf { com.kino.app.player.YouTube.isYoutube(uri) || uri.startsWith("youtube:") }
            ?.let { return "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
        return ""
    }

    /** Отдаёт только кадры из своего кэша обложек и только приложениям семейства. */
    override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor? {
        if (callingPackage !in family || mode != "r") throw SecurityException("нет доступа")
        val name = uri.lastPathSegment ?: return null
        if (!Regex("""[0-9a-f]{32}\.jpg""").matches(name)) return null
        val f = java.io.File(java.io.File(context!!.cacheDir, "covers"), name)
        if (!f.isFile) return null
        return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}
