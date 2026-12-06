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
}
