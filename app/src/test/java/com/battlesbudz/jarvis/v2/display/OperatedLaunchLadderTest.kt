package com.battlesbudz.jarvis.v2.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperatedLaunchLadderTest {
    @Test fun hasDeterministicRungOrder() {
        assertEquals(listOf("explicit_component", "shell_am_display", "launch_then_move", "freeform_bounds", "display_flag_variant", "alternate_exported_activity"),
            OperatedLaunchLadder.sequence.map { it.wireName })
    }

    @Test fun successStopsTheLadder() {
        val attempts = listOf(
            OperatedLaunchAttempt(OperatedLaunchRung.EXPLICIT, "foreground_not_confirmed", false),
            OperatedLaunchAttempt(OperatedLaunchRung.SHELL_DISPLAY, "foreground_confirmed", true),
        )
        assertFalse(OperatedLaunchLadder.shouldContinue(attempts.last()))
        assertFalse(OperatedLaunchLadder.exhausted(attempts))
    }

    @Test fun exhaustionProducesPlainRefusalAndEvidenceLine() {
        val attempts = OperatedLaunchLadder.sequence.map {
            OperatedLaunchAttempt(it, "foreground_not_confirmed", false)
        }
        assertTrue(OperatedLaunchLadder.exhausted(attempts))
        assertEquals("All operated-display launch methods were exhausted without foreground confirmation.", OperatedLaunchLadder.refusal(attempts))
        assertEquals("launch_ladder rung=explicit_component outcome=foreground_not_confirmed",
            OperatedLaunchLadder.evidence(attempts.first()))
    }

    @Test fun verifyWindowsGiveColdStartMoreTimeAndLaterRungsFiveSeconds() {
        assertEquals(8_000L, OperatedLaunchLadder.verifyWindowMs(OperatedLaunchRung.EXPLICIT))
        OperatedLaunchLadder.sequence.drop(1).forEach {
            assertEquals(5_000L, OperatedLaunchLadder.verifyWindowMs(it))
        }
    }

    @Test fun verifyClassificationSeparatesConfirmationBounceAndLoading() {
        assertEquals(OperatedLaunchLadder.VerifyOutcome.CONFIRMED,
            OperatedLaunchLadder.classifyVerify("com.example.app", "com.example.app", "com.android.launcher", false, 0))
        assertEquals(OperatedLaunchLadder.VerifyOutcome.BOUNCED_TO_MAIN,
            OperatedLaunchLadder.classifyVerify("com.example.app", "com.android.launcher", "com.example.app", true, 1_000))
        assertEquals(OperatedLaunchLadder.VerifyOutcome.STILL_LOADING_TIMEOUT,
            OperatedLaunchLadder.classifyVerify("com.example.app", null, "com.android.launcher", true, 0))
        assertEquals(OperatedLaunchLadder.VerifyOutcome.NEVER_APPEARED,
            OperatedLaunchLadder.classifyVerify("com.example.app", "com.android.settings", "com.android.launcher", false, 0))
    }

    @Test fun staleDisplayRequiresEveryLivenessSignalToBeAbsent() {
        assertTrue(OperatedLaunchLadder.shouldRecreateStaleDisplay(false, false, false))
        assertFalse(OperatedLaunchLadder.shouldRecreateStaleDisplay(true, false, false))
        assertFalse(OperatedLaunchLadder.shouldRecreateStaleDisplay(false, true, false))
        assertFalse(OperatedLaunchLadder.shouldRecreateStaleDisplay(false, false, true))
    }
}
