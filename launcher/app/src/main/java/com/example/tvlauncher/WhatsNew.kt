package com.example.tvlauncher

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * «Что нового» — один раз после обновления показывает, что изменилось (текст из updates.json).
 * Общий код семейства: common/WhatsNew.kt.tpl → tools/sync-common.sh.
 */
object WhatsNew {
    private const val URL_JSON = "https://raw.githubusercontent.com/Izak701/tvhub/main/updates.json"

    private fun code(a: Activity): Long = runCatching {
        val i = a.packageManager.getPackageInfo(a.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) i.longVersionCode else @Suppress("DEPRECATION") i.versionCode.toLong()
    }.getOrDefault(0L)

    /** Вызвать в onCreate главного экрана. */
    fun check(a: Activity) {
        val sp = a.getSharedPreferences("whatsnew", 0)
        val now = code(a)
        val seen = sp.getLong("seen", -1)
        sp.edit().putLong("seen", now).apply()
        if (seen < 0 || now <= seen) return  // первая установка или та же версия
        val name = runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName }.getOrNull().orEmpty()
        Thread {
            val notes = runCatching {
                val c = (URL(URL_JSON).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000; useCaches = false }
                val arr = JSONObject(c.inputStream.bufferedReader().readText()).getJSONArray("apps")
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .firstOrNull { it.optString("pkg") == a.packageName && it.optLong("code") == now }?.optString("notes")
            }.getOrNull()
            if (notes.isNullOrBlank()) return@Thread
            Handler(Looper.getMainLooper()).post {
                if (a.isFinishing) return@post
                AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Что нового в версии $name")
                    .setMessage(notes.replace(" · ", "\n• ").let { if (it.contains("\n• ")) "• $it" else it })
                    .setPositiveButton("Отлично", null).show()
            }
        }.start()
    }
}
