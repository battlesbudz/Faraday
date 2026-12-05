package com.battlesbudz.jarvis.v2.voice.speaker

import com.battlesbudz.jarvis.v2.voice.SpeechDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnrollmentEndpointPolicyTest {
    private val speech = SpeechDecision(isSpeech = true, probability = 1f, speechSamples = 1_600)
    private val silence = SpeechDecision(isSpeech = false, probability = 0f, speechSamples = 0)

    @Test
    fun slowSpeakerIsNotCutMidPhrase() {
        val policy = EnrollmentEndpointPolicy()

        repeat(4) {
            repeat(6) {
                assertFalse(policy.accept(speech, 1_600))
            }
            repeat(4) {
                assertFalse(policy.accept(silence, 1_600))
            }
        }
        val phraseSamples = policy.totalSamples
        assertTrue("Phrase should exceed the old three-second window.", phraseSamples > 3 * 16_000)

        repeat(9) {
            assertFalse(policy.accept(silence, 1_600))
        }
        assertTrue(policy.accept(silence, 1_600))
        assertEquals(10 * 1_600, policy.totalSamples - phraseSamples)
    }

    @Test
    fun coughDoesNotCompleteTheStep() {
        val policy = EnrollmentEndpointPolicy()
        repeat(3) { assertFalse(policy.accept(speech, 1_600)) }

        while (policy.totalSamples < 240_000 - 1_600) {
            assertFalse(policy.accept(silence, 1_600))
        }
        assertEquals(4_800, policy.speechSamples)
        assertTrue(policy.accept(silence, 1_600))
        assertEquals(240_000, policy.totalSamples)
    }

    @Test
    fun continuousSpeechStopsAtTheCap() {
        val policy = EnrollmentEndpointPolicy()

        repeat(149) {
            assertFalse(policy.accept(speech, 1_600))
        }
        assertTrue(policy.accept(speech, 1_600))
        assertEquals(240_000, policy.totalSamples)
    }

    @Test
    fun silenceOnlyStopsAtTheNoSpeechLimit() {
        val policy = EnrollmentEndpointPolicy()

        repeat(79) {
            assertFalse(policy.accept(silence, 1_600))
        }
        assertTrue(policy.accept(silence, 1_600))
        assertEquals(128_000, policy.totalSamples)
    }
}
