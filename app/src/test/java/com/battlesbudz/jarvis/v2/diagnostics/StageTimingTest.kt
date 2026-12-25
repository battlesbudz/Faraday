package com.battlesbudz.jarvis.v2.diagnostics

import org.junit.Assert.*
import org.junit.Test

class StageTimingTest {
    @Test fun orderDurationsSumToFeltWaitAndApprovalIsSeparate() {
        val timing = StageTiming({ 0L }, "test")
        timing.markAt(StageTiming.Stage.SPEECH_ENDED, 10)
        timing.markAt(StageTiming.Stage.RECIPE_CHOSEN, 20)
        timing.markAt(StageTiming.Stage.APPROVAL_SHOWN, 25)
        timing.markAt(StageTiming.Stage.APPROVAL_ANSWERED, 75)
        timing.markAt(StageTiming.Stage.DONE_VERIFIED, 100)
        assertEquals(50L, timing.approvalWaitMs())
        assertEquals(30L, timing.executionMs())
        assertEquals(90L, timing.breakdown().sumOf { it.second })
        assertEquals(90L, timing.feltWaitMs())
    }

    @Test fun missingStagesStayAbsentAndDurationsStayNull() {
        val timing = StageTiming({ 8L }, "test")
        timing.mark(StageTiming.Stage.RECIPE_CHOSEN)
        assertNull(timing.duration(StageTiming.Stage.APPROVAL_SHOWN, StageTiming.Stage.APPROVAL_ANSWERED))
        assertNull(timing.executionMs())
        assertTrue(timing.render().contains("approval_shown=absent"))
        assertTrue(timing.render().contains("approval_wait_ms=absent"))
    }

    @Test fun firstMarkWins() {
        val timing = StageTiming({ 0L }, "test")
        timing.markAt(StageTiming.Stage.RECIPE_CHOSEN, 4)
        timing.markAt(StageTiming.Stage.RECIPE_CHOSEN, 9)
        assertEquals(4L, timing.at(StageTiming.Stage.RECIPE_CHOSEN))
    }

    @Test fun unansweredApprovalHasAbsentExecutionAndRenderIncludesBreakdown() {
        val timing = StageTiming({ 0L }, "test")
        timing.markAt(StageTiming.Stage.RECIPE_CHOSEN, 10)
        timing.markAt(StageTiming.Stage.APPROVAL_SHOWN, 20)
        timing.markAt(StageTiming.Stage.DONE_VERIFIED, 100)
        assertNull(timing.executionMs())
        assertTrue(timing.render().contains("recipe_chosen_to_approval_shown_ms=10"))
        assertTrue(timing.render().contains("approval_shown_to_done_verified_ms=80"))
    }
}
