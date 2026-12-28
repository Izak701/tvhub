package com.example.tvlauncher

import android.app.ActivityManager
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.widget.Toast

/**
 * «Состояние системы»: всё, от чего молча зависят функции лаунчера и семейства, — на одном экране.
 * И облегчённый режим для слабых приставок.
 */
object Health {
    private const val KINO = "com.kino.app"

    // ---------- облегчённый режим ----------

    fun totalRamMb(c: Context): Long = runCatching {
        val mi = ActivityManager.MemoryInfo()
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        mi.totalMem / 1048576
    }.getOrDefault(0L)

    fun weak(c: Context) = totalRamMb(c) in 1..1600

    /** По умолчанию включён на приставках, где памяти до ~1,5 ГБ. */
    fun lite(p: SharedPreferences, c: Context) = SafeMode.on || p.getBoolean("lite", weak(c))

    fun apply(p: SharedPreferences, c: Context) {
        val on = lite(p, c)
        Anim.lite = on
        SpectrometerView.lite = on
    }

    // ---------- проверки ----------

    private fun a11yOn(c: Context, cls: String): Boolean = runCatching {
        Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().contains(cls, true)
    }.getOrDefault(false)

    fun launcherService(c: Context) = a11yOn(c, c.packageName + "/")

    private fun version(c: Context, pkg: String): String? = runCatching {
        c.packageManager.getPackageInfo(pkg, 0).versionName
    }.getOrNull()

    private fun freeMb(): Long = runCatching {
        val s = StatFs(Environment.getDataDirectory().path); s.availableBytes / 1048576
    }.getOrDefault(0L)

    private fun availRamMb(c: Context): Long = runCatching {
        val mi = ActivityManager.MemoryInfo()
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        mi.availMem / 1048576
    }.getOrDefault(0L)

    /** Температура процессора, °C: самый горячий датчик. Часть приставок датчики приложениям не показывает — тогда null. */
    fun cpuTemp(): Int? = runCatching {
        java.io.File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty().mapNotNull { z ->
            val type = runCatching { java.io.File(z, "type").readText().trim().lowercase() }.getOrDefault("")
            if (type.contains("batt") || type.contains("charg")) return@mapNotNull null
            runCatching { java.io.File(z, "temp").readText().trim().toInt() }.getOrNull()?.let { if (it > 1000) it / 1000 else it }?.takeIf { it in 15..125 }
        }.maxOrNull()
    }.getOrNull()

    /** Мнение самого Android о нагреве (10+): 0 — норма, 3 и больше — уже притормаживает. */
    private fun heat(c: Context): Int = if (android.os.Build.VERSION.SDK_INT >= 29)
        runCatching { (c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).currentThermalStatus }.getOrDefault(0) else 0

    private fun gb(mb: Long) = if (mb >= 1024) String.format(java.util.Locale.US, "%.1f ГБ", mb / 1024.0).replace('.', ',') else "$mb МБ"

