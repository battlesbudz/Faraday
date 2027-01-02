package com.battlesbudz.faraday.pendant.gesture

import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import com.battlesbudz.faraday.pendant.protocol.PendantEvent
import com.battlesbudz.faraday.pendant.protocol.PendantGesture

/** Maps pendant gestures and approval touches onto Faraday actions. */
object PendantGesturePolicy {
    fun actionFor(event: PendantEvent): PendantAction? {
        if (event.kind == OrbitalProtocol.EVENT_TOUCH) {
            return when (event.code) {
                OrbitalProtocol.TOUCH_APPROVE -> PendantAction.APPROVE
                OrbitalProtocol.TOUCH_DECLINE -> PendantAction.DECLINE
                else -> null
            }
        }
        if (event.kind != OrbitalProtocol.EVENT_GESTURE) return null
        return when (PendantGesture.fromCode(event.code)) {
            PendantGesture.LIFT_TO_WAKE -> PendantAction.WAKE
            PendantGesture.TAP_TO_ANSWER -> PendantAction.ANSWER
            PendantGesture.SWIPE_AWAY -> PendantAction.DISMISS
            PendantGesture.SWIPE_UP -> PendantAction.SCROLL_UP
            PendantGesture.SWIPE_DOWN -> PendantAction.SCROLL_DOWN
            PendantGesture.TURN_TO_SCROLL -> PendantAction.SCROLL
            PendantGesture.FLIP_TO_SILENCE -> PendantAction.SILENCE
            PendantGesture.DOUBLE_SHAKE_UNDO -> PendantAction.UNDO
            PendantGesture.GLANCE_CARDS -> PendantAction.GLANCE
            PendantGesture.COVER_TO_SILENCE -> PendantAction.SILENCE
            null -> null
        }
    }
}

enum class PendantAction {
    WAKE, ANSWER, DISMISS, SCROLL_UP, SCROLL_DOWN, SCROLL, SILENCE, UNDO, GLANCE, APPROVE, DECLINE
}
