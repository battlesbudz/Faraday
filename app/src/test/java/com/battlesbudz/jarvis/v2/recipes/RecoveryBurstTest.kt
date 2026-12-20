package com.battlesbudz.jarvis.v2.recipes

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryBurstTest {
    @Test fun shouldBurstChecksOptInAndCooldown() {
        assertFalse(shouldBurst(false, 100_000, null))
        assertTrue(shouldBurst(true, 100_000, null))
        assertFalse(shouldBurst(true, 100_000, 40_001))
        assertTrue(shouldBurst(true, 100_001, 40_001))
        assertFalse(shouldBurst(true, 100_000, 100_001))
        assertTrue(shouldBurst(true, 10_000, 9_000, cooldownMs = 500))
        assertFalse(shouldBurst(true, 10_000, 9_000, cooldownMs = 1_001))
    }

    @Test fun photoNamesAreStrictlyValidated() {
        assertTrue(isValidPhotoName("burst-0-1.jpg"))
        assertTrue(isValidPhotoName("burst-1734567890123-3.jpg"))
        assertFalse(isValidPhotoName("../burst-1-1.jpg"))
        assertFalse(isValidPhotoName("burst-1-1.jpg/other"))
        assertFalse(isValidPhotoName("burst-1-4.jpg"))
        assertFalse(isValidPhotoName("burst-1-1.jpeg"))
        assertFalse(isValidPhotoName("burst-1-01.jpg"))
        assertFalse(isValidPhotoName("burst--1.jpg"))
    }

    @Test fun directoryNameUsesBurstEpoch() {
        assertEquals("burst-1734567890123", burstDirName(1_734_567_890_123L))
    }

    @Test fun metadataIncludesTriggerPhotosAndNullableLocation() {
        val json = JSONObject(metadataJson("wrong_credential", 123L, listOf("burst-123-1.jpg")))
        assertEquals("wrong_credential", json.getString("trigger"))
        assertEquals(123L, json.getLong("epoch_ms"))
        assertEquals("burst-123-1.jpg", json.getJSONArray("photos").getString(0))
        assertTrue(json.isNull("lat"))
        assertTrue(json.isNull("lon"))
        assertTrue(json.isNull("accuracy_m"))
    }
}
