package com.kino.app.data

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns

/**
 * Голосовой поиск Android TV (кнопка микрофона → Google) ищет и в Kino: фильмы и сериалы каталога
 * и то, что вы смотрели. Нажатие на результат открывает его в Kino.
 */
class SearchProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val q = (args?.firstOrNull() ?: uri.lastPathSegment).orEmpty().trim()
            .takeIf { it.isNotEmpty() && it != SearchManager.SUGGEST_URI_PATH_QUERY } ?: return empty()
        val cols = arrayOf(
            BaseColumns._ID, SearchManager.SUGGEST_COLUMN_TEXT_1, SearchManager.SUGGEST_COLUMN_TEXT_2,
            SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE, SearchManager.SUGGEST_COLUMN_INTENT_DATA_ID,
            SearchManager.SUGGEST_COLUMN_CONTENT_TYPE, SearchManager.SUGGEST_COLUMN_PRODUCTION_YEAR,
            SearchManager.SUGGEST_COLUMN_IS_LIVE, SearchManager.SUGGEST_COLUMN_DURATION
        )
        val c = MatrixCursor(cols)
        val limit = uri.getQueryParameter(SearchManager.SUGGEST_PARAMETER_LIMIT)?.toIntOrNull() ?: 20
        var n = 0
        runCatching {
            for (t in Repo.search(q)) {
                if (n >= limit) break
                c.addRow(arrayOf<Any?>(n, t.name, listOf(t.year, t.genres).filter { it.isNotBlank() }.joinToString(" · "),
                    t.poster.ifBlank { null }, "t/" + Uri.encode(t.id), "video/mp4", t.year.take(4).toIntOrNull(), 0, 0))
                n++
            }
            val ql = q.lowercase()
            for (r in Repo.recent) {
                if (n >= limit) break
                if (!r.name.lowercase().contains(ql)) continue
                c.addRow(arrayOf<Any?>(n, r.name, "Продолжить в Kino", null, "r/" + Uri.encode(r.uri), "video/mp4", null, 0, 0))
                n++
            }
        }
        return c
    }

    private fun empty() = MatrixCursor(arrayOf(BaseColumns._ID))

    override fun getType(uri: Uri): String = SearchManager.SUGGEST_MIME_TYPE
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}
