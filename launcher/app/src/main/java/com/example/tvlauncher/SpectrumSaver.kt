package com.example.tvlauncher

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import com.example.tvlauncher.spectrum.Modes
import com.example.tvlauncher.spectrum.SaverActivity
import com.example.tvlauncher.spectrum.SpectrumActivity

/** Заставка «Спектр»: эффект поверх любого приложения после простоя. Встроен в лаунчер, отдельное приложение не нужно. */
object SpectrumSaver {
    val NAMES get() = Modes.NAMES

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    /** Выбран ли «Спектр» как заставка. */
    fun active(ctx: Context) = prefs(ctx).getInt("saver_mode", 0) == 2

    /** -1 — эффект, последний выбранный в самом «Спектре». */
    fun mode(ctx: Context) = prefs(ctx).getInt("saver_spec_mode", -1)

    fun modeLabel(ctx: Context) = mode(ctx).let { if (it < 0) L.t("как в «Спектре»") else L.t(NAMES.getOrElse(it) { NAMES[0] }) }

    /** Что-то играет (видео/музыка) — заставку не показываем. */
    fun mediaPlaying(ctx: Context) = try {
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive
    } catch (e: Throwable) { false }

    fun launch(ctx: Context): Boolean = try {
        ctx.startActivity(Intent(ctx, SaverActivity::class.java).putExtra("mode", mode(ctx))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        true
    } catch (e: Throwable) { false }

    /** Сам «Спектр» на весь экран, с настройками. */
    fun open(ctx: Context): Boolean = try {
        ctx.startActivity(Intent(ctx, SpectrumActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Throwable) { false }
}
