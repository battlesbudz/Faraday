package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SmartTurnFusedEndpointPolicyTest {
    private val eligible = NativePauseEndpointPolicy.smartTurnSanity(true, 8_000, 7_000)

    private fun evaluate(
        probability: Float?,
        completeness: SmartTurnEndpointPolicy.TranscriptCompleteness,
        silenceMs: Long,
        sane: Boolean = true
    ) = SmartTurnEndpointPolicy.fusedDecision(
        decision = CaptureEndpointDecision(
            state = when (probability) {
                null -> CaptureEndpointState.FALLBACK
                else -> if (probability > 0.5f) CaptureEndpointState.COMPLETE else CaptureEndpointState.CONTINUE
            },
            modelThroughSample = 8_000,
            probability = probability
        ),
        eligible = if (sane) eligible else NativePauseEndpointPolicy.smartTurnSanity(false, 8_000, 7_000),
        collectedBytes = 16_000,
        lastSpeechSample = 7_000,
        completeness = completeness,
        silenceMs = silenceMs
    )

    @Test fun mapsAdaptiveCuesToCompleteness() {
        for (cue in listOf("complete_and_stable", "transcript_settling"))
            assertEquals(SmartTurnEndpointPolicy.TranscriptCompleteness.COMPLETE,
                SmartTurnEndpointPolicy.transcriptCompleteness(cue))
        for (cue in listOf("unfinished", "explicit_hesitation"))
            assertEquals(SmartTurnEndpointPolicy.TranscriptCompleteness.INCOMPLETE,
                SmartTurnEndpointPolicy.transcriptCompleteness(cue))
        for (cue in listOf("uncertain", "no_transcript", "other"))
            assertEquals(SmartTurnEndpointPolicy.TranscriptCompleteness.UNKNOWN,
                SmartTurnEndpointPolicy.transcriptCompleteness(cue))
    }

    @Test fun positiveSignalsEndAtFloorOnlyWithoutNegativeEvidence() {
        val completeTranscript = evaluate(null, SmartTurnEndpointPolicy.TranscriptCompleteness.COMPLETE, 0)
        assertEquals(AdaptiveTurnEnd.Decision(300, "fused_transcript_complete"), completeTranscript.decision)
        assertEquals("transcript", completeTranscript.factor)
        assertEquals("floor", completeTranscript.bound)

        val completeProbability = evaluate(.9f, SmartTurnEndpointPolicy.TranscriptCompleteness.UNKNOWN, 300)
        assertEquals(AdaptiveTurnEnd.Decision(300, "smart_turn_complete"), completeProbability.decision)
        assertEquals("probability", completeProbability.factor)

        val both = evaluate(.9f, SmartTurnEndpointPolicy.TranscriptCompleteness.COMPLETE, 600)
        assertEquals("probability_and_transcript", both.factor)
        assertEquals(AdaptiveTurnEnd.Decision(300, "smart_turn_complete"), both.decision)
        assertEquals("floor", both.bound)
    }

    @Test fun absentWeakAndNegativeSignalsWaitBeforeCeiling() {
        val completeness = SmartTurnEndpointPolicy.TranscriptCompleteness.UNKNOWN
        for (probability in listOf(null, .02f, .34f, .5f)) {
            val result = evaluate(probability, completeness, 599)
            assertEquals(AdaptiveTurnEnd.Decision(600, "fused_wait"), result.decision)
        }
        assertEquals("fused_wait", evaluate(.01f, completeness, 300).decision.cue)
    }

    @Test fun probabilityCompletenessAndTimingSignalMatrix() {
        val probabilities = listOf(null, .01f, .34f, .9f)
        val transcriptStates = SmartTurnEndpointPolicy.TranscriptCompleteness.values()
        for (probability in probabilities) for (completeness in transcriptStates) {
            val probabilityPositive = probability != null && probability > .5f
            val probabilityNegative = probability != null && probability <= .02f
            val positive = probabilityPositive || completeness == SmartTurnEndpointPolicy.TranscriptCompleteness.COMPLETE
            val negative = probabilityNegative || completeness == SmartTurnEndpointPolicy.TranscriptCompleteness.INCOMPLETE
            for (silence in listOf(299L, 300L, 600L)) {
                val result = evaluate(probability, completeness, silence)
                val expectedCue = when {
                    silence < 600 && positive && !negative -> if (probabilityPositive) "smart_turn_complete" else "fused_transcript_complete"
                    silence < 600 -> "fused_wait"
                    positive && !negative -> if (probabilityPositive) "smart_turn_complete" else "fused_transcript_complete"
                    negative -> "smart_turn_continue"
                    else -> "fused_ceiling"
                }
                assertEquals("p=$probability completeness=$completeness silence=$silence", expectedCue,
                    result.decision.cue)
                val expectedTarget = when (expectedCue) {
                    "fused_wait", "fused_ceiling" -> 600L
                    "smart_turn_continue" -> if (completeness == SmartTurnEndpointPolicy.TranscriptCompleteness.INCOMPLETE)
                        SmartTurnEndpointPolicy.EXPLICIT_INCOMPLETE_SILENCE_MS else SmartTurnEndpointPolicy.CONTINUE_SILENCE_MS
                    else -> 300L
                }
                assertEquals("p=$probability completeness=$completeness silence=$silence", expectedTarget,
                    result.decision.silenceMs)
            }
        }
    }

    @Test fun ceilingRendersWeakAndAbsentSignalsOrContinuesOnNegativeSignals() {
        val unknown = SmartTurnEndpointPolicy.TranscriptCompleteness.UNKNOWN
        val noSignals = evaluate(null, unknown, 600)
        assertEquals(AdaptiveTurnEnd.Decision(600, "fused_ceiling"), noSignals.decision)
        assertEquals("ceiling_no_signals", noSignals.factor)
        assertEquals("ceiling", noSignals.bound)

        val uncommitted = evaluate(.34f, unknown, 600)
        assertEquals(AdaptiveTurnEnd.Decision(600, "fused_ceiling"), uncommitted.decision)
        assertEquals("ceiling_probability_uncommitted", uncommitted.factor)

        val probabilityContinue = evaluate(.02f, unknown, 600)
        assertEquals(AdaptiveTurnEnd.Decision(2500, "smart_turn_continue"), probabilityContinue.decision)
        assertEquals("continue_probability", probabilityContinue.factor)

        val transcriptContinue = evaluate(null, SmartTurnEndpointPolicy.TranscriptCompleteness.INCOMPLETE, 600)
        assertEquals("continue_transcript", transcriptContinue.factor)
        assertEquals(AdaptiveTurnEnd.Decision(3500, "smart_turn_continue"), transcriptContinue.decision)
    }

    @Test fun strongPositiveAndNegativeConflictsWaitThenContinueAtCeiling() {
        for ((probability, completeness) in listOf(
            .9f to SmartTurnEndpointPolicy.TranscriptCompleteness.INCOMPLETE,
            .01f to SmartTurnEndpointPolicy.TranscriptCompleteness.COMPLETE
        )) {
            val waiting = evaluate(probability, completeness, 450)
            assertEquals(AdaptiveTurnEnd.Decision(600, "fused_wait"), waiting.decision)
            val ceiling = evaluate(probability, completeness, 600)
            assertEquals(AdaptiveTurnEnd.Decision(
                if (completeness == SmartTurnEndpointPolicy.TranscriptCompleteness.INCOMPLETE) 3500 else 2500,
                "smart_turn_continue"), ceiling.decision)
            assertEquals("continue_conflict", ceiling.factor)
        }
    }

    @Test fun sanityFailedAcousticProbabilityIsAbsent() {
        val result = evaluate(.9f, SmartTurnEndpointPolicy.TranscriptCompleteness.UNKNOWN, 600, sane = false)
        assertEquals(AdaptiveTurnEnd.Decision(600, "fused_ceiling"), result.decision)
        assertEquals("ceiling_no_signals", result.factor)
    }

    @Test fun endpointSilenceIsBoundedByTheDecisionEvenWhenFramesArriveLate() {
        assertEquals(300L, SmartTurnEndpointPolicy.silenceEvidenceMs(
            AdaptiveTurnEnd.Decision(300, "smart_turn_complete"), null, 16_000, 8_000, 1_094))
        assertEquals(600L, SmartTurnEndpointPolicy.silenceEvidenceMs(
            AdaptiveTurnEnd.Decision(600, "fused_ceiling"), null, 16_000, 8_000, 1_094))
    }
}
