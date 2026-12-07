package com.example.tvlauncher

import android.content.Context
import android.content.Intent
import android.media.AudioManager

/** Заставка «Спектр»: эффект приложения «Спектр» поверх любого приложения после простоя. */
object SpectrumSaver {
    const val PKG = "com.example.spectrum"
    val NAMES = listOf("Столбцы", "Зеркало", "LED", "Волна", "Круг", "Осциллограф", "Частицы", "Спектрограмма")

    fun installed(ctx: Context) = try {
        ctx.packageManager.getPackageInfo(PKG, 0); true
    } catch (e: Throwable) { false }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    /** Выбран ли «Спектр» как заставка (и он установлен). */
    fun active(ctx: Context) = prefs(ctx).getInt("saver_mode", 0) == 2 && installed(ctx)

    /** -1 — эффект, последний выбранный в самом «Спектре». */
    fun mode(ctx: Context) = prefs(ctx).getInt("saver_spec_mode", -1)

    fun modeLabel(ctx: Context) = mode(ctx).let { if (it < 0) L.t("как в «Спектре»") else L.t(NAMES.getOrElse(it) { NAMES[0] }) }

    /** Что-то играет (видео/музыка) — заставку не показываем. */
    fun mediaPlaying(ctx: Context) = try {
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive
    } catch (e: Throwable) { false }

    fun launch(ctx: Context): Boolean = try {
        ctx.startActivity(Intent("com.example.spectrum.SAVER").setPackage(PKG)
            .putExtra("mode", mode(ctx))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        true
    } catch (e: Throwable) { false }
}
