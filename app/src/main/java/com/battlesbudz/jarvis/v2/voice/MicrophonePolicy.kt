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

data class RecordingConfigSnapshot(
    val sessionId: Int,
    val audioSource: Int,
    val silenced: Boolean,
    val deviceType: Int? = null,
    val clientSampleRate: Int? = null,
    val clientChannelCount: Int? = null,
    val clientEncoding: Int? = null,
    val actualAudioSource: Int? = null
)

enum class MicrophoneStartDecision { ATTEMPT, YIELD_COMMUNICATION, YIELD_DICTATION, YIELD_MUTED, YIELD_PRIORITY, FAIL_SILENCED, PROCEED }

object MicrophoneArbitration {
    // Android exposes no uid or package for another app's recording configuration.
    fun foreignConfigs(configs: List<RecordingConfigSnapshot>, ownSessionIds: Set<Int>): List<RecordingConfigSnapshot> =
        configs.filterNot { it.sessionId in ownSessionIds }

    fun callStartDecision(
        foreign: List<RecordingConfigSnapshot>, communication: Boolean, dictation: Boolean,
        muted: Boolean, priorityHold: Boolean = false, ownSilenced: Boolean? = null
    ): MicrophoneStartDecision = when {
        dictation -> MicrophoneStartDecision.YIELD_DICTATION
        communication -> MicrophoneStartDecision.YIELD_COMMUNICATION
        muted -> MicrophoneStartDecision.YIELD_MUTED
        priorityHold -> MicrophoneStartDecision.YIELD_PRIORITY
        ownSilenced == true -> MicrophoneStartDecision.FAIL_SILENCED
        ownSilenced == false -> MicrophoneStartDecision.PROCEED
        else -> MicrophoneStartDecision.ATTEMPT
    }

    fun untolerated(foreign: List<RecordingConfigSnapshot>, toleratedSessionIds: Set<Int>): List<RecordingConfigSnapshot> =
        foreign.filterNot { it.sessionId in toleratedSessionIds }

    fun audioSourceName(source: Int): String = when (source) {
        0 -> "DEFAULT"
        1 -> "MIC"
        4 -> "VOICE_COMMUNICATION"
        5 -> "CAMCORDER"
        6 -> "VOICE_RECOGNITION"
        7 -> "VOICE_COMMUNICATION"
        9 -> "UNPROCESSED"
        else -> "UNKNOWN"
    }

    fun deviceTypeName(type: Int): String = when (type) {
        1 -> "BUILTIN_EARPIECE"
        2 -> "BUILTIN_SPEAKER"
        3 -> "WIRED_HEADSET"
        4 -> "WIRED_HEADPHONES"
        7 -> "BLUETOOTH_SCO"
        8 -> "BLUETOOTH_A2DP"
        9 -> "HDMI"
        11 -> "USB_DEVICE"
        12 -> "USB_ACCESSORY"
        15 -> "BUILTIN_MIC"
        18 -> "TELEPHONY"
        22 -> "USB_HEADSET"
        23 -> "HEARING_AID"
        else -> "UNKNOWN"
    }

    fun describeHolder(foreign: List<RecordingConfigSnapshot>): String {
        if (foreign.isEmpty()) return "no other app"
        val descriptions = foreign.map { config ->
            val sourceName = audioSourceName(config.audioSource)
            val kind = when (config.audioSource) {
                0 -> "a default-source (DEFAULT) recording"
                1 -> "a default-source (MIC) recording"
                6 -> "a voice-recognition recording"
                4, 7 -> "a voice-communication/call recording"
                5 -> "a camcorder recording"
                9 -> "an unprocessed recording"
                else -> "an audio recording"
            }
            buildString {
                append("an app Android does not identify ($kind, source=${config.audioSource} $sourceName, session=${config.sessionId}")
                config.actualAudioSource?.takeIf { it != config.audioSource }?.let {
                    append(", actualSource=$it ${audioSourceName(it)}")
                }
                config.deviceType?.let { append(", device=$it ${deviceTypeName(it)}") }
                if (config.clientSampleRate != null || config.clientChannelCount != null || config.clientEncoding != null) {
                    append(", format=${config.clientSampleRate ?: "?"}Hz/${config.clientChannelCount ?: "?"}ch/encoding-${config.clientEncoding ?: "?"}")
                }
                append(")")
            }
        }
        return if (descriptions.size == 1) descriptions.single() else "${descriptions.size} recordings: ${descriptions.joinToString("; ")}"
    }
}

class MicrophoneUnavailableException(message: String) : IllegalStateException(message)

fun AudioRecordingConfiguration.toSnapshot(): RecordingConfigSnapshot = RecordingConfigSnapshot(
    sessionId = clientAudioSessionId,
    audioSource = runCatching { clientAudioSource }.getOrDefault(-1),
    silenced = runCatching { isClientSilenced }.getOrDefault(false),
    deviceType = runCatching { audioDevice?.type }.getOrNull(),
    clientSampleRate = runCatching { clientFormat.sampleRate }.getOrNull(),
    clientChannelCount = runCatching { clientFormat.channelCount }.getOrNull(),
    clientEncoding = runCatching { clientFormat.encoding }.getOrNull(),
    actualAudioSource = runCatching { audioSource }.getOrNull()
)
