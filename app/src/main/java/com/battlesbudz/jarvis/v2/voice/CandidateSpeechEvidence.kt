package com.battlesbudz.jarvis.v2.voice

/** Strong and admitted speech duration shared by endpoint admission and the barge pause gate. */
internal class CandidateSpeechEvidence {
    data class Snapshot(val admittedMs: Long, val strongMs: Long)
    private var admittedBytes = 0L
    private var strongBytes = 0L
    fun observe(bytes: Int, decision: SpeechDecision) {
        if (decision.isSpeech) {
            admittedBytes += decision.speechSamples?.times(2) ?: bytes
            strongBytes += decision.strongSpeechSamples?.times(2) ?: if (decision.probability >= .8f) bytes else 0
        }
    }
    fun snapshot() = Snapshot(admittedBytes / 32, strongBytes / 32)
    fun reset() { admittedBytes = 0; strongBytes = 0 }
}

