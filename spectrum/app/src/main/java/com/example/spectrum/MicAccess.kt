package com.example.spectrum

import android.content.Context

/** Каким приложениям телефон отдаёт звук микрофона по Wi‑Fi. */
object MicAccess {
    /** Свои приложения — известны заранее (пакет → название). */
    val FAMILY = linkedMapOf(
        "com.example.spectrum" to "Спектр",
        "com.example.tvlauncher" to "Лаунчер",
        "com.example.pult" to "Пульт",
        "com.example.peredacha" to "Передача",
        "com.kino.app" to "Kino"
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("mic_access", Context.MODE_PRIVATE)

    @Volatile private var cacheAll: Boolean? = null
    @Volatile private var cache: Set<String>? = null

    /** «Всем приложениям» — без списка. */
    fun allowAll(ctx: Context): Boolean = cacheAll ?: prefs(ctx).getBoolean("all", false).also { cacheAll = it }

    fun allowedSet(ctx: Context): Set<String> =
        cache ?: (prefs(ctx).getStringSet("apps", null)?.toSet() ?: FAMILY.keys.toSet()).also { cache = it }

    fun isAllowed(ctx: Context, pkg: String) = allowAll(ctx) || pkg in allowedSet(ctx)

    fun setAllowAll(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("all", on).apply(); cacheAll = on }

    fun setAllowed(ctx: Context, set: Set<String>) { prefs(ctx).edit().putStringSet("apps", HashSet(set)).apply(); cache = set }

    /** Запомненные названия приложений, которые когда-либо просили звук. */
    fun known(ctx: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>(FAMILY)
        prefs(ctx).getStringSet("seen", emptySet())!!.forEach { e ->
            val pkg = e.substringBefore('|'); val label = e.substringAfter('|', pkg)
            if (pkg !in out) out[pkg] = label
        }
        return out
    }

    fun remember(ctx: Context, pkg: String, label: String) {
        if (pkg in FAMILY) return
        val p = prefs(ctx)
        val set = HashSet(p.getStringSet("seen", emptySet())!!)
        if (set.none { it.startsWith("$pkg|") }) { set += "$pkg|$label"; p.edit().putStringSet("seen", set).apply() }
    }
}
