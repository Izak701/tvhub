package com.kino.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Сохранённые сайты с видео (плитки «Сайты и закреплённое»).
 * Удалённые помним с временем удаления — иначе синхронизация с телефоном/облаком возвращала их обратно.
 */
object Sites {
    /** t — когда добавлен/изменён (для синхронизации: что новее — удаление или добавление) */
    data class Site(val name: String, val url: String, val web: Boolean = false, val t: Long = 0)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Site> = runCatching {
        JSONArray(prefs(ctx).getString("sites", "[]")).objects().map { Site(it.optString("name"), it.optString("url"), it.optBoolean("web"), it.optLong("t")) }
    }.getOrDefault(emptyList())

    private fun store(ctx: Context, list: List<Site>) = prefs(ctx).edit().putString("sites",
        JSONArray().apply { list.forEach { put(JSONObject().put("name", it.name).put("url", it.url).put("web", it.web).put("t", it.t)) } }.toString()).apply()

    /** Удалённые: адрес → время удаления. */
    fun deleted(ctx: Context): Map<String, Long> = runCatching {
        val o = JSONObject(prefs(ctx).getString("sites_del", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.optLong(it) }
    }.getOrDefault(emptyMap())

    private fun storeDeleted(ctx: Context, m: Map<String, Long>) {
        // старше полугода — забываем, чтобы список не рос бесконечно
        val old = System.currentTimeMillis() - 180L * 24 * 3600 * 1000
        prefs(ctx).edit().putString("sites_del", JSONObject().apply { m.filterValues { it > old }.forEach { (k, v) -> put(k, v) } }.toString()).apply()
    }

    fun put(ctx: Context, site: Site, oldUrl: String? = null) {
        val l = all(ctx).filter { it.url != (oldUrl ?: site.url) }.toMutableList()
        l += site.copy(t = System.currentTimeMillis())
        store(ctx, l)
        val d = deleted(ctx)
        if (site.url in d) storeDeleted(ctx, d - site.url)
    }

    /**
     * Встроенные закладки: один раз кладём плитку на главную (открывается во встроенном браузере Kino).
     * Удалили — больше не возвращаем (флаг + пометка удаления, которая уходит и на другие устройства).
     */
    private val PRESETS = listOf(Site("HDrezka", "https://hdrezka.cm/", web = true))

    /** Сайт переехал: старый адрес → новый (для плиток, порядка плиток, детского режима и страниц из истории). */
    fun moved(url: String): String = url.replace(Regex("^https?://(www\\.)?hdrezka\\.ag(?=[/?#]|$)"), "https://hdrezka.cm")

    /** Один раз переводим сохранённое на новый адрес. Старый помечаем удалённым — иначе синхронизация вернёт его с другого устройства. */
    private fun moveOld(ctx: Context) {
        val sp = prefs(ctx)
        if (sp.getBoolean("moved_rezka_cm", false)) return
        all(ctx).forEach { s ->
            val to = moved(s.url); if (to == s.url) return@forEach
            if (all(ctx).none { it.url == to }) put(ctx, s.copy(url = to))
            remove(ctx, s.url)
        }
        // плитку убирали под старым адресом — под новым она тоже не нужна
        val del = deleted(ctx); val have = all(ctx)
        val gone = PRESETS.filter { p -> have.none { it.url == p.url } && del.keys.any { moved(it) == p.url } }
        val e = sp.edit()
        gone.forEach { e.putBoolean("preset_v2_" + it.url, true) }
        sp.getString("tiles_order", null)?.let { o -> e.putString("tiles_order", o.split('\n').joinToString("\n") { k -> tile(k) }) }
        sp.getStringSet("tiles_hidden", null)?.let { v -> e.putStringSet("tiles_hidden", v.map { tile(it) }.toSet()) }
        // настройки браузера для этого сайта: блокировщик, вид, версия для компьютера
        for ((k, v) in sp.all) if (k.endsWith(":hdrezka.ag")) k.removeSuffix("ag").let { n -> when (v) { is Boolean -> e.putBoolean(n + "cm", v); is String -> e.putString(n + "cm", v) } }
        val kids = ctx.getSharedPreferences("profiles", Context.MODE_PRIVATE)
        kids.getStringSet("kids_sites", null)?.let { v -> kids.edit().putStringSet("kids_sites", v.map { moved(it) }.toSet()).apply() }
        e.putBoolean("moved_rezka_cm", true).apply()
    }

    private fun tile(key: String) = if (key.startsWith("site:")) "site:" + moved(key.removePrefix("site:")) else moved(key)

    fun ensurePresets(ctx: Context) {
        moveOld(ctx)
        val sp = prefs(ctx)
        val del = deleted(ctx)
        val have = all(ctx)
        PRESETS.forEach { p ->
            val flag = "preset_v2_" + p.url   // v2: в 4.59 проверяем ещё раз — раньше вместо ссылки могла стоять плитка приложения HDrezka
            if (sp.getBoolean(flag, false)) return@forEach
            sp.edit().putBoolean(flag, true).apply()
            val host = android.net.Uri.parse(p.url).host.orEmpty().removePrefix("www.")
            // уже есть этот сайт (любое зеркало rezka) или его удаляли — не трогаем
            if (p.url in del || have.any { s -> android.net.Uri.parse(s.url).host.orEmpty().contains("rezka") || s.url.contains(host) }) return@forEach
            put(ctx, p)
        }
    }

    /** Вернуть встроенные закладки, даже если их удаляли (кнопка «Вернуть плитки как было»). */
    fun restorePresets(ctx: Context) {
        val sp = prefs(ctx)
        val have = all(ctx)
        PRESETS.forEach { p ->
            sp.edit().putBoolean("preset_v2_" + p.url, true).apply()
            if (have.any { it.url == p.url }) return@forEach
            put(ctx, p)   // put снимает и пометку удаления (вернётся и на других устройствах)
        }
    }

    fun remove(ctx: Context, url: String) {
        store(ctx, all(ctx).filter { it.url != url })
        storeDeleted(ctx, deleted(ctx) + (url to System.currentTimeMillis()))
    }

    /**
     * Слияние с другим устройством: удаление побеждает, если оно новее добавления (и наоборот).
     * @return true, если что-то изменилось
     */
    fun merge(ctx: Context, remote: List<Site>, remoteDel: Map<String, Long>): Boolean {
        val mine = all(ctx).associateBy { it.url }.toMutableMap()
        val del = deleted(ctx).toMutableMap()
        var changed = false
        remoteDel.forEach { (u, t) ->
            if ((del[u] ?: 0) < t) { del[u] = t; changed = true }
            val s = mine[u]
            if (s != null && s.t <= t) { mine.remove(u); changed = true }
        }
        remote.forEach { s ->
            if (s.url.isBlank() || s.url in mine) return@forEach
            val dt = del[s.url]
            if (dt != null && dt >= s.t) return@forEach // удалён позже, чем добавлен там
            mine[s.url] = s; del.remove(s.url); changed = true
        }
        if (changed) { store(ctx, mine.values.toList()); storeDeleted(ctx, del) }
        return changed
    }
}
