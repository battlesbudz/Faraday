package com.battlesbudz.faraday.pendant.codec

import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import org.concentus.OpusApplication
import org.concentus.OpusDecoder
import org.concentus.OpusEncoder
import org.concentus.OpusSignal

/** 16 kHz mono Opus encode/decode for 20 ms pendant frames. */
class OpusCodec(
    sampleRateHz: Int = OrbitalProtocol.SAMPLE_RATE_HZ,
    bitrate: Int = OrbitalProtocol.OPUS_BITRATE,
) {
    private val encoder = OpusEncoder(sampleRateHz, 1, OpusApplication.OPUS_APPLICATION_VOIP).apply {
        setBitrate(bitrate)
        setComplexity(5)
        setSignalType(OpusSignal.OPUS_SIGNAL_VOICE)
    }
    private val decoder = OpusDecoder(sampleRateHz, 1)
    private val encodeOut = ByteArray(400)
    private val decodeOut = ShortArray(OrbitalProtocol.FRAME_SAMPLES * 2)

    fun encode(pcm: ShortArray): ByteArray {
        require(pcm.size == OrbitalProtocol.FRAME_SAMPLES) { "Opus frames are 20 ms of 16 kHz mono PCM." }
        val length = encoder.encode(pcm, 0, pcm.size, encodeOut, 0, encodeOut.size)
        return encodeOut.copyOf(length)
    }

    fun decode(opus: ByteArray): ShortArray {
        val samples = decoder.decode(opus, 0, opus.size, decodeOut, 0, OrbitalProtocol.FRAME_SAMPLES, false)
        return decodeOut.copyOf(samples)
    }

    fun decodePlc(): ShortArray {
        val samples = decoder.decode(null, 0, 0, decodeOut, 0, OrbitalProtocol.FRAME_SAMPLES, false)
        return decodeOut.copyOf(samples)
    }

    companion object {
        fun pcmBytesToShorts(pcm: ByteArray): ShortArray {
            val out = ShortArray(pcm.size / 2)
            var i = 0
            while (i < out.size) {
                val lo = pcm[i * 2].toInt() and 0xFF
                val hi = pcm[i * 2 + 1].toInt()
                out[i] = ((hi shl 8) or lo).toShort()
                i++
            }
            return out
        }

        fun shortsToPcmBytes(samples: ShortArray): ByteArray {
            val out = ByteArray(samples.size * 2)
            samples.forEachIndexed { index, sample ->
                out[index * 2] = (sample.toInt() and 0xFF).toByte()
                out[index * 2 + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
            }
            return out
        }
    }
}
