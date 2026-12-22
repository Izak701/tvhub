package com.example.tvlauncher.spectrum

import android.graphics.Color

/** Палитры. at(t, shift): t — 0…1 по палитре, shift — сдвиг для «перелива» (палитра замкнута в кольцо). */
object Palette {
    data class P(val name: String, val colors: IntArray)

    private fun c(vararg hex: String) = IntArray(hex.size) { Color.parseColor(hex[it]) }

    val ALL = listOf(
        P("Северное сияние", c("#00E5FF", "#2979FF", "#7C4DFF", "#E040FB")),
        P("Неон", c("#FF00E5", "#7C4DFF", "#00E5FF", "#00FF9C")),
        P("Огонь", c("#FF1E00", "#FF6D00", "#FFC400", "#FFF59D")),
        P("Радуга", c("#FF1744", "#FF9100", "#FFEA00", "#00E676", "#00E5FF", "#2979FF", "#D500F9")),
        P("Матрица", c("#00FF41", "#00C853", "#B9F6CA")),
        P("Океан", c("#0D47A1", "#1E88E5", "#26C6DA", "#A7FFEB")),
        P("Светофор", c("#00E676", "#C6FF00", "#FFEA00", "#FF3D00")),
        P("Тепловизор", c("#1A0A4A", "#5E1A8C", "#C2185B", "#FF6F00", "#FFEB3B", "#FFFFFF")),
        P("Закат", c("#FF512F", "#DD2476", "#6A11CB")),
        P("Лёд", c("#E0F7FA", "#80DEEA", "#4FC3F7", "#FFFFFF")),
        P("Белый", c("#FFFFFF", "#B0BEC5"))
    )

    /** Цвет палитры p в точке t (0…1) со сдвигом shift; brightness 0…1 — темнее, 1…2 — ярче (высветление к белому). */
    fun at(p: Int, t: Float, shift: Float = 0f, brightness: Float = 1f): Int {
        val cols = ALL[p.coerceIn(0, ALL.lastIndex)].colors
        val n = cols.size
        val cyclic = shift != 0f
        var x = t + shift
        val pos: Float
        if (cyclic) {
            x -= kotlin.math.floor(x)
            pos = x * n            // кольцо: последний цвет плавно переходит в первый
        } else {
            pos = x.coerceIn(0f, 1f) * (n - 1)
        }
        val i0 = pos.toInt().coerceIn(0, n - 1)
        val i1 = if (cyclic) (i0 + 1) % n else (i0 + 1).coerceAtMost(n - 1)
        val f = pos - i0
        val a = cols[i0]; val b = cols[i1]
        var r = Color.red(a) + (Color.red(b) - Color.red(a)) * f
        var g = Color.green(a) + (Color.green(b) - Color.green(a)) * f
        var bl = Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f
        if (brightness <= 1f) { r *= brightness; g *= brightness; bl *= brightness }
        else {
            // ярче 100 %: сначала растягиваем до максимума канала, потом подмешиваем белый
            val k = (brightness - 1f).coerceAtMost(1f)
            val mx = maxOf(r, g, bl, 1f)
            val boost = 1f + (255f / mx - 1f) * minOf(1f, k * 2f)
            r *= boost; g *= boost; bl *= boost
            val wmix = (k - 0.5f).coerceAtLeast(0f) * 1.2f
            r += (255f - r) * wmix; g += (255f - g) * wmix; bl += (255f - bl) * wmix
        }
        return Color.rgb(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), bl.toInt().coerceIn(0, 255))
    }

    fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)
}
