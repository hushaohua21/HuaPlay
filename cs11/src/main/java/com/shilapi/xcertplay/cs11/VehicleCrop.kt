package com.shilapi.xcertplay.cs11

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import com.shilapi.xcertplay.AirPlayIconSizing
import kotlin.math.roundToInt

/** Preview and saved icon use the same source rectangle, including after a zoom near an edge. */
internal class VehicleCrop(context: Context, private val image: Bitmap) : View(context) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val source = Rect()
    private val target = Rect()
    private var centerX = image.width / 2f
    private var centerY = image.height / 2f
    private var lastX = 0f
    private var lastY = 0f
    private val full = minOf(image.width, image.height)

    init { zoom(0) }

    fun zoom(percent: Int) {
        val side = (full * 100f / (100 + percent)).roundToInt().coerceIn(1, full)
        source.set(0, 0, side, side)
        move(0f, 0f)
    }

    internal fun move(dx: Float, dy: Float) {
        val half = source.width() / 2f
        centerX = (centerX + dx).coerceIn(half, image.width - half)
        centerY = (centerY + dy).coerceIn(half, image.height - half)
        source.offsetTo((centerX - half).roundToInt(), (centerY - half).roundToInt())
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        target.set(0, 0, width, height)
        canvas.drawBitmap(image, source, target, paint)
    }

    fun result(): Bitmap {
        val side = AirPlayIconSizing.MAX_PIXELS
        return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(image, source, Rect(0, 0, side, side), paint)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_MOVE -> {
                val scale = source.width().toFloat() / width.coerceAtLeast(1)
                move((lastX - event.x) * scale, (lastY - event.y) * scale)
            }
            MotionEvent.ACTION_UP -> performClick()
        }
        lastX = event.x
        lastY = event.y
        return true
    }
}
