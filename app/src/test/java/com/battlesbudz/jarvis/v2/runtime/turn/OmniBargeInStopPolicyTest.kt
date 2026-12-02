package com.battlesbudz.jarvis.v2.runtime.turn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmniBargeInStopPolicyTest {
    @Test fun onlyAudiblePlaybackCanBeStopped() {
        assertFalse(OmniBargeInStopPolicy.shouldStopPlayback(null))
        assertTrue(OmniBargeInStopPolicy.shouldStopPlayback(1L))
    }
}
