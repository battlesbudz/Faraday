package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf

class OmniDuplexCaptureTest {
    @Test fun vadNeedsLongerConfirmationDuringPlaybackAndResetsOnEcho() {
        val gate = OmniDuplexBargeInGate(playbackConfirmationMs = 240, idleConfirmationMs = 96)
        assertEquals(OmniDuplexBargeInGate.Decision.WAIT, gate.update(true, true, false, 0))
        assertEquals(OmniDuplexBargeInGate.Decision.WAIT, gate.update(true, true, false, 120))
        assertEquals(OmniDuplexBargeInGate.Decision.WAIT, gate.update(true, true, true, 180))
        assertEquals(OmniDuplexBargeInGate.Decision.WAIT, gate.update(true, true, false, 200))
        assertEquals(OmniDuplexBargeInGate.Decision.CONFIRMED, gate.update(true, true, false, 440))
        assertEquals(OmniDuplexBargeInGate.Decision.CONFIRMED, gate.update(false, true, false, 441))
    }

    @Test fun idleConfirmationUsesShorterVADWindow() {
        val gate = OmniDuplexBargeInGate()
        assertEquals(OmniDuplexBargeInGate.Decision.WAIT, gate.update(true, false, false, 100))
        assertEquals(OmniDuplexBargeInGate.Decision.WAIT, gate.update(true, false, false, 195))
        assertEquals(OmniDuplexBargeInGate.Decision.CONFIRMED, gate.update(true, false, false, 196))
    }

    @Test fun recordedPlaybackReferenceRejectsItsDelayedSpeakerEcho() {
        val guard = OmniPlaybackEchoGuard(maxDelayMs = 300)
        val spoken = RecordedSpeechFixture.pcm
        guard.rememberPlayback(spoken)
        // A 100 ms slice from the pinned human-speech recording, delayed 275 ms.
        val delayedEcho = spoken.copyOfRange(spoken.size - 12_000, spoken.size - 8_800)
        val isEcho = guard.isPlaybackEcho(delayedEcho)
        assertTrue(isEcho)
        val gate = OmniDuplexBargeInGate()
        repeat(20) { frame ->
            assertEquals(OmniDuplexBargeInGate.Decision.WAIT,
                gate.update(speech = true, playing = true, playbackEcho = isEcho, nowMs = frame * 20L))
        }
        assertFalse(guard.isPlaybackEcho(pcm(1600, seed = 91)))
    }

