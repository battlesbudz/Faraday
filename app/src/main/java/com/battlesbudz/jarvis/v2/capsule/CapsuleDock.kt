package com.battlesbudz.jarvis.v2.capsule

import kotlin.math.roundToInt

/** Adapted from Mika CapsuleDock (Wang Zan, Apache-2.0); dimensions are pixel-free scalar inputs. */
enum class CapsuleDockSide { Left, Right }
data class CapsuleDockPosition(val x: Float, val y: Float, val side: CapsuleDockSide, val heightFraction: Float)
data class CapsuleDockArea(
    val width: Int, val left: Int, val top: Int, val right: Int, val bottom: Int,
    val edgeLeft: Int = left, val edgeRight: Int = right,
)
object CapsuleDock {
    fun clampCapsule(x: Float, y: Float, screenWidth: Float, screenHeight: Float, width: Float, height: Float): CapsuleDockPosition {
        val maxX = (screenWidth - width).coerceAtLeast(0f)
        val maxY = (screenHeight - height).coerceAtLeast(0f)
        val cx = x.coerceIn(0f, maxX)
        val cy = y.coerceIn(0f, maxY)
        return CapsuleDockPosition(cx, cy, if (cx + width / 2f < screenWidth / 2f) CapsuleDockSide.Left else CapsuleDockSide.Right,
            if (maxY == 0f) 0f else cy / maxY)
    }

    fun maxCardHeight(screenHeight: Int, areaHeight: Int, shadowRoom: Int): Int =
        minOf((screenHeight * CARD_SHARE).toInt(), (areaHeight - 2 * shadowRoom).coerceAtLeast(0))

    fun cardTop(fraction: Float, areaTop: Int, areaHeight: Int, cardHeight: Int): Int {
        val range = (areaHeight - cardHeight).coerceAtLeast(0)
        return areaTop + (range * fraction.coerceIn(0f, 1f)).toInt()
    }

    const val CARD_SHARE = 0.58f
}

/** Integer window placement port of Mika's dock math, with the platform inset calculation supplied by the host. */
object CapsuleDocking {
    fun y(fraction: Float, area: CapsuleDockArea, height: Int): Int =
        area.top + (fraction.coerceIn(0f, 1f) * range(area, height)).roundToInt()
    fun fraction(y: Int, area: CapsuleDockArea, height: Int): Float {
        val range = range(area, height)
        return if (range == 0) 0f else ((y - area.top).toFloat() / range).coerceIn(0f, 1f)
    }
    fun fitY(y: Int, area: CapsuleDockArea, height: Int): Int = y.coerceIn(area.top, maxOf(area.top, area.bottom - height))
    fun dragX(x: Int, area: CapsuleDockArea, width: Int): Int = x.coerceIn(area.edgeLeft, maxOf(area.edgeLeft, area.edgeRight - width))
    fun dockedX(side: CapsuleDockSide, area: CapsuleDockArea, width: Int): Int =
        if (side == CapsuleDockSide.Left) area.left else area.right - width
    fun release(x: Int, y: Int, width: Int, height: Int, area: CapsuleDockArea): CapsuleDockPosition {
        val side = if (x + width / 2 < area.width / 2) CapsuleDockSide.Left else CapsuleDockSide.Right
        return CapsuleDockPosition(dockedX(side, area, width).toFloat(), fitY(y, area, height).toFloat(), side,
            fraction(fitY(y, area, height), area, height))
    }
    private fun range(area: CapsuleDockArea, height: Int) = maxOf(0, area.bottom - area.top - height)
}

object CapsuleCardDocking {
    const val DEFAULT_FRACTION = 0.5f
    fun maxHeight(screenHeight: Int, area: CapsuleDockArea, shadowRoom: Int): Int =
        minOf((screenHeight * CapsuleDock.CARD_SHARE).toInt(), area.bottom - area.top - 2 * shadowRoom).coerceAtLeast(0)
    fun top(fraction: Float, base: CapsuleDockArea, current: CapsuleDockArea, fullHeight: Int, cardHeight: Int): Int {
        val topRange = maxOf(0, base.bottom - base.top - fullHeight)
        val desired = base.top + (fraction.coerceIn(0f, 1f) * topRange).roundToInt()
        return desired.coerceIn(current.top, maxOf(current.top, current.bottom - cardHeight))
    }
}
