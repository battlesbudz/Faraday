package com.battlesbudz.jarvis.v2.voice

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ReplyInterruptionTest {
    @Test fun verifiedFarewellDuringPlaybackEndsCallEvenWithoutAudio() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var stopped = 0
        val outcome = withTimeout(2000) {
            runInterruptibleReply(
                reply = { started.complete(Unit); awaitCancellation() },
                listen = { confirmed ->
                    started.await(); confirmed()
                    CapturedVoiceTurn("Stop listening.", byteArrayOf())
                }, stopReply = { stopped++ })
        }
        assertEquals(1, stopped)
        val interrupted = outcome as ReplyOutcome.Interrupted
        assertTrue(interrupted.correction.wav.isEmpty())
        assertTrue(interrupted.endsCallSegment)
    }

    @Test fun unverifiedOrQuotedFarewellAndStopReplyKeepCall() {
        for (correction in listOf(
            CapturedVoiceTurn("stop listening", byteArrayOf(), recognitionIssue = "incomplete_audio"),
            CapturedVoiceTurn("Explain what stop listening means", byteArrayOf()),
            CapturedVoiceTurn("\"stop listening\"", byteArrayOf()),
            CapturedVoiceTurn("stop speaking", byteArrayOf()),
            CapturedVoiceTurn("", byteArrayOf())
        )) assertFalse(ReplyOutcome.Interrupted(correction).endsCallSegment)
    }

    @Test fun correctionCancelsReplyOnceAndRetainsItsAudio() = runBlocking {
        var stopped = 0
        var cancelled = false
        val replyStarted = CompletableDeferred<Unit>()
        val audio = byteArrayOf(1, 2, 3, 4)
        val outcome = withTimeout(2000) {
            runInterruptibleReply(
                reply = { replyStarted.complete(Unit); try { awaitCancellation() } finally { cancelled = true } },
                listen = { confirmed -> replyStarted.await(); confirmed(); CapturedVoiceTurn("Open YouTube", audio) },
                stopReply = { stopped++ })
        }
        assertTrue(cancelled)
        assertEquals(1, stopped)
        assertTrue(outcome is ReplyOutcome.Interrupted)
        assertArrayEquals(audio, (outcome as ReplyOutcome.Interrupted).correction.wav)
    }
    @Test fun capturedFinalKeepsStableAdmissionIdentityWhenDeferred() {
        val captured = CapturedVoiceTurn("Open YouTube", byteArrayOf(9))
        val deferred = captured.copy()
        assertEquals(captured.utteranceId, deferred.utteranceId)
    }

    @Test fun spokenCorrectionKeepsItsActualSpeechEndAcrossDeferral() {
        val captured = CapturedVoiceTurn("Open YouTube", byteArrayOf(1), speechEndedAtMs = 1234L)
        assertEquals(1234L, captured.copy().speechEndedAtMs)
        assertNull(CapturedVoiceTurn("typed", byteArrayOf(), origin = TranscriptOrigin.TYPED).speechEndedAtMs)
    }

    @Test fun normalReplyCancelsAndClosesUnusedListener() = runBlocking {
        val listening = CompletableDeferred<Unit>()
        var listenerClosed = false
        val outcome = runInterruptibleReply(
            reply = { listening.await(); "done" },
            listen = { listening.complete(Unit); try { awaitCancellation() } finally { listenerClosed = true } },
            stopReply = { error("No interruption") })
        assertEquals(ReplyOutcome.Finished("done"), outcome)
        assertTrue(listenerClosed)
    }
    @Test fun manualStopCancelsBothSidesWithoutReturningCorrection() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        var closed = false
        val job = launch {
            runInterruptibleReply(reply = { awaitCancellation() },
                listen = { ready.complete(Unit); try { awaitCancellation() } finally { closed = true } },
                stopReply = {})
        }
        ready.await()
        job.cancelAndJoin()
        assertTrue(closed)
    }
    @Test fun completionDoesNotHoldListenerForAnotherKeyword() = runBlocking {
        val listening = CompletableDeferred<Unit>()
        val outcome = withTimeout(250) {
            runInterruptibleReply(
                reply = { listening.await(); "done" },
                listen = { listening.complete(Unit); awaitCancellation() },
                stopReply = { fail("Natural completion is not interruption") })
        }
        assertEquals(ReplyOutcome.Finished("done"), outcome)
    }
    @Test fun captureCompletedBeforeAudibleReplyBecomesOrdinaryFollowupWithoutStoppingReply() = runBlocking {
        var stopped = 0
        val correction = CapturedVoiceTurn("unverified machine transcript", byteArrayOf(1, 2, 3, 4))
        val outcome = runInterruptibleReply(
            reply = { delay(10); "answer completed" },
            listen = { correction },
            stopReply = { stopped++ })
        assertEquals(0, stopped)
        val finished = outcome as ReplyOutcome.Finished
        assertEquals("answer completed", finished.value)
        assertEquals(correction, finished.followup)
    }

    @Test fun wordBearingPartialAndCompletionBeforeAudiblePlaybackAreOrdinaryFollowup() = runBlocking {
        val playbackStarted = CompletableDeferred<Unit>()
        val marks = mutableListOf<String>()
        var stopped = 0
        val completion = CapturedVoiceTurn("unverified machine transcript at completion", byteArrayOf(1, 2, 3, 4))
        val outcome = runInterruptibleReply(
            // The reply is still playing when the capture completes, but it
            // does complete: Finished carries the reply's own result, so no
            // outcome can exist before then (the production handoff path
            // awaits the reply the same way). A never-completing reply here
            // deadlocked this test and stalled the full suite.
            reply = { playbackStarted.complete(Unit); delay(50); "answer completed" },
            listen = { confirm ->
                playbackStarted.await()
                val hasAudiblePlayback = false
                val partial = "unverified machine partial transcript"
                if (hasAudiblePlayback && partial.isNotBlank()) {
                    marks += "INTERRUPTION_CONFIRMED"
                    marks += "PLAYBACK_STOP_REQUESTED"
                    confirm()
                }
                if (hasAudiblePlayback && completion.transcript.isNotBlank()) {
                    marks += "INTERRUPTION_CONFIRMED"
                    marks += "PLAYBACK_STOP_REQUESTED"
                    confirm()
                }
                completion
            },
            stopReply = { stopped++ })

        assertEquals(0, stopped)
        assertTrue(marks.isEmpty())
        val finished = outcome as ReplyOutcome.Finished
        assertEquals("answer completed", finished.value)
        assertNotNull(finished.followup)
        assertEquals(completion, finished.followup)
    }
    @Test fun confirmationAtReplyCompletionWinsAndRetainsCorrectionOnce() = runBlocking {
        val replyDone = CompletableDeferred<String>()
        var stopped = 0
        val outcome = runInterruptibleReply(
            reply = { replyDone.await() },
            listen = { confirmed ->
                // Both await clauses become ready in the same dispatcher turn.
                replyDone.complete("done")
                confirmed()
                CapturedVoiceTurn("Actually use the other one", byteArrayOf(7))
            },
            stopReply = { stopped++ })
        assertEquals(1, stopped)
        assertEquals("Actually use the other one", (outcome as ReplyOutcome.Interrupted).correction.transcript)
    }
}
