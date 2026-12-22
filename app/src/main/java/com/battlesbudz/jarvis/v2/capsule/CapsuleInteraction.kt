// Adapted from Mika capsule presentation constants (Wang Zan, Apache-2.0); Faraday mappings are changed.
package com.battlesbudz.jarvis.v2.capsule

/** Pure Mika-parity presentation and window-focus decisions used by the plain-View host. */
object CapsuleInteraction {
    const val THREAD_PAGE_SIZE = 10
    const val IDLE_FADE_DELAY_MS = 3_000L
    const val FADE_ALPHA = 0.4f

    fun visibleTurns(total: Int, loaded: Int): Int = loaded.coerceIn(0, total)
    fun loadEarlier(total: Int, loaded: Int): Int = (loaded + THREAD_PAGE_SIZE).coerceAtMost(total)
    fun threadStart(total: Int, loaded: Int): Int = total - visibleTurns(total, loaded)

    fun badge(kind: CapsuleKind, count: Int): CapsuleBadge = when {
        count >= 2 -> CapsuleBadge.Count(count, kind.needsYou)
        kind == CapsuleKind.Done -> CapsuleBadge.Mark("✓", 0xff43c47a.toInt())
        kind == CapsuleKind.Failed -> CapsuleBadge.Mark("!", 0xffa9a9b0.toInt())
        kind == CapsuleKind.Cancelled -> CapsuleBadge.Mark("■", 0xffa9a9b0.toInt())
        kind == CapsuleKind.KeptPage -> CapsuleBadge.Live
        else -> CapsuleBadge.None
    }

    fun ring(kind: CapsuleKind): CapsuleRing = when {
        kind.needsYou -> CapsuleRing.NeedsYou
        kind == CapsuleKind.Running -> CapsuleRing.Running
        kind == CapsuleKind.Held -> CapsuleRing.Held
        else -> CapsuleRing.None
    }

    fun alpha(now: Long, touchedAt: Long, kind: CapsuleKind, pill: Boolean, expanded: Boolean): Float =
        if (kind == CapsuleKind.Idle && !pill && !expanded && now - touchedAt >= IDLE_FADE_DELAY_MS) FADE_ALPHA else 1f

    fun windowFocusable(inputOpen: Boolean, cardOpen: Boolean) = inputOpen && cardOpen
}

sealed interface CapsuleBadge {
    data object None : CapsuleBadge
    data object Live : CapsuleBadge
    data class Count(val count: Int, val needsYou: Boolean) : CapsuleBadge
    data class Mark(val text: String, val color: Int) : CapsuleBadge
}

enum class CapsuleRing { None, NeedsYou, Running, Held }
