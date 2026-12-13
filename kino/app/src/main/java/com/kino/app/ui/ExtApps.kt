package com.kino.app.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast

/**
 * Установленные приложения с фильмами и аниме (Anixart, HDrezka и их клоны) — «Открыть в …».
 * Ищем по названию и пакету среди приложений с ярлыком; тайтл копируется — его остаётся вставить в поиск.
 */
object ExtApps {
    class App(val label: String, val pkg: String)

    private val words = listOf("anixart", "hdrezka", "rezka", "резка")

    fun installed(ctx: Context): List<App> = runCatching {
        val pm = ctx.packageManager
        val intents = listOf(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        intents.flatMap { pm.queryIntentActivities(it, 0) }
            .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { a -> a.pkg != ctx.packageName && words.any { w -> a.label.lowercase().contains(w) || a.pkg.lowercase().contains(w) } }
            .distinctBy { it.pkg }
    }.getOrDefault(emptyList())

    /**
     * Открыть приложение и, если оно умеет, сразу запустить в нём поиск [title]:
     * пробуем «поиск» (ACTION_SEARCH), затем «поделиться текстом» (ACTION_SEND). Не умеет — открываем
     * как обычно, а название копируем, чтобы вставить в поиск.
     */
    fun open(a: Activity, app: App, title: String) {
        val pm = a.packageManager
        if (title.isNotBlank()) {
            val tries = listOf(
                Intent(Intent.ACTION_SEARCH).setPackage(app.pkg).putExtra(android.app.SearchManager.QUERY, title),
                Intent(Intent.ACTION_SEND).setPackage(app.pkg).setType("text/plain").putExtra(Intent.EXTRA_TEXT, title),
                Intent(Intent.ACTION_WEB_SEARCH).setPackage(app.pkg).putExtra(android.app.SearchManager.QUERY, title))
            for (i in tries) {
                val r = runCatching { pm.queryIntentActivities(i, 0) }.getOrNull()?.firstOrNull() ?: continue
                i.setClassName(app.pkg, r.activityInfo.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { a.startActivity(i) }.isSuccess) {
                    android.util.Log.i("KinoExt", "${app.pkg}: поиск через ${i.action}")
                    return
                }
            }
        }
        val i = pm.getLaunchIntentForPackage(app.pkg) ?: pm.getLeanbackLaunchIntentForPackage(app.pkg)
            ?: run { Toast.makeText(a, "Не удалось открыть ${app.label}", Toast.LENGTH_SHORT).show(); return }
        if (title.isNotBlank()) {
            (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("title", title))
            Toast.makeText(a, "${app.label} не принимает поиск от других приложений. «$title» скопировано — нажмите 🔍 и вставьте", Toast.LENGTH_LONG).show()
        }
        a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Пункты «Открыть в …» для меню. */
    fun menuItems(a: Activity, title: String): List<Pair<String, () -> Unit>> =
        installed(a).map { app -> "📱  Открыть в ${app.label}" to { open(a, app, title) } }
}
