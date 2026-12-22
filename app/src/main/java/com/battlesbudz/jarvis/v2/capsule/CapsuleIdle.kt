package com.battlesbudz.jarvis.v2.capsule

/** Adapted from Mika CapsuleIdle (Wang Zan, Apache-2.0); conversation data stays opaque. */
data class CurrentCapsuleChat(val conversationId: String, val title: String = "")
data class CapsuleIdleTarget(val conversationId: String?, val title: String, val current: Boolean, val fresh: Boolean = false)
object CapsuleIdle {
    fun select(current: CurrentCapsuleChat?, recent: CurrentCapsuleChat?, fresh: Boolean = false): CapsuleIdleTarget = when {
        fresh -> CapsuleIdleTarget(null, "", current = false, fresh = true)
        current != null -> CapsuleIdleTarget(current.conversationId, current.title, current = true)
        recent != null -> CapsuleIdleTarget(recent.conversationId, recent.title, current = false)
        else -> CapsuleIdleTarget(null, "", current = false, fresh = true)
    }
}
