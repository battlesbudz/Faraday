package com.battlesbudz.jarvis.v2.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build

internal interface SpeechAudioTrack {
    val playbackHeadPosition: Int
    val sampleRate: Int
    val playState: Int
    val underrunCount: Int
    val state: Int
    val bufferSizeInFrames: Int
    val startThresholdInFrames: Int
    val routeType: Int?
    val routeId: Int?
    fun play()
    fun pause()
    fun flush()
    fun release()
    fun write(pcm: ShortArray, offset: Int, size: Int, mode: Int): Int
}

internal interface SpeechAudioTrackFactory {
    fun create(sampleRate: Int, firstPhraseFrames: Int): SpeechAudioTrack
    fun releaseAfterWriterStops(track: SpeechAudioTrack)
}

/** Mono PCM16 answer buffer: 500 ms of audio, floored by Android's route-specific minimum. */
internal fun answerAudioTrackBufferBytes(sampleRate: Int, minBufferBytes: Int): Int =
    maxOf(minBufferBytes, sampleRate * 2 / 2)

/**
 * Android configuration for the answer stream. The caller owns the returned track.
 * Pausing, writing, draining and interruption remain under PiperVoiceOutput's playback lock.
 */
internal class AndroidSpeechAudioTrackFactory(private val log: (String) -> Unit) : SpeechAudioTrackFactory {
    override fun create(sampleRate: Int, firstPhraseFrames: Int): SpeechAudioTrack {
        log("audio_track_create sampleRate=$sampleRate usage=${CallAudioRouting.usage}")
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        // The passage queue carries jitter headroom; keep the track threshold to 500 ms of PCM.
        val bufferSize = answerAudioTrackBufferBytes(sampleRate, minBuffer)
        log("audio_track_buffer minBytes=$minBuffer selectedBytes=$bufferSize bufferMs=${bufferSize * 1_000L / (sampleRate * 2)}")
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(CallAudioRouting.usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build().also { track ->
                check(track.state == AudioTrack.STATE_INITIALIZED) {
                    "AudioTrack could not initialize for Piper output."
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    val requested = PlaybackDrain.startThreshold(sampleRate, firstPhraseFrames)
                    val actual = track.setStartThresholdInFrames(requested)
                    log("audio_start_threshold requestedFrames=$requested actualFrames=$actual capacityFrames=${track.bufferCapacityInFrames}")
                } else {
                    log("audio_start_threshold legacy=true capacityFrames=${track.bufferCapacityInFrames}")
                }
                track.setVolume(1.0f)
                log("audio_track_ready state=${track.state} sampleRate=$sampleRate buffer=$bufferSize")
            }
        return AndroidSpeechAudioTrack(track)
    }

    /** Invoke under the playback lock only after the PCM writer has stopped using the track. */
    override fun releaseAfterWriterStops(track: SpeechAudioTrack) {
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
    }
}

private class AndroidSpeechAudioTrack(private val track: AudioTrack) : SpeechAudioTrack {
    override val playbackHeadPosition get() = track.playbackHeadPosition
    override val sampleRate get() = track.sampleRate
    override val playState get() = track.playState
    override val underrunCount get() = track.underrunCount
    override val state get() = track.state
    override val bufferSizeInFrames get() = track.bufferSizeInFrames
    override val startThresholdInFrames get() = if (Build.VERSION.SDK_INT >= 31) track.startThresholdInFrames else track.bufferSizeInFrames
    override val routeType get() = track.routedDevice?.type
    override val routeId get() = track.routedDevice?.id
    override fun play() = track.play()
    override fun pause() = track.pause()
    override fun flush() = track.flush()
    override fun release() = track.release()
    override fun write(pcm: ShortArray, offset: Int, size: Int, mode: Int) = track.write(pcm, offset, size, mode)
}
