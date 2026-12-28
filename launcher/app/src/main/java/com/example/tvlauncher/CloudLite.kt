package com.example.tvlauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Облачная копия настроек через общий аккаунт Kino.
 * Токен GitHub и ключ шифрования остаются в Kino: приложение отдаёт настройки Kino (content://com.kino.app.cloud),
 * Kino шифрует их AES‑256 и кладёт в приватный Gist. Копия обновляется сама, когда вы выходите из приложения.
 * Общий код семейства: common/CloudLite.kt.tpl → tools/sync-common.sh.
 */
object CloudLite {
    const val REQ = 9177
    const val REPO_URL = "https://github.com/Izak701/tvhub"
    private const val KINO = "com.kino.app"
    private val URI = Uri.parse("content://com.kino.app.cloud")

    private fun p(ctx: Context) = ctx.getSharedPreferences("cloudlite", Context.MODE_PRIVATE)
    fun connected(ctx: Context): Boolean {
        val sp = p(ctx)
        if (sp.contains("token") || sp.contains("key")) sp.edit().remove("token").remove("key").remove("gist").apply()  // старый способ — стираем
        return sp.getBoolean("on", false)
    }

    private fun kino(ctx: Context, method: String, data: String? = null): Bundle {
        val b = ctx.contentResolver.call(URI, method, null, Bundle().apply { if (data != null) putString("data", data) })
            ?: error("Kino не установлен или старый")
        b.getString("err")?.let { error(it) }
        return b
    }

    /** Меню «Облако» для настроек приложения. */
    fun menu(a: Activity) {
        if (!connected(a)) {
            AlertDialog.Builder(a).setTitle("Облачная синхронизация")
                .setMessage("Настройки этого приложения будут сохраняться в ваш общий облачный аккаунт и переноситься на другие устройства.\n\nПодключение — через Kino (там должна быть включена синхронизация). Пароли и ключи остаются в Kino.")
                .setPositiveButton("Подключить через Kino") { _, _ -> connect(a) }
                .setNegativeButton("Отмена", null).show()
            return
        }
        val last = p(a).getLong("up", 0)
        val items = arrayOf("Сохранить в облако сейчас", "Загрузить настройки из облака", "Отключить")
        AlertDialog.Builder(a).setTitle("Облако · ${p(a).getString("user", "")}" + if (last > 0) " · сохранено ${android.text.format.DateUtils.getRelativeTimeSpanString(last)}" else "")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> job(a, "Сохранено ✓") { upload(a, force = true) }
                    1 -> AlertDialog.Builder(a).setTitle("Заменить настройки на облачные?")
                        .setPositiveButton("Да") { _, _ -> loadAndRestart(a) }
                        .setNegativeButton("Нет", null).show()
                    2 -> { p(a).edit().clear().apply(); Toast.makeText(a, "Отключено", Toast.LENGTH_SHORT).show() }
                }
            }.show()
    }

    private fun job(a: Activity, ok: String, f: () -> Unit) = Thread {
        val r = runCatching(f)
        a.runOnUiThread { Toast.makeText(a, r.fold({ ok }, { "Не получилось: ${it.message}" }), Toast.LENGTH_LONG).show() }
    }.start()

    /** Загрузить настройки из облака и перезапустить приложение (чтобы старые значения из памяти не затёрли новые). */
    private fun loadAndRestart(a: Activity) = Thread {
        val r = runCatching { if (!download(a)) error("в облаке ещё нет копии") }
        a.runOnUiThread {
            if (r.isFailure) { Toast.makeText(a, "Не получилось: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show(); return@runOnUiThread }
            Toast.makeText(a, "Загружено ✓ Перезапуск…", Toast.LENGTH_SHORT).show()
            a.window.decorView.postDelayed({
                a.packageManager.getLaunchIntentForPackage(a.packageName)?.let {
                    a.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                }
                android.os.Process.killProcess(android.os.Process.myPid())
            }, 800)
        }
    }.start()

    fun connect(a: Activity) {
        try {
            a.startActivityForResult(Intent("com.kino.app.CLOUD_GRANT").setPackage(KINO), REQ)
        } catch (e: Throwable) {
            AlertDialog.Builder(a).setTitle("Нужен Kino")
                .setMessage("Общий аккаунт подключается через приложение Kino. Скачать его можно в репозитории:\n$REPO_URL")
                .setPositiveButton("Открыть") { _, _ -> runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL))) } }
                .setNegativeButton("Закрыть", null).show()
        }
    }

    /** Вызывать из onActivityResult. */
    fun onResult(a: Activity, req: Int, res: Int, data: Intent?): Boolean {
        if (req != REQ) return false
        if (res != Activity.RESULT_OK) { Toast.makeText(a, "Доступ не дан", Toast.LENGTH_SHORT).show(); return true }
        p(a).edit().putBoolean("on", true).putString("user", data?.getStringExtra("user").orEmpty()).apply()
        Thread {
            val has = runCatching { kino(a, "get").getString("data") != null }.getOrDefault(false)
            a.runOnUiThread {
                if (has) AlertDialog.Builder(a).setTitle("В облаке есть копия настроек")
                    .setMessage("Загрузить её на это устройство?")
                    .setPositiveButton("Загрузить") { _, _ -> loadAndRestart(a) }
                    .setNegativeButton("Нет, сохранить эти") { _, _ -> job(a, "Сохранено ✓") { upload(a, true) } }.show()
                else job(a, "Подключено ✓ Настройки сохранены в облако") { upload(a, true) }
            }
        }.start()
        return true
    }

    // ---------- данные ----------

    /** Временное и привязанное к устройству — не переносим. */
    private val skip = setOf("partials", "transfers", "autosync", "channel", "safe_mode")

    private fun prefsDir(ctx: Context) = File(ctx.applicationInfo.dataDir, "shared_prefs")
    private fun prefFiles(ctx: Context) = prefsDir(ctx).listFiles { f -> f.name.endsWith(".xml") && !f.name.startsWith("cloudlite") && !f.name.contains("WebView") && f.name.removeSuffix(".xml") !in skip }?.toList().orEmpty()

    private fun exportPrefs(ctx: Context): JSONObject {
        val out = JSONObject()
        prefFiles(ctx).forEach { f ->
            val name = f.name.removeSuffix(".xml")
            val o = JSONObject()
            ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
                val e = when (v) {
                    is String -> JSONObject().put("t", "s").put("v", v)
                    is Boolean -> JSONObject().put("t", "b").put("v", v)
                    is Int -> JSONObject().put("t", "i").put("v", v)
                    is Long -> JSONObject().put("t", "l").put("v", v)
                    is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                    is Set<*> -> JSONObject().put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                    else -> null
                }
                if (e != null) o.put(k, e)
            }
            out.put(name, o)
        }
        return JSONObject().put("prefs", out).put("at", System.currentTimeMillis()).put("pkg", ctx.packageName)
    }

    private fun importPrefs(ctx: Context, b: JSONObject) {
        val all = b.optJSONObject("prefs") ?: return
        all.keys().forEach { name ->
            val o = all.getJSONObject(name)
            val ed = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            o.keys().forEach { k ->
                val e = o.getJSONObject(k)
                when (e.optString("t")) {
                    "s" -> ed.putString(k, e.optString("v")); "b" -> ed.putBoolean(k, e.optBoolean("v"))
                    "i" -> ed.putInt(k, e.optInt("v")); "l" -> ed.putLong(k, e.optLong("v"))
                    "f" -> ed.putFloat(k, e.optDouble("v").toFloat())
                    "ss" -> ed.putStringSet(k, e.optJSONArray("v")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet())
                }
            }
            ed.commit()
        }
    }

    private fun prefsChanged(ctx: Context) = prefFiles(ctx).maxOfOrNull { it.lastModified() } ?: 0L

    /** Сохранить в облако (если настройки менялись). Вызывать не из главного потока. */
    fun upload(ctx: Context, force: Boolean = false) {
        if (!connected(ctx)) return
        val changed = prefsChanged(ctx)
        if (!force && changed <= p(ctx).getLong("up", 0)) return
        kino(ctx, "put", exportPrefs(ctx).toString())
        p(ctx).edit().putLong("up", System.currentTimeMillis()).apply()
    }

    /** Тихое сохранение при выходе из приложения. */
    fun autoUpload(ctx: Context) {
        if (!connected(ctx)) return
        val app = ctx.applicationContext
        Thread { runCatching { upload(app) } }.start()
    }

    fun download(ctx: Context): Boolean {
        val text = kino(ctx, "get").getString("data") ?: return false
        importPrefs(ctx, JSONObject(text))
        return true
    }
}
