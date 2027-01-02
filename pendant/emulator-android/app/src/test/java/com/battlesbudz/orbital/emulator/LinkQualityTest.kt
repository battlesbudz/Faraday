package com.battlesbudz.orbital.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LinkQualityTest {
    @Test fun latencyStaysInsideTheRequestedBand() {
        val quality = LinkQuality(latencyMs = 10, jitterMs = 40, lossPercent = 0)
        repeat(40) {
            val delay = quality.delayMs(Random(it))
            assertTrue(delay in 60..300)
        }
        quality.latencyMs = 400
        assertEquals(300, quality.delayMs(Random(1)))
    }

    @Test fun loopbackPortIsPrivate() {
        assertEquals(17820, LoopbackServer.PORT)
    }
}
