package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.*
import org.junit.Test

class RecognizedInterruptionWordsTest {
    @Test fun literalWordsRemainEligibleWithoutSpeakerIdentity() {
        assertEquals(listOf("no"), RecognizedInterruptionWords.words("No"))
        assertEquals(listOf("actually", "wait"), RecognizedInterruptionWords.words("Actually wait"))
    }

}
