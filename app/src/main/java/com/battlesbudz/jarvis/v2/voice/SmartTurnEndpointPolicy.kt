package com.battlesbudz.jarvis.v2.voice

/** Endpoint arbitration only. The capture owner still retains and drains every admitted byte. */
internal object SmartTurnEndpointPolicy {
    // Reuse existing complete/stable and explicit-hesitation acoustic margins. These are
    // bounded product policy, not a claim of calibrated model confidence or phone latency.
    const val COMPLETE_SILENCE_MS = 350L
    const val CONTINUE_SILENCE_MS = 2500L
    /** Legacy fixed-endpoint route retains its original longer pause bound. */
    const val LEGACY_CONTINUE_SILENCE_MS = 3500L
    const val EXPLICIT_INCOMPLETE_SILENCE_MS = 3500L

    const val FUSED_FLOOR_MS = 300L
    const val FUSED_CEILING_MS = 600L
    const val FUSED_VETO_PROBABILITY = 0.02f
    const val FUSED_COMPLETE_PROBABILITY = 0.5f
    const val CUE_FUSED_TRANSCRIPT_COMPLETE = "fused_transcript_complete"
    const val CUE_FUSED_CEILING = "fused_ceiling"

    enum class TranscriptCompleteness { COMPLETE, INCOMPLETE, UNKNOWN }
    data class FusedDecision(val decision: AdaptiveTurnEnd.Decision,
        val completeness: TranscriptCompleteness, val factor: String?, val bound: String?)

    /** Pinned Pipecat v3.2 semantics; this threshold is not Jarvis calibration. */
    fun modelState(probability: Float): CaptureEndpointState {
        require(probability.isFinite() && probability in 0f..1f)
        return if (probability > 0.5f) CaptureEndpointState.COMPLETE else CaptureEndpointState.CONTINUE
    }

    /**
     * [bindVerdict] is the Whisper/ASR-authoritative route: a COMPLETE verdict is the
     * endpoint authority there, and [eligible] is the input-sanity eligibility from
     * [NativePauseEndpointPolicy.smartTurnSanity] (speech existed; the model snapshot
     * covers the speech span). The native-audio route passes bindVerdict = false and
     * keeps the full native eligibility conjunction plus the byte-exact raw-coverage
     * clauses below: its snapshot must cover every collected byte, because no
     * recognizer finalization stands behind that route's endpoint.
     */
    fun decision(fallback: AdaptiveTurnEnd.Decision, decision: CaptureEndpointDecision,
                 eligible: NativePauseEndpointPolicy.Eligibility, routeAllowed: Boolean,
                 raw: RawVadCoverage?, collectedBytes: Long, silenceMs: Long,
                 lastSpeechSample: Long, bindVerdict: Boolean): AdaptiveTurnEnd.Decision {
        if (!routeAllowed) return fallback
        val state = decision.state
        if (state == CaptureEndpointState.CONTINUE) {
            return AdaptiveTurnEnd.Decision(maxOf(fallback.silenceMs, LEGACY_CONTINUE_SILENCE_MS), "smart_turn_continue")
        }
        if (state != CaptureEndpointState.COMPLETE || !eligible.allowed) return fallback
        val modelThrough = decision.modelThroughSample ?: return fallback
        if (modelThrough * 2 > collectedBytes) return fallback
        if (bindVerdict) {
            // Sanity already established the snapshot covers the speech span; later
            // retained bytes are the pause itself and need no byte-exact coverage.
            if (modelThrough < lastSpeechSample) return fallback
        } else {
            // The model snapshot may precede this boundary by classified quiet audio only.
            // Never infer silence for an unclassified suffix, cached probability, or time gap.
            val modelCoversAll = modelThrough * 2 == collectedBytes
            // COMPLETE covers every byte of its own snapshot, including a partial Silero frame.
            // Any later retained bytes need actual complete raw quiet classification, never padding.
            if (!modelCoversAll && (raw == null || raw.receivedPcmBytes != collectedBytes ||
                    raw.classifiedThroughSample * 2 != collectedBytes || raw.quietFromSample > modelThrough)) return fallback
        }
        if (silenceMs < COMPLETE_SILENCE_MS) return fallback
        return AdaptiveTurnEnd.Decision(minOf(fallback.silenceMs, COMPLETE_SILENCE_MS), "smart_turn_complete")
    }

    /**
     * Input sanity for a verdict under fused endpoint arbitration. [eligible]
     * is [NativePauseEndpointPolicy.smartTurnSanity] on every route — real
     * speech existed and the model snapshot covers the speech span it judged.
     * Later retained bytes are the pause itself and need no byte-exact
     * coverage: the capture owner's finalization drain, not this policy,
     * protects unclassified audio behind the seal.
     */
    fun saneVerdict(decision: CaptureEndpointDecision,
                    eligible: NativePauseEndpointPolicy.Eligibility,
                    collectedBytes: Long, lastSpeechSample: Long): Boolean {
        if (!eligible.allowed) return false
        val modelThrough = decision.modelThroughSample ?: return false
        if (modelThrough * 2 > collectedBytes) return false
        return modelThrough >= lastSpeechSample
    }

