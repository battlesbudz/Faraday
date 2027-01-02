package com.battlesbudz.faraday.pendant.audio

import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import com.battlesbudz.faraday.pendant.session.PendantSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** Collects decoded pendant PCM so Faraday's AudioInput adapter can read 16 kHz chunks. */
class PendantPcmBridge(
    private val session: PendantSession,
    private val scope: CoroutineScope,
) {
    private val chunks = Channel<ByteArray>(64)
    private var job: Job? = null
    val sampleRateHz: Int = OrbitalProtocol.SAMPLE_RATE_HZ

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            session.startMic()
            session.pcm.collect { chunks.send(it) }
        }
    }

    suspend fun stop() {
        job?.cancel()
        job = null
        session.stopMic()
    }

    fun pcmChunks(): Flow<ByteArray> = flow {
        for (chunk in chunks) emit(chunk)
    }

    suspend fun playReply(pcm: ByteArray) {
        session.startSpeaker()
        session.sendSpeakerPcm(pcm)
    }
}
