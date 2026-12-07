package com.kino.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle

/**
 * Облако для других приложений семейства без передачи им токена и ключа.
 * contentResolver.call("content://com.kino.app.cloud", метод, null, extras):
 *   status → ok, user, granted
 *   put    (extras data = JSON настроек) → ok / err
 *   get    → data (или пусто, если копии нет) / err
 * Только Лаунчер, Пульт, Передача, Спектр и только после «Разрешить» в Kino (CloudGrantActivity).
 */
class CloudProvider : ContentProvider() {
    companion object {
        val FAMILY = mapOf(
            "com.example.tvlauncher" to "Лаунчер", "com.example.pult" to "Пульт",
            "com.example.peredacha" to "Передача", "com.example.spectrum" to "Спектр"
        )
        private fun p(c: Context) = c.getSharedPreferences("cloud_grants", Context.MODE_PRIVATE)
        fun granted(c: Context): Set<String> = p(c).getStringSet("pk", emptySet()) ?: emptySet()
        fun grant(c: Context, pkg: String) = p(c).edit().putStringSet("pk", granted(c) + pkg).apply()
        fun revoke(c: Context, pkg: String) = p(c).edit().putStringSet("pk", granted(c) - pkg).apply()
    }

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context!!
        val caller = callingPackage
        val out = Bundle()
        if (caller !in FAMILY) return out.apply { putString("err", "нет доступа") }
        val ok = caller in granted(ctx)
        if (method == "status") return out.apply {
            putBoolean("ok", Cloud.signedIn() && Vault.has(ctx)); putString("user", Cloud.user()); putBoolean("granted", ok)
        }
        if (!ok) return out.apply { putString("err", "доступ не разрешён в Kino") }
        try {
            when (method) {
                "put" -> { Cloud.putApp(ctx, caller!!, extras?.getString("data") ?: throw IllegalArgumentException("нет данных")); out.putBoolean("ok", true) }
                "get" -> { out.putString("data", Cloud.getApp(ctx, caller!!)); out.putBoolean("ok", true) }
                else -> out.putString("err", "неизвестный метод")
            }
        } catch (e: Throwable) {
            out.putString("err", e.message ?: e.javaClass.simpleName)
        }
        return out
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0
}
