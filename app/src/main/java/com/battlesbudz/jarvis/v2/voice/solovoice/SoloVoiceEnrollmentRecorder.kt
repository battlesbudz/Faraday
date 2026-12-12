package com.battlesbudz.jarvis.v2.voice.solovoice

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.battlesbudz.jarvis.v2.voice.MicrophoneHandoff
import java.io.ByteArrayOutputStream
import kotlin.math.min

/** 16 kHz mono PCM16 enrollment capture; call [requestStop] after the 12 second minimum. */
class SoloVoiceEnrollmentRecorder {
    @Volatile private var stopRequested = false

    fun requestStop() { stopRequested = true }

    fun record(onElapsedSeconds: (Int) -> Unit = {}): FloatArray {
        stopRequested = false
        val minimumMs = 12_000L
        val maximumMs = 20_000L
        val minBuffer = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBuffer > 0) { "AudioRecord could not initialize at 16 kHz." }
        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minBuffer, 16_000 * 2))
            .build()
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            error("AudioRecord failed to initialize.")
        }
        val pcm = ByteArrayOutputStream(16_000 * 2 * 20)
        try {
            MicrophoneHandoff.registerOwnSession(recorder.audioSessionId)
            MicrophoneHandoff.registerRecorder(recorder, { recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING },
                { requestStop(); runCatching { recorder.stop() } })
            recorder.startRecording()
            val buffer = ByteArray(3200)
            val start = System.currentTimeMillis()
            var reported = -1
            while (true) {
                val elapsed = System.currentTimeMillis() - start
                val seconds = (elapsed / 1000).toInt()
                if (seconds != reported) { reported = seconds; onElapsedSeconds(seconds) }
                if (elapsed >= maximumMs || (stopRequested && elapsed >= minimumMs)) break
                val count = recorder.read(buffer, 0, buffer.size)
                if (count < 0) error("Enrollment microphone read failed ($count).")
                if (count > 0) pcm.write(buffer, 0, count)
            }
            onElapsedSeconds(min(20, ((System.currentTimeMillis() - start) / 1000).toInt()))
        } finally {
            runCatching { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
            MicrophoneHandoff.unregisterOwnSession(recorder.audioSessionId)
            MicrophoneHandoff.unregisterRecorder(recorder)
            recorder.release()
        }
        val bytes = pcm.toByteArray()
        return FloatArray(bytes.size / 2) { i ->
            (((bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()).toFloat() / 32768f
        }
    }
}
