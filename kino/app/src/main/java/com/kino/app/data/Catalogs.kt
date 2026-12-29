package com.kino.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Каталоги по ссылке: JSON (формат Kino или массив тайтлов) или M3U-плейлист. */
object Catalogs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun urls(ctx: Context): List<String> =
        prefs(ctx).getString("catalogs", "").orEmpty().lines().map { it.trim() }.filter { it.startsWith("http") }

    fun setUrls(ctx: Context, text: String) = prefs(ctx).edit().putString("catalogs", text.trim()).apply()

    fun lastUpdate(ctx: Context) = prefs(ctx).getLong("catalogsAt", 0)

    /** Обновить все каталоги в фоне. onDone(сообщение) вызывается в UI-потоке. */
    fun update(ctx: Context, onDone: (String) -> Unit = {}) {
        val list = urls(ctx)
        if (list.isEmpty()) { onDone("Нет ссылок на каталоги"); return }
        val app = ctx.applicationContext
        Thread {
            val results = list.map { u -> u to runCatching { Fetcher.catalog(u) } }
            Handler(Looper.getMainLooper()).post {
                var total = 0
                val errors = mutableListOf<String>()
                results.forEach { (u, r) ->
                    r.onSuccess { total += Repo.mergeCatalog(it) }
                        .onFailure { errors += "${u.substringAfter("://").substringBefore("/")}: ${it.message}" }
                }
                prefs(app).edit().putLong("catalogsAt", System.currentTimeMillis()).apply()
                onDone(buildString {
                    append("Обновлено тайтлов: $total")
                    if (errors.isNotEmpty()) append("\nОшибки:\n" + errors.joinToString("\n"))
                })
            }
        }.start()
    }

    /** Автообновление не чаще раза в 6 часов. */
    fun autoUpdate(ctx: Context, onDone: (String) -> Unit) {
        if (!com.kino.app.SafeMode.on && urls(ctx).isNotEmpty() && System.currentTimeMillis() - lastUpdate(ctx) > 6 * 3600_000L) update(ctx, onDone)
    }
}
