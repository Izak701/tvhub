package com.example.tvlauncher

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper

/** «Очистка»: тихо, без окон настроек. Освобождает память от фоновых процессов; сами приложения не останавливаются. */
object Cleaner {
    private fun avail(c: Context): Long {
        val mi = ActivityManager.MemoryInfo()
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.availMem shr 20
    }

    /** [onScreen] — приложение, поверх которого нажали кнопку: его не трогаем. [done] — освобождено, МБ. */
    fun run(c: Context, onScreen: String?, done: (Long) -> Unit) {
        val before = avail(c)
        c.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit().putString("recent", "").apply()
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        for (a in c.packageManager.getInstalledApplications(0))
            if (a.packageName != c.packageName && a.packageName != onScreen) runCatching { am.killBackgroundProcesses(a.packageName) }
        Handler(Looper.getMainLooper()).postDelayed({ done(avail(c) - before) }, 1500)
    }
}
