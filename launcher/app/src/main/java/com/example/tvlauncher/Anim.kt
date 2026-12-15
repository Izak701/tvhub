package com.example.tvlauncher

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.ScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Вид и скорость анимаций лаунчера. */
object Anim {
    val speedNames = listOf(L.t("Медленно"), L.t("Обычно"), L.t("Быстро"), L.t("Очень быстро"))
    private val speedMul = floatArrayOf(0.6f, 1f, 1.6f, 2.6f)

    val styleNames = listOf(L.t("Плавная"), L.t("Пружина"), L.t("Парение"), L.t("Выключена"))
    val styleSubs = listOf(
        L.t("мягкое замедление"),
        L.t("лёгкий отскок"),
        L.t("плитка приподнимается"),
        L.t("всё мгновенно")
    )

    /** Индекс в speedNames. */
    var speed = 1

    /** Индекс в styleNames. */
    var style = 0

    /** Облегчённый режим (слабая приставка): без анимаций. */
    var lite = false

    val enabled: Boolean get() = style != 3 && !lite

    fun load(p: SharedPreferences) {
        speed = p.getInt("anim_speed", 1).coerceIn(0, speedNames.size - 1)
        style = p.getInt("anim_style", 0).coerceIn(0, styleNames.size - 1)
    }

    /** Длительность в мс с учётом скорости; 0, если анимации выключены. */
    fun dur(base: Int): Long = if (!enabled) 0L else (base / speedMul[speed]).toLong()

    /** Для сдвигов, прокрутки и появления. */
    fun moveInterp(): Interpolator = when (style) {
        1 -> DecelerateInterpolator(1.8f)
        2 -> PathInterpolator(0.4f, 0f, 0.2f, 1f)
        else -> PathInterpolator(0.2f, 0f, 0f, 1f)
    }

    /** Для увеличения плитки при выборе. */
    fun focusInterp(): Interpolator = when (style) {
        1 -> OvershootInterpolator(2.2f)
        2 -> DecelerateInterpolator()
        else -> PathInterpolator(0.2f, 0f, 0f, 1f)
    }

    fun focusScale(): Float = when (style) {
        1 -> 1.12f
        2 -> 1.06f
        else -> 1.08f
    }

    /** «Парение»: на сколько dp приподнимается выбранная плитка. */
    fun lift(): Float = if (style == 2) 6f else 0f
}

/**
 * Горизонтальная строка приложений. Выбранная плитка плавно подъезжает к центру
 * (вместо мгновенного рывка), скорость и вид берутся из настроек анимации.
 */
class AnimLayoutManager(ctx: Context, lines: Int = 1) : androidx.recyclerview.widget.GridLayoutManager(ctx, maxOf(1, lines), HORIZONTAL, false) {

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean
    ): Boolean {
        val childCenter = (getDecoratedLeft(child) + getDecoratedRight(child)) / 2
        val parentCenter = (paddingLeft + width - paddingRight) / 2
        val dx = childCenter - parentCenter
        if (dx == 0) return false
        if (!Anim.enabled || immediate) {
            parent.scrollBy(dx, 0)
        } else {
            parent.smoothScrollBy(dx, 0, Anim.moveInterp(), Anim.dur(320).toInt())
        }
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean
    ): Boolean = requestChildRectangleOnScreen(parent, child, rect, immediate, false)
}

/** Вертикальная прокрутка строк приложений (плавное движение делает MainActivity через animateScrollBy / свой аниматор). */
class AnimScrollView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : ScrollView(ctx, attrs, defStyle) {

    private var anim: ValueAnimator? = null

    // фокус остался на ряду, который только что пересоздали (уже не внутри прокрутки), — Android падал
    // «parameter must be a descendant of this view»; пропускаем только подкрутку к фокусу
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        try { super.onSizeChanged(w, h, oldw, oldh) } catch (_: IllegalArgumentException) {}
    }

    /** Плавная прокрутка на dy пикселей с выбранным видом и скоростью анимации. */
    fun animateScrollBy(dy: Int) {
        if (dy == 0) return
        anim?.cancel()
        if (!Anim.enabled) {
            scrollTo(0, scrollY + dy)
            return
        }
        val start = scrollY
        val a = ValueAnimator.ofInt(start, start + dy)
        a.duration = Anim.dur(320).coerceAtLeast(1)
        a.interpolator = Anim.moveInterp()
        a.addUpdateListener { scrollTo(0, it.animatedValue as Int) }
        anim = a
        a.start()
    }
}
