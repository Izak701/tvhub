package com.example.tvlauncher

import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable

/** Акцентный цвет: рамка выбранной плитки, выбранные пункты меню, ползунки. */
object Theme {
    // 0 — фирменный красный семейства (как рамка сайтов в Kino)
    val names = listOf(
        L.t("Красный Kino"), L.t("Изумруд"), L.t("Лайм"), L.t("Бирюза"), L.t("Голубой"), L.t("Синий"), L.t("Индиго"),
        L.t("Фиолетовый"), L.t("Розовый"), L.t("Коралловый"), L.t("Оранжевый"), L.t("Жёлтый"), L.t("Белый")
    )
    val colors = intArrayOf(
        0xFFFF1744.toInt(), 0xFF00E676.toInt(), 0xFFC6FF00.toInt(), 0xFF1DE9B6.toInt(), 0xFF40C4FF.toInt(),
        0xFF448AFF.toInt(), 0xFF7C4DFF.toInt(), 0xFFE040FB.toInt(), 0xFFFF4081.toInt(),
        0xFFFF5252.toInt(), 0xFFFF9100.toInt(), 0xFFFFD740.toInt(), 0xFFFFFFFF.toInt()
    )

    var index = 0
    val accent: Int get() = colors[index]
    fun accentName(): String = names[index].lowercase()

    private var cache: Drawable.ConstantState? = null
    private var cacheIdx = -1
    private var cacheDens = 0f

    fun load(p: SharedPreferences) {
        // единый стиль семейства: один раз переводим всех на фирменный красный
        if (!p.getBoolean("accent_v2", false)) p.edit().putInt("accent_idx", 0).putBoolean("accent_v2", true).apply()
        index = p.getInt("accent_idx", 0).coerceIn(0, colors.size - 1)
        cache = null
    }

    fun set(p: SharedPreferences, i: Int) {
        index = i.coerceIn(0, colors.size - 1)
        p.edit().putInt("accent_idx", index).apply()
        cache = null
    }

    /** Кнопки верхней строки (часы, сеть, Bluetooth, IPTV, настройки): в фокусе — акцентный цвет, а не белый. */
    fun chip(density: Float, oval: Boolean, radiusDp: Float = 24f): Drawable {
        fun shape(fill: Int, stroke: Int) = GradientDrawable().apply {
            shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
            if (!oval) cornerRadius = radiusDp * density
            setColor(fill)
            if (stroke != 0) setStroke((2f * density).toInt(), stroke)
        }
        return StateListDrawable().apply {
            setEnterFadeDuration(140); setExitFadeDuration(260)
            addState(intArrayOf(android.R.attr.state_focused), shape((accent and 0x00FFFFFF) or 0x55000000, accent))
            addState(intArrayOf(), shape(0x26FFFFFF, 0))
        }
    }

    /** Неоновая рамка выбранной плитки: яркая линия и мягкое свечение внутри. */
    fun tileFocus(density: Float): Drawable {
        val cs = cache
        if (cs != null && cacheIdx == index && cacheDens == density) return cs.newDrawable()
        val r = 18f * density
        val glow = GradientDrawable()
        glow.shape = GradientDrawable.RECTANGLE
        glow.cornerRadius = r
        glow.setColor(0x00000000)
        glow.setStroke((8f * density).toInt(), (accent and 0x00FFFFFF) or 0x22000000)
        val ring = GradientDrawable()
        ring.shape = GradientDrawable.RECTANGLE
        ring.cornerRadius = r
        ring.setColor(0x00000000)
        ring.setStroke((3f * density).toInt(), accent)
        val focused = LayerDrawable(arrayOf<Drawable>(glow, ring))
        val none = GradientDrawable()
        none.shape = GradientDrawable.RECTANGLE
        none.setColor(0x00000000)
        val sl = StateListDrawable()
        sl.addState(intArrayOf(android.R.attr.state_focused), focused)
        sl.addState(intArrayOf(), none)
        cache = sl.constantState
        cacheIdx = index
        cacheDens = density
        return sl
    }
}
