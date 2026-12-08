package com.kino.app.data

import android.app.ActivityManager
import android.content.Context

/**
 * Насколько мощное устройство. Мощное — можно заранее и параллельно делать тяжёлое
 * (невидимо открывать страницу сайта, пока плеер пробует старую ссылку). Слабое — только когда нужно,
 * без картинок и сразу освобождать память.
 */
object DeviceTier {
    @Volatile private var cached: Boolean? = null

    fun strong(ctx: Context): Boolean = cached ?: run {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val cores = Runtime.getRuntime().availableProcessors()
        val ok = !am.isLowRamDevice && mi.totalMem >= 2_500L * 1024 * 1024 && cores >= 4 && am.memoryClass >= 192
        cached = ok
        ok
    }

    fun label(ctx: Context) = if (strong(ctx)) "мощное" else "экономный режим"
}
