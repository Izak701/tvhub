package com.example.tvlauncher

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/** Отдаёт приложению «Передача» текущий акцентный цвет, чтобы оформление совпадало. */
class ThemeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor? {
        val c = context ?: return null
        val idx = c.getSharedPreferences("launcher", 0).getInt("accent_idx", 0).coerceIn(0, Theme.colors.size - 1)
        val m = MatrixCursor(arrayOf("accent"))
        m.addRow(arrayOf<Any>(Theme.colors[idx]))
        return m
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
