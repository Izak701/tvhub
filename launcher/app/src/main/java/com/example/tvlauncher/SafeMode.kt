package com.example.tvlauncher

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Безопасный режим: приложение упало или зависло 3 раза за 10 минут — запускается без тяжёлых функций,
 * чтобы можно было войти, обновиться или отправить отчёт. Новая версия всегда начинает с обычного режима.
 * Общий код семейства: common/SafeMode.kt.tpl → tools/sync-common.sh (не править копии в приложениях).
 */
object SafeMode {
    private const val TIMES = 3
    private const val WINDOW = 10 * 60_000L

    @Volatile private var ready = false
    @Volatile var on = false; private set
    private var shown = false

    private fun p(c: Context) = c.getSharedPreferences("safe_mode", Context.MODE_PRIVATE)

    /** Как можно раньше при запуске, до тяжёлых функций. Повторные вызовы ничего не делают. */
    @Synchronized fun init(c: Context) {
        if (ready) return
        ready = true
        val app = c.applicationContext ?: c
        CrashLog.onCrash = { note(app) }
        runCatching {
            val sp = p(app); val now = System.currentTimeMillis()
            val installed = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
            if (sp.getBoolean("on", false)) {
                if (sp.getLong("at", 0) >= installed) { on = true; return }
                sp.edit().remove("on").apply()   // поставили другую версию — пробуем как обычно
            }
            if (crashes(app, maxOf(installed, sp.getLong("since", 0), now - WINDOW)) >= TIMES) {
                on = true
                sp.edit().putBoolean("on", true).putLong("at", now).apply()
            }
        }
    }

    private fun crashes(c: Context, since: Long): Int {
        // Android 11+ сам помнит причины закрытия — в том числе падения внутри плеера и зависания
        if (Build.VERSION.SDK_INT >= 30) {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            return am.getHistoricalProcessExitReasons(c.packageName, 0, 10).count {
                it.processName == c.packageName && it.timestamp > since &&
                    (it.reason == ApplicationExitInfo.REASON_CRASH || it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || it.reason == ApplicationExitInfo.REASON_ANR)
            }
        }
        return times(c).count { it > since }
    }

    private fun times(c: Context) = p(c).getString("times", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    /** Старые Android: время падения записываем сами. Процесс вот-вот закроется, поэтому commit. */
    private fun note(c: Context) {
        if (Build.VERSION.SDK_INT >= 30) return
        p(c).edit().putString("times", (times(c).takeLast(9) + System.currentTimeMillis()).joinToString(",")).commit()
    }

    /** На главном экране: сказать, что режим включён (один раз за запуск). */
    fun offer(a: Activity, update: () -> Unit) {
        if (!on || shown) return
        shown = true
        a.window.decorView.postDelayed({
            if (a.isFinishing || a.isDestroyed) return@postDelayed
            val d = AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert).setTitle("Безопасный режим")
                .setMessage("Приложение закрылось с ошибкой 3 раза подряд, поэтому тяжёлые функции пока выключены. Настройки и история на месте.\n\nПроверьте обновление: возможно, ошибку уже исправили.")
                .setPositiveButton("Проверить обновление") { _, _ -> update() }
                .setNeutralButton("Обычный режим") { _, _ -> leave(a) }
                .setNegativeButton("Закрыть", null).show()
            d.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
        }, 900)
    }

    /** Вернуться в обычный режим: прошлые падения больше не считаются, приложение перезапускается. */
    @Suppress("ApplySharedPref")
    fun leave(a: Activity) {
        p(a).edit().remove("on").putLong("since", System.currentTimeMillis()).commit()
        a.packageManager.getLaunchIntentForPackage(a.packageName)?.let {
            a.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
