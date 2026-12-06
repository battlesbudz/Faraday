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

data class RecordingConfigSnapshot(val sessionId: Int, val uid: Int, val packageName: String?, val audioSource: Int, val silenced: Boolean)

object MicrophoneArbitration {
    fun foreignConfigs(configs: List<RecordingConfigSnapshot>, ownSessionIds: Set<Int>, ownUid: Int): List<RecordingConfigSnapshot> =
        configs.filterNot { it.sessionId in ownSessionIds || (it.uid != -1 && it.uid == ownUid) }

    fun describeHolder(foreign: List<RecordingConfigSnapshot>): String {
        if (foreign.isEmpty()) return "no other app"
        val descriptions = foreign.map { config ->
            config.packageName ?: "an app Android does not identify (uid=${config.uid}, source=${config.audioSource}, session=${config.sessionId})"
        }
        return if (descriptions.size == 1) descriptions.single() else "${descriptions.size} recordings: ${descriptions.joinToString("; ")}"
    }
}

class MicrophoneUnavailableException(message: String) : IllegalStateException(message)

fun AudioRecordingConfiguration.toSnapshot(): RecordingConfigSnapshot = RecordingConfigSnapshot(
    sessionId = clientAudioSessionId,
    uid = runCatching { clientUid }.getOrDefault(-1),
    packageName = if (android.os.Build.VERSION.SDK_INT >= 31) runCatching { clientPackageName }.getOrNull() else null,
    audioSource = runCatching { clientAudioSource }.getOrDefault(-1),
    silenced = runCatching { isClientSilenced }.getOrDefault(false)
)
