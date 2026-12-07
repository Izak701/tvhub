package com.kino.app.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.data.Sync

/** Окно с PIN на ТВ/проекторе: появляется само, когда телефон выбирает это устройство. */
object PairUi {
    private var showing: androidx.appcompat.app.AlertDialog? = null

    fun showPin(a: Activity, onDone: () -> Unit = {}) {
        if (a.isFinishing) return
        showing?.takeIf { it.isShowing }?.dismiss()
        val pin = Sync.startPairing()
        val d = a.resources.displayMetrics.density
        val big = TextView(a).apply {
            text = pin.chunked(3).joinToString(" "); textSize = 48f; letterSpacing = 0.12f; gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE); setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        }
        val dlg = MaterialAlertDialogBuilder(a).setTitle("Подключение к главному устройству")
            .setMessage("Введите этот PIN на телефоне. Код действует 5 минут.")
            .setView(big)
            .setNegativeButton("Отмена", null)
            .setOnDismissListener { Sync.stopPairing(); Sync.onPaired = null }
            .show()
        showing = dlg
        Sync.onPaired = {
            dlg.dismiss()
            Toast.makeText(a, "Подключено ✓ Данные с главного устройства загружаются…", Toast.LENGTH_LONG).show()
            onDone()
        }
    }
}
