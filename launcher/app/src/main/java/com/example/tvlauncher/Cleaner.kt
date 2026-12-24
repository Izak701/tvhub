package com.example.tvlauncher

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/** «Очистить память»: закрывает всё, кроме самого лаунчера. */
object Cleaner {
    private const val KINO = "com.kino.app"
    private val FAMILY = setOf(KINO, "com.example.pult", "com.example.peredacha")

    /** Kino закрыт очисткой: строку «Продолжить» берём из памяти — запрос к Kino запустил бы его снова. */
    @Volatile var kinoClosed = false

    private fun avail(c: Context): Long {
        val mi = ActivityManager.MemoryInfo()
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.availMem shr 20
    }

    /**
     * [onScreen] — приложение, поверх которого нажали кнопку: его не закрываем. null — нажали в лаунчере, тогда
     * служба ещё и останавливает по-настоящему то, что Android иначе закрыть не даёт. [done] — освобождено, МБ.
     */
    fun run(c: Context, onScreen: String?, done: (Long) -> Unit) {
        val before = avail(c)
        val rest = {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            for (a in c.packageManager.getInstalledApplications(0))
                if (a.packageName != c.packageName && a.packageName != onScreen) runCatching { am.killBackgroundProcesses(a.packageName) }
            if (onScreen != KINO) {
                kinoClosed = true
                c.sendBroadcast(Intent("com.kino.app.CLOSE").setPackage(KINO).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY))
            }
            Handler(Looper.getMainLooper()).postDelayed({ done(avail(c) - before) }, 3000)
            Unit
        }
        val svc = LauncherAccessibilityService.inst
        val stop = if (onScreen == null && svc != null) running(c) else emptyList()
        if (stop.isEmpty()) rest() else svc!!.forceStopAll(stop) { rest() }
    }

    /**
     * Что останавливать через «О приложении»: сторонние приложения, запускавшиеся с прошлой остановки.
     * Не трогаем своих, клавиатуру, службы спец. возможностей и VPN. На телефоне — ничего: пропали бы уведомления мессенджеров.
     */
    private fun running(c: Context): List<String> {
        val pm = c.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return emptyList()
        fun secure(k: String) = Settings.Secure.getString(c.contentResolver, k).orEmpty()
        val keep = (secure(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).split(":") + secure(Settings.Secure.DEFAULT_INPUT_METHOD))
            .map { it.substringBefore("/") } + pm.queryIntentServices(Intent("android.net.VpnService"), 0).map { it.serviceInfo.packageName } +
            FAMILY + c.packageName
        return pm.getInstalledApplications(0)
            .filter { it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_STOPPED) == 0 && it.enabled }
            .map { it.packageName }.filter { it !in keep }
    }
}
