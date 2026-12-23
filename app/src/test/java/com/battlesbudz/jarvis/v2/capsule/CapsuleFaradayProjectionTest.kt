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
    @Test fun operatedPauseAndHandOverProjectToHeldAndHandedOver() {
        val base = com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State("send", "Messages", 3, null, 100L, false)
        val held = CapsuleFaradayProjection.operated(base.copy(paused = true), "thread")
        assertEquals(CapsuleRunStatus.Held, held.status)
        val handed = CapsuleFaradayProjection.operated(base.copy(paused = true, handedOver = true), "thread")
        assertEquals(CapsuleRunStatus.WaitingTakeover, handed.status)
        assertEquals(TakeoverStage.HandedOver, handed.stage)
    }
    @Test fun producerWaitsProjectQueuePromptOptionsAndReplaceMatchingJournalRun() {
        val first = TakeoverWait("t1", "same", "conv", TakeoverReason.Payment, "Review this step", stage = TakeoverStage.Waiting, createdAtMs = 1, waitKey = 7)
        val second = TakeoverWait("t2", "later", "conv", TakeoverReason.Physical, "Check this step", createdAtMs = 2, waitKey = 8)
        val question = QuestionWait("q", "ask", "conv", "Which option?", listOf("A", "B"), 3)
        val merged = CapsuleFaradayProjection.withProducers(
            listOf(CapsuleRun("same", "conv", CapsuleRunStatus.Running), CapsuleRun("other", "conv", CapsuleRunStatus.Running)),
            CapsuleProducerSnapshot(listOf(first, second), listOf(question)))
        assertEquals(4, merged.size)
        val waiting = merged.first { it.key == "same" }
        assertEquals(CapsuleRunStatus.WaitingTakeover, waiting.status)
        assertEquals(0, waiting.queueAhead); assertEquals(1, waiting.queueBehind)
        val input = merged.single { it.key == "ask" }
        assertEquals("Which option?", input.prompt); assertEquals(listOf("A", "B"), input.options)
    }
    @Test fun onlyFrontWaitingTakeoverCanBeTakenOver() {
        val front = TakeoverWait("front", "run-front", "conv", TakeoverReason.Payment, "Approve payment",
            createdAtMs = 1, waitKey = 1)
        val next = TakeoverWait("next", "run-next", "conv", TakeoverReason.Physical, "Check screen",
            createdAtMs = 2, waitKey = 2)
        val snapshot = CapsuleProducerSnapshot(takeovers = listOf(front, next))
        assertTrue(CapsuleFaradayProjection.canTakeOver(front, snapshot))
        assertFalse(CapsuleFaradayProjection.canTakeOver(next, snapshot))
        assertFalse(CapsuleFaradayProjection.canTakeOver(front.copy(stage = TakeoverStage.HandedOver), snapshot))
        assertFalse(CapsuleFaradayProjection.canTakeOver(front, CapsuleProducerSnapshot()))
    }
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
        assertEquals(CapsuleFaradayProjection.InputDecision.Steer, CapsuleFaradayProjection.routeInput(CapsuleInputKind.Steer, true, true))
        assertEquals(CapsuleFaradayProjection.InputDecision.SendTargeted, CapsuleFaradayProjection.routeInput(CapsuleInputKind.Continue, true, false))
        assertEquals(CapsuleFaradayProjection.InputDecision.SendCurrent,
            CapsuleFaradayProjection.routeInput(CapsuleInputKind.Continue, false, true))
        assertEquals(CapsuleFaradayProjection.InputDecision.SendTargeted,
            CapsuleFaradayProjection.routeInput(CapsuleInputKind.Continue, false, false))
        assertEquals(CapsuleFaradayProjection.InputDecision.SendTargeted,
            CapsuleFaradayProjection.routeInput(CapsuleInputKind.Start, true, true))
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
        assertEquals(CapsuleDoubleTapAction.Expand, CapsuleTargetSelection.doubleTap(CapsuleKind.HandedOver))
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

    @Test fun voiceHoldAndDropRoutingMatchesMikaThresholds() {
        assertFalse(CapsuleVoice.shouldStart(399))
        assertTrue(CapsuleVoice.shouldStart(400))
        assertFalse(CapsuleVoice.shouldFinish(499))
        assertTrue(CapsuleVoice.shouldFinish(500))
        assertEquals(60_000L, CapsuleVoice.clampDuration(70_000))
        val cancel = CapsuleRect(0f, 0f, 40f, 40f)
        val edit = CapsuleRect(60f, 0f, 100f, 40f)
        assertEquals(CapsuleVoiceDrop.Cancel, CapsuleVoice.drop(-14f, 20f, cancel, edit))
        assertEquals(CapsuleVoiceDrop.Edit, CapsuleVoice.drop(114f, 20f, cancel, edit))
        assertEquals(1_500L, CapsuleVoice.route(CapsuleVoiceDrop.Send, CapsuleInputKind.Start, "hello").noteDurationMs)
    }
}
