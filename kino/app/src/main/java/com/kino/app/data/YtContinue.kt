package com.kino.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount
import org.json.JSONArray
import org.json.JSONObject

/**
 * «Продолжить просмотр» для YouTube на главной Kino: несколько недосмотренных роликов.
 * Источник — история аккаунта YouTube (общая со всеми устройствами и официальным приложением):
 * начали в YouTube — продолжите в Kino, и наоборот. Без входа — то, что смотрели в Kino.
 * В «Недавних» и истории Kino ролики YouTube не показываются — их история живёт в YouTube.
 */
object YtContinue {
    data class Item(val uri: String, val name: String, val pct: Int, val durSec: Long)

    private const val MAX = 5
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var loading = false
    @Volatile private var loadedAt = 0L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("yt_continue", Context.MODE_PRIVATE)

    fun list(ctx: Context): List<Item> = runCatching {
        val a = JSONArray(prefs(ctx).getString("items", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Item(it.getString("u"), it.optString("n"), it.optInt("p", -1), it.optLong("d"))
        }
    }.getOrDefault(emptyList())

    /** Обновить в фоне (не чаще раза в минуту, если не force); onDone — на главном потоке, если что-то изменилось. */
    fun load(ctx: Context, force: Boolean = false, onDone: () -> Unit) {
        if (com.kino.app.SafeMode.on || loading || (!force && System.currentTimeMillis() - loadedAt < 60_000)) return
        loading = true
        val app = ctx.applicationContext
        Thread {
            val before = prefs(app).getString("items", "[]")
            runCatching { refresh(app) }.onFailure { android.util.Log.w("KinoYT", "continue refresh failed", it) }
            loadedAt = System.currentTimeMillis(); loading = false
            if (prefs(app).getString("items", "[]") != before) main.post(onDone)
        }.start()
    }

    /** После просмотра: через пару секунд подтянуть свежую историю. */
    fun refreshSoon(ctx: Context) { loadedAt = 0; load(ctx) {} }

    private fun refresh(ctx: Context) {
        val out = ArrayList<Item>()
        if (YtAccount.signedIn()) {
            // история аккаунта: недосмотренные (полоска прогресса 3…95 %)
            YtAccount.historyPage(null).items.filter { it.progress in 3..95 }.take(MAX).forEach { v ->
                out += Item(v.url, v.title, v.progress, v.duration.coerceAtLeast(0))
                applyPosition(v.url, v.title, v.progress, v.duration)
            }
        } else {
            Repo.recent.toList().filter { YouTube.isYoutube(it.uri) }.forEach { r ->
                if (out.size >= MAX) return@forEach
                val p = Repo.progress[r.uri] ?: return@forEach
                if (p.watched || p.position < 5000 || p.duration <= 0 || p.position > p.duration - 30_000) return@forEach
                out += Item(r.uri, r.name, (p.position * 100 / p.duration).toInt(), p.duration / 1000)
            }
        }
        val a = JSONArray()
        out.forEach { a.put(JSONObject().put("u", it.uri).put("n", it.name).put("p", it.pct).put("d", it.durSec)) }
        prefs(ctx).edit().putString("items", a.toString()).apply()
    }

    /**
     * Место из аккаунта YouTube → в позицию плеера Kino, чтобы «Продолжить» начинал с него.
     * Если в Kino этот ролик смотрели только что (10 минут) — своё место точнее, его не трогаем.
     */
    private fun applyPosition(uri: String, name: String, pct: Int, durSec: Long) = main.post {   // Repo — на главном потоке
        if (durSec <= 0) return@post
        val now = System.currentTimeMillis()
        val keys = Repo.progressKeys(uri, name, "")
        val fresh = keys.mapNotNull { Repo.progress[it] }.any { now - it.time < 10 * 60_000 }
        if (fresh) return@post
        val dur = durSec * 1000
        keys.forEach { k ->
            val p = Repo.progress.getOrPut(k) { Progress() }
            p.position = dur * pct / 100; p.duration = dur; p.watched = false; p.time = now - 11 * 60_000
        }
        Repo.saveProgress()
    }
}