    /** Экран. isDefault — лаунчер главный; openA11y — открыть «Спец. возможности». */
    fun show(a: Activity, p: SharedPreferences, isDefault: Boolean, makeDefault: () -> Unit, openA11y: () -> Unit) {
        UiDialogs.screen { show(a, p, isDefault, makeDefault, openA11y) }
        fun ok(b: Boolean) = if (b) "✓ " else "⚠ "
        val svc = launcherService(a)
        val kino = version(a, KINO)
        val pult = version(a, "com.example.pult")
        val pultSvc = pult != null && a11yOn(a, "com.example.pult/")
        val free = freeMb()
        val ram = totalRamMb(a)
        val entries = ArrayList<MenuEntry>()
        val acts = ArrayList<() -> Unit>()
        fun add(e: MenuEntry, f: () -> Unit = {}) { entries += e; acts += f }

        add(MenuEntry(L.t("Лаунчер"), header = true))
        add(MenuEntry(ok(svc) + L.t("Служба лаунчера"),
            if (svc) L.t("включена: «Домой», кнопки пульта, заставка, видео с телефона") else L.t("ВЫКЛЮЧЕНА — не работают «Домой», кнопки пульта, заставка и видео с телефона. Нажмите, чтобы включить"),
            danger = !svc)) { openA11y() }
        add(MenuEntry(ok(isDefault) + L.t("Главный экран"), if (isDefault) L.t("этот лаунчер") else L.t("другой — нажмите, чтобы сделать главным"), danger = !isDefault)) { makeDefault() }

        if (SafeMode.on) add(MenuEntry("⚠ " + L.t("Безопасный режим"), L.t("после ошибок выключены видеофон, спектрометр и автозапуск. Нажмите, чтобы вернуть обычный"), danger = true)) { SafeMode.leave(a) }

        add(MenuEntry(L.t("Приложения"), header = true))
        add(MenuEntry(ok(kino != null) + "Kino", kino?.let { L.f("версия {} · «Работать в фоне» — в Kino: Ещё → Обмен", it) } ?: L.t("не установлено — нажмите, чтобы установить"))) {
            if (kino == null) Updater.family(a)
        }
        add(MenuEntry((if (pult == null) "• " else ok(pultSvc)) + L.t("Пульт"),
            when { pult == null -> L.t("не установлен"); pultSvc -> L.f("версия {} · служба включена", pult); else -> L.f("версия {} · служба выключена — управление с телефона не работает", pult) })) {
            if (pult != null && !pultSvc) openA11y()
        }
        add(MenuEntry(L.t("Проверить обновления"), L.t("все приложения семейства"))) { Updater.run(a, true) }
        add(MenuEntry(L.t("Папка с обновлениями"), L.t("Загрузки → TvHub: установить скачанное вручную"))) {
            // открыть «Загрузки/TvHub», куда кладутся скачанные APK
            val doc = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/TvHub")
            val tries = listOf(
                Intent(Intent.ACTION_VIEW).setDataAndType(doc, android.provider.DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
            if (tries.none { t -> runCatching { a.startActivity(t.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess })
                Toast.makeText(a, L.t("Нет приложения «Файлы»"), Toast.LENGTH_LONG).show()
        }

        add(MenuEntry(L.t("Устройство"), header = true))
        add(MenuEntry(L.t("Память"), L.f("свободно {} из {}", gb(availRamMb(a)), gb(ram))))
        val t = cpuTemp(); val heat = heat(a); val hot = heat >= 3 || (t ?: 0) >= 85
        add(MenuEntry(ok(!hot) + L.t("Температура"), when {
            hot -> (if (t != null) "$t °C · " else "") + L.t("перегрев: дайте остыть и освободите решётки вентиляции")
            t != null -> "$t °C · " + if (heat > 0 || t >= 70) L.t("тёплый, это нормально под нагрузкой") else L.t("в норме")
            else -> if (heat == 0) L.t("датчик закрыт, но Android перегрева не видит") else L.t("устройство нагрелось")
        }, danger = hot))
        add(MenuEntry(ok(free > 500) + L.t("Накопитель"), L.f("свободно {}", gb(free)) + if (free <= 500) L.t(" — мало, обновления могут не скачаться") else "", danger = free <= 500))
        val lite = lite(p, a)
        add(MenuEntry(L.t("Облегчённый режим: ") + if (lite) L.t("включён") else L.t("выключен"),
            L.t("без анимаций, спектрометр реже обновляется — плавнее на слабой приставке") + if (weak(a)) L.t(" (рекомендуется: памяти ") + gb(ram) + ")" else "")) {
            p.edit().putBoolean("lite", !lite).apply()
            apply(p, a)
            Toast.makeText(a, if (!lite) L.t("Облегчённый режим включён") else L.t("Облегчённый режим выключен"), Toast.LENGTH_SHORT).show()
        }
        UiDialogs.menuEx(a, L.t("Состояние системы"), entries) { i -> acts[i]() }
    }
}
