package com.battlesbudz.jarvis.v2.voice

import com.battlesbudz.faraday.pendant.audio.PendantPcmBridge
import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import kotlinx.coroutines.flow.Flow

/** Feeds decoded pendant microphone PCM into Faraday's existing AudioInput path. */
class PendantAudioInput(
    private val bridge: PendantPcmBridge,
) : AudioInput {
    override val sampleRateHz: Int = OrbitalProtocol.SAMPLE_RATE_HZ
    override val channelCount: Int = 1

    override fun chunks(): Flow<ByteArray> = bridge.pcmChunks()

    override suspend fun start() {
        bridge.start()
    }

    override suspend fun stop() {
        bridge.stop()
    }
}
