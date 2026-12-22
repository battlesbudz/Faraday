package com.battlesbudz.jarvis.v2.capsule

import com.battlesbudz.jarvis.v2.actions.ActionRequest
import com.battlesbudz.jarvis.v2.actions.ToolTaskAttempt
import com.battlesbudz.jarvis.v2.actions.ToolTaskGroup
import com.battlesbudz.jarvis.v2.actions.ToolTaskJournal
import com.battlesbudz.jarvis.v2.actions.ToolTaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleFaradayProjectionTest {
    private fun journal(state: ToolTaskState): ToolTaskJournal {
        val group = ToolTaskGroup("group", "conversation", "Open Settings", listOf("attempt"), 100, 100_000)
        val attempt = ToolTaskAttempt("attempt", 2, state, ActionRequest("open_app", mapOf("app" to "Settings")),
            100, 200, result = if (state == ToolTaskState.SUCCEEDED) "Opened Settings" else null, groupId = group.id)
        return ToolTaskJournal(attempts = listOf(attempt), groups = listOf(group))
    }

    @Test fun journalStatesProjectToCapsuleStates() {
        assertEquals(CapsuleRunStatus.Running, CapsuleFaradayProjection.project(journal(ToolTaskState.RUNNING), 500).single().status)
        assertEquals(CapsuleRunStatus.WaitingConfirmation,
            CapsuleFaradayProjection.project(journal(ToolTaskState.WAITING_APPROVAL), 500).single().status)
        assertEquals(CapsuleRunStatus.Held, CapsuleFaradayProjection.project(journal(ToolTaskState.PAUSED), 500).single().status)
        assertEquals(CapsuleRunStatus.Succeeded,
            CapsuleFaradayProjection.project(journal(ToolTaskState.SUCCEEDED), 500).single().status)
    }

    @Test fun steerAndNonCurrentRoutingNeverPretendToSend() {
        assertTrue(CapsuleFaradayProjection.routeInput(CapsuleInputKind.Steer, false, true) is CapsuleFaradayProjection.InputDecision.Busy)
        assertTrue(CapsuleFaradayProjection.routeInput(CapsuleInputKind.Continue, true, false) is CapsuleFaradayProjection.InputDecision.Error)
        assertEquals(CapsuleFaradayProjection.InputDecision.SendCurrent,
            CapsuleFaradayProjection.routeInput(CapsuleInputKind.Continue, false, true))
    }

    @Test fun idleCardNeverShowsStop() {
        val idle = CapsuleCards.of(emptyList(), idle = CapsuleIdleTarget("conversation", "Faraday", current = true))
        assertFalse(checkNotNull(idle).showStop)
        val live = CapsuleCards.of(listOf(CapsuleModel().cardRunOf(CapsuleRun("live", "conversation",
            CapsuleRunStatus.Running, goal = "Working"))))
        assertTrue(checkNotNull(live).showStop)
    }

    @Test fun screenGestureKeepsAttentionCardsAndKeptPageAsExpansionTargets() {
        assertEquals(CapsuleDoubleTapAction.Expand, CapsuleTargetSelection.doubleTap(CapsuleKind.NeedTakeover))
        assertEquals(CapsuleDoubleTapAction.Expand, CapsuleTargetSelection.doubleTap(CapsuleKind.NeedConfirm))
        assertEquals(CapsuleDoubleTapAction.Expand, CapsuleTargetSelection.doubleTap(CapsuleKind.KeptPage))
        assertEquals(CapsuleDoubleTapAction.SendScreen, CapsuleTargetSelection.doubleTap(CapsuleKind.Running))
    }

    @Test fun voiceSendRetainsTheCardInputTarget() {
        val route = CapsuleVoice.route(CapsuleVoiceDrop.Send, CapsuleInputKind.Answer, "Yes, continue")
        assertEquals(CapsuleVoiceOutcome.Submit, route.outcome)
        assertEquals(CapsuleInputKind.Answer, route.input)
        val edit = CapsuleVoice.route(CapsuleVoiceDrop.Edit, CapsuleInputKind.Continue, "Add one detail")
        assertEquals(CapsuleVoiceOutcome.OpenDraft, edit.outcome)
    }
}