    @Test fun userSpeechMixedWithPlaybackLowersCorrelationEnoughToPass() {
        val guard = OmniPlaybackEchoGuard(maxDelayMs = 300)
        val playback = pcm(6400, seed = 17)
        guard.rememberPlayback(playback)
        val user = pcm(1600, seed = 91)
        val mixed = playback.copyOfRange(1600, 3200)
        for (i in 0 until mixed.size / 2) {
            val p = sample(mixed, i).toInt()
            val u = sample(user, i).toInt()
            putSample(mixed, i, ((p / 5) + u).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        assertFalse(guard.isPlaybackEcho(mixed))
    }

    @Test fun turnIncludesSixSecondPrerollAndDeadlineFirstEndpoint() {
        val capture = OmniDuplexTurnBuffer(preRollMs = 6000, endpointSilenceMs = 300, mergeSilenceMs = 300)
        val sixSeconds = ByteArray(16_000 * 2 * 6) { 3 }
        val speech = ByteArray(3200) { 9 }
        capture.observe(sixSeconds, speech = false, nowMs = 0)
        capture.observe(speech, speech = true, nowMs = 100)
        assertTrue(capture.begin(nowMs = 100))
        assertEquals(sixSeconds.size + speech.size, capture.currentPcm().size)
        assertNull(capture.endpoint(399))
        val endpoint = capture.endpoint(400)
        assertEquals(OmniDuplexTurnBuffer.Reason.SILENCE, endpoint?.reason)
        assertEquals(400L, endpoint?.decisionAtMs)
        assertEquals(sixSeconds.size + speech.size, endpoint?.pcm?.size)
    }

    @Test fun smartTurnCanHoldOnlyOneDeadlineWindowAndAudioCapWins() {
        val capture = OmniDuplexTurnBuffer(preRollMs = 10, maxTurnMs = 50, endpointSilenceMs = 20, mergeSilenceMs = 20)
        capture.observe(ByteArray(100), speech = false, nowMs = 0)
        capture.observe(ByteArray(200), speech = true, nowMs = 10)
        capture.begin(nowMs = 10)
        assertNull(capture.endpoint(30, smartTurnWantsMore = true))
        assertNull(capture.endpoint(49, smartTurnWantsMore = true))
        assertEquals(OmniDuplexTurnBuffer.Reason.SILENCE, capture.endpoint(50, smartTurnWantsMore = true)?.reason)

        capture.observe(ByteArray(100), speech = false, nowMs = 100)
        capture.observe(ByteArray(200), speech = true, nowMs = 110)
        capture.begin(nowMs = 110)
        capture.observe(ByteArray(1500), speech = false, nowMs = 120)
        assertEquals(OmniDuplexTurnBuffer.Reason.AUDIO_CAP, capture.endpoint(121, smartTurnWantsMore = true)?.reason)
    }

    @Test fun mergeWindowKeepsPauseAndBothSpeechSegmentsThenTrimsTrailingSilence() {
        val buffer = OmniDuplexTurnBuffer(sampleRateHz = 1_000, preRollMs = 2, maxTurnMs = 5_000,
            endpointSilenceMs = 300, mergeSilenceMs = 1_200)
        val pre = ByteArray(4) { 1 }
        val a = ByteArray(200) { 2 }
        val pause = ByteArray(1_200) { 0 }
        val b = ByteArray(200) { 3 }
        buffer.observe(pre, false, 0); buffer.observe(a, true, 10); buffer.begin(10)
        buffer.observe(pause, false, 610)
        assertNull(buffer.endpoint(700)); assertTrue(buffer.isActive())
        assertNull(buffer.endpoint(1_000)); assertTrue(buffer.isActive())
        buffer.observe(b, true, 1_210)
        buffer.observe(ByteArray(2_400) { 0 }, false, 2_410)
        assertNull(buffer.endpoint(2_000)); assertTrue(buffer.isActive())
        val endpoint = buffer.endpoint(2_410)
        assertEquals(OmniDuplexTurnBuffer.Reason.SILENCE, endpoint?.reason)
        assertEquals(2_410L, endpoint?.decisionAtMs)
        assertEquals(pre.size + a.size + pause.size + b.size + 600, endpoint?.pcm?.size)
        val aStart = endpoint.pcm.indices.first { i -> i + a.size <= endpoint.pcm.size && endpoint.pcm.copyOfRange(i, i + a.size).contentEquals(a) }
        val bStart = endpoint.pcm.indices.first { i -> i + b.size <= endpoint.pcm.size && endpoint.pcm.copyOfRange(i, i + b.size).contentEquals(b) }
        assertTrue(aStart < bStart)
    }

    @Test fun smartTurnExtensionStartsAtMergeDeadlineAndOnlyOnce() {
        val buffer = OmniDuplexTurnBuffer(sampleRateHz = 1_000, preRollMs = 2, maxTurnMs = 5_000,
            endpointSilenceMs = 300, mergeSilenceMs = 1_200)
        buffer.observe(ByteArray(200) { 7 }, true, 0); buffer.begin(0)
        assertNull(buffer.endpoint(1_200, smartTurnWantsMore = true))
        assertNull(buffer.endpoint(1_400, smartTurnWantsMore = true))
        assertEquals(OmniDuplexTurnBuffer.Reason.SILENCE, buffer.endpoint(1_500, smartTurnWantsMore = true)?.reason)
    }

    @Test fun audioCapSealsImmediatelyInsideMergeWindow() {
        val buffer = OmniDuplexTurnBuffer(sampleRateHz = 1_000, preRollMs = 1, maxTurnMs = 10,
            endpointSilenceMs = 300, mergeSilenceMs = 1_200)
        buffer.observe(ByteArray(20) { 4 }, true, 0)
        buffer.begin(0)
        buffer.observe(ByteArray(20) { 0 }, false, 100)
        val endpoint = buffer.endpoint(100)
        assertEquals(OmniDuplexTurnBuffer.Reason.AUDIO_CAP, endpoint?.reason)
        assertEquals(100L, endpoint?.decisionAtMs)
    }

    @Test fun pumpStillStartsInterruptingTurnAfterConfirmedBargeIn() = runBlocking {
        var now = -120L
        var bargeIns = 0
        val input = object : AudioInput {
            override val sampleRateHz = 16_000
            override val channelCount = 1
            override fun chunks(): Flow<ByteArray> = flowOf(ByteArray(640), ByteArray(640), ByteArray(640))
            override suspend fun start() = Unit
            override suspend fun stop() = Unit
        }
        val capture = OmniDuplexCapture(
            input = input, scope = this,
            createVad = { object : SpeechDetector {
                override fun accept(pcm: ByteArray) = SpeechDecision(true, 1f)
                override fun close() = Unit
            } },
            assistantActive = { true }, onBargeIn = { bargeIns++ },
            nowMs = { now.also { now += 120 } },
        )
        capture.start()
        val started = withTimeout(2_000) {
            capture.events.first { it is OmniDuplexCapture.Event.SpeechTurnStarted }
        } as OmniDuplexCapture.Event.SpeechTurnStarted
        assertTrue(started.interruptedAssistantResponse)
        assertEquals(1, bargeIns)
        capture.stop()
    }

    private fun pcm(samples: Int, seed: Int): ByteArray {
        var state = seed
        val result = ByteArray(samples * 2)
        repeat(samples) { index ->
            state = state * 1103515245 + 12345
            putSample(result, index, (state shr 16).toShort())
        }
        return result
    }

    private fun sample(pcm: ByteArray, index: Int): Short =
        ((pcm[index * 2].toInt() and 0xff) or (pcm[index * 2 + 1].toInt() shl 8)).toShort()

    private fun putSample(pcm: ByteArray, index: Int, value: Short) {
        pcm[index * 2] = value.toByte()
        pcm[index * 2 + 1] = (value.toInt() shr 8).toByte()
    }
}
