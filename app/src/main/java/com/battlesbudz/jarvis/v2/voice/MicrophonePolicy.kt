package com.battlesbudz.jarvis.v2.voice

import android.media.AudioRecordingConfiguration

/** Counts are used because Android anonymizes other applications' recording identities. */
object MicrophonePolicy {
    fun externalCommunication(mode: Int, ownsCommunication: Boolean): Boolean =
        mode == 2 || (mode == 3 && !ownsCommunication)

    fun shouldYield(recordingCount: Int, ownsRecorder: Boolean, silenced: Boolean, communication: Boolean): Boolean =
        silenced || communication || recordingCount > if (ownsRecorder) 1 else 0
}
class MicrophoneBusyException : IllegalStateException("Another app is using the microphone; Jarvis yielded.")

class MicrophoneYieldCancellation : kotlinx.coroutines.CancellationException("Microphone yielded to another app")

data class RecordingConfigSnapshot(val sessionId: Int, val audioSource: Int, val silenced: Boolean)

object MicrophoneArbitration {
    // Android exposes no uid or package for another app's recording configuration
    // (those accessors are not public API), so identity is the audio session id:
    // every recorder Faraday creates registers its session id in MicrophoneHandoff.
    fun foreignConfigs(configs: List<RecordingConfigSnapshot>, ownSessionIds: Set<Int>): List<RecordingConfigSnapshot> =
        configs.filterNot { it.sessionId in ownSessionIds }

    fun describeHolder(foreign: List<RecordingConfigSnapshot>): String {
        if (foreign.isEmpty()) return "no other app"
        val descriptions = foreign.map { config ->
            "an app Android does not identify (source=${config.audioSource}, session=${config.sessionId})"
        }
        return if (descriptions.size == 1) descriptions.single() else "${descriptions.size} recordings: ${descriptions.joinToString("; ")}"
    }
}

class MicrophoneUnavailableException(message: String) : IllegalStateException(message)

fun AudioRecordingConfiguration.toSnapshot(): RecordingConfigSnapshot = RecordingConfigSnapshot(
    sessionId = clientAudioSessionId,
    audioSource = runCatching { clientAudioSource }.getOrDefault(-1),
    silenced = runCatching { isClientSilenced }.getOrDefault(false)
)
