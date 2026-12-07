package com.kino.app.data

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.kino.app.R
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Уведомления о новых сериях. Kino запоминает сериалы, которые вы смотрели в плеере
 * (страница сайта + сколько серий было), и раз в 12 часов проверяет эти страницы.
 * Появилась серия с бо́льшим номером — уведомление «Вышла новая серия».
 */
object NewEpisodes {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("new_episodes", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("ep_notify", true)

    /** Запомнить сериал: страница и наибольший номер серии сейчас. */
    fun follow(ctx: Context, page: String, name: String, maxEp: Int) {
        if (!page.startsWith("http") || maxEp <= 0) return
        val key = name.ifBlank { page }
        val old = runCatching { JSONObject(prefs(ctx).getString(key, "{}")) }.getOrDefault(JSONObject())
        if (old.optInt("max") >= maxEp && old.optString("page") == page) return
        prefs(ctx).edit().putString(key, JSONObject().put("page", page).put("name", name).put("max", maxOf(maxEp, old.optInt("max"))).toString()).apply()
    }

    fun followed(ctx: Context): Map<String, JSONObject> = prefs(ctx).all.mapNotNull { (k, v) ->
        runCatching { k to JSONObject(v as String) }.getOrNull()
    }.toMap()

    fun unfollow(ctx: Context, key: String) = prefs(ctx).edit().remove(key).apply()

    /** Номер последней серии на странице (по тексту «N серия» и атрибутам data-episode). */
    fun maxEpisode(html: String): Int {
        var m = 0
        Regex("""(?i)(\d{1,3})\s*(?:-?я\s*)?(серия|эпизод|episode)""").findAll(html).forEach { m = maxOf(m, it.groupValues[1].toIntOrNull() ?: 0) }
        Regex("""(?i)(?:серия|episode)\s*(\d{1,3})""").findAll(html).forEach { m = maxOf(m, it.groupValues[1].toIntOrNull() ?: 0) }
        Regex("""data-episode(?:_id|-id)?="(\d{1,3})"""").findAll(html).forEach { m = maxOf(m, it.groupValues[1].toIntOrNull() ?: 0) }
        return m
    }

    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(ctx, 41, Intent(ctx, Receiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.setInexactRepeating(AlarmManager.RTC, System.currentTimeMillis() + AlarmManager.INTERVAL_HOUR, AlarmManager.INTERVAL_HALF_DAY, pi)
    }

    /** Проверить все сериалы (не из главного потока). */
    fun check(ctx: Context) {
        if (!enabled(ctx)) return
        val ua = com.kino.app.ui.Play.UA
        followed(ctx).forEach { (key, o) ->
            runCatching {
                val c = URL(o.getString("page")).openConnection() as HttpURLConnection
                c.connectTimeout = 10000; c.readTimeout = 15000; c.setRequestProperty("User-Agent", ua)
                val html = c.inputStream.use { it.readBytes().decodeToString() }
                c.disconnect()
                val now = maxEpisode(html)
                if (now > o.optInt("max")) {
                    notify(ctx, key.hashCode(), o.optString("name"), now, o.getString("page"))
                    prefs(ctx).edit().putString(key, o.put("max", now).toString()).apply()
                }
            }
        }
    }

    private fun notify(ctx: Context, id: Int, name: String, ep: Int, page: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("episodes", "Новые серии", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(ctx, com.kino.app.ui.WebPlayerActivity::class.java).putExtra("url", page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val n = NotificationCompat.Builder(ctx, "episodes")
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle("Вышла новая серия")
            .setContentText("$name — $ep серия")
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        runCatching { nm.notify(id, n) }
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent?) {
            val r = goAsync()
            Thread { try { check(ctx.applicationContext) } finally { r.finish() } }.start()
        }
    }
}
