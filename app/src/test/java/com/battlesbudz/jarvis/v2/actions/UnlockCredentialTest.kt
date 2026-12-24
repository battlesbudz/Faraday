package com.battlesbudz.jarvis.v2.actions

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UnlockCredentialTest {
    private class FakeCipher : UnlockCipher {
        var keyDeleted = false
        override fun encrypt(plain: ByteArray): EncryptedBlob = EncryptedBlob(byteArrayOf(3, 7, 1), plain.mapIndexed { i, b -> (b.toInt() xor (i + 41)).toByte() }.toByteArray())
        override fun decrypt(blob: EncryptedBlob): ByteArray = blob.ciphertext.mapIndexed { i, b -> (b.toInt() xor (i + 41)).toByte() }.toByteArray()
        override fun deleteKey() { keyDeleted = true }
    }

    private fun fixture(): Pair<File, UnlockCredentialStore> {
        val dir = Files.createTempDirectory("unlock-test-").toFile()
        val file = File(dir, UnlockCredentialStore.FILE_NAME)
        return file to UnlockCredentialStore(file, FakeCipher())
    }

    private fun chars(value: String) = value.toCharArray()

    @Test fun pinAndPasswordRoundTripAndStoredBytesAreEncrypted() {
        for ((kind, value) in listOf(UnlockCredentialKind.PIN to "739152", UnlockCredentialKind.PASSWORD to "mossy-river-44")) {
            val (file, store) = fixture()
            try {
                val input = chars(value)
                store.set(kind, input)
                input.fill('\u0000')
                val loaded = store.loadForAttempt()!!
                assertEquals(kind, loaded.kind)
                assertArrayEquals(chars(value), loaded.copyChars())
                loaded.wipe()
                assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains(value))
                assertFalse(loaded.toString().contains(value))
                val blob = EncryptedBlob(byteArrayOf(1), byteArrayOf(2))
                assertEquals("EncryptedBlob(redacted)", blob.toString())
            } finally { store.delete(); file.parentFile?.deleteRecursively() }
        }
        val credential = DeviceCredential(UnlockCredentialKind.PIN, chars("5629"))
        assertEquals("DeviceCredential(Pin, redacted)", credential.toString())
        credential.wipe()
    }

    @Test fun rejectsInvalidShapesWithoutEchoingInput() {
        val (_, store) = fixture()
        for (bad in listOf("12a4", "123", "12345678901234567")) {
            val thrown = try { store.set(UnlockCredentialKind.PIN, chars(bad)); fail("Expected validation"); null }
            catch (e: IllegalArgumentException) { e }
            assertFalse(thrown!!.message.orEmpty().contains(bad))
        }
        val badPassword = "abc"
        val thrown = try { store.set(UnlockCredentialKind.PASSWORD, chars(badPassword)); fail("Expected validation"); null }
        catch (e: IllegalArgumentException) { e }
        assertFalse(thrown!!.message.orEmpty().contains(badPassword))
        store.delete()
    }

    @Test fun redactorTracksSetAndDelete() {
        val value = "739152"
        val (_, store) = fixture()
        try {
            store.set(UnlockCredentialKind.PIN, chars(value))
            assertFalse(SecretRedactor.scrub("credential is $value").contains(value))
            store.delete()
            assertTrue(SecretRedactor.scrub("credential is $value").contains(value))
        } finally { SecretRedactor.unregisterSecret(value); store.delete() }
    }

    @Test fun metadataSurvivesNewStoreAndPauseConfirmationClearsFlags() {
        val (file, store) = fixture()
        val cipher = FakeCipher()
        try {
            store.set(UnlockCredentialKind.PIN, chars("8426"))
            store.setEnabled(false)
            store.markAttemptInProgress()
            val reopened = UnlockCredentialStore(file, cipher)
            assertFalse(reopened.state().enabled)
            assertTrue(reopened.state().attemptInProgress)
            reopened.clearAttemptAndPause()
            assertFalse(reopened.state().attemptInProgress)
            assertFalse(reopened.state().paused)
            reopened.pause()
            assertTrue(UnlockCredentialStore(file, cipher).state().paused)
        } finally { store.delete(); file.parentFile?.deleteRecursively() }
    }

    @Test fun corruptDataFailsClosed() {
        val (file, store) = fixture()
        file.writeText("not a valid record")
        assertTrue(store.state().isSet)
        assertTrue(store.state().paused)
        assertNull(store.loadForAttempt())
        store.delete()
        file.parentFile?.deleteRecursively()
    }

    @Test fun deleteRevokesFileAndKeyAndIsSafeWhenEmpty() {
        val cipher = FakeCipher()
        val dir = Files.createTempDirectory("unlock-test-").toFile()
        val file = File(dir, UnlockCredentialStore.FILE_NAME)
        val store = UnlockCredentialStore(file, cipher)
        store.set(UnlockCredentialKind.PIN, chars("6842"))
        store.delete()
        assertFalse(file.exists())
        assertTrue(cipher.keyDeleted)
        assertFalse(store.state().isSet)
        assertNull(store.loadForAttempt())
        store.delete()
        dir.deleteRecursively()
    }

    private class FakeEntry(var available: Boolean = true, var result: UnlockEntryResult = UnlockEntryResult.ENTERED) : UnlockEntryMechanism {
        var calls = 0
        var captured: DeviceCredential? = null
        var during: (suspend () -> Unit)? = null
        var thrown = false
        override fun isAvailable() = available
        override suspend fun enter(credential: DeviceCredential): UnlockEntryResult {
            calls++
            captured = credential
            during?.invoke()
            if (thrown) error("entry failed")
            return result
        }
    }

    private fun readyStore(): Pair<File, UnlockCredentialStore> {
        val (file, store) = fixture()
        store.set(UnlockCredentialKind.PIN, chars("9137"))
        return file to store
    }

    @Test fun controllerRefusesUnavailableAndPreconditionFailures() = runBlocking {
        val (file, store) = readyStore()
        try {
            val unavailable = FakeEntry(available = false)
            val audit = mutableListOf<String>()
            val controller = UnlockController(store, unavailable, { true }, { false }, audit::add)
            assertFalse(controller.requestUnlock("test"))
            assertFalse(store.state().attemptInProgress)
            assertFalse(store.state().paused)
            assertEquals(0, unavailable.calls)
            assertTrue(audit.none { it.contains("9137") })

            val entry = FakeEntry()
            val attempts = listOf<() -> Unit>(
                { store.delete() },
                { store.set(UnlockCredentialKind.PIN, chars("9137")); store.setEnabled(false) },
                { store.setEnabled(true); store.pause() },
                { store.clearAttemptAndPause(); store.markAttemptInProgress() },
            )
            for (prepare in attempts) {
                prepare()
                assertFalse(UnlockController(store, entry, { true }, { false }, audit::add).requestUnlock("reason"))
            }
            store.delete()
            store.set(UnlockCredentialKind.PIN, chars("9137"))
            assertFalse(UnlockController(store, entry, { true }, { true }, audit::add).requestUnlock("reason"))
            assertEquals(0, entry.calls)
            assertTrue(audit.none { it.contains("9137") })
        } finally { store.delete(); file.parentFile?.deleteRecursively() }
    }

    @Test fun controllerSuccessWipesCredentialAndClearsAttempt() = runBlocking {
        val (file, store) = readyStore()
        try {
            var locked = false
            val entry = FakeEntry()
            val audit = mutableListOf<String>()
            assertTrue(UnlockController(store, entry, { locked }, { false }, audit::add).requestUnlock("recipe"))
            assertEquals(1, entry.calls)
            assertTrue(entry.captured!!.copyChars().all { it == '\u0000' })
            assertFalse(store.state().attemptInProgress)
            assertFalse(store.state().paused)
            assertTrue(audit.none { it.contains("9137") })
        } finally { store.delete(); file.parentFile?.deleteRecursively() }
    }

    @Test fun controllerFailuresPauseAndNeverRetry() = runBlocking {
        for (entry in listOf(FakeEntry(result = UnlockEntryResult.WRONG_CREDENTIAL), FakeEntry(result = UnlockEntryResult.ENTERED).also { it.thrown = true })) {
            val (file, store) = readyStore()
            try {
                val audit = mutableListOf<String>()
                assertFalse(UnlockController(store, entry, { true }, { false }, audit::add).requestUnlock("reason"))
                assertTrue(store.state().paused)
                assertTrue(store.state().attemptInProgress)
                assertEquals(1, entry.calls)
                assertTrue(entry.captured!!.copyChars().all { it == '\u0000' })
                assertTrue(audit.none { it.contains("9137") })
            } finally { store.delete(); file.parentFile?.deleteRecursively() }
        }
        val (file, store) = readyStore()
        try {
            val audit = mutableListOf<String>()
            assertFalse(UnlockController(store, FakeEntry(), { true }, { false }, audit::add).requestUnlock("still locked"))
            assertTrue(store.state().paused)
        } finally { store.delete(); file.parentFile?.deleteRecursively() }
    }

    @Test fun controllerRefusesReentrantRequest() = runBlocking {
        val (file, store) = readyStore()
        try {
            lateinit var controller: UnlockController
            val audit = mutableListOf<String>()
            val entry = FakeEntry().also { it.during = { assertFalse(controller.requestUnlock("nested")) } }
            controller = UnlockController(store, entry, { false }, { false }, audit::add)
            assertTrue(controller.requestUnlock("outer"))
            assertEquals(1, entry.calls)
            assertTrue(audit.none { it.contains("9137") })
        } finally { store.delete(); file.parentFile?.deleteRecursively() }
    }

    @Test fun patternRoundTripValidationAndGeometry() {
        val (file, store) = fixture()
        try {
            store.set(UnlockCredentialKind.PATTERN, chars("01258"))
            val loaded = store.loadForAttempt()!!
            assertEquals(UnlockCredentialKind.PATTERN, loaded.kind)
            assertArrayEquals(chars("01258"), loaded.copyChars())
            assertFalse(loaded.toString().contains("01258"))
            loaded.wipe()
            for (bad in listOf("012", "0012", "0129", "0123456789")) {
                try { store.set(UnlockCredentialKind.PATTERN, chars(bad)); fail("Expected validation") }
                catch (_: IllegalArgumentException) { }
            }
            assertArrayEquals(intArrayOf(0, 1, 2, 5, 8), PatternGeometry.decode(chars("01258")))
            assertNull(PatternGeometry.decode(chars("0012")))
            val centers = PatternGeometry.cellCenters(0, 0, 300, 300, intArrayOf(0, 4, 8))
            assertEquals(50f to 50f, centers[0])
            assertEquals(150f to 150f, centers[1])
            assertEquals(250f to 250f, centers[2])
        } finally { store.delete(); file.parentFile?.deleteRecursively() }
    }
}
