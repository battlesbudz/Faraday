package com.battlesbudz.jarvis.v2

import org.junit.Assert.*
import org.junit.Test

class BatteryWhitelistTest {
    @Test
    fun shouldPromptOnlyWhenNotExemptAndNotShown() {
        assertTrue(BatteryWhitelist.shouldPrompt(false, false))
        assertFalse(BatteryWhitelist.shouldPrompt(true, false))
        assertFalse(BatteryWhitelist.shouldPrompt(false, true))
        assertFalse(BatteryWhitelist.shouldPrompt(true, true))
    }
}
