package com.kino.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import com.kino.app.R

/**
 * ТВ: меню поверх плеера сайта (Юпикс и другие, чей поток играет только их плеер) — такое же, как у плеера Kino.
 * До кнопок самого плеера пультом не добраться — он живёт в чужом окне, поэтому кнопки свои, а команды уходят скрипту
 * внутри окна. Кнопки сайта на это время прячет он же (команда «bare»).
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class SiteBar(private val a: Activity, parent: FrameLayout, private val act: (String, Int) -> Unit) {
    private val box = a.layoutInflater.inflate(R.layout.view_site_bar, parent, false)
    private fun <T : View> v(id: Int): T = box.findViewById(id)

    private val title = v<TextView>(R.id.sbTitle)
    private val subtitle = v<TextView>(R.id.sbSubtitle)
    private val prev = v<ImageButton>(R.id.sbPrev)
    private val play = v<ImageButton>(R.id.sbPlay)
    private val next = v<ImageButton>(R.id.sbNext)
    private val seek = v<SeekBar>(R.id.sbSeek)
    private val cur = v<TextView>(R.id.sbCur)
    private val total = v<TextView>(R.id.sbTotal)
    private val qual = v<TextView>(R.id.sbQuality)
    private val speed = v<TextView>(R.id.sbSpeed)
    private val rows: List<List<View>> = listOf(listOf(v(R.id.sbBack), v(R.id.sbPage)), listOf(prev, play, next), listOf(seek), listOf(qual, speed))

    /** чёрный экран с надписью, пока открывается страница другой серии */
    private val cover = TextView(a).apply { setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; setBackgroundColor(Color.BLACK); visibility = View.GONE }

    val shown get() = box.visibility == View.VISIBLE
    private var playing = false
    private var length = 0.0
    private val tick = object : Runnable { override fun run() { act("info", 0); box.postDelayed(this, 1000) } }
    private val auto = Runnable { if (playing) hide() }

    init {
        parent.addView(cover, FrameLayout.LayoutParams(-1, -1))
        parent.addView(box, FrameLayout.LayoutParams(-1, -1))
        rows.flatten().forEach { it.isFocusable = true; it.isFocusableInTouchMode = true }
        for ((b, cmd) in listOf<Pair<View, String>>(v<View>(R.id.sbBack) to "close", v<View>(R.id.sbPage) to "page", prev to "prev", play to "toggle", next to "next", qual to "quality", speed to "speed"))
            b.setOnClickListener { keep(); act(cmd, 0) }
        box.setOnClickListener { hide() }   // щелчок мышью мимо кнопок
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user && length > 0) cur.text = PlayerActivity.fmt((length * p).toLong()) }
            override fun onStartTrackingTouch(s: SeekBar) = keep()
            override fun onStopTrackingTouch(s: SeekBar) { keep(); if (length > 0) act("seekto", (length * s.progress / 1000).toInt()) }
        })
    }

    fun show(name: String, site: String) {
        title.text = name; subtitle.text = site
        box.visibility = View.VISIBLE
        play.requestFocus()
        box.removeCallbacks(tick); box.post(tick); keep()
    }

    fun hide() {
        if (!shown) return
        box.removeCallbacks(tick); box.removeCallbacks(auto)
        box.visibility = View.GONE
        act("hidden", 0)
    }

    /** Меню трогают — не прячем ещё 6 секунд (на паузе не прячется само). */
    fun keep() { box.removeCallbacks(auto); box.postDelayed(auto, 6000) }

    fun state(sec: Double, dur: Double, paused: Boolean) {
        val was = playing
        playing = !paused
        play.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        play.contentDescription = if (paused) "Продолжить" else "Пауза"
        length = if (dur > 0 && !dur.isInfinite()) dur else 0.0
        if (!seek.isPressed) {
            seek.progress = if (length > 0) (sec * 1000 / length).toInt() else 0
            cur.text = PlayerActivity.fmt((sec * 1000).toLong())
        }
        total.text = PlayerActivity.fmt((length * 1000).toLong())
        if (playing && !was) keep()
    }

    /** Соседние серии: названия — в строке под заголовком, недоступная кнопка бледная. */
    fun episodes(p: String?, n: String?, site: String) {
        prev.alpha = if (p == null) .35f else 1f; next.alpha = if (n == null) .35f else 1f
        subtitle.text = listOfNotNull(p?.let { "◂ $it" }, n?.let { "$it ▸" }).joinToString("   ·   ").ifEmpty { site }
    }

    fun quality(now: String) { qual.text = now; qual.visibility = if (now.isBlank()) View.GONE else View.VISIBLE }
    fun speed(r: Float) { speed.text = "${r}×" }

    fun cover(t: String?) { cover.text = t.orEmpty(); cover.visibility = if (t == null) View.GONE else View.VISIBLE }

    /** Стрелки ходят по рядам кнопок и из меню не уводят; на полосе влево/вправо — перемотка. ОК отдаём кнопке. */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val live = rows.map { r -> r.filter { it.visibility == View.VISIBLE } }.filter { it.isNotEmpty() }
        val r = live.indexOfFirst { l -> l.any { it.isFocused } }
        val i = live.getOrNull(r)?.indexOfFirst { it.isFocused } ?: -1
        fun row(to: Int) { live.getOrNull(to)?.let { l -> (if (play in l) play else if (qual in l) qual else l[0]).requestFocus() } }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) {
                val d = if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                when {
                    r < 0 -> play.requestFocus()
                    seek.isFocused -> act("seek", d * if (e.repeatCount > 0) 30 else 10)
                    else -> live[r].getOrNull(i + d)?.requestFocus()
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> if (down) { if (r < 0) play.requestFocus() else row(r - 1) }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down) { if (r < 0) play.requestFocus() else row(r + 1) }
            KeyEvent.KEYCODE_MENU -> if (!down) { hide(); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE ->
                if (down && e.repeatCount == 0) { if (r < 0 || seek.isFocused) play.performClick() else live[r][i].performClick() }
            else -> return false
        }
        keep()
        return true
    }
}
