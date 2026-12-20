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

    @Test fun metadataIncludesFaceCheckOnlyWhenProvided() {
        val summary = summarizeFaceCheck(listOf(PhotoFaceResult("burst-123-1.jpg", 2, 0.8f)), 1)
        val withCheck = JSONObject(metadataJson("wrong_credential", 123L, listOf("burst-123-1.jpg"), faceCheck = summary))
            .getJSONObject("face_check")
        assertEquals("checked", withCheck.getString("status"))
        assertEquals(2, withCheck.getInt("faces_found"))
        assertEquals("burst-123-1.jpg", withCheck.getString("best_photo"))
        val perPhoto = withCheck.getJSONArray("per_photo").getJSONObject(0)
        assertEquals("burst-123-1.jpg", perPhoto.getString("name"))
        assertEquals(2, perPhoto.getInt("faces"))
        assertEquals(0.8, perPhoto.getDouble("max_confidence"), 0.0001)
        assertFalse(JSONObject(metadataJson("wrong_credential", 123L, emptyList())).has("face_check"))
    }

    @Test fun faceCheckSummaryUsesHonestStatusesAndSelectsBestPhoto() {
        assertEquals("no_photos", summarizeFaceCheck(emptyList(), 0).status)
        val failed = summarizeFaceCheck(listOf(PhotoFaceResult("bad.jpg", 0, null)), 0)
        assertEquals("error", failed.status)
        val checked = summarizeFaceCheck(listOf(
            PhotoFaceResult("one.jpg", 2, 0.7f),
            PhotoFaceResult("two.jpg", 2, 0.9f),
            PhotoFaceResult("three.jpg", 1, 0.99f),
        ), 3)
        assertEquals("checked", checked.status)
        assertEquals(5, checked.totalFaces)
        assertEquals("two.jpg", checked.bestPhoto)
        assertEquals(null, summarizeFaceCheck(listOf(PhotoFaceResult("none.jpg", 0, null)), 1).bestPhoto)
        val confidenceTie = summarizeFaceCheck(listOf(
            PhotoFaceResult("lower.jpg", 1, 0.6f), PhotoFaceResult("higher.jpg", 1, 0.8f)), 2)
        assertEquals("higher.jpg", confidenceTie.bestPhoto)
    }

    @Test fun trustedContactsAreNormalizedAndCapped() {
        val longEntry = "x".repeat(90)
        val raw = " Alice, Bob \nAlice\n$longEntry" + (1..12).joinToString(separator = "\n", prefix = "\n") { "Contact $it" }
        val contacts = parseTrustedContacts(raw)
        assertEquals(10, contacts.size)
        assertEquals("Alice", contacts[0])
        assertEquals("Bob", contacts[1])
        assertEquals(80, contacts[2].length)
        assertEquals("Contact 7", contacts.last())
    }
}
