package com.battlesbudz.jarvis.v2.voice

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
