package com.battlesbudz.jarvis.v2.voice

import android.media.AudioTrack
import org.junit.Assert.*
import org.junit.Test

class PiperVoiceOutputAudibilityTest {
    private class Track(var head: Int = 0) : SpeechAudioTrack {
        var pauses = 0
        var plays = 0
        var flushes = 0
        override val playbackHeadPosition get() = head
        override val sampleRate = 16_000
        override val playState = AudioTrack.PLAYSTATE_PLAYING
        override val underrunCount = 0
        override val state = 1
        override val bufferSizeInFrames = 32_000
        override val startThresholdInFrames = 1_600
        override val routeType: Int? = null
        override val routeId: Int? = null
        override fun play() { plays++ }
        override fun pause() { pauses++ }
        override fun flush() { flushes++ }
        override fun release() = Unit
        override fun write(pcm: ShortArray, offset: Int, size: Int, mode: Int) = size
    }
    private class Factory : SpeechAudioTrackFactory {
        override fun create(sampleRate: Int, firstPhraseFrames: Int): SpeechAudioTrack = Track()
        override fun releaseAfterWriterStops(track: SpeechAudioTrack) = Unit
    }

    @Test fun requiresAConfirmedHeadPastFirstAudibleFrame() {
        val output = PiperVoiceOutput("unused", audioTrackFactory = Factory())
        assertFalse(output.hasAudiblePlayback) // No track yet.
        val track = Track(100)
        set(output, "audioTrack", track)
        set(output, "firstAudibleFrame", 100L)
        set(output, "playbackConfirmed", true)
        set(output, "writtenFrames", 200L)
        assertFalse(output.hasAudiblePlayback) // Head at the first audible frame.
        track.head = 101
        assertTrue(output.hasAudiblePlayback)
        set(output, "playbackConfirmed", false)
        assertFalse(output.hasAudiblePlayback)
    }

    @Test fun bargePauseFreezesTheCurrentHeadWithoutFlushingQueuedFrames() {
        val events = mutableListOf<String>()
        val output = PiperVoiceOutput("unused", log = events::add, audioTrackFactory = Factory())
        val track = Track(101)
        set(output, "audioTrack", track)
        set(output, "firstAudibleFrame", 100L)
        set(output, "playbackConfirmed", true)
        set(output, "writtenFrames", 500L)
        output.setBargePaused(true)
        val pauseHead = track.playbackHeadPosition
        output.setBargePaused(false, "no_words")
        assertEquals(pauseHead, track.playbackHeadPosition)
        assertEquals(1, track.pauses)
        assertEquals(1, track.plays)
        assertEquals(0, track.flushes)
        assertTrue(events.any { it.startsWith("barge_pause") && it.contains("head=$pauseHead") })
        assertTrue(events.any { it.startsWith("barge_resume") && it.contains("outcome=no_words") })
    }

    @Test fun pauseLandingAcrossPhraseAndBackpressurePositionsNeverRewindsWrittenFrames() {
        // The track seam models the three queue positions; these are frame
        // positions only, not synthesized speech or acoustic evidence.
        for ((landing, head, written) in listOf(
            Triple("mid_phrase", 1_200, 4_000),
            Triple("between_phrases", 2_000, 2_100),
            Triple("synthesis_backpressure", 800, 5_000)
        )) {
            val events = mutableListOf<String>()
            val output = PiperVoiceOutput("unused", log = events::add, audioTrackFactory = Factory())
            val track = Track(head)
            set(output, "audioTrack", track)
            set(output, "firstAudibleFrame", 100L)
            set(output, "playbackConfirmed", true)
            set(output, "writtenFrames", written.toLong())
            output.setBargePaused(true)
            val frozenHead = track.playbackHeadPosition
            val frozenWritten = field(output, "writtenFrames") as Long
            output.setBargePaused(false, "window_expired")

            assertEquals(landing, frozenHead, track.playbackHeadPosition)
            assertEquals(landing, frozenWritten, field(output, "writtenFrames") as Long)
            assertEquals(0, track.flushes)
            assertEquals(1, events.count { it.startsWith("barge_pause ") })
            assertEquals(1, events.count { it.startsWith("barge_resume ") && it.contains("outcome=window_expired") })
        }
    }

    private fun set(output: PiperVoiceOutput, field: String, value: Any) {
        PiperVoiceOutput::class.java.getDeclaredField(field).apply { isAccessible = true }.set(output, value)
    }
    private fun field(output: PiperVoiceOutput, name: String): Any? =
        PiperVoiceOutput::class.java.getDeclaredField(name).apply { isAccessible = true }.get(output)
}
