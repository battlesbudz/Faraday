package com.battlesbudz.jarvis.v2.capsule

import android.graphics.Bitmap

/** Adapted from Mika CapsulePreview (Wang Zan, Apache-2.0); host supplies frame equality. */
class CapsulePreviewGate<T>(private val minIntervalMs: Long = 1_000L / PREVIEW_FPS, private val sameFrame: (T, T) -> Boolean) {
    private var previous: T? = null
    private var pending: T? = null
    private var publishedAt: Long? = null
    fun offer(frame: T?, now: Long): T? {
        if (frame == null) { previous = null; pending = null; publishedAt = null; return null }
        val old = pending ?: previous
        if (old != null && sameFrame(old, frame)) return null
        val lastAt = publishedAt
        if (lastAt != null && now - lastAt < minIntervalMs) {
            pending = frame
            return null
        }
        previous = frame
        pending = null
        publishedAt = now
        return frame
    }

    fun poll(now: Long): T? {
        val frame = pending ?: return null
        val lastAt = publishedAt ?: return offer(frame, now)
        if (now - lastAt < minIntervalMs) return null
        previous = frame
        pending = null
        publishedAt = now
        return frame
    }
}
const val PREVIEW_FPS = 5

/** Pixel equality avoids pushing unchanged operated-screen snapshots into the overlay. */
fun sameCapsuleBitmap(left: Bitmap, right: Bitmap): Boolean {
    if (left === right) return true
    if (left.width != right.width || left.height != right.height || left.isRecycled || right.isRecycled) return false
    val rowA = IntArray(left.width)
    val rowB = IntArray(right.width)
    for (y in 0 until left.height) {
        left.getRowPixels(rowA, y)
        right.getRowPixels(rowB, y)
        if (!rowA.contentEquals(rowB)) return false
    }
    return true
}

private fun Bitmap.getRowPixels(pixels: IntArray, y: Int) = getPixels(pixels, 0, width, 0, y, width, 1)
