package com.battlesbudz.jarvis.v2.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayMechanicsTest {
    @Test fun policyConstantsMatchDisplayContract() {
        assertEquals(4_000L, DisplayMechanicsPolicy.KEEP_AWAKE_INTERVAL_MS)
        assertEquals(0, DisplayMechanicsPolicy.IME_POLICY_LOCAL)
        assertEquals(1, DisplayMechanicsPolicy.WINDOWING_MODE_FULLSCREEN)
    }

    @Test fun keepAwakeRequiresAnOwnedNonZeroDisplay() {
        assertTrue(DisplayMechanicsPolicy.shouldKeepAwake(12, listOf(12)))
        assertFalse(DisplayMechanicsPolicy.shouldKeepAwake(0, listOf(0)))
        assertFalse(DisplayMechanicsPolicy.shouldKeepAwake(12, listOf(13)))
    }

    @Test fun orientationLabelsCoverRotationsAndUnknown() {
        assertEquals("portrait", DisplayMechanicsPolicy.orientationLabel(0))
        assertEquals("landscape", DisplayMechanicsPolicy.orientationLabel(1))
        assertEquals("reverse_portrait", DisplayMechanicsPolicy.orientationLabel(2))
        assertEquals("reverse_landscape", DisplayMechanicsPolicy.orientationLabel(3))
        assertEquals("unknown", DisplayMechanicsPolicy.orientationLabel(-1))
    }

    @Test fun frameRouteNamesBothSources() {
        assertEquals("app_imagereader", DisplayMechanicsPolicy.frameRoute(true))
        assertEquals("helper_binder", DisplayMechanicsPolicy.frameRoute(false))
    }

    @Test fun surfaceRouteRequiresPositiveDisplayId() {
        assertTrue(DisplayMechanicsPolicy.surfaceRouteAccepted(1))
        assertFalse(DisplayMechanicsPolicy.surfaceRouteAccepted(0))
        assertFalse(DisplayMechanicsPolicy.surfaceRouteAccepted(-1))
    }
}
