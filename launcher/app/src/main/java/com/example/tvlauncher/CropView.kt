package com.example.tvlauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max

/**
 * Выбор ракурса обоев: двигаем и масштабируем картинку под экран.
 * Пульт: стрелки двигают кадр, OK переключает режим «сдвиг / масштаб».
 * Телефон: тянуть пальцем и щипком менять масштаб.
 */
class CropView(ctx: Context, private val bmp: Bitmap) : View(ctx) {

    var mode = 0
        private set
    var onModeChanged: ((Int) -> Unit)? = null

    private var scale = 1f
    private var minScale = 1f
    private var tx = 0f
    private var ty = 0f
    private var pendingZoom = 1f
    private var pendingCx = 0.5f
    private var pendingCy = 0.5f

    private val m = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val grid = Paint().apply {
        color = 0x40FFFFFF
        strokeWidth = 1f
    }

    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    private val scaler = ScaleGestureDetector(
        ctx,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        }
    )

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun setInitial(zoom: Float, cx: Float, cy: Float) {
        pendingZoom = zoom
        pendingCx = cx
        pendingCy = cy
        if (width > 0 && height > 0) applyInitial()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyInitial()
    }

    private fun applyInitial() {
        if (width <= 0 || height <= 0) return
        minScale = max(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        scale = (minScale * pendingZoom).coerceIn(minScale, minScale * 6f)
        tx = width / 2f - pendingCx * bmp.width * scale
        ty = height / 2f - pendingCy * bmp.height * scale
        clampPos()
    }

    private fun clampPos() {
        val iw = bmp.width * scale
        val ih = bmp.height * scale
        tx = tx.coerceIn(width - iw, 0f)
        ty = ty.coerceIn(height - ih, 0f)
    }

    private fun zoomBy(f: Float, fx: Float, fy: Float) {
        val ns = (scale * f).coerceIn(minScale, minScale * 6f)
        val r = ns / scale
        tx = fx - (fx - tx) * r
        ty = fy - (fy - ty) * r
        scale = ns
        clampPos()
        invalidate()
    }

    /** zoom, центр X, центр Y (доли изображения) — чтобы запомнить выбранный ракурс. */
    fun state(): FloatArray = floatArrayOf(
        scale / minScale,
        (width / 2f - tx) / (bmp.width * scale),
        (height / 2f - ty) / (bmp.height * scale)
    )

    /** Готовая картинка под экран шириной outW. */
    fun render(outW: Int): Bitmap {
        val outH = (outW.toFloat() * height / width).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565)
        val k = outW.toFloat() / width
        val mm = Matrix()
        mm.setScale(scale * k, scale * k)
        mm.postTranslate(tx * k, ty * k)
        Canvas(out).drawBitmap(bmp, mm, paint)
        return out
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val step = width * 0.02f * (1f + event.repeatCount.coerceAtMost(10) * 0.5f)
        val cx = width / 2f
        val cy = height / 2f
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (mode == 0) tx += step else zoomBy(1f / 1.05f, cx, cy)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (mode == 0) tx -= step else zoomBy(1.05f, cx, cy)
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (mode == 0) ty += step else zoomBy(1.05f, cx, cy)
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (mode == 0) ty -= step else zoomBy(1f / 1.05f, cx, cy)
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (event.repeatCount == 0) {
                    mode = 1 - mode
                    onModeChanged?.invoke(mode)
                }
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        clampPos()
        invalidate()
        return true
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        if (!scaler.isInProgress && e.pointerCount == 1) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = e.x
                    lastY = e.y
                    dragging = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        lastX = e.x
                        lastY = e.y
                        dragging = true
                    } else {
                        tx += e.x - lastX
                        ty += e.y - lastY
                        lastX = e.x
                        lastY = e.y
                        clampPos()
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
            }
        } else {
            dragging = false
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        m.setScale(scale, scale)
        m.postTranslate(tx, ty)
        c.drawBitmap(bmp, m, paint)
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawLine(w / 3f, 0f, w / 3f, h, grid)
        c.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, grid)
        c.drawLine(0f, h / 3f, w, h / 3f, grid)
        c.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, grid)
    }
}
