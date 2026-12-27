package com.battlesbudz.jarvis.v2.voice

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import io.airlift.compress.zstd.ZstdOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhononModelStoreTest {
    private val store = PhononModelStore(ApplicationProvider.getApplicationContext<Context>())

    @Test fun pinsArchiveAndExactPhononFiles() {
        assertEquals(163_693_770L, PhononModelStore.ARCHIVE_BYTES)
        assertEquals("6bd8119ac5a637e5ece0666f5c1e43dbcd99e1c36b3d0ef3ec5f9b58260a9dd4", PhononModelStore.ARCHIVE_HASH)
        assertEquals(mapOf(
            "bps_manifest.json" to 799L,
            "config.json" to 277_503L,
            "model.fermion" to 177_479_389L,
            "packed_manifest.json" to 507L), PhononModelStore.FILES.associate { it.name to it.bytes })
    }

    @Test fun archiveEntriesRequireExactUnprefixedNamesTypeAndSize() {
        assertTrue(store.validEntry("config.json", true, false, 277_503))
        assertTrue(store.validEntry("model.fermion", true, false, 177_479_389))
        assertFalse(store.validEntry("/config.json", true, false, 277_503))
        assertFalse(store.validEntry("../config.json", true, false, 277_503))
        assertFalse(store.validEntry("subdir/config.json", true, false, 277_503))
        assertFalse(store.validEntry("unknown", true, false, 1))
        assertFalse(store.validEntry("config.json", false, false, 277_503))
        assertFalse(store.validEntry("config.json", true, true, 277_503))
        assertFalse(store.validEntry("config.json", true, false, 277_504))
    }

    @Test fun downloadUsesPlain200ReportsProgressSyncsOnceThenVerifiesDigestAndInstalls() = kotlinx.coroutines.runBlocking<Unit> {
        val model = "model bytes".toByteArray()
        val archive = archive("model.fermion" to model)
        val root = freshRoot("download")
        val statuses = mutableListOf<String>()
        var syncCount = 0
        var syncedSize = -1L
        var requestRange: String? = null
        val store = fixtureStore(root, archive, "model.fermion", model, sync = { output ->
            syncCount++
            syncedSize = output.channel.size()
        }) { url ->
            object : StubConnection(url, 200, archive) {
                override fun setRequestProperty(key: String, value: String) {
                    if (key.equals("Range", true)) requestRange = value
                }
            }
        }

        val installed = store.prepare(statuses::add)

        assertEquals(null, requestRange)
        assertTrue(statuses.any { it.startsWith("Downloading Phonon-2.5 English:") })
        assertEquals(1, syncCount)
        assertEquals(archive.size.toLong(), syncedSize)
        assertEquals(model.toList(), File(installed, "model.fermion").readBytes().toList())
        assertFalse(File(root, "phonon-2.5-en.part").exists())
        assertFalse(File(root, "phonon-2.5-en.staging").exists())
        root.deleteRecursively()
    }

    @Test fun hashMismatchFailsAndCleansPartAndStagingWithoutReadyClaim() = kotlinx.coroutines.runBlocking<Unit> {
        val model = "model bytes".toByteArray()
        val archive = archive("model.fermion" to model)
        val root = freshRoot("hash-mismatch")
        val store = fixtureStore(root, archive, "model.fermion", model, hash = "0".repeat(64)) { url -> StubConnection(url, 200, archive) }
        val failure = try { store.prepare {}; null } catch (error: IllegalStateException) { error }
        assertTrue(failure?.message.orEmpty().contains("archive integrity check failed"))
        assertFalse(store.isReady())
        assertFalse(File(root, "phonon-2.5-en.part").exists())
        assertFalse(File(root, "phonon-2.5-en.staging").exists())
        root.deleteRecursively()
    }

    @Test fun corruptZstdArchiveFailsWithMessageAndDoesNotClaimReady() = kotlinx.coroutines.runBlocking<Unit> {
        val model = "model bytes".toByteArray()
        val archive = archive("model.fermion" to model).copyOf(10)
        val root = freshRoot("corrupt-zstd")
        val store = fixtureStore(root, archive, "model.fermion", model) { url -> StubConnection(url, 200, archive) }

        val failure = try { store.prepare {}; null } catch (error: IllegalStateException) { error }

        assertTrue(failure?.message.orEmpty().startsWith("Phonon setup failed:"))
        assertFalse(store.isReady())
        assertFalse(File(root, "phonon-2.5-en.part").exists())
        assertFalse(File(root, "phonon-2.5-en.staging").exists())
        root.deleteRecursively()
    }

    @Test fun sizeMismatchFailsAndCleansPartAndStaging() = kotlinx.coroutines.runBlocking<Unit> {
        val model = "model bytes".toByteArray()
        val archive = archive("model.fermion" to model)
        val root = freshRoot("size-mismatch")
        val store = PhononModelStore(root, archive.size.toLong() + 1, sha(archive),
            listOf(PhononModelStore.Spec("model.fermion", model.size.toLong(), sha(model))), "https://fixture.invalid/archive",
            { url -> StubConnection(url, 200, archive) })
        val failure = try { store.prepare {}; null } catch (error: IllegalStateException) { error }
        assertTrue(failure?.message.orEmpty().contains("download was incomplete"))
        assertFalse(store.isReady())
        assertFalse(File(root, "phonon-2.5-en.part").exists())
        assertFalse(File(root, "phonon-2.5-en.staging").exists())
        root.deleteRecursively()
    }

    @Test fun midDownloadFailureLeavesNoReadyClaimAndCleansPartialFiles() = kotlinx.coroutines.runBlocking<Unit> {
        val model = "model bytes".toByteArray()
        val archive = archive("model.fermion" to model)
        val root = freshRoot("mid-download")
        val store = fixtureStore(root, archive, "model.fermion", model) { url ->
            object : StubConnection(url, 200, archive) {
                override fun getInputStream() = object : java.io.InputStream() {
                    private var delivered = false
                    override fun read(): Int = throw java.io.IOException("connection closed")
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (delivered) throw java.io.IOException("connection closed")
                        delivered = true
                        "abc".toByteArray().copyInto(buffer, offset)
                        return 3
                    }
                }
            }
        }
        val failure = try { store.prepare {}; null } catch (error: IllegalStateException) { error }
        assertTrue(failure?.message.orEmpty().contains("connection closed"))
        assertFalse(store.isReady())
        assertFalse(File(root, "phonon-2.5-en.part").exists())
        assertFalse(File(root, "phonon-2.5-en.staging").exists())
        root.deleteRecursively()
    }

    @Test fun traversalAndUnknownEntriesAreRejectedAndStagingIsRemoved() = kotlinx.coroutines.runBlocking<Unit> {
        val model = "model bytes".toByteArray()
        for (name in listOf("../model.fermion", "unknown")) {
            val archive = archive(name to model)
            val root = freshRoot("bad-entry-${name.hashCode()}")
            val store = fixtureStore(root, archive, "model.fermion", model) { url -> StubConnection(url, 200, archive) }
            val failure = try { store.prepare {}; null } catch (error: IllegalStateException) { error }
            assertTrue(failure?.message.orEmpty().contains("Unexpected Phonon archive entry"))
            assertFalse(store.isReady())
            assertFalse(File(root, "phonon-2.5-en.staging").exists())
            root.deleteRecursively()
        }
    }

    @Test fun stagingRenamesOnlyAfterEveryFileValidAndExistingInstallShortCircuits() = kotlinx.coroutines.runBlocking<Unit> {
        val model = "model bytes".toByteArray()
        val archive = archive("model.fermion" to model)
        val root = freshRoot("atomic-install")
        val stagingPath = File(root, "phonon-2.5-en.staging")
        val store = fixtureStore(root, archive, "model.fermion", model) { url -> StubConnection(url, 200, archive) }
        val statuses = mutableListOf<String>()
        val installed = store.prepare(statuses::add)
        assertTrue(statuses.indexOfFirst { it.startsWith("Installing") } > statuses.indexOfFirst { it.startsWith("Extracting") })
        assertFalse(stagingPath.exists())
        assertTrue(store.isReady())
        val reused = fixtureStore(root, archive, "model.fermion", model) { error("valid install must short-circuit") }.prepare {}
        assertEquals(installed, reused)
        root.deleteRecursively()
    }

    private fun fixtureStore(
        root: File,
        archive: ByteArray,
        name: String,
        model: ByteArray,
        hash: String = sha(archive),
        sync: (java.io.FileOutputStream) -> Unit = { it.fd.sync() },
        opener: (String) -> HttpURLConnection
    ) = PhononModelStore(root, archive.size.toLong(), hash,
        listOf(PhononModelStore.Spec(name, model.size.toLong(), sha(model))), "https://fixture.invalid/archive", opener, sync)

    private fun freshRoot(name: String) = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "phonon-$name-test")
        .apply { deleteRecursively(); mkdirs() }

    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        TarArchiveOutputStream(ZstdOutputStream(output)).use { tar ->
            entries.forEach { (name, bytes) ->
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = bytes.size.toLong() })
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
            tar.finish()
        }
        return output.toByteArray()
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private open class StubConnection(url: String, private val code: Int, private val bytes: ByteArray) : HttpURLConnection(URL(url)) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getInputStream(): java.io.InputStream = ByteArrayInputStream(bytes)
    }
}
