package com.battlesbudz.jarvis.v2.capsule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleLogicTest {
    @Test fun keptPageCardRetainsSourceAndActiveRunWins() {
        val kept = KeptPage("source-conversation", "preview", "p1", "run", "Find a place",
            "stay.example", "https://stay.example", "Stay options", 1_000, 7_201_000, 6_000_000)
        val card = CapsuleCards.of(emptyList(), kept = kept)!!
        assertEquals(CapsuleCardKind.Kept, card.kind)
        assertEquals("source-conversation", card.conversationId)
        assertEquals("Stay options", card.title)
        assertTrue(card.body.contains("stay.example"))
        assertTrue(card.body.contains("Find a place"))
        assertNull(card.input)
        val active = CapsuleRun("active", "other", CapsuleRunStatus.Running, goal = "Working")
        assertEquals(CapsuleCardKind.Chat, CapsuleCards.of(listOf(CardRun(active, CapsuleKind.Running, "Working")), kept = kept)?.kind)
    }

    @Test fun keptRemainingDurationRoundsUpAndUsesHourMinuteFormat() {
        assertEquals("1m", KeptPageCopy.duration(1))
        assertEquals("1m", KeptPageCopy.duration(60_000))
        assertEquals("1h", KeptPageCopy.duration(3_600_000))
        assertEquals("1h 1m", KeptPageCopy.duration(3_600_001))
    }

    @Test fun keptPageSuppliesPillOnlyWhenNoRunHasPriority() {
        val kept = KeptPage("source", host = "example.com", closesAtMs = 10_000, remainingMs = 9_000)
        val model = CapsuleModel()
        val keptView = model.update(CapsuleInputs(emptyList(), kept = kept), 1_000) as CapsuleView.Shown
        assertEquals(CapsuleKind.KeptPage, keptView.kind)
        val active = run("active", CapsuleRunStatus.Running)
        val activeView = model.update(CapsuleInputs(listOf(active), kept = kept), 1_001) as CapsuleView.Shown
        assertEquals(CapsuleKind.Running, activeView.kind)
    }

    private fun run(key: String, status: CapsuleRunStatus, conversation: String = key, stage: TakeoverStage = TakeoverStage.None,
        onScreen: Boolean = false, queueAhead: Int = -1, queueBehind: Int = 0) = CapsuleRun(key, conversation, status,
        stage = stage, onScreen = onScreen, queueAhead = queueAhead, queueBehind = queueBehind)
    private fun inputs(vararg runs: CapsuleRun, mode: CapsuleMode = CapsuleMode.Always) = CapsuleInputs(runs.toList(), mode)

    @Test fun priorityAndCountsChooseOneThing() {
        val m = CapsuleModel()
        val view = m.update(inputs(run("r", CapsuleRunStatus.Running), run("q", CapsuleRunStatus.WaitingInput)), 10) as CapsuleView.Shown
        assertEquals(CapsuleKind.NeedAnswer, view.kind)
        assertEquals(2, view.count)
        assertEquals(1, view.needCount)
        assertTrue(view.text.contains("1 need you"))
    }

    @Test fun handedOverBeatsAllNeedsAndRunning() {
        val m = CapsuleModel()
        val view = m.update(inputs(run("r", CapsuleRunStatus.Running),
            run("n", CapsuleRunStatus.WaitingInput), run("h", CapsuleRunStatus.WaitingTakeover, stage = TakeoverStage.HandedOver)), 1) as CapsuleView.Shown
        assertEquals(CapsuleKind.HandedOver, view.kind)
        assertEquals("h", view.runKey)
    }

    @Test fun activePriorityLadderIsStable() {
        val ordered = listOf(
            run("handover", CapsuleRunStatus.WaitingTakeover, stage = TakeoverStage.HandedOver),
            run("takeover", CapsuleRunStatus.WaitingTakeover, stage = TakeoverStage.Waiting),
            run("confirm", CapsuleRunStatus.WaitingConfirmation),
            run("answer", CapsuleRunStatus.WaitingInput),
            run("step", CapsuleRunStatus.Held).copy(held = CapsuleHeldReason("do this", needsYou = true)),
            run("held", CapsuleRunStatus.Held),
            run("running", CapsuleRunStatus.Running),
        )
        ordered.zipWithNext().forEach { (higher, lower) ->
            val view = CapsuleModel().update(inputs(lower, higher), 5) as CapsuleView.Shown
            assertEquals(higher.key, view.runKey)
        }
    }

    @Test fun takeoverQueuePositionBreaksPriorityTies() {
        val m = CapsuleModel()
        val view = m.update(inputs(run("late", CapsuleRunStatus.WaitingTakeover, stage = TakeoverStage.Waiting, queueAhead = 2),
            run("early", CapsuleRunStatus.WaitingTakeover, stage = TakeoverStage.Waiting, queueAhead = 0)), 1) as CapsuleView.Shown
        assertEquals("early", view.runKey)
    }

    @Test fun waitingMarkSeenInCardAndNewStageReexpands() {
        val m = CapsuleModel()
        val waiting = run("a", CapsuleRunStatus.WaitingInput)
        assertTrue((m.update(inputs(waiting), 1) as CapsuleView.Shown).pill)
        m.update(CapsuleInputs(listOf(waiting), cardOpen = true), 2)
        assertFalse((m.update(inputs(waiting), 3) as CapsuleView.Shown).pill)
        val changed = waiting.copy(status = CapsuleRunStatus.WaitingConfirmation)
        assertTrue((m.update(inputs(changed), 4) as CapsuleView.Shown).pill)
    }

    @Test fun resultPillExpiresThenLingersAndCardOpenPausesClock() {
        val m = CapsuleModel(); val done = run("a", CapsuleRunStatus.Succeeded)
        assertTrue((m.update(inputs(done), 100) as CapsuleView.Shown).pill)
        assertFalse((m.update(inputs(done), 4_100) as CapsuleView.Shown).pill)
        m.update(CapsuleInputs(listOf(done), cardOpen = true), 8_000)
        assertTrue(m.update(CapsuleInputs(listOf(done), cardOpen = true), 15_000) is CapsuleView.Shown)
        assertTrue(m.update(inputs(done), 18_000) is CapsuleView.Shown)
        assertEquals(CapsuleKind.Idle, (m.update(inputs(done), 28_000) as CapsuleView.Shown).kind)
    }

    @Test fun endedRunIsRetainedWhenItDisappearsFromInputAndCanBeForgotten() {
        val m = CapsuleModel(); val done = run("a", CapsuleRunStatus.Succeeded, conversation = "c")
        m.update(inputs(done), 10)
        assertEquals(CapsuleKind.Done, (m.update(inputs(mode = CapsuleMode.DuringTasks), 11) as CapsuleView.Shown).kind)
        m.forget("c")
        assertEquals(CapsuleView.Hidden, m.update(inputs(mode = CapsuleMode.DuringTasks), 12))
    }

    @Test fun sentenceThrottleDoesNotDelayIdentityChange() {
        val m = CapsuleModel(); val r = run("a", CapsuleRunStatus.Running).copy(narration = "one")
        assertEquals("one", (m.update(inputs(r), 0) as CapsuleView.Shown).text)
        val later = (m.update(inputs(r.copy(narration = "two")), 500) as CapsuleView.Shown)
        assertEquals("one", later.text); assertEquals(1_500L, m.nextChangeAt)
        assertEquals("two", (m.update(inputs(r.copy(narration = "two")), 1_500) as CapsuleView.Shown).text)
        assertEquals(CapsuleKind.NeedAnswer, (m.update(inputs(run("q", CapsuleRunStatus.WaitingInput)), 1_600) as CapsuleView.Shown).kind)
    }

    @Test fun visibilityAndDefaultMode() {
        assertEquals(CapsuleMode.Always, CapsuleMode.DEFAULT)
        val m = CapsuleModel()
        assertEquals(CapsuleView.Hidden, m.update(inputs(mode = CapsuleMode.Off), 1))
        assertEquals(CapsuleView.Hidden, m.update(CapsuleInputs(emptyList(), faradayInForeground = true), 2))
        assertEquals(CapsuleView.Hidden, m.update(CapsuleInputs(emptyList(), screenInteractive = false), 3))
        assertEquals(CapsuleView.Hidden, m.update(CapsuleInputs(emptyList(), serviceAvailable = false), 4))
        assertEquals(CapsuleKind.Idle, (m.update(CapsuleInputs(emptyList()), 5) as CapsuleView.Shown).kind)
        assertEquals(CapsuleView.Hidden, m.update(CapsuleInputs(emptyList(), mode = CapsuleMode.DuringTasks), 6))
    }

    @Test fun idleFadeAndUrgentContentStayVisible() {
        val fade = CapsuleFade(); fade.touch(100)
        val idle = CapsuleView.Shown(CapsuleKind.Idle, "")
        assertEquals(1f, fade.alpha(3_099, idle, false))
        assertEquals(0.4f, fade.alpha(3_100, idle, false))
        assertEquals(1f, fade.alpha(10_000, idle.copy(pill = true), false))
        assertEquals(1f, fade.alpha(10_000, idle, true))
    }

    @Test fun cardSelectionPrefersFollowAndTaskOnlyForLiveOnScreenRun() {
        val m = CapsuleModel(); m.update(inputs(run("a", CapsuleRunStatus.Running), run("b", CapsuleRunStatus.WaitingInput)), 10)
        val cards = m.cardRuns()
        assertEquals("b", CapsuleCards.of(cards, "b")?.run?.run?.key)
        val task = CapsuleCards.fromRun(m.cardRunOf(run("screen", CapsuleRunStatus.Running, onScreen = true)))
        assertEquals(CapsuleCardKind.Task, task.kind); assertEquals(CapsuleContentKind.Working, task.content)
        assertEquals("screen", task.stopKey)
        assertEquals(CapsuleCardKind.Chat, CapsuleCards.fromRun(m.cardRunOf(run("done", CapsuleRunStatus.Succeeded, onScreen = true))).kind)
    }

    @Test fun cardInputsAndNoInputStatesIncludingIdleStopRegression() {
        val m = CapsuleModel()
        fun card(status: CapsuleRunStatus, stage: TakeoverStage = TakeoverStage.None) =
            CapsuleCards.fromRun(m.cardRunOf(run("key", status, stage = stage)))
        assertEquals(CapsuleInputKind.Steer, card(CapsuleRunStatus.Running).input)
        assertEquals(CapsuleInputKind.Answer, card(CapsuleRunStatus.WaitingInput).input)
        assertEquals(CapsuleInputKind.Continue, card(CapsuleRunStatus.Succeeded).input)
        assertNull(card(CapsuleRunStatus.WaitingConfirmation).input)
        assertNull(card(CapsuleRunStatus.WaitingTakeover, TakeoverStage.Waiting).input)
        assertNull(card(CapsuleRunStatus.WaitingConfirmation).stopKey)
        assertNull(CapsuleCards.of(emptyList(), idle = CapsuleIdleTarget(null, "", false, true))?.stopKey)
        assertNull(CapsuleCards.of(emptyList(), kept = KeptPage("c"))?.input)
    }

    @Test fun stepListIsCapped() {
        val m = CapsuleModel(); val run = run("a", CapsuleRunStatus.Running).copy(steps = (1..60).map(Int::toString))
        val steps = CapsuleCards.fromRun(m.cardRunOf(run)).steps
        assertEquals(50, steps.size); assertEquals("11", steps.first()); assertEquals("60", steps.last())
    }

    @Test fun dockClampsAndComputesCardGeometry() {
        val left = CapsuleDock.clampCapsule(-10f, 50f, 400f, 800f, 40f, 40f)
        assertEquals(0f, left.x, 0f); assertEquals(CapsuleDockSide.Left, left.side)
        val right = CapsuleDock.clampCapsule(900f, 900f, 400f, 800f, 40f, 40f)
        assertEquals(360f, right.x, 0f); assertEquals(760f, right.y, 0f); assertEquals(1f, right.heightFraction, 0f)
        assertEquals(464, CapsuleDock.maxCardHeight(800, 700, 8))
        assertEquals(180, CapsuleDock.cardTop(0.5f, 0, 400, 40))
    }

    @Test fun doubleTapWindowSettlesOnceAndBoundaryIsInclusive() {
        val tap = DoubleTap(300)
        assertEquals(TapResult.Pending, tap.tap(100)); assertFalse(tap.settle(399)); assertTrue(tap.settle(400))
        assertFalse(tap.settle(500))
        tap.tap(1_000); assertEquals(TapResult.Double, tap.tap(1_300)); assertFalse(tap.settle(1_400))
    }

    @Test fun previewGateDedupesAndRateLimitsWithNullReset() {
        val gate = CapsulePreviewGate<Int>(100) { a, b -> a == b }
        assertEquals(1, gate.offer(1, 0)); assertNull(gate.offer(1, 100)); assertNull(gate.offer(2, 50))
        assertEquals(2, gate.poll(100)); assertNull(gate.offer(null, 101)); assertEquals(2, gate.offer(2, 102))
    }

    @Test fun threadPagingPreviewBadgeFadeAndImeStateMatchAudit() {
        assertEquals(10, CapsuleInteraction.loadEarlier(30, 0))
        assertEquals(20, CapsuleInteraction.loadEarlier(30, 10))
        assertEquals(20, CapsuleInteraction.threadStart(30, 10))
        assertEquals(CapsuleBadge.Count(3, true), CapsuleInteraction.badge(CapsuleKind.NeedConfirm, 3))
        assertEquals(CapsuleBadge.Mark("✓", 0xff43c47a.toInt()), CapsuleInteraction.badge(CapsuleKind.Done, 1))
        assertEquals(CapsuleBadge.Live, CapsuleInteraction.badge(CapsuleKind.KeptPage, 1))
        assertEquals(CapsuleRing.Running, CapsuleInteraction.ring(CapsuleKind.Running))
        assertEquals(0.4f, CapsuleInteraction.alpha(3_000, 0, CapsuleKind.Idle, false, false))
        assertEquals(1f, CapsuleInteraction.alpha(9_000, 0, CapsuleKind.Idle, true, false))
        assertFalse(CapsuleInteraction.windowFocusable(false, true))
        assertTrue(CapsuleInteraction.windowFocusable(true, true))
        assertFalse(CapsuleInteraction.windowFocusable(true, false))
    }

    @Test fun voiceDropCancelEditAndSubmitRouting() {
        val cancel = CapsuleRect(0f, 0f, 20f, 20f); val edit = CapsuleRect(40f, 0f, 60f, 20f)
        assertEquals(CapsuleVoiceDrop.Cancel, CapsuleVoice.drop(20f, 10f, cancel, edit))
        assertEquals(CapsuleVoiceDrop.Edit, CapsuleVoice.drop(39f, 10f, cancel, edit))
        val sent = CapsuleVoice.route(CapsuleVoiceDrop.Send, CapsuleInputKind.Answer, "hello there")
        assertEquals(CapsuleVoiceOutcome.Submit, sent.outcome); assertEquals(CapsuleInputKind.Answer, sent.input)
        assertEquals("Sent: hello there", CapsuleVoice.sent("hello   there"))
        assertEquals("Guide the task", CapsuleVoice.title(CapsuleInputKind.Steer, "the task"))
        assertEquals(CapsuleVoiceOutcome.OpenDraft, CapsuleVoice.route(CapsuleVoiceDrop.Send, null, "hello").outcome)
        assertEquals(CapsuleVoiceOutcome.Discard, CapsuleVoice.route(CapsuleVoiceDrop.Cancel, CapsuleInputKind.Steer, "x").outcome)
        assertEquals(CapsuleVoiceOutcome.NoMatch, CapsuleVoice.route(CapsuleVoiceDrop.Send, null, null).outcome)
        assertEquals(CapsuleVoiceOutcome.OpenFaraday, CapsuleVoice.route(CapsuleVoiceDrop.Send, null, null, VoiceProblem.Unavailable).outcome)
    }

    @Test fun idleSelectionUsesCurrentThenRecentThenFresh() {
        assertEquals("current", CapsuleIdle.select(CurrentCapsuleChat("current", "Now"), CurrentCapsuleChat("recent")).conversationId)
        assertEquals("recent", CapsuleIdle.select(null, CurrentCapsuleChat("recent")).conversationId)
        val fresh = CapsuleIdle.select(null, null)
        assertTrue(fresh.fresh); assertNull(fresh.conversationId)
        assertTrue(CapsuleIdle.select(CurrentCapsuleChat("current"), CurrentCapsuleChat("recent"), fresh = true).fresh)
    }

    @Test fun currentIdleConversationWinsOverAnotherConversationsEndedResult() {
        val m = CapsuleModel(); val ended = run("old", CapsuleRunStatus.Succeeded, conversation = "old-chat")
        val card = CapsuleCards.of(listOf(m.cardRunOf(ended)),
            idle = CapsuleIdleTarget("current-chat", "Current", current = true))
        assertEquals(CapsuleCardKind.Idle, card?.kind)
        assertEquals(CapsuleInputKind.Start, card?.input)
    }
}
