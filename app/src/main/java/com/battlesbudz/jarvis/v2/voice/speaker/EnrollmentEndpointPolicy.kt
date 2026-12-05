package com.battlesbudz.jarvis.v2.voice.speaker

import com.battlesbudz.jarvis.v2.voice.SpeechDecision

internal class EnrollmentEndpointPolicy(
    private val minSpeechSamples: Int = 12_800, // Let slow readers finish before silence can end capture.
    private val endpointSilenceSamples: Int = 16_000, // Require a full second of trailing silence to end a phrase.
    private val maxSamples: Int = 240_000, // Bound capture time if speech never ends.
    private val noSpeechLimitSamples: Int = 128_000, // Stop waiting after eight seconds without confirmed speech.
) {
    private var samplesSinceSpeech = 0

    var totalSamples: Int = 0
        private set

    var speechSamples: Int = 0
        private set

    fun accept(decision: SpeechDecision, chunkSamples: Int): Boolean {
        totalSamples += chunkSamples
        val creditedSpeechSamples = decision.speechSamples ?: 0
        speechSamples += creditedSpeechSamples
        samplesSinceSpeech = if (creditedSpeechSamples > 0 || decision.isSpeech) {
            0
        } else {
            samplesSinceSpeech + chunkSamples
        }

        return (speechSamples >= minSpeechSamples && samplesSinceSpeech >= endpointSilenceSamples) ||
            totalSamples >= maxSamples ||
            (speechSamples == 0 && totalSamples >= noSpeechLimitSamples)
    }
}
