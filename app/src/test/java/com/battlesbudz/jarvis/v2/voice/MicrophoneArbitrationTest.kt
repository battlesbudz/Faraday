package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneArbitrationTest {
    private fun config(sessionId: Int, audioSource: Int = 1) =
        RecordingConfigSnapshot(sessionId, audioSource, false)

    @Test fun ownSessionIdIsNotForeign() {
        assertTrue(MicrophoneArbitration.foreignConfigs(listOf(config(41)), setOf(41)).isEmpty())
    }

    @Test fun unknownSessionIsForeign() {
        assertEquals(listOf(config(99)), MicrophoneArbitration.foreignConfigs(listOf(config(99)), emptySet()))
    }

    @Test fun foreignConfigsPreserveOrderAndExcludeOwnEntries() {
        val first = config(1)
        val ownSession = config(41)
        val second = config(2)
        assertEquals(listOf(first, second), MicrophoneArbitration.foreignConfigs(
            listOf(first, ownSession, second), setOf(41)))
    }

    @Test fun describesNoHolder() {
        assertEquals("no other app", MicrophoneArbitration.describeHolder(emptyList()))
    }

    @Test fun describesUnknownHolderWithSourceAndSession() {
        val description = MicrophoneArbitration.describeHolder(listOf(config(7, 6)))
        assertTrue(description.startsWith("an app Android does not identify"))
        assertTrue(description.contains("source=6"))
        assertTrue(description.contains("session=7"))
    }

    @Test fun prefixesMultipleRecordings() {
        assertTrue(MicrophoneArbitration.describeHolder(listOf(config(1), config(2))).startsWith("2 recordings: "))
    }

    @Test fun unknownMicHolderAllowsAttemptAndSilencedProofFails() {
        val mic = config(99, 1)
        assertEquals(MicrophoneStartDecision.ATTEMPT,
            MicrophoneArbitration.callStartDecision(listOf(mic), false, false, false))
        assertEquals(MicrophoneStartDecision.FAIL_SILENCED,
            MicrophoneArbitration.callStartDecision(listOf(mic), false, false, false, ownSilenced = true))
        assertEquals(MicrophoneStartDecision.PROCEED,
            MicrophoneArbitration.callStartDecision(listOf(mic), false, false, false, ownSilenced = false))
    }

    @Test fun priorityReasonsYieldBeforeCapture() {
        val mic = config(99)
        assertEquals(MicrophoneStartDecision.YIELD_COMMUNICATION,
            MicrophoneArbitration.callStartDecision(listOf(mic), true, false, false))
        assertEquals(MicrophoneStartDecision.YIELD_DICTATION,
            MicrophoneArbitration.callStartDecision(listOf(mic), false, true, false))
        assertEquals(MicrophoneStartDecision.YIELD_MUTED,
            MicrophoneArbitration.callStartDecision(listOf(mic), false, false, true))
        assertEquals(MicrophoneStartDecision.YIELD_PRIORITY,
            MicrophoneArbitration.callStartDecision(listOf(mic), false, false, false, priorityHold = true))
    }

    @Test fun holderDescriptionNamesSourceAndFormatWithoutGuessingOwner() {
        val holder = RecordingConfigSnapshot(8, 1, false, deviceType = 15,
            clientSampleRate = 48000, clientChannelCount = 1, clientEncoding = 2)
        val description = MicrophoneArbitration.describeHolder(listOf(holder))
        assertTrue(description.startsWith("an app Android does not identify"))
        assertTrue(description.contains("default-source (MIC)"))
        assertTrue(description.contains("source=1"))
        assertTrue(description.contains("session=8"))
        assertTrue(description.contains("device=15 BUILTIN_MIC"))
        assertTrue(description.contains("48000Hz/1ch"))
        assertTrue(!description.contains("browser", ignoreCase = true))
    }
}
