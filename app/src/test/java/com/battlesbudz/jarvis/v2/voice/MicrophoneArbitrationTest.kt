package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneArbitrationTest {
    private fun config(sessionId: Int, uid: Int, packageName: String? = null, audioSource: Int = 1) =
        RecordingConfigSnapshot(sessionId, uid, packageName, audioSource, false)

    @Test fun ownSessionIdIsNotForeignEvenWithForeignUid() {
        assertTrue(MicrophoneArbitration.foreignConfigs(listOf(config(41, 900)), setOf(41), 100).isEmpty())
    }

    @Test fun ownUidIsNotForeignWithUnknownSession() {
        assertTrue(MicrophoneArbitration.foreignConfigs(listOf(config(99, 100)), emptySet(), 100).isEmpty())
    }

    @Test fun unknownUidAndSessionIsForeign() {
        assertEquals(listOf(config(99, -1)), MicrophoneArbitration.foreignConfigs(listOf(config(99, -1)), emptySet(), 100))
    }

    @Test fun foreignConfigsPreserveOrderAndExcludeOwnEntries() {
        val first = config(1, 200)
        val ownSession = config(41, 900)
        val second = config(2, -1)
        val ownUid = config(3, 100)
        assertEquals(listOf(first, second), MicrophoneArbitration.foreignConfigs(
            listOf(first, ownSession, second, ownUid), setOf(41), 100))
    }

    @Test fun describesNoHolder() {
        assertEquals("no other app", MicrophoneArbitration.describeHolder(emptyList()))
    }

    @Test fun describesPackageName() {
        assertTrue(MicrophoneArbitration.describeHolder(listOf(config(1, 200, "com.example.recorder"))).contains("com.example.recorder"))
    }

    @Test fun describesUnknownPackageWithUid() {
        val description = MicrophoneArbitration.describeHolder(listOf(config(1, 200)))
        assertTrue(description.startsWith("an app Android does not identify"))
        assertTrue(description.contains("uid=200"))
    }

    @Test fun prefixesMultipleRecordings() {
        assertTrue(MicrophoneArbitration.describeHolder(listOf(config(1, 200), config(2, 201))).startsWith("2 recordings: "))
    }
}
