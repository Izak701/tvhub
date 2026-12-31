package com.kino.app.data

import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle

/**
 * Фильмы из «Домашнего облака». Ссылка вида http://127.0.0.1:8788/… ведёт на само это устройство, поэтому на другом
 * она не работает: там ссылку надо получить у своего облака. Заодно вызов будит его, если система успела закрыть.
 */
object HomeCloud {
    private const val AUTHORITY = "com.homecloud.app.link"
    /** Пока держим связь, система не закрывает облако во время просмотра. */
    private var client: ContentProviderClient? = null

    /** Именно ссылка облака: на 127.0.0.1 бывают и другие адреса. */
    private val LINK = Regex("http://127\\.0\\.0\\.1:\\d+/[0-9a-f]{32}/\\d+/\\d+/.+")

    fun mine(uri: String) = LINK.matches(uri)

    /** Рабочие на этом устройстве ссылки; null — облака здесь нет или оно не привязано. */
    @Synchronized fun local(c: Context, uris: List<String>): List<String>? = runCatching {
        val k = client ?: c.applicationContext.contentResolver.acquireUnstableContentProviderClient(Uri.parse("content://$AUTHORITY")) ?: return null
        client = k
        k.call("open", null, Bundle().apply { putStringArrayList("uris", ArrayList(uris)) })?.getStringArrayList("uris")?.takeIf { it.size == uris.size }
    }.onFailure { release() }.getOrNull()

    @Synchronized fun release() {
        val k = client ?: return
        client = null
        runCatching { if (Build.VERSION.SDK_INT >= 24) k.close() else @Suppress("DEPRECATION") k.release() }
    }
}
