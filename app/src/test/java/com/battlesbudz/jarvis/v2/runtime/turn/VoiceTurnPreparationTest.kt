package com.battlesbudz.jarvis.v2.runtime.turn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTurnPreparationTest {
    @Test fun speculationBacklogAdmissionMatchesPrefillBoundary() {
        assertTrue(speculationAdmissible(true, false, true, 0, 4))
        assertTrue(speculationAdmissible(true, false, true, 200, 4))
        assertFalse(speculationAdmissible(true, false, true, 201, 4))
        assertFalse(speculationAdmissible(true, false, true, 0, 5))
        assertFalse(speculationAdmissible(false, false, true, 0, 0))
        assertFalse(speculationAdmissible(true, true, true, 0, 0))
        assertFalse(speculationAdmissible(true, false, false, 0, 0))
    }

    /**
     * The build-1624 first-turn defect: a call starts with the video
     * toggle OFF (onCallBegan resets it), the user turns it on from the
     * call screen, and the first question must still get a vision-capable
     * engine — capability follows the model, the attach decision follows
     * the live toggle at finalization.
     */
    @Test fun firstCallTurnIsVisionCapableEvenThoughTheCallStartsWithVideoOff() {
        assertTrue(snapshotVisionCapability(
            supportsVision = true, comparisonTrial = false, videoToggleOn = false))
    }

    @Test fun callTurnWithVideoOnIsVisionCapable() {
        assertTrue(snapshotVisionCapability(
            supportsVision = true, comparisonTrial = false, videoToggleOn = true))
    }

    @Test fun textOnlyModelIsNeverVisionCapable() {
        assertFalse(snapshotVisionCapability(
            supportsVision = false, comparisonTrial = false, videoToggleOn = false))
        assertFalse(snapshotVisionCapability(
            supportsVision = false, comparisonTrial = false, videoToggleOn = true))
    }

    @Test fun comparisonTrialsKeepTheToggleSample() {
        assertFalse(snapshotVisionCapability(
            supportsVision = true, comparisonTrial = true, videoToggleOn = false))
        assertTrue(snapshotVisionCapability(
            supportsVision = true, comparisonTrial = true, videoToggleOn = true))
    }

    @Test fun callAdoptsMatchingResidentWithRequiredCapabilities() {
        assertEquals(CallEngineResidency("adopted_resident", "resident_satisfies_requirements", false),
            callEngineResidency(modelMatches = true, audioEnabled = true, audioRequired = true,
                visionEnabled = true, visionRequired = false))
    }

    @Test fun callRebuildsResidentMissingRequiredVisionAndRecordsReason() {
        assertEquals(CallEngineResidency("rebuilt", "vision_capability_missing", true),
            callEngineResidency(modelMatches = true, audioEnabled = true, audioRequired = true,
                visionEnabled = false, visionRequired = true))
    }
}