    fun transcriptCompleteness(cue: String): TranscriptCompleteness = when (cue) {
        "complete_and_stable", "transcript_settling" -> TranscriptCompleteness.COMPLETE
        "unfinished", "explicit_hesitation" -> TranscriptCompleteness.INCOMPLETE
        else -> TranscriptCompleteness.UNKNOWN
    }

    /** Fuses sane current-pause model evidence, adaptive transcript cues and bounded timing. */
    fun fusedDecision(decision: CaptureEndpointDecision,
                      eligible: NativePauseEndpointPolicy.Eligibility,
                      collectedBytes: Long, lastSpeechSample: Long,
                      completeness: TranscriptCompleteness, silenceMs: Long): FusedDecision {
        val probability = decision.probability?.takeIf { it.isFinite() && it in 0f..1f }?.takeIf {
            decision.state == CaptureEndpointState.COMPLETE || decision.state == CaptureEndpointState.CONTINUE
        }?.takeIf { saneVerdict(decision, eligible, collectedBytes, lastSpeechSample) }
        val positiveProbability = probability != null && probability > FUSED_COMPLETE_PROBABILITY
        val negativeProbability = probability != null && probability <= FUSED_VETO_PROBABILITY
        val positiveTranscript = completeness == TranscriptCompleteness.COMPLETE
        val negativeTranscript = completeness == TranscriptCompleteness.INCOMPLETE
        val positive = positiveProbability || positiveTranscript
        val negative = negativeProbability || negativeTranscript
        val conflict = positive && negative
        if (positive && !negative) {
            val factor = when {
                positiveProbability && positiveTranscript -> "probability_and_transcript"
                positiveProbability -> "probability"
                else -> "transcript"
            }
            // A complete verdict is tied to the end of speech, even if its
            // inference finishes after the no-signal ceiling has elapsed.
            return FusedDecision(AdaptiveTurnEnd.Decision(FUSED_FLOOR_MS,
                if (positiveProbability) "smart_turn_complete" else CUE_FUSED_TRANSCRIPT_COMPLETE),
                completeness, factor, "floor")
        }
        if (silenceMs < FUSED_CEILING_MS) return FusedDecision(
            AdaptiveTurnEnd.Decision(FUSED_CEILING_MS, "fused_wait"), completeness, null, null)
        if (negative) {
            val factor = if (conflict) "continue_conflict" else when {
                negativeProbability -> "continue_probability"
                else -> "continue_transcript"
            }
            val continueMs = if (negativeTranscript) EXPLICIT_INCOMPLETE_SILENCE_MS else CONTINUE_SILENCE_MS
            return FusedDecision(AdaptiveTurnEnd.Decision(continueMs, "smart_turn_continue"),
                completeness, factor, "continue")
        }
        val factor = if (probability != null) "ceiling_probability_uncommitted" else "ceiling_no_signals"
        return FusedDecision(AdaptiveTurnEnd.Decision(FUSED_CEILING_MS, CUE_FUSED_CEILING),
            completeness, factor, "ceiling")
    }

    /** A timestamp gap or unclassified suffix cannot spend CONTINUE's protection.
     * Require the current collector boundary to be fully classified, including the last sample. */
    fun silenceEvidenceMs(endpoint: AdaptiveTurnEnd.Decision, raw: RawVadCoverage?,
                          collectedBytes: Long, lastSpeechSample: Long, captureSilenceMs: Long): Long {
        if (endpoint.cue != "smart_turn_continue") {
            return if (endpoint.cue == "smart_turn_complete" ||
                endpoint.cue == CUE_FUSED_TRANSCRIPT_COMPLETE ||
                endpoint.cue == CUE_FUSED_CEILING) minOf(captureSilenceMs, endpoint.silenceMs)
            else captureSilenceMs
        }
        if (raw == null || raw.receivedPcmBytes != collectedBytes || collectedBytes % 2 != 0L ||
            raw.classifiedThroughSample != collectedBytes / 2 || raw.quietFromSample < 0 ||
            raw.quietFromSample > raw.classifiedThroughSample || lastSpeechSample < 0) return 0
        val quietSamples = (raw.classifiedThroughSample - maxOf(raw.quietFromSample, lastSpeechSample)).coerceAtLeast(0)
        return minOf(captureSilenceMs, endpoint.silenceMs, quietSamples / 16).coerceAtLeast(0)
    }

    fun permitsSpeculation(state: CaptureEndpointState): Boolean =
        state == CaptureEndpointState.FALLBACK || state == CaptureEndpointState.COMPLETE
}
