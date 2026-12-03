package com.battlesbudz.jarvis.v2.verification

import android.content.Context
import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.ai.ModelStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseJourneyMediaStoreShadowTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun test32_installedModelAndCompletedDownloadSurviveStoreRecreation() = runBlocking {
        val bytes = ByteArray(4097) { (it % 251).toByte() }
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val spec = LocalModelSpec(
            id = "verification-storage", fileName = "verification-storage.litertlm",
            expectedSha256 = hash, recommendedGpu = false, downloadBytes = bytes.size.toLong(),
            downloadUrl = "https://127.0.0.1:9/must-not-download.litertlm"
        )
        val store = com.battlesbudz.jarvis.v2.ai.ModelStore(context)
        val file = store.fileFor(spec)
        val preferences = context.getSharedPreferences("model_setup", android.content.Context.MODE_PRIVATE)
        val key = "sha256_${spec.id}"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, spec.fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/")
        }
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
        try {
            assertTrue(store.importModel(uri, spec).isSuccess)
            assertTrue(store.hasModel(spec))
            assertTrue(com.battlesbudz.jarvis.v2.ai.ModelStore(context).isUsable(spec))
            // Lose only verification metadata, as can happen on upgrade/restore.
            preferences.edit().remove(key).remove("${key}_length").remove("${key}_modified").commit()
            val restored = com.battlesbudz.jarvis.v2.ai.ModelStore(context)
            assertTrue(restored.hasModel(spec))
            assertFalse(restored.isUsable(spec))
            assertTrue(restored.verifyIntegrity(spec))
            assertTrue(restored.isUsable(spec))
            assertTrue(restored.downloadOrReuse(spec).isSuccess)
            assertArrayEquals(bytes, file.readBytes())
            // Corrupt installed bytes must never be accepted as usable.
            file.writeBytes(ByteArray(bytes.size))
            preferences.edit().remove("${key}_modified").commit()
            assertFalse(restored.verifyIntegrity(spec))
            assertFalse(restored.isUsable(spec))
            // A fully downloaded checkpoint installs without a network request.
            file.delete()
            File(file.parentFile, "${spec.fileName}.part").writeBytes(bytes)
            // Simulate the actual voice owner's native lease. Installing another
            // model must neither reject the transfer nor release that lease.
            val selectedId = restored.selectedModel().id
            assertTrue(restored.tryBeginModelOperation())
            try {
                assertTrue(restored.downloadOrReuse(spec).isSuccess)
                assertTrue("Download completion must preserve the voice owner's lock", restored.isModelOperationActive())
                assertFalse(restored.tryBeginModelOperation())
                assertEquals(selectedId, restored.selectedModel().id)
            } finally { restored.endModelOperation() }
            assertFalse(restored.isModelOperationActive())
            assertTrue(restored.downloadOrReuse(spec).isSuccess)
            assertTrue(com.battlesbudz.jarvis.v2.ai.ModelStore(context).isUsable(spec))
            assertArrayEquals(bytes, file.readBytes())
        } finally {
            resolver.delete(uri, null, null)
            file.delete()
            File(file.parentFile, "${spec.fileName}.part").delete()
            val edit = preferences.edit()
            preferences.all.keys.filter { it.contains(spec.id) }.forEach { edit.remove(it) }
            edit.commit()
        }
}}
