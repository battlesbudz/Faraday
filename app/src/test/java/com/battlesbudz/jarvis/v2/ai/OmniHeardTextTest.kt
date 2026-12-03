package com.battlesbudz.jarvis.v2.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class OmniHeardTextTest {
    @Test fun trimsTextBlocksToPlayedSpeechFrames() {
        val firstBlock = (1..6).toList()
        val secondBlock = (7..12).toList()
        val trailingBlock = (13..15).toList()
        val sequence = firstBlock + List(12) { OmniSpeechTokens.AUDIO_OUT } +
            secondBlock + List(12) { OmniSpeechTokens.AUDIO_OUT } + trailingBlock

        assertEquals(emptyList<Int>(), OmniHeardText.heardTokenIds(sequence, 0))
        assertEquals(firstBlock, OmniHeardText.heardTokenIds(sequence, 1))
        assertEquals(firstBlock, OmniHeardText.heardTokenIds(sequence, 12))
        assertEquals(firstBlock + secondBlock, OmniHeardText.heardTokenIds(sequence, 13))
        assertEquals(firstBlock + secondBlock, OmniHeardText.heardTokenIds(sequence, 24))
        assertEquals(firstBlock + secondBlock, OmniHeardText.heardTokenIds(sequence, 10_000))
    }

    @Test fun textWithoutSpeechFramesIsNotHeard() {
        assertEquals(emptyList<Int>(), OmniHeardText.heardTokenIds(listOf(1, 2, 3), 1))
    }
}
