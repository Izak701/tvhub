package com.kino.app.ui

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kino.app.data.Profiles

/** Выбор и настройка профилей. */
object ProfileUi {
    fun switchDialog(a: Activity, onDone: () -> Unit) {
        val list = Profiles.all()
        val names = list.map { (if (it.id == Profiles.currentId) "✓ " else "    ") + it.emoji + "  " + it.name + if (it.kids) " (детский)" else "" } + "＋  Новый профиль"
        MaterialAlertDialogBuilder(a).setTitle("Кто смотрит?")
            .setItems(names.toTypedArray()) { _, w ->
                if (w == list.size) { addDialog(a, onDone); return@setItems }
                val p = list[w]
                if (p.id == Profiles.currentId) return@setItems
                // из детского профиля — только по PIN
                withPin(a, Profiles.kids()) { Profiles.switch(p.id); Toast.makeText(a, "Профиль: ${p.emoji} ${p.name}", Toast.LENGTH_SHORT).show(); onDone() }
            }.show()
    }

    fun withPin(a: Activity, need: Boolean, ok: () -> Unit) {
        val pin = Profiles.pin()
        if (!need || pin.isBlank()) { ok(); return }
        val et = EditText(a).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "PIN" }
        MaterialAlertDialogBuilder(a).setTitle("Введите PIN").setView(box(a, et))
            .setNegativeButton("Отмена", null)
            .setPositiveButton("ОК") { _, _ -> if (et.text.toString() == pin) ok() else Toast.makeText(a, "Неверный PIN", Toast.LENGTH_SHORT).show() }
            .show()
    }

    private fun box(a: Activity, v: android.view.View) = FrameLayout(a).apply {
        val d = a.resources.displayMetrics.density
        setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0); addView(v)
    }

    private val EMOJI = arrayOf("😎", "🙂", "👩", "👨", "👧", "👦", "🧒", "👵", "👴", "🐱", "🦊", "🐼", "🚀", "⭐")

    fun addDialog(a: Activity, onDone: () -> Unit) {
        val et = EditText(a).apply { hint = "Имя"; setSingleLine() }
        MaterialAlertDialogBuilder(a).setTitle("Новый профиль").setView(box(a, et))
            .setNegativeButton("Отмена", null)
            .setNeutralButton("Детский") { _, _ -> pickEmoji(a) { e -> Profiles.add(et.text.toString().ifBlank { "Дети" }, true, e); onDone() } }
            .setPositiveButton("Обычный") { _, _ -> pickEmoji(a) { e -> Profiles.add(et.text.toString().ifBlank { "Гость" }, false, e); onDone() } }
            .show()
    }

    fun pickEmoji(a: Activity, done: (String) -> Unit) {
        MaterialAlertDialogBuilder(a).setTitle("Значок").setItems(EMOJI) { _, w -> done(EMOJI[w]) }.show()
    }
}
