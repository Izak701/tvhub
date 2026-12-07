package com.kino.app.ht

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/** План комнаты: зритель, экран и колонки по результатам замера. +y — к экрану. */
/** Домашний кинотеатр работает с Android 6 (вход в раздел закрыт на более старых). */
@android.annotation.TargetApi(23)
class RoomPlanView(ctx: Context) : View(ctx) {
    var speakers: List<Ht.Spk> = emptyList(); set(v) { field = v; invalidate() }
    var roomW = 0f; var roomL = 0f

    private val d = resources.displayMetrics.density
    private val grid = Paint().apply { color = Color.parseColor("#22FFFFFF"); strokeWidth = d }
    private val wall = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#66FFFFFF"); style = Paint.Style.STROKE; strokeWidth = 2 * d; pathEffect = DashPathEffect(floatArrayOf(8 * d, 6 * d), 0f) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 12 * d; textAlign = Paint.Align.CENTER }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#9A9AA2"); textSize = 13 * d; textAlign = Paint.Align.CENTER }

    private val colors = mapOf("FL" to "#4FC3F7", "FR" to "#4FC3F7", "C" to "#FFD54F", "SL" to "#BA68C8", "SR" to "#BA68C8",
        "SB" to "#BA68C8", "SUB" to "#FF7043", "M" to "#81C784")

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        setMeasuredDimension(width, (width * 0.8f).toInt())
    }

    override fun onDraw(c: Canvas) {
        val placed = speakers.filter { !it.x.isNaN() }
        if (placed.isEmpty()) {
            c.drawText("Плана пока нет: сделайте калибровку в 4 точках", width / 2f, height / 2f, hint)
            return
        }
        // границы: колонки, зритель (0,0), комната
        var ext = 1.5
        for (s in placed) ext = max(ext, max(abs(s.x), abs(s.y)) + 0.6)
        if (roomW > 0) ext = max(ext, roomW / 2.0 + 0.3)
        if (roomL > 0) ext = max(ext, roomL / 2.0 + 0.3)
        val scale = (minOf(width, height) / 2f - 24 * d) / ext.toFloat()
        val cx = width / 2f; val cy = height / 2f
        fun px(x: Double) = cx + x.toFloat() * scale
        fun py(y: Double) = cy - y.toFloat() * scale

        // сетка через метр
        var m = -ext.toInt()
        while (m <= ext) { c.drawLine(px(m.toDouble()), 0f, px(m.toDouble()), height.toFloat(), grid); c.drawLine(0f, py(m.toDouble()), width.toFloat(), py(m.toDouble()), grid); m++ }
        // комната (зритель — в центре по ширине, на 1/3 от задней стены)
        if (roomW > 0 && roomL > 0) c.drawRect(RectF(px(-roomW / 2.0), py(roomL * 2 / 3.0), px(roomW / 2.0), py(-roomL / 3.0)), wall)
        // экран — над фронтальными колонками
        val front = placed.filter { it.role in setOf("FL", "FR", "C") }.maxOfOrNull { it.y } ?: 2.5
        dot.color = Color.parseColor("#FF1744")
        c.drawRoundRect(RectF(px(-0.8), py(front + 0.35) - 3 * d, px(0.8), py(front + 0.35) + 3 * d), 3 * d, 3 * d, dot)
        c.drawText("экран", cx, py(front + 0.35) - 8 * d, hint)
        // зритель
        dot.color = Color.WHITE
        c.drawCircle(px(0.0), py(0.0), 9 * d, dot)
        c.drawText("вы", px(0.0), py(0.0) + 24 * d, text)
        // колонки
        for (s in placed) {
            dot.color = Color.parseColor(colors[s.role] ?: "#81C784")
            c.drawCircle(px(s.x), py(s.y), 13 * d, dot)
            c.drawText(s.role, px(s.x), py(s.y) + 4 * d, text.apply { color = Color.BLACK })
            text.color = Color.WHITE
            c.drawText(s.name.take(14), px(s.x), py(s.y) + 28 * d, text)
        }
    }
}
