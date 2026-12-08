package com.kino.app.ui

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Вопрос «Присоединиться к совместному просмотру?» — окно поверх всего (и на проекторе). */
class TogetherInviteActivity : androidx.appcompat.app.AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val play = if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("play", Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra("play")
        if (play == null) { finish(); return }
        val from = intent.getStringExtra("from").orEmpty().ifBlank { "Другое устройство" }
        val title = intent.getStringExtra("title").orEmpty()
        val d = MaterialAlertDialogBuilder(this)
            .setTitle("👥 Смотреть вместе?")
            .setMessage("«$from» приглашает смотреть вместе" + (if (title.isNotBlank()) ":\n$title" else "") +
                "\n\nВидео пойдёт одновременно на обоих устройствах; пауза и перемотка — общие.")
            .setPositiveButton("Присоединиться") { _, _ ->
                runCatching { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(78) }
                startActivity(play.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish()
            }
            .setNegativeButton("Нет") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
        d.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.requestFocus()
        // никто не ответил — тихо закрываемся (уведомление остаётся)
        Handler(Looper.getMainLooper()).postDelayed({ if (!isFinishing) { d.dismiss(); finish() } }, 60_000)
    }
}
