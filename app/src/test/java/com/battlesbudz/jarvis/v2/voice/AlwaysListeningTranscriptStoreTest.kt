package com.battlesbudz.jarvis.v2.voice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule

class AlwaysListeningTranscriptStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun expiresEntriesOlderThanThirtyDays() {
        var now = 50L * 24 * 60 * 60 * 1000
        val file = File(temporary.root, "journal.json")
        val store = AlwaysListeningTranscriptStore(file) { now }
        val fresh = store.append("The appointment is Friday")!!
        now += AlwaysListeningTranscriptStore.RETENTION_MS + 1
        assertEquals(emptyList<AlwaysListeningTranscriptStore.Entry>(), store.recent())
        assertEquals("[]", file.readText())
        assertEquals(fresh.text, "The appointment is Friday")
    }

    @Test fun ignoresBlankEntriesAndRetrievesRelevantRecentSegments() {
        var now = 1_000L
        val store = AlwaysListeningTranscriptStore(File(temporary.root, "journal.json")) { now }
        assertNull(store.append("  "))
        store.append("The dentist appointment is Friday")
        now += 1
        store.append("Buy oat milk on the way home")
        now += 1
        store.append("Dentist moved to Thursday afternoon")
        assertEquals(listOf("Dentist moved to Thursday afternoon", "The dentist appointment is Friday"),
            store.retrieve("when is my dentist appointment", 2).map { it.text })
        assertEquals(emptyList<AlwaysListeningTranscriptStore.Entry>(), store.retrieve("weather forecast", 2))
    }
}
