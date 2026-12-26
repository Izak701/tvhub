package com.kino.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.kino.app.R

/**
 * ТВ: меню поверх плеера сайта (Юпикс и другие, чей поток играет только их плеер). До кнопок самого плеера пультом
 * не добраться — он живёт в чужом окне, поэтому кнопки свои, а команды уходят скрипту внутри окна.
 */
@SuppressLint("ViewConstructor")
class SiteBar(private val a: Activity, private val parent: FrameLayout, private val act: (String) -> Unit) {
    private fun px(v: Float) = (v * a.resources.displayMetrics.density).toInt()
    private fun text(size: Float) = TextView(a).apply { setTextColor(Color.WHITE); textSize = size; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }

    private val title = text(18f)
    private val time = text(14f)
    private val line = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(a, R.color.accent)) }

    private fun icon(res: Int, what: String, cmd: String) = ImageButton(a).apply {
        setImageResource(res); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        setBackgroundResource(R.drawable.bg_ctrl_btn); contentDescription = what
        isFocusable = true; isFocusableInTouchMode = true; id = View.generateViewId(); setOnClickListener { act(cmd) }
    }
    private fun chip(t: String, cmd: String) = text(15f).apply {
        text = t; gravity = Gravity.CENTER; setBackgroundResource(R.drawable.bg_chip_btn); setPadding(px(14f), 0, px(14f), 0)
        isFocusable = true; isFocusableInTouchMode = true; isClickable = true; id = View.generateViewId(); setOnClickListener { act(cmd) }
    }

    private val prev = chip("⏮  Предыдущая", "prev")
    private val back = chip("−10 с", "back")
    private val play = icon(R.drawable.ic_pause, "Пауза", "toggle")
    private val fwd = chip("+10 с", "fwd")
    private val next = chip("Следующая  ⏭", "next")
    private val qual = chip("Качество", "quality")
    private val page = chip("На сайт", "page")
    private val buttons = listOf(prev, back, play, fwd, next, qual, page)

    private val box = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; visibility = View.GONE
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xFF000000.toInt(), 0xF0000000.toInt(), 0xB0000000.toInt(), 0))
        setPadding(px(32f), px(40f), px(32f), px(22f))
        addView(title)
        val row1 = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        row1.addView(line, LinearLayout.LayoutParams(0, px(6f), 1f))
        row1.addView(time, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(14f) })
        addView(row1, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f); bottomMargin = px(12f) })
        val row2 = LinearLayout(a).apply { gravity = Gravity.CENTER }
        buttons.forEach { b -> row2.addView(b, LinearLayout.LayoutParams(if (b === play) px(52f) else -2, if (b === play) px(52f) else px(40f)).apply { marginStart = px(6f); marginEnd = px(6f) }) }
        addView(row2, LinearLayout.LayoutParams(-1, -2))
    }
    /** чёрный экран с надписью, пока открывается страница другой серии */
    private val cover = text(20f).apply { gravity = Gravity.CENTER; setBackgroundColor(Color.BLACK); visibility = View.GONE }

    init {
        parent.addView(cover, FrameLayout.LayoutParams(-1, -1))
        parent.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    val shown get() = box.visibility == View.VISIBLE
    private var playing = false
    private val tick = object : Runnable { override fun run() { act("info"); box.postDelayed(this, 1000) } }
    private val auto = Runnable { if (playing) hide() }

    fun show(name: String) {
        title.text = name
        box.visibility = View.VISIBLE
        play.requestFocus()
        box.removeCallbacks(tick); box.post(tick); keep()
    }

    fun hide() {
        if (!shown) return
        box.removeCallbacks(tick); box.removeCallbacks(auto)
        box.visibility = View.GONE
        act("hidden")
    }

    /** Меню трогают — не прячем ещё 6 секунд (на паузе не прячется само). */
    fun keep() { box.removeCallbacks(auto); box.postDelayed(auto, 6000) }

    fun state(sec: Double, dur: Double, paused: Boolean) {
        val was = playing
        playing = !paused
        play.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        play.contentDescription = if (paused) "Продолжить" else "Пауза"
        val d = if (dur > 0 && !dur.isInfinite()) dur else 0.0
        line.progress = if (d > 0) (sec * 1000 / d).toInt() else 0
        time.text = PlayerActivity.fmt((sec * 1000).toLong()) + if (d > 0) " / " + PlayerActivity.fmt((d * 1000).toLong()) else ""
        if (playing && !was) keep()
    }

    fun episodes(p: String?, n: String?) {
        prev.text = "⏮  " + (p ?: "Предыдущая"); next.text = (n ?: "Следующая") + "  ⏭"
        prev.alpha = if (p == null) .45f else 1f; next.alpha = if (n == null) .45f else 1f
    }

    fun quality(now: String) { qual.text = now.ifBlank { "Качество" }; qual.alpha = if (now.isBlank()) .45f else 1f }

    fun cover(t: String?) { cover.text = t.orEmpty(); cover.visibility = if (t == null) View.GONE else View.VISIBLE }

    /** Влево/вправо — по кнопкам, вверх/вниз из меню не уводят. ОК отдаём кнопке. */
    fun key(e: KeyEvent): Boolean {
        keep()
        val i = buttons.indexOfFirst { it.isFocused }
        return when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (e.action == KeyEvent.ACTION_DOWN) {
                    val to = if (i < 0) buttons.indexOf(play) else i + if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                    buttons.getOrNull(to)?.requestFocus()
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> true
            KeyEvent.KEYCODE_MENU -> { if (e.action == KeyEvent.ACTION_UP) hide(); true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE -> {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) (buttons.getOrNull(i) ?: play).performClick()
                true
            }
            else -> false
        }
    }
}
