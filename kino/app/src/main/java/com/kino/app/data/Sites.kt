package com.kino.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Сохранённые сайты с видео. */
object Sites {
    data class Site(val name: String, val url: String, val web: Boolean = false)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Site> = runCatching {
        JSONArray(prefs(ctx).getString("sites", "[]")).objects().map { Site(it.optString("name"), it.optString("url"), it.optBoolean("web")) }
    }.getOrDefault(emptyList())

    private fun store(ctx: Context, list: List<Site>) = prefs(ctx).edit().putString("sites",
        JSONArray().apply { list.forEach { put(JSONObject().put("name", it.name).put("url", it.url).put("web", it.web)) } }.toString()).apply()

    fun put(ctx: Context, site: Site, oldUrl: String? = null) {
        val l = all(ctx).filter { it.url != (oldUrl ?: site.url) }.toMutableList()
        l += site
        store(ctx, l)
    }

    fun remove(ctx: Context, url: String) = store(ctx, all(ctx).filter { it.url != url })
}
