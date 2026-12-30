package com.battlesbudz.jarvis.v2.voice

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceLanguagePreferencesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val preferences get() = context.getSharedPreferences("voice_input", Context.MODE_PRIVATE)
    @Before fun reset() { preferences.edit().clear().commit() }
    @After fun cleanup() { preferences.edit().clear().commit() }

    @Test fun englishIsTheDefaultAndLanguageChoicePersists() {
        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguage.selected(context))
        VoiceLanguage.select(context, VoiceLanguage.FRENCH)
        assertEquals(VoiceLanguage.FRENCH, VoiceLanguage.selected(context))
        VoiceLanguage.select(context, VoiceLanguage.ENGLISH)
        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguage.selected(context))
        assertEquals(AsrEngine.WHISPER_NPU, AsrEngine.selected(context))
    }

    @Test fun failedFrenchPreparationDoesNotPersistTheLanguage() = runBlocking {
        var persisted = false
        try {
            prepareThenSelectVoiceLanguage(VoiceLanguage.FRENCH,
                prepare = { error("pinned archive rejected") }, persist = { persisted = true })
            fail("expected preparation failure")
        } catch (expected: IllegalStateException) {
            assertEquals("pinned archive rejected", expected.message)
        }
        assertFalse(persisted)
        assertEquals(VoiceLanguage.ENGLISH, VoiceLanguage.selected(context))
    }
}
