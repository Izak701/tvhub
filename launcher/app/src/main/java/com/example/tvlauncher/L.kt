package com.example.tvlauncher

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/**
 * Переводы. Исходные строки в коде русские: L.t("Русский текст") и L.f("Текст {} и {}", a, b).
 * Словари лежат в assets/lang/<код>.json: {"русская строка": "перевод"}. Нет перевода — показывается русский.
 */
object L {
    val CODES = listOf("auto", "ru", "en", "kk", "uk", "tr", "fr")
    private val NAMES = listOf("Авто / Auto", "Русский", "English", "Қазақша", "Українська", "Türkçe", "Français")

    @Volatile var stamp = 0
        private set
    @Volatile private var ctx: Context? = null
    @Volatile private var code = ""
    @Volatile private var map: Map<String, String> = emptyMap()

    private fun app(): Context? {
        ctx?.let { return it }
        return try {
            val a = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Context
            if (a != null) ctx = a.applicationContext ?: a
            ctx
        } catch (e: Throwable) {
            null
        }
    }

    fun init(c: Context) {
        if (ctx == null) ctx = c.applicationContext ?: c
        if (code.isEmpty()) load()
    }

    private fun pref(c: Context) = c.getSharedPreferences("lang_prefs", Context.MODE_PRIVATE)

    fun saved(): String = try { pref(app()!!).getString("lang", "auto") ?: "auto" } catch (e: Throwable) { "auto" }

    private fun resolve(v: String): String {
        if (v != "auto") return if (v in CODES) v else "ru"
        return when (Locale.getDefault().language) {
            "ru", "be" -> "ru"
            "kk" -> "kk"
            "uk" -> "uk"
            "tr" -> "tr"
            "fr" -> "fr"
            else -> "en"
        }
    }

    private fun load() {
        val c = app() ?: return
        val r = resolve(saved())
        var m: Map<String, String> = emptyMap()
        if (r != "ru") {
            try {
                val txt = c.assets.open("lang/$r.json").bufferedReader().use { it.readText() }
                val o = JSONObject(txt)
                val h = HashMap<String, String>(o.length() * 2)
                val it = o.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    h[k] = o.getString(k)
                }
                m = h
            } catch (e: Throwable) {
            }
        }
        map = m
        code = r
    }

    fun set(c: Context, v: String) {
        init(c)
        pref(c).edit().putString("lang", v).apply()
        code = ""
        load()
        stamp++
    }

    fun current(): String {
        if (code.isEmpty()) load()
        return code
    }

    fun labels(): List<String> = NAMES
    fun index(): Int = CODES.indexOf(saved()).coerceAtLeast(0)
    fun label(): String = NAMES[index()]

    private var back: Map<String, String> = emptyMap()
    private var backOf: Map<String, String>? = null

    /** Русский исходник по переводу (для подбора значков); не нашёлся — та же строка. */
    fun src(s: String): String {
        if (map.isEmpty()) return s
        if (backOf !== map) { backOf = map; back = map.entries.associate { it.value to it.key } }
        return back[s] ?: back[s.substringBefore(": ")] ?: back[s.substringBefore(": ") + ": "] ?: s
    }

    fun t(s: String): String {
        if (code.isEmpty()) load()
        if (code == "ru" || code.isEmpty()) return s
        return map[s] ?: s
    }

    fun f(tpl: String, vararg a: Any?): String {
        val s = t(tpl)
        if (a.isEmpty()) return s
        val sb = StringBuilder(s.length + 16)
        var i = 0
        var k = 0
        while (i < s.length) {
            if (s[i] == '{' && i + 1 < s.length && s[i + 1] == '}') {
                if (k < a.size) sb.append(a[k].toString().let { v -> if (v.any { ch -> ch in 'А'..'я' || ch == 'ё' || ch == 'Ё' }) t(v) else v })
                k++
                i += 2
            } else {
                sb.append(s[i])
                i++
            }
        }
        return sb.toString()
    }
}
