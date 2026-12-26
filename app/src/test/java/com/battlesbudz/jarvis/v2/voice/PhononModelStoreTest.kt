package com.battlesbudz.jarvis.v2.voice

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhononModelStoreTest {
    private val store = PhononModelStore(ApplicationProvider.getApplicationContext<Context>())

    @Test fun archiveEntriesRequireExactAllowlistTypeAndSize() {
        assertTrue(store.validEntry("config.json", true, false, 277_503))
        assertTrue(store.validEntry("model.fermion", true, false, 177_479_389))
        assertFalse(store.validEntry("../config.json", true, false, 277_503))
        assertFalse(store.validEntry("subdir/config.json", true, false, 277_503))
        assertFalse(store.validEntry("config.json", false, false, 277_503))
        assertFalse(store.validEntry("config.json", true, true, 277_503))
        assertFalse(store.validEntry("config.json", true, false, 277_504))
    }

    @Test fun pinsArchiveAndAllFourExtractedFiles() {
        assertEquals(163_693_770L, PhononModelStore.ARCHIVE_BYTES)
        assertEquals(64, PhononModelStore.ARCHIVE_HASH.length)
        assertEquals(setOf("bps_manifest.json", "config.json", "model.fermion", "packed_manifest.json"),
            PhononModelStore.FILES.map { it.name }.toSet())
        assertTrue(PhononModelStore.FILES.all { it.hash.length == 64 && it.bytes > 0 })
    }

    @Test fun runtimeChoiceUsesDotProductOnlyWhenFeatureIsPresent() {
        assertEquals("libphonon.so", phononRuntimeName(hasAsimdDotProduct = true))
        assertEquals("libphonon-base.so", phononRuntimeName(hasAsimdDotProduct = false))
    }

    @Test fun interruptedPartialResumesWithRangeAndKeepsArchiveAndFailedStage() = kotlinx.coroutines.runBlocking<Unit> {
        val bytes = "abcdefgh".toByteArray()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-range-test").apply { deleteRecursively(); mkdirs() }
        File(root, "phonon-2.5-en.part").writeBytes(bytes.copyOfRange(0, 3))
        var range: String? = null
        val store = fixtureStore(root, bytes) { url ->
            object : StubConnection(url, 206, bytes.copyOfRange(3, bytes.size), "bytes 3-7/8") {
                override fun setRequestProperty(key: String, value: String) { if (key == "Range") range = value }
            }
        }
        try { store.prepare {} } catch (_: IllegalStateException) { }
        assertEquals("bytes=3-", range)
        assertArrayEquals(bytes, File(root, "phonon-2.5-en.part").readBytes())
        assertEquals("failed(extracting)", store.installState()?.stage)
        assertEquals("failed(extracting)", fixtureStore(root, bytes) { error("should not download complete archive") }.installState()?.stage)
        root.deleteRecursively()
    }

    @Test fun serverIgnoringRangeRestartsPartialFromZero() = kotlinx.coroutines.runBlocking<Unit> {
        val bytes = "abcdefgh".toByteArray()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-range-200-test").apply { deleteRecursively(); mkdirs() }
        File(root, "phonon-2.5-en.part").writeBytes("old".toByteArray())
        var range: String? = null
        val store = fixtureStore(root, bytes) { url ->
            object : StubConnection(url, 200, bytes, null) {
                override fun setRequestProperty(key: String, value: String) { if (key == "Range") range = value }
            }
        }
        try { store.prepare {} } catch (_: IllegalStateException) { }
        assertEquals("bytes=3-", range)
        assertArrayEquals(bytes, File(root, "phonon-2.5-en.part").readBytes())
        assertEquals("failed(extracting)", store.installState()?.stage)
        root.deleteRecursively()
    }

    @Test fun mismatchedPartialResponseKeepsExistingArchiveAndFailsDuringDownload() = kotlinx.coroutines.runBlocking<Unit> {
        val bytes = "abcdefgh".toByteArray()
        val partial = "abc".toByteArray()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-mismatched-range-test").apply { deleteRecursively(); mkdirs() }
        val archive = File(root, "phonon-2.5-en.part").apply { writeBytes(partial) }
        val store = fixtureStore(root, bytes) { url -> StubConnection(url, 206, "wrong".toByteArray(), "bytes 4-8/9") }
        val failure = try { store.prepare {}; null } catch (error: IllegalStateException) { error }
        assertTrue(failure?.message.orEmpty().contains("mismatched Content-Range"))
        assertArrayEquals(partial, archive.readBytes())
        assertEquals("failed(downloading)", store.installState()?.stage)
        root.deleteRecursively()
    }

    @Test fun earlyCloseKeepsPartialAndFailsAsIncompleteDownload() = kotlinx.coroutines.runBlocking<Unit> {
        val bytes = "abcdefgh".toByteArray()
        val partial = "abc".toByteArray()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-early-close-test").apply { deleteRecursively(); mkdirs() }
        val archive = File(root, "phonon-2.5-en.part").apply { writeBytes(partial) }
        val store = fixtureStore(root, bytes) { url -> StubConnection(url, 206, "de".toByteArray(), "bytes 3-7/8") }
        val failure = try { store.prepare {}; null } catch (error: IllegalStateException) { error }
        assertTrue(failure?.message.orEmpty().contains("download incomplete"))
        assertArrayEquals("abcde".toByteArray(), archive.readBytes())
        assertEquals("failed(downloading)", store.installState()?.stage)
        root.deleteRecursively()
    }

    @Test fun markedStagingIsPromotedAndValidBackupReplacesHalfDestination() = kotlinx.coroutines.runBlocking<Unit> {
        val bytes = "abcdefgh".toByteArray()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-recovery-test").apply { deleteRecursively(); mkdirs() }
        val staged = File(root, "phonon-2.5-en.staging").apply { mkdirs() }
        writeMarkedFixture(staged, bytes)
        File(root, PhononModelStore.STATE_FILE).writeText("stage=extracting\nbytes=8\nerror=\n")
        val noNetwork = fixtureStore(root, bytes) { error("ready staging must not download") }
        assertEquals(File(root, PhononModelStore.DIRECTORY), noNetwork.prepare {})
        assertEquals("ready", noNetwork.installState()?.stage)

        File(root, PhononModelStore.DIRECTORY).deleteRecursively()
        val backup = File(root, "phonon-2.5-en.previous").apply { mkdirs() }
        writeMarkedFixture(backup, bytes)
        val halfDestination = File(root, PhononModelStore.DIRECTORY).apply { mkdirs(); File(this, "fixture").writeText("bad") }
        File(root, PhononModelStore.STATE_FILE).writeText("stage=installing\nbytes=8\nerror=\n")
        assertEquals(halfDestination, fixtureStore(root, bytes) { error("valid backup must not download") }.prepare {})
        assertEquals("x", File(halfDestination, "fixture").readText())
        root.deleteRecursively()
    }

    @Test fun completeValidArchiveResumesWithoutNetworkAndInstalls() = kotlinx.coroutines.runBlocking<Unit> {
        val archive = tinyArchive()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-complete-archive-test").apply { deleteRecursively(); mkdirs() }
        File(root, "phonon-2.5-en.part").writeBytes(archive)
        File(root, PhononModelStore.STATE_FILE).writeText("stage=extracting\nbytes=${archive.size}\nerror=\n")
        val installed = tinyStore(root, archive) { error("complete archive must be reused") }.prepare {}
        assertEquals("x", File(installed, "fixture").readText())
        assertFalse(File(root, "phonon-2.5-en.part").exists())
        root.deleteRecursively()
    }

    @Test fun completeArchiveIntegrityFailureIsDiscardedBeforeFreshDownload() = kotlinx.coroutines.runBlocking<Unit> {
        val archive = tinyArchive()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-corrupt-archive-test").apply { deleteRecursively(); mkdirs() }
        val corrupt = archive.clone().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0x40).toByte() }
        File(root, "phonon-2.5-en.part").writeBytes(corrupt)
        var opens = 0
        val installed = tinyStore(root, archive) { url -> opens++; StubConnection(url, 200, archive, null) }.prepare {}
        assertEquals(1, opens)
        assertEquals("x", File(installed, "fixture").readText())
        root.deleteRecursively()
    }

    @Test fun insufficientStorageFailsBeforeOpeningNetwork() = kotlinx.coroutines.runBlocking<Unit> {
        val bytes = "abcdefgh".toByteArray()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-storage-test").apply { deleteRecursively(); mkdirs() }
        val store = PhononModelStore(root, bytes.size.toLong(), sha(bytes),
            listOf(PhononModelStore.Spec("fixture", 1, "0".repeat(64))), "https://fixture.invalid/archive",
            { error("network must not open") }, { 0L })
        val failure = try { store.prepare {}; null } catch (error: IllegalStateException) { error }
        assertTrue(failure?.message.orEmpty().contains("Not enough free storage"))
        assertEquals("failed(checking_storage)", store.installState()?.stage)
        root.deleteRecursively()
    }

    @Test fun resumedDownloadStorageUsesRemainingArchiveAndSpecBytes() = kotlinx.coroutines.runBlocking<Unit> {
        val bytes = "abcdefgh".toByteArray()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-resume-storage-test").apply { deleteRecursively(); mkdirs() }
        File(root, "phonon-2.5-en.part").writeBytes(bytes.copyOfRange(0, 6))
        var opens = 0
        val free = 32L * 1024 * 1024 + 5L + 1L
        val store = PhononModelStore(root, bytes.size.toLong(), sha(bytes),
            listOf(PhononModelStore.Spec("fixture", 1, "0".repeat(64))), "https://fixture.invalid/archive",
            { url -> opens++; StubConnection(url, 206, bytes.copyOfRange(6, bytes.size), "bytes 6-7/8") }, { free })
        try { store.prepare {} } catch (_: IllegalStateException) { }
        assertEquals(1, opens)
        assertArrayEquals(bytes, File(root, "phonon-2.5-en.part").readBytes())
        assertEquals("failed(extracting)", store.installState()?.stage)
        root.deleteRecursively()
    }

    @Test fun cancellationKeepsWrittenPartialAndRecordsTheInterruptedStage() = kotlinx.coroutines.runBlocking<Unit> {
        val bytes = "abcdefgh".toByteArray()
        val root = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-cancel-test").apply { deleteRecursively(); mkdirs() }
        val store = fixtureStore(root, bytes) { url ->
            object : StubConnection(url, 200, byteArrayOf(), null) {
                override fun getInputStream(): java.io.InputStream = object : java.io.InputStream() {
                    private var delivered = false
                    override fun read(): Int = throw kotlinx.coroutines.CancellationException("test stop")
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (delivered) throw kotlinx.coroutines.CancellationException("test stop")
                        delivered = true
                        "abc".toByteArray().copyInto(buffer, offset)
                        return 3
                    }
                }
            }
        }
        try { store.prepare {}; fail("Cancellation must propagate") }
        catch (_: kotlinx.coroutines.CancellationException) { }
        assertArrayEquals("abc".toByteArray(), File(root, "phonon-2.5-en.part").readBytes())
        assertEquals("failed(downloading)", store.installState()?.stage)
        assertEquals("CancellationException", store.installState()?.error)
        root.deleteRecursively()
    }

    private fun fixtureStore(root: File, archive: ByteArray, opener: (String) -> HttpURLConnection) =
        PhononModelStore(root, archive.size.toLong(), sha(archive),
            listOf(PhononModelStore.Spec("fixture", 1, "0".repeat(64))), "https://fixture.invalid/archive", opener) { 1_000_000_000L }

    private fun tinyStore(root: File, archive: ByteArray, opener: (String) -> HttpURLConnection) =
        PhononModelStore(root, archive.size.toLong(), sha(archive),
            listOf(PhononModelStore.Spec("fixture", 1, sha("x".toByteArray()))), "https://fixture.invalid/archive", opener) { 1_000_000_000L }

    private fun tinyArchive(): ByteArray {
        val output = ByteArrayOutputStream()
        TarArchiveOutputStream(ZstdCompressorOutputStream(output)).use { tar ->
            tar.putArchiveEntry(TarArchiveEntry("fixture").apply { size = 1 })
            tar.write("x".toByteArray())
            tar.closeArchiveEntry()
            tar.finish()
        }
        return output.toByteArray()
    }

    private fun writeMarkedFixture(directory: File, archive: ByteArray) {
        File(directory, "fixture").writeText("x")
        File(directory, ".ready").writeText(sha(archive))
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private open class StubConnection(url: String, private val code: Int, private val bytes: ByteArray, private val contentRange: String?) : HttpURLConnection(URL(url)) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getHeaderField(name: String): String? = if (name.equals("Content-Range", true)) contentRange else null
        override fun getInputStream(): java.io.InputStream = ByteArrayInputStream(bytes)
    }
}
