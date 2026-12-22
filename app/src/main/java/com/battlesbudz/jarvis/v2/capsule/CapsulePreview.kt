package com.battlesbudz.jarvis.v2.capsule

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
