package com.battlesbudz.faraday.pendant.meter

import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol

/** Counts GATT payload bytes and the longest gap between accepted mic packets. */
class ThroughputGapMeter(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var startedAtMs: Long? = null
    private var lastPacketAtMs: Long? = null
    var bytes: Long = 0
        private set
    var packets: Long = 0
        private set
    var longestGapMs: Long = 0
        private set

    @Synchronized
    fun reset() {
        startedAtMs = clockMs()
        lastPacketAtMs = null
        bytes = 0
        packets = 0
        longestGapMs = 0
    }

    @Synchronized
    fun onPacket(payloadBytes: Int) {
        val now = clockMs()
        if (startedAtMs == null) startedAtMs = now
        lastPacketAtMs?.let { previous ->
            val gap = now - previous
            if (gap > longestGapMs) longestGapMs = gap
        }
        lastPacketAtMs = now
        bytes += payloadBytes
        packets += 1
    }

    @Synchronized
    fun snapshot(): MeterSnapshot {
        val start = startedAtMs ?: clockMs()
        val elapsed = (clockMs() - start).coerceAtLeast(1)
        val kbps = (bytes * 8.0) / elapsed
        return MeterSnapshot(elapsed, bytes, packets, longestGapMs, kbps)
    }

    @Synchronized
    fun benchResult(requiredDurationMs: Long = OrbitalProtocol.BENCH_DURATION_MS.toLong()): BenchResult {
        val snap = snapshot()
        val durationOk = snap.elapsedMs >= requiredDurationMs
        val throughputOk = snap.kbps >= OrbitalProtocol.BENCH_MIN_KBPS
        val gapOk = snap.longestGapMs <= OrbitalProtocol.BENCH_MAX_GAP_MS
        return BenchResult(snap, durationOk && throughputOk && gapOk, durationOk, throughputOk, gapOk)
    }
}

data class MeterSnapshot(
    val elapsedMs: Long,
    val bytes: Long,
    val packets: Long,
    val longestGapMs: Long,
    val kbps: Double,
)

data class BenchResult(
    val snapshot: MeterSnapshot,
    val passed: Boolean,
    val durationOk: Boolean,
    val throughputOk: Boolean,
    val gapOk: Boolean,
)
