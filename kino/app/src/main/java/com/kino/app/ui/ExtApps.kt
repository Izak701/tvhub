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

    fun open(a: Activity, app: App, title: String) {
        val pm = a.packageManager
        val i = pm.getLaunchIntentForPackage(app.pkg) ?: pm.getLeanbackLaunchIntentForPackage(app.pkg)
            ?: run { Toast.makeText(a, "Не удалось открыть ${app.label}", Toast.LENGTH_SHORT).show(); return }
        if (title.isNotBlank()) {
            (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("title", title))
            Toast.makeText(a, "«$title» скопировано — вставьте в поиск ${app.label}", Toast.LENGTH_LONG).show()
        }
        a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Пункты «Открыть в …» для меню. */
    fun menuItems(a: Activity, title: String): List<Pair<String, () -> Unit>> =
        installed(a).map { app -> "📱  Открыть в ${app.label}" to { open(a, app, title) } }
}
