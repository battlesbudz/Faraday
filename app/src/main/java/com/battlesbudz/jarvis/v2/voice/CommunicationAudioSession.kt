package com.battlesbudz.jarvis.v2.voice

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Communication speaker ownership, serialized with microphone priority and recorder creation. */
internal class CommunicationAudioSession private constructor(
    private val audio: AudioManager, private val log: (String) -> Unit
) : AutoCloseable {
    private lateinit var lease: DuplexRouteLease
    private var target = -1
    private var toleratedAtOpen: Set<Int> = emptySet()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener({ change ->
            if (change < 0) MicrophoneHandoff.withRecorderLock {
                if (current === this@CommunicationAudioSession) MicrophoneHandoff.requestInterruption("duplex_audio_focus_lost")
            }
        }, Handler(Looper.getMainLooper())).build()

    val valid: Boolean get() = MicrophoneHandoff.withRecorderLock { current === this@CommunicationAudioSession && lease.valid }
    suspend fun awaitReady() = withTimeout(2000) {
        while (!valid) {
            check(MicrophoneHandoff.withRecorderLock {
                current === this@CommunicationAudioSession && !MicrophoneHandoff.dictationRequested && !MicrophoneHandoff.priorityHoldActive()
            }) {
                "Communication route ownership was lost."
            }
            delay(25)
        }
        log("duplex_route_ready mode=${audio.mode} deviceId=$target volume=${audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}/${audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)}")
    }

    override fun close() = MicrophoneHandoff.withRecorderLock {
        if (current === this@CommunicationAudioSession) {
            current = null // Focus callbacks cannot recursively release this owner.
            try {
                lease.close()
                log("duplex_route_released mode=${audio.mode} ownRequestCleared=true")
                if (MicrophoneHandoff.backgroundRecorders.get() == 0) MicrophoneHandoff.revokeToleratedForeignSessions(toleratedAtOpen)
            } catch (error: Throwable) {
                log("duplex_route_release_failed mode=${audio.mode} reason=${error.javaClass.simpleName}")
                throw error
            }
        }
    }

    companion object {
        // Read/write only with MicrophoneHandoff's recorder lock, including during setMode().
        private var current: CommunicationAudioSession? = null
        fun ownsMode(): Boolean = MicrophoneHandoff.withRecorderLock { current?.lease?.ownsCommunication == true }
        fun releaseForInterruption() = MicrophoneHandoff.withRecorderLock {
            current?.let { owner -> runCatching { owner.close() }.onFailure { owner.log("duplex_release_failed reason=${it.javaClass.simpleName}") } }
        }
        fun openSpeaker(audio: AudioManager, log: (String) -> Unit): CommunicationAudioSession = MicrophoneHandoff.withRecorderLock {
            val configs = runCatching { audio.activeRecordingConfigurations.map { it.toSnapshot() } }.getOrDefault(emptyList())
            MicrophoneHandoff.pruneRecentOwnSessions(configs.map { it.sessionId }.toSet())
            val foreign = MicrophoneArbitration.foreignConfigs(configs, MicrophoneHandoff.ownSessionIds())
            val communication = MicrophonePolicy.externalCommunication(audio.mode, ownsMode())
            MicrophoneHandoff.updateArbitrationState(foreign, communication, audio.isMicrophoneMute)
            check(current == null && !MicrophoneHandoff.dictationRequested && !communication && !audio.isMicrophoneMute &&
                !MicrophoneHandoff.priorityHoldFor(foreign) && MicrophoneHandoff.backgroundRecorders.get() == 0) {
                "Another microphone user has priority over the communication route."
            }
            val owner = CommunicationAudioSession(audio, log)
            owner.toleratedAtOpen = foreign.map { it.sessionId }.toSet()
            owner.lease = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val speaker = audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    ?: error("No communication speaker is available.")
                owner.target = speaker.id
                DuplexRouteLease(object : DuplexRouteLease.Port {
                    override var mode: Int
                        get() = audio.mode
                        set(value) { audio.mode = value }
                    override val device get() = audio.communicationDevice?.id
                    override fun selectDevice(id: Int) = audio.setCommunicationDevice(speaker)
                    override fun clearDevice() = audio.clearCommunicationDevice()
                    override fun requestFocus() = audio.requestAudioFocus(owner.focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                    override fun abandonFocus() { audio.abandonAudioFocusRequest(owner.focus) }
                }, speaker.id)
            } else {
                // Before API 31, MODE_IN_COMMUNICATION plus speakerphone routing is
                // the platform equivalent of selecting the built-in communication speaker.
                owner.target = LEGACY_SPEAKER_TARGET
                DuplexRouteLease(object : DuplexRouteLease.Port {
                    override var mode: Int
                        get() = audio.mode
                        set(value) { audio.mode = value }
                    override val device get() = if (audio.isSpeakerphoneOn) LEGACY_SPEAKER_TARGET else null
                    override fun selectDevice(id: Int): Boolean {
                        audio.isSpeakerphoneOn = true
                        return audio.isSpeakerphoneOn
                    }
                    override fun clearDevice() { audio.isSpeakerphoneOn = false }
                    override fun requestFocus() = audio.requestAudioFocus(owner.focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                    override fun abandonFocus() { audio.abandonAudioFocusRequest(owner.focus) }
                }, LEGACY_SPEAKER_TARGET)
            }
            MicrophoneHandoff.tolerateForeignSessions(owner.toleratedAtOpen)
            if (foreign.isNotEmpty()) log("duplex_route_holder_tolerated holder=${MicrophoneArbitration.describeHolder(foreign)} sessions=${owner.toleratedAtOpen.sorted()}")
            current = owner // Claim before changing mode; the monitor cannot observe a half-owned transition.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    log("duplex_route_acquire priorMode=${audio.mode} priorObservedDevice=${audio.communicationDevice?.id} targetDevice=${owner.target}")
                } else {
                    val priorObservedDevice = if (audio.isSpeakerphoneOn) LEGACY_SPEAKER_TARGET else null
                    log("duplex_route_acquire priorMode=${audio.mode} priorObservedDevice=$priorObservedDevice targetDevice=${owner.target}")
                }
                owner.lease.start()
                owner
            } catch (error: Throwable) {
                runCatching { owner.close() }.onFailure { error.addSuppressed(it) }
                MicrophoneHandoff.revokeToleratedForeignSessions(owner.toleratedAtOpen)
                throw error
            }
        }

        private const val LEGACY_SPEAKER_TARGET = -2
    }
}
