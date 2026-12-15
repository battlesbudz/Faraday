package com.battlesbudz.jarvis.v2.voice.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerGatePolicyTest {
    @Test fun enrollmentOffPreservesBehavior() {
        val d = SpeakerGatePolicy.decide(false, null, 0)
        assertEquals(SpeakerState.NOT_ENROLLED, d.state); assertTrue(d.admitted); assertTrue(d.actionEligible)
    }
    @Test fun thresholdsAndUnverifiable() {
        assertEquals(SpeakerState.MATCH, SpeakerGatePolicy.decide(true, .65f, 900).state)
        val chatBoundary = SpeakerGatePolicy.decide(true, .40f, 900)
        assertTrue(chatBoundary.admitted)
        assertFalse(chatBoundary.actionEligible)
        // Build 2328 first-turn near miss: 0.431 must admit, not silently drop.
        assertTrue(SpeakerGatePolicy.decide(true, .431f, 900).admitted)
        assertFalse(SpeakerGatePolicy.decide(true, .399f, 900).admitted)
        assertTrue(SpeakerGatePolicy.decide(true, .60f, 900).actionEligible)
        assertFalse(SpeakerGatePolicy.decide(true, .599f, 900).actionEligible)
        val mid = SpeakerGatePolicy.decide(true, .55f, 900); assertTrue(mid.admitted); assertFalse(mid.actionEligible)
        val short = SpeakerGatePolicy.decide(true, .8f, 799); assertEquals(SpeakerState.UNVERIFIABLE, short.state)
        assertTrue(short.admitted); assertFalse(short.actionEligible)
    }
}
