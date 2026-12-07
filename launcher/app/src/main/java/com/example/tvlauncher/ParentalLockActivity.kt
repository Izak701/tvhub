package com.example.tvlauncher

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Экран PIN поверх закрытого приложения. Верный PIN — приложение открыто 10 минут; «Назад» — на главный экран. */
class ParentalLockActivity : Activity() {
    private var target = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        target = intent.getStringExtra("pkg").orEmpty()
        val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(target, 0)).toString() }.getOrDefault(target)
        val d = resources.displayMetrics.density
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            textSize = 28f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); hint = "PIN"
            imeOptions = EditorInfo.IME_ACTION_DONE; setSingleLine()
        }
        val msg = TextView(this).apply { textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; text = L.f("«{}» закрыто детским замком", label) }
        val err = TextView(this).apply { textSize = 15f; setTextColor(Color.parseColor("#FF6E6E")); gravity = Gravity.CENTER }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Color.parseColor("#F2000000"))
            setPadding((48 * d).toInt(), 0, (48 * d).toInt(), 0)
            addView(msg); addView(et, LinearLayout.LayoutParams((220 * d).toInt(), -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = (24 * d).toInt() }); addView(err)
        })
        fun submit() {
            if (Parental.check(this, et.text.toString())) finish()
            else { err.text = L.t("Неверный PIN"); et.setText("") }
        }
        et.setOnEditorActionListener { _, a, ev -> if (a == EditorInfo.IME_ACTION_DONE || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { submit(); true } else false }
        et.requestFocus()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = goHome()

    private fun goHome() {
        runCatching { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)) }
        finish()
    }

    override fun onUserLeaveHint() { super.onUserLeaveHint(); if (Parental.needsPin(this, target)) finish() }
}
