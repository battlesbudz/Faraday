package com.battlesbudz.jarvis.v2.display

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperatedKeepAliveTest {
    @Test fun holdsOnlyAfterSuccessfulLaunchedRecipe() {
        assertTrue(OperatedKeepAliveDecision.shouldHold(
            successfulOutcome = true, spilled = false, stopped = false, launchSucceeded = true))
    }

    @Test fun closesForEveryNonSuccessfulTerminalCondition() {
        val terminalCases = listOf(
            listOf(false, false, false, true),
            listOf(true, true, false, true),
            listOf(true, false, true, true),
            listOf(true, false, false, false),
        )
        terminalCases.forEach { (success, spill, stopped, launched) ->
            assertFalse(OperatedKeepAliveDecision.shouldHold(success, spill, stopped, launched))
        }
    }
}
