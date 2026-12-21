package com.battlesbudz.jarvis.v2.recipes

/** Bounds-derived points for an element-anchored vertical drag. */
object DragElement {
    data class Point(val x: Int, val y: Int)
    data class Plan(val start: Point, val end: Point)

    fun plan(bounds: RecipeBounds, direction: String, screenHeight: Int? = null): Plan? {
        if (direction !in setOf("up", "down")) return null
        val width = bounds.right - bounds.left
        val height = bounds.bottom - bounds.top
        if (width <= 0 || height <= 0) return null
        val start = Point(bounds.left + width / 2, bounds.top + height / 2)
        val distance = maxOf(height * 4L, 300L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val requestedEnd = start.y + if (direction == "up") -distance else distance
        val endY = if (screenHeight != null && screenHeight > 0)
            requestedEnd.coerceIn(0, screenHeight - 1) else requestedEnd
        if (endY == start.y) return null
        return Plan(start, Point(start.x, endY))
    }
}
