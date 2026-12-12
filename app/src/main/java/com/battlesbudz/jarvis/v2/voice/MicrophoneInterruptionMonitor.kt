package com.battlesbudz.jarvis.v2.voice

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.first

/** Recording callbacks run independently of UI/model work. Polling never opens a recorder. */
class MicrophoneInterruptionMonitor(context: Context, private val changed: (Boolean, String) -> Unit) : AutoCloseable {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val thread = HandlerThread("Jarvis-microphone-priority").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val policy = MicrophoneInterruptionPolicy()
    @Volatile private var active = true
    private var lastDetails = ""
    private var lastReported = false
    private var lastForeignKey: String? = null
    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) { inspect() }
    }
    private val poll = object : Runnable {
        override fun run() {
            if (!active) return
            inspect()
            handler.postDelayed(this, 2000)
        }
    }
    init {
        MicrophoneHandoff.installMonitor { handler.post { inspect() } }
        audio.registerAudioRecordingCallback(callback, handler)
        handler.post(poll)
    }
    private fun inspect() {
        if (!active) return
        MicrophoneHandoff.withRecorderLock {
            if (!active) return@withRecorderLock
            val configSnapshot = runCatching { audio.activeRecordingConfigurations.map { it.toSnapshot() } }
            val configs = configSnapshot.getOrDefault(emptyList())
            val sessionIds = configs.map { it.sessionId }.toSet()
            if (configSnapshot.isSuccess) MicrophoneHandoff.pruneRecentOwnSessions(sessionIds)
            val ownSessions = MicrophoneHandoff.ownSessionIds()
            val foreign = MicrophoneArbitration.foreignConfigs(configs, ownSessions)
            MicrophoneHandoff.pruneToleratedForeignSessions(foreign.map { it.sessionId }.toSet())
            val own = MicrophoneHandoff.recordingCount()
            val external = foreign.size
            val foreignKey = foreign.joinToString(",") { it.sessionId.toString() }
            if (foreignKey != lastForeignKey) {
                if (foreign.isNotEmpty()) {
                    val text = MicrophoneArbitration.describeHolder(foreign)
                    MicrophoneHandoff.setHolderDescription(text)
                    MicrophoneHandoff.record("recording_holder $text")
                } else MicrophoneHandoff.setHolderDescription(null)
                MicrophoneHandoff.record("recording_snapshot configs=[${configs.joinToString("; ") { config ->
                    "session=${config.sessionId} source=${config.audioSource} actualSource=${config.actualAudioSource} device=${config.deviceType?.let { MicrophoneArbitration.deviceTypeName(it) }} format=${config.clientSampleRate}/${config.clientChannelCount}/${config.clientEncoding} silenced=${config.silenced}"
                }}] ownSessions=${ownSessions.sorted()} ownRecorders=$own registeredRecorders=${MicrophoneHandoff.backgroundRecorders.get()} dictation=${MicrophoneHandoff.dictationRequested} tolerated=${MicrophoneHandoff.toleratedSessionIds().sorted()} priorityHold=${MicrophoneHandoff.priorityHoldSessionIds().sorted()}")
                lastForeignKey = foreignKey
            }
            val communication = MicrophonePolicy.externalCommunication(audio.mode, CommunicationAudioSession.ownsMode())
            val muted = audio.isMicrophoneMute
            MicrophoneHandoff.updateArbitrationState(foreign, communication, muted)
            val requested = MicrophoneHandoff.consumeRequest()
            val untolerated = MicrophoneArbitration.untolerated(foreign, MicrophoneHandoff.toleratedSessionIds())
            val busy = untolerated.isNotEmpty() || communication || muted || MicrophoneHandoff.dictationRequested || MicrophoneHandoff.ownRecorderSilenced
            val priority = MicrophoneHandoff.priorityHoldActive()
            if (!busy && MicrophoneHandoff.toleratedSessionIds().isNotEmpty() && !priority) policy.reset()
            val effectiveRequested = requested && (busy || priority)
            val held = policy.update(busy || priority || effectiveRequested, SystemClock.elapsedRealtime(),
                ownReleased = MicrophoneHandoff.backgroundRecorders.get() == 0)
            if (held && !MicrophoneHandoff.interrupted.value) {
                MicrophoneHandoff.requestInterruption("recording_state")
            }
            MicrophoneHandoff.interrupted.value = held
            val details = "external=$external own=$own silenced=${MicrophoneHandoff.ownRecorderSilenced} communication=$communication muted=$muted dictation=${MicrophoneHandoff.dictationRequested} tolerated=${MicrophoneHandoff.toleratedSessionIds().size} priorityHold=${if (priority) MicrophoneHandoff.priorityHoldSessionIds().size.coerceAtLeast(1) else 0} held=$held"
            if (lastDetails != details) { MicrophoneHandoff.record("recording_state $details"); lastDetails = details }
            if (lastReported != held) {
                lastReported = held
                main.post { if (active) changed(held, details) }
            }
        }
    }
    override fun close() {
        MicrophoneHandoff.withRecorderLock {
            active = false
            MicrophoneHandoff.installMonitor(null)
        }
        audio.unregisterAudioRecordingCallback(callback)
        handler.removeCallbacksAndMessages(null)
        main.removeCallbacksAndMessages(null)
        thread.quitSafely()
    }
    companion object {
        const val CALL_START_TIMEOUT_MS = 12_000L
        suspend fun awaitAvailable() { MicrophoneHandoff.interrupted.first { !it } }
    }
}
