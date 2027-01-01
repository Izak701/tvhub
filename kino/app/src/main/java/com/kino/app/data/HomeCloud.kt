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
        val b = k.call("open", null, Bundle().apply { putStringArrayList("uris", ArrayList(uris)) })
        b?.getStringArrayList("uris")?.takeIf { it.size == uris.size }?.also { places(it, b) }
    }.onFailure { release() }.getOrNull()

    /** Где остановились на других устройствах: если там смотрели позже, продолжаем оттуда. */
    private fun places(uris: List<String>, b: Bundle) {
        val ms = b.getLongArray("ms") ?: return // старое облако мест не знает
        val all = b.getLongArray("all") ?: return
        val at = b.getLongArray("at") ?: return
        uris.forEachIndexed { i, u ->
            val old = Repo.progressKeys(u, "", "", true).mapNotNull { Repo.progress[it] }.maxByOrNull { it.time }
            if (ms[i] >= 0 && at[i] > (old?.time ?: 0)) Repo.progress[u] = Progress(ms[i], all[i], Repo.seen(ms[i], all[i]), at[i])
        }
    }

    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Сообщить облаку место просмотра — его увидят все устройства. */
    @Synchronized fun seen(uri: String, pos: Long, duration: Long) {
        val k = client ?: return
        if (mine(uri)) io.execute { runCatching { k.call("seen", uri, Bundle().apply { putLong("ms", pos); putLong("all", duration) }) } }
    }

    @Synchronized fun release() {
        val k = client ?: return
        client = null
        // в той же очереди: последнее место успеет уйти
        io.execute { close(k) }
    }

    private fun close(k: ContentProviderClient) {
        runCatching { if (Build.VERSION.SDK_INT >= 24) k.close() else @Suppress("DEPRECATION") k.release() }
    }
}
