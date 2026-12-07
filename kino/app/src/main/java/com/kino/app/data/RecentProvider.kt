package com.kino.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * «Продолжить просмотр» для лаунчера: только чтение, только для своих приложений семейства.
 * content://com.kino.app.recent/recent → name, uri, page, time, pos, dur
 */
class RecentProvider : ContentProvider() {
    private val family = setOf("com.example.tvlauncher", "com.example.pult", "com.example.peredacha", "com.example.spectrum")

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        if (callingPackage !in family) return null
        val c = MatrixCursor(arrayOf("name", "uri", "page", "time", "pos", "dur"))
        Repo.recent.asSequence().filter { r ->
            val p = Repo.savedPosition(r.uri, r.name, r.page)
            p != null && !p.watched && p.position > 5000 && (p.duration <= 0 || p.position < p.duration - 10_000)
        }.take(15).forEach { r ->
            val p = Repo.savedPosition(r.uri, r.name, r.page)!!
            c.addRow(arrayOf<Any>(r.name, r.uri, r.page, r.time, p.position, p.duration))
        }
        return c
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}
