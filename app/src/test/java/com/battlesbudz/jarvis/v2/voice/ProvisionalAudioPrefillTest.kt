package com.battlesbudz.jarvis.v2.voice

import com.battlesbudz.jarvis.v2.ai.GenerationResult
import org.junit.Assert.*
import org.junit.Test

class ProvisionalAudioPrefillTest {
    private data class AudioAppend(val rows: FloatArray, val count: Int, val width: Int,
                                  val begin: Boolean, val end: Boolean)

    private class FakeSession(private val failAudio: Boolean = false,
                             private val failText: Boolean = false) : VoicePrefillSession {
        val text = mutableListOf<String>()
        val audio = mutableListOf<AudioAppend>()
        var closed = false
        override fun append(text: String) { if (failText) error("fake_text_failure"); this.text += text }
        override fun appendImage(imageBytes: ByteArray) = error("unused")
        override fun appendAudioChunk(rows: FloatArray, tokenCount: Int, embeddingWidth: Int,
                                      includeBeginMarker: Boolean, includeEndMarker: Boolean) {
            if (failAudio) error("fake_audio_failure")
            audio += AudioAppend(rows.copyOf(), tokenCount, embeddingWidth, includeBeginMarker, includeEndMarker)
        }
        override suspend fun decode(onToken: (String) -> Unit): GenerationResult = error("unused")
        override fun close() { closed = true }
    }

    @Test fun startAndOrderedRowsUseOneBeginMarkerThenFinalTailGetsEndMarker() {
        val session = FakeSession()
        val feeder = ProvisionalAudioPrefill("preview", { session })
        feeder.start()
        val first = FloatArray(4) { it.toFloat() }
        feeder.onRows(RetainedPcmEncoderWorker.ProvisionalRows(0, 2, first))

        assertEquals(listOf("preview"), session.text)
        assertEquals(listOf(true), session.audio.map { it.begin })
        assertTrue(session.audio.all { !it.end })
        assertTrue(first.all { it == 0f })
        val finalRows = FloatArray(6) { it.toFloat() }
        assertSame(session, feeder.complete(finalRows, 3, 2))
        assertEquals(2, feeder.rowsFed)
        assertEquals(1, feeder.chunksFed)
        assertEquals(false, session.audio.last().begin)
        assertEquals(true, session.audio.last().end)
        assertArrayEquals(floatArrayOf(4f, 5f), session.audio.last().rows, 0f)
        assertTrue(finalRows.all { it == 0f })
    }

    @Test fun allRowsFedBeforeCompletionCannotPlaceEndMarker() {
        val session = FakeSession()
        val feeder = ProvisionalAudioPrefill("preview", { session })
        feeder.start()
        feeder.onRows(RetainedPcmEncoderWorker.ProvisionalRows(0, 2, FloatArray(4)))
        feeder.onRows(RetainedPcmEncoderWorker.ProvisionalRows(2, 3, FloatArray(2)))

        assertNull(feeder.complete(FloatArray(6), 3, 2))
        assertEquals("provisional_end_marker_unplaceable", feeder.deadReason)
        assertTrue(session.closed)
    }

    @Test fun sealedMatrixCanSupplyEntirePayloadWhenNoRowsArrivedDuringCapture() {
        val session = FakeSession()
        val feeder = ProvisionalAudioPrefill("preview", { session })
        feeder.start()
        val finalValues = floatArrayOf(1f, 2f, 3f, 4f)
        assertSame(session, feeder.complete(finalValues, 2, 2))
        assertTrue(session.audio.single().begin)
        assertTrue(session.audio.single().end)
        assertTrue(finalValues.all { it == 0f })
    }

    @Test fun outOfOrderAndWidthChangingRowsKillAndCloseFeeder() {
        val outOfOrderSession = FakeSession()
        val outOfOrder = ProvisionalAudioPrefill("preview", { outOfOrderSession })
        outOfOrder.start()
        outOfOrder.onRows(RetainedPcmEncoderWorker.ProvisionalRows(1, 2, FloatArray(2)))
        assertEquals("provisional_row_order", outOfOrder.deadReason)
        assertTrue(outOfOrderSession.closed)

        val widthSession = FakeSession()
        val width = ProvisionalAudioPrefill("preview", { widthSession })
        width.start()
        width.onRows(RetainedPcmEncoderWorker.ProvisionalRows(0, 1, FloatArray(2)))
        width.onRows(RetainedPcmEncoderWorker.ProvisionalRows(1, 2, FloatArray(3)))
        assertEquals("provisional_width_changed", width.deadReason)
        assertTrue(widthSession.closed)
    }

    @Test fun throwingSessionAndStartFailuresAreRecordedAndNeverReused() {
        val audioSession = FakeSession(failAudio = true)
        val feeder = ProvisionalAudioPrefill("preview", { audioSession })
        feeder.start()
        feeder.onRows(RetainedPcmEncoderWorker.ProvisionalRows(0, 1, FloatArray(2)))
        assertTrue(feeder.deadReason!!.startsWith("provisional_append_failed:"))
        assertTrue(audioSession.closed)
        assertNull(feeder.complete(FloatArray(2), 1, 2))

        val startFailure = ProvisionalAudioPrefill("preview", { error("create_failed") })
        startFailure.start()
        assertTrue(startFailure.deadReason!!.startsWith("start_failed:"))
        assertNull(startFailure.complete(FloatArray(0), 0, 1))

        val textSession = FakeSession(failText = true)
        val textFailure = ProvisionalAudioPrefill("preview", { textSession })
        textFailure.start()
        assertTrue(textFailure.deadReason!!.startsWith("start_failed:"))
        assertTrue(textSession.closed)
    }

    @Test fun completeWithAllRowsFedCannotPlaceEndMarkerAndCompleteAfterDeathReturnsNull() {
        val fullSession = FakeSession()
        val full = ProvisionalAudioPrefill("preview", { fullSession })
        full.start()
        full.onRows(RetainedPcmEncoderWorker.ProvisionalRows(0, 1, FloatArray(2)))
        assertNull(full.complete(FloatArray(2), 1, 2))
        assertEquals("provisional_end_marker_unplaceable", full.deadReason)
        assertTrue(fullSession.closed)

        val deadSession = FakeSession()
        val dead = ProvisionalAudioPrefill("preview", { deadSession })
        dead.start()
        dead.onRows(RetainedPcmEncoderWorker.ProvisionalRows(1, 2, FloatArray(2)))
        assertNull(dead.complete(FloatArray(2), 1, 2))
    }
}
