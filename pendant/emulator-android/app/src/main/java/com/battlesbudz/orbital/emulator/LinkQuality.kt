package com.battlesbudz.orbital.emulator

import kotlin.random.Random

/** Injected loopback impairment. Latency stays inside the requested 60-300 ms band. */
class LinkQuality(
    var latencyMs: Int = 60,
    var jitterMs: Int = 0,
    var lossPercent: Int = 0,
) {
    fun delayMs(random: Random = Random.Default): Int {
        val base = latencyMs.coerceIn(60, 300)
        val jitter = if (jitterMs <= 0) 0 else random.nextInt(-jitterMs, jitterMs + 1)
        return (base + jitter).coerceIn(60, 300)
    }

    fun drop(random: Random = Random.Default): Boolean =
        lossPercent > 0 && random.nextInt(100) < lossPercent.coerceIn(0, 100)
}
