package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlVerbsTest {
    @Test fun validatesLiteralTextAndPlaceholderStrategy() {
        assertTrue(ControlVerbs.validateAskUser(" ", null).isNotEmpty())
        assertTrue(ControlVerbs.validateAskUser("q".repeat(501), null).isNotEmpty())
        assertTrue(ControlVerbs.validateAskUser("question", " ").isNotEmpty())
        assertTrue(ControlVerbs.validateAskUser("question", "o".repeat(501)).isNotEmpty())
        assertTrue(ControlVerbs.validateHandleObstacle(" ", "ask_user").isNotEmpty())
        assertTrue(ControlVerbs.validateHandleObstacle("o".repeat(501), "ask_user").isNotEmpty())
        assertTrue(ControlVerbs.validateHandleObstacle("obstacle", "ask").isNotEmpty())
        assertTrue(ControlVerbs.validateHandleObstacle("obstacle", "{strategy}").isEmpty())
        assertTrue(ControlVerbs.validateEndNotDone("").isNotEmpty())
        assertTrue(ControlVerbs.validateEndNotDone("r".repeat(501)).isNotEmpty())
    }

    @Test fun buildsMessagesForAllControlOutcomes() {
        assertEquals("Needs Battles: What next?\nOptions: Retry or stop", ControlVerbs.askUserMessage("What next?", "Retry or stop"))
        assertEquals("Needs Battles: What next?", ControlVerbs.askUserMessage("What next?", " "))
        assertEquals("Obstacle: Screen is blocked. Needs Battles to decide how to handle it.", ControlVerbs.handleObstacleMessage("Screen is blocked", "ask_user"))
        assertEquals("Obstacle: Screen is blocked. Handed to Battles to handle.", ControlVerbs.handleObstacleMessage("Screen is blocked", "hand_to_user"))
        assertEquals("Obstacle: Screen is blocked. Ended not done.", ControlVerbs.handleObstacleMessage("Screen is blocked", "end_not_done"))
        assertEquals("Ended not done: Could not finish", ControlVerbs.endNotDoneMessage("Could not finish"))
    }
}
