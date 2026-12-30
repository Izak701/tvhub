package com.kino.app.ui

import android.app.Activity
import android.content.Intent
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.player.YouTube
import com.kino.app.player.YtAccount

/**
 * YouTube не дал включить ролик (обычно детский) ни нашему плееру, ни своему встроенному. Раньше Kino молча закрывал
 * плеер и открывал сайт — выглядело как вылет. Теперь остаёмся на месте, говорим причину и предлагаем, что сделать.
 */
object YtRefused {
    private val APPS = listOf("com.google.android.youtube.tv", "com.google.android.youtube", "com.google.android.apps.youtube.kids")

    /** @param login ушли входить в аккаунт — по возвращении экран пробует ролик снова */
    fun show(a: Activity, url: String, code: Int, retry: () -> Unit, login: () -> Unit, close: () -> Unit): AlertDialog? {
        if (a.isFinishing || a.isDestroyed) return null
        val id = YouTube.videoId(url).orEmpty()
        val why = YouTube.refusal(id)
        com.kino.app.Trail.add("youtube", "ролик не дали: плеер $code, ответ «$why»")
        android.util.Log.w("KinoYT", "embed refused $id code=$code why=$why signed=${YtAccount.signedIn()}")
        val bot = why.contains("LOGIN_REQUIRED")
        val signed = YtAccount.signedIn()
        val b = MaterialAlertDialogBuilder(a).setTitle("YouTube не включил этот ролик")
            .setMessage((if (bot && !signed) "Для этого ролика YouTube просит войти в аккаунт и подтвердить, что вы не робот. Войдите один раз — Kino попробует включить его снова."
                else if (bot) "YouTube просит подтвердить, что вы не робот. Откройте ролик на сайте или попробуйте позже."
                else "YouTube не разрешил показать его в Kino.") + "\n\nКод: $code" + if (why.isEmpty()) "" else " · $why")
            .setOnCancelListener { close() }
            .setNegativeButton("Закрыть") { _, _ -> close() }
        // «не робот» при выполненном входе: повтор не поможет, а сайт YouTube в той же сети ролики играет — он главная кнопка
        if (bot && signed) b.setPositiveButton("Открыть сайт") { _, _ -> site(a, url); close() }
        else if (signed) b.setPositiveButton("Повторить") { _, _ -> retry() }
        else b.setPositiveButton("Войти") { _, _ -> login(); a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", YtAccountSheet.LOGIN)) }
        val app = if (id.isEmpty() || (bot && !signed)) null else APPS.firstOrNull { p -> runCatching { a.packageManager.getApplicationInfo(p, 0).enabled }.getOrDefault(false) }
        if (app != null) b.setNeutralButton("Приложение YouTube") { _, _ ->
            runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$id")).setPackage(app)) }
                .onFailure { site(a, url) }
            close()
        } else if (bot && signed) b.setNeutralButton("Повторить") { _, _ -> retry() }
        else b.setNeutralButton("Открыть сайт") { _, _ -> site(a, url); close() }
        val d = b.show()
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.let { it.requestFocus() || it.requestFocusFromTouch() }
        return d
    }

    private fun site(a: Activity, url: String) = a.startActivity(Intent(a, WebPlayerActivity::class.java).putExtra("url", url).putExtra("stay", true))
}
