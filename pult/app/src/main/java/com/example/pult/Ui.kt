package com.example.pult

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Единый стиль с лаунчером и «Передачей»: тёмный градиент, стекло, акцентный цвет лаунчера. */
object Ui {
    val DEFAULT_ACCENT = Color.parseColor("#00E676")
    var accent = DEFAULT_ACCENT

    /** Масштаб кнопок и подписей (настройка «Размер кнопок»). */
    var scale = 1f

    fun loadScale(ctx: Context) {
        scale = ctx.getSharedPreferences("pult", Context.MODE_PRIVATE).getInt("ui_scale", 100) / 100f
    }

    fun readAccent(ctx: Context): Int {
        var a = DEFAULT_ACCENT
        try {
            ctx.contentResolver.query(Uri.parse("content://com.example.tvlauncher.theme/accent"), null, null, null, null)?.use {
                if (it.moveToFirst()) a = it.getInt(0)
            }
        } catch (e: Throwable) {
        }
        accent = a
        return a
    }

    fun dp(ctx: Context, v: Float) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun tint(a: Int) = (accent and 0x00FFFFFF) or (a shl 24)

    fun gradient() = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.parseColor("#17123A"), Color.parseColor("#0D1B2A"), Color.parseColor("#08080F"))
    )

    fun glass(ctx: Context, radius: Float, base: Int = Color.parseColor("#33FFFFFF")): StateListDrawable {
        val s = StateListDrawable()
        val f = GradientDrawable()
        f.setColor(Color.parseColor("#55FFFFFF"))
        f.setStroke(dp(ctx, 3f), accent)
        f.cornerRadius = dp(ctx, radius).toFloat()
        val half = (((base ushr 24) / 2) shl 24) or (base and 0x00FFFFFF)
        val n = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(base, half))
        n.setStroke(dp(ctx, 1f), Color.parseColor("#26FFFFFF"))
        n.cornerRadius = dp(ctx, radius).toFloat()
        s.addState(intArrayOf(android.R.attr.state_focused), f)
        s.addState(intArrayOf(android.R.attr.state_pressed), f)
        s.addState(intArrayOf(), n)
        return s
    }

    fun label(ctx: Context, t: String, sp: Float, color: Int = Color.WHITE, bold: Boolean = false): TextView {
        val v = TextView(ctx)
        v.text = t
        v.textSize = sp
        v.setTextColor(color)
        if (bold) v.setTypeface(null, Typeface.BOLD)
        return v
    }

    fun button(ctx: Context, text: String, big: Boolean = false, onClick: () -> Unit): TextView {
        val b = TextView(ctx)
        b.text = text
        b.textSize = if (big) 20f else 17f
        b.setTextColor(Color.WHITE)
        b.gravity = if (big) Gravity.CENTER else Gravity.CENTER_VERTICAL
        val v = dp(ctx, if (big) 22f else 14f)
        b.setPadding(dp(ctx, 18f), v, dp(ctx, 18f), v)
        b.isFocusable = true
        b.isClickable = true
        b.background = glass(ctx, 24f)
        b.setOnClickListener { onClick() }
        return b
    }

    fun add(parent: LinearLayout, v: View, top: Float = 8f) {
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.topMargin = dp(parent.context, top)
        parent.addView(v, lp)
    }

    fun section(parent: LinearLayout, text: String) {
        val l = label(parent.context, text, 14f, Color.parseColor("#99FFFFFF"), true)
        l.setPadding(dp(parent.context, 4f), dp(parent.context, 20f), 0, dp(parent.context, 2f))
        parent.addView(l)
    }

    /** Подсказка простым языком. */
    fun hint(parent: LinearLayout, text: String) {
        val l = label(parent.context, text, 14f, Color.parseColor("#B3FFFFFF"))
        l.setLineSpacing(0f, 1.15f)
        l.setPadding(dp(parent.context, 4f), dp(parent.context, 4f), dp(parent.context, 4f), 0)
        parent.addView(l)
    }

    fun card(ctx: Context, title: String, body: String): LinearLayout {
        val c = LinearLayout(ctx)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(ctx, 16f), dp(ctx, 12f), dp(ctx, 16f), dp(ctx, 12f))
        c.background = glass(ctx, 22f, tint(0x22))
        c.addView(label(ctx, title, 17f, Color.WHITE, true))
        val b = label(ctx, body, 15f, Color.parseColor("#E6FFFFFF"))
        b.setLineSpacing(0f, 1.15f)
        b.setPadding(0, dp(ctx, 6f), 0, 0)
        c.addView(b)
        return c
    }

    /** Строка настройки: название, текущее значение и пояснение. */
    fun row(ctx: Context, title: String, value: String, explain: String, onClick: () -> Unit): LinearLayout {
        val c = LinearLayout(ctx)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(ctx, 18f), dp(ctx, 12f), dp(ctx, 18f), dp(ctx, 12f))
        c.isFocusable = true
        c.isClickable = true
        c.background = glass(ctx, 22f)
        val top = LinearLayout(ctx)
        top.orientation = LinearLayout.HORIZONTAL
        top.addView(label(ctx, title, 17f, Color.WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(label(ctx, value, 16f, accent, true))
        c.addView(top)
        if (explain.isNotEmpty()) {
            val e = label(ctx, explain, 13f, Color.parseColor("#B3FFFFFF"))
            e.setLineSpacing(0f, 1.1f)
            e.setPadding(0, dp(ctx, 4f), 0, 0)
            c.addView(e)
        }
        c.setOnClickListener { onClick() }
        return c
    }

    /** Страница: градиентный фон, прокрутка, колонка. */
    fun page(act: Activity, title: String, subtitle: String): Pair<ScrollView, LinearLayout> {
        val sv = ScrollView(act)
        sv.background = gradient()
        sv.isFillViewport = true
        val root = LinearLayout(act)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(act, 18f), dp(act, 24f), dp(act, 18f), dp(act, 28f))
        sv.addView(root)
        val head = LinearLayout(act)
        head.orientation = LinearLayout.VERTICAL
        head.setPadding(dp(act, 18f), dp(act, 14f), dp(act, 18f), dp(act, 14f))
        head.background = glass(act, 24f)
        head.addView(label(act, title, 26f, Color.WHITE, true))
        if (subtitle.isNotEmpty()) head.addView(label(act, subtitle, 13f, Color.parseColor("#B3FFFFFF")))
        root.addView(head)
        return sv to root
    }

    fun toast(ctx: Context, t: String) = Toast.makeText(ctx, t, Toast.LENGTH_LONG).show()

    fun pick(ctx: Context, title: String, names: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setItems(names.toTypedArray()) { _, i -> onPick(i) }
            .show()
    }

    fun confirm(
        ctx: Context, title: String, msg: String, ok: String, cancel: String,
        onOk: () -> Unit, onCancel: () -> Unit = {}, neutral: String? = null, onNeutral: () -> Unit = {}
    ) {
        val b = AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton(ok) { _, _ -> onOk() }
            .setNegativeButton(cancel) { _, _ -> onCancel() }
        if (neutral != null) b.setNeutralButton(neutral) { _, _ -> onNeutral() }
        b.show()
    }

    fun input(ctx: Context, title: String, hint: String, numeric: Boolean, onOk: (String) -> Unit) {
        val et = EditText(ctx)
        et.hint = hint
        et.setTextColor(Color.WHITE)
        et.setHintTextColor(Color.parseColor("#66FFFFFF"))
        et.setSingleLine()
        if (numeric) et.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setView(et)
            .setPositiveButton(L.t("Готово")) { _, _ -> onOk(et.text.toString().trim()) }
            .setNegativeButton(L.t("Отмена"), null)
            .show()
    }

    /** Красивая клавиша: стеклянная, крупная, с откликом на нажатие. */
    fun key(ctx: Context, text: String, accentFill: Boolean = false, size: Float = 17f, onClick: () -> Unit): TextView {
        val b = TextView(ctx)
        b.text = text
        b.textSize = size * scale
        b.setTextColor(Color.WHITE)
        b.typeface = android.graphics.Typeface.DEFAULT_BOLD
        b.gravity = android.view.Gravity.CENTER
        b.minHeight = dp(ctx, 54f * scale)
        b.setPadding(dp(ctx, 6f), dp(ctx, 8f), dp(ctx, 6f), dp(ctx, 8f))
        b.background = glass(ctx, 16f, if (accentFill) tint(0x88) else Color.parseColor("#2EFFFFFF"))
        b.isClickable = true
        b.isFocusable = true
        b.setOnClickListener { onClick() }
        return b
    }

    /** Ряд клавиш одинаковой ширины. */
    fun keys(ctx: Context, vararg items: Pair<String, () -> Unit>): LinearLayout {
        val r = LinearLayout(ctx)
        r.orientation = LinearLayout.HORIZONTAL
        for ((t, a) in items) {
            val k = key(ctx, t, false, 16f) { a() }
            val lp = LinearLayout.LayoutParams(0, -2, 1f)
            lp.setMargins(dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f))
            r.addView(k, lp)
        }
        return r
    }

    /** Открыть системный экран так, чтобы отсутствие такого экрана (на ТВ/проекторах) не роняло приложение. */
    fun startSafe(act: Activity, i: android.content.Intent, code: Int = -1, onFail: (Throwable) -> Unit) {
        try {
            if (code >= 0) act.startActivityForResult(i, code) else act.startActivity(i)
        } catch (e: Throwable) {
            Dbg.log("не открылся экран ${i.action}: ${e}")
            onFail(e)
        }
    }
}
