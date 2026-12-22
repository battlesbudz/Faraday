package com.battlesbudz.jarvis.v2.capsule

/** Adapted from Mika DoubleTap (Wang Zan, Apache-2.0). */
class DoubleTap(private val timeoutMs: Long) {
    private var firstAt: Long? = null
    fun tap(now: Long): TapResult {
        val first = firstAt
        return if (first != null && now - first <= timeoutMs) {
            firstAt = null
            TapResult.Double
        } else {
            firstAt = now
            TapResult.Pending
        }
    }
    fun settle(now: Long): Boolean {
        val first = firstAt ?: return false
        if (now - first < timeoutMs) return false
        firstAt = null
        return true
    }
    fun reset() { firstAt = null }
}
enum class TapResult { Pending, Double }
