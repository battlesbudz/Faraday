package com.battlesbudz.jarvis.v2.voice.solovoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SoloVoiceEqTest {
    @Test fun derivesAlphaFromCentroidAndClamps() {
        assertEquals(1.27f, SoloVoiceEq.deriveAlpha(339f), 0.02f)
        assertEquals(0f, SoloVoiceEq.deriveAlpha(1100f), 0.001f)
        assertEquals(1.6f, SoloVoiceEq.deriveAlpha(10f), 0.001f)
        assertEquals(0f, SoloVoiceEq.deriveAlpha(20_000f), 0.001f)
    }

    @Test fun shelfCascadeBrightensMuffledSignal() {
        val signal = FloatArray(16_000) { i ->
            (sin(2 * PI * 150 * i / 16_000) + 0.025 * sin(2 * PI * 2400 * i / 16_000)).toFloat()
        }
        val before = SoloVoiceEq.spectrumStats(signal).centroidHz
        val after = SoloVoiceEq.spectrumStats(SoloVoiceEq(1.25f).process(signal)).centroidHz
        assertTrue("Expected EQ centroid to rise ($before -> $after)", after > before)
    }

    @Test fun spectrumStatsFindsSineFrequencyAndBand() {
        val frequency = 1500
        val sine = FloatArray(8192) { i -> (0.4 * sin(2 * PI * frequency * i / 16_000)).toFloat() }
        val stats = SoloVoiceEq.spectrumStats(sine)
        assertEquals(frequency.toFloat(), stats.centroidHz, 18f)
        assertTrue(stats.band1kTo3k > 0.9f)
        assertEquals(0f, stats.below300, 0.01f)
        assertTrue(stats.frames > 0)
    }

    @Test fun streamingFilterStateMatchesSinglePass() {
        val signal = FloatArray(12_345) { i ->
            (0.3 * sin(2 * PI * 220 * i / 16_000) + 0.1 * sin(2 * PI * 3200 * i / 16_000)).toFloat()
        }
        val wholeEq = SoloVoiceEq(0.9f)
        val whole = wholeEq.process(signal)
        val chunkedEq = SoloVoiceEq(0.9f)
        val chunked = FloatArray(signal.size)
        var offset = 0
        for (length in listOf(1, 17, 512, 1600, 2048, 4096, 4071)) {
            if (offset == signal.size) break
            val end = minOf(signal.size, offset + length)
            chunkedEq.process(signal.copyOfRange(offset, end)).copyInto(chunked, offset)
            offset = end
        }
        if (offset < signal.size) chunkedEq.process(signal.copyOfRange(offset, signal.size)).copyInto(chunked, offset)
        assertEquals(whole.size, chunked.size)
        for (i in whole.indices) assertEquals(whole[i], chunked[i], 0f)
    }
}
