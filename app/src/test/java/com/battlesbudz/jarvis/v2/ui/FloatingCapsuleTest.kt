package com.battlesbudz.jarvis.v2.ui

import org.junit.Assert.*
import org.junit.Test

class FloatingCapsuleTest {
    @Test fun shouldShowRequiresSettingAndPermission() {
        assertFalse(FloatingCapsuleSettings.shouldShow(false, false))
        assertFalse(FloatingCapsuleSettings.shouldShow(false, true))
        assertFalse(FloatingCapsuleSettings.shouldShow(true, false))
        assertTrue(FloatingCapsuleSettings.shouldShow(true, true))
    }

    @Test fun statusLabelUsesReadyForNullOrBlankStatus() {
        assertEquals("Faraday · Ready", FloatingCapsuleSettings.statusLabel(null))
        assertEquals("Faraday · Ready", FloatingCapsuleSettings.statusLabel("   "))
    }

    @Test fun statusLabelTrimsAndAddsStatus() {
        assertEquals("Faraday · Listening", FloatingCapsuleSettings.statusLabel("Listening"))
        assertEquals("Faraday · Working", FloatingCapsuleSettings.statusLabel("  Working  "))
    }

    @Test fun statusLabelCapsStatusTextAtThirtyTwoCharacters() {
        assertEquals("Faraday · 12345678901234567890123456789012", FloatingCapsuleSettings.statusLabel("123456789012345678901234567890123456"))
    }
}
