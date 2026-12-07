package com.kino.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Профили: у каждого своя история, прогресс и «Продолжить». Каталог и сайты общие.
 * Детский профиль: без новинок и популярного, только сайты, отмеченные «для детей», и вход по PIN не нужен.
 * Сменить профиль из детского можно только по PIN (если он задан).
 */
object Profiles {
    data class P(val id: String, val name: String, val kids: Boolean, val emoji: String)

    @Volatile var currentId = "main"; private set
    private lateinit var app: Context

    private fun prefs() = app.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        app = ctx.applicationContext
        currentId = prefs().getString("current", "main") ?: "main"
        if (all().none { it.id == currentId }) currentId = "main"
    }

    fun all(): List<P> {
        val arr = runCatching { JSONArray(prefs().getString("list", "[]")) }.getOrDefault(JSONArray())
        val list = (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            P(it.getString("id"), it.getString("n"), it.optBoolean("k"), it.optString("e", "🙂"))
        }
        return listOf(P("main", prefs().getString("main_name", "Я") ?: "Я", false, prefs().getString("main_emoji", "😎") ?: "😎")) + list
    }

    fun current(): P = all().firstOrNull { it.id == currentId } ?: all().first()
    fun kids() = current().kids

    fun add(name: String, kids: Boolean, emoji: String): P {
        val p = P("u" + System.currentTimeMillis().toString(36), name, kids, emoji)
        save(all().drop(1) + p)
        return p
    }

    fun remove(id: String) {
        if (id == "main") return
        save(all().drop(1).filter { it.id != id })
        listOf("recent.json", "progress.json", "recent_deleted.json").forEach { java.io.File(app.filesDir, "p_${id}_$it").delete() }
        if (currentId == id) switch("main")
    }

    fun rename(id: String, name: String, emoji: String) {
        if (id == "main") { prefs().edit().putString("main_name", name).putString("main_emoji", emoji).apply(); return }
        save(all().drop(1).map { if (it.id == id) it.copy(name = name, emoji = emoji) else it })
    }

    private fun save(list: List<P>) = prefs().edit().putString("list", JSONArray().apply {
        list.forEach { put(JSONObject().put("id", it.id).put("n", it.name).put("k", it.kids).put("e", it.emoji)) }
    }.toString()).apply()

    fun switch(id: String) {
        currentId = id
        prefs().edit().putString("current", id).apply()
        Repo.reloadPersonal()
    }

    // ---------- PIN для выхода из детского профиля ----------
    fun pin(): String = prefs().getString("pin", "").orEmpty()
    fun setPin(p: String) = prefs().edit().putString("pin", p).apply()

    /** Сайт разрешён в детском профиле? */
    fun kidsAllowed(url: String): Boolean = prefs().getStringSet("kids_sites", emptySet())!!.any { url.startsWith(it) }
    fun setKidsAllowed(url: String, on: Boolean) {
        val s = prefs().getStringSet("kids_sites", emptySet())!!.toMutableSet()
        if (on) s += url else s -= url
        prefs().edit().putStringSet("kids_sites", s).apply()
    }
}
