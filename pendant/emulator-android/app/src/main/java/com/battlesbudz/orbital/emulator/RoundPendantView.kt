package com.battlesbudz.orbital.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

class RoundPendantView(context: Context) : View(context) {
    private val pixels = ShortArray(466 * 466)
    private val bitmap = Bitmap.createBitmap(466, 466, Bitmap.Config.RGB_565)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    var trueSize = false
    private var downX = 0f
    private var downY = 0f

    fun refresh() {
        NativeFirmware.tick()
        NativeFirmware.copyFrame(pixels)
        bitmap.copyPixelsFromBuffer(java.nio.ShortBuffer.wrap(pixels))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val side = if (trueSize) {
            // 1.75 inch diagonal round panel, using the phone's physical density.
            val inches = 1.75f / 1.4142f
            inches * resources.displayMetrics.xdpi
        } else {
            min(width, height).toFloat()
        }
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        clip.reset()
        clip.addCircle(width / 2f, height / 2f, side / 2f, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawBitmap(bitmap, null, android.graphics.RectF(left, top, left + side, top + side), paint)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val side = min(width, height).toFloat().coerceAtLeast(1f)
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        val x = (((event.x - left) / side) * 466f).toInt().coerceIn(0, 465)
        val y = (((event.y - top) / side) * 466f).toInt().coerceIn(0, 465)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                NativeFirmware.touch(x, y, true)
            }
            MotionEvent.ACTION_UP -> {
                NativeFirmware.touch(x, y, false)
                NativeFirmware.swipe((event.x - downX).toInt(), (event.y - downY).toInt())
            }
        }
        return true
    }
}
