package com.battlesbudz.jarvis.v2.voice

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Serializes our recorder lifecycle with priority requests and recording snapshots. */
object MicrophoneHandoff {
    private val requested = java.util.concurrent.atomic.AtomicBoolean(false)
    val dictationRequested: Boolean get() = requested.get()
    val backgroundRecorders = java.util.concurrent.atomic.AtomicInteger(0)
    val keyboardHelperConnected = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val recorderLock = Any()
    private val ownSessions = mutableSetOf<Int>()
    private val recentOwnSessions = linkedMapOf<Int, Unit>()
    private const val MAX_RECENT_OWN_SESSIONS = 128
    private const val PRIORITY_HOLD_MS = 10_000L
    private data class Recorder(val recording: () -> Boolean, val stop: () -> Unit, val dictation: Boolean)
    private val recorders = mutableMapOf<Any, Recorder>()
    private var pendingRequest = false
    private var refresh: (() -> Unit)? = null
    private val events = java.util.ArrayDeque<String>()
    private var foreignHolders: List<RecordingConfigSnapshot> = emptyList()
    private var communicationHeld = false
    private var mutedHeld = false
    private var arbitrationUpdatedAtMs = 0L
    private val toleratedSessions = linkedSetOf<Int>()
    private var priorityHoldUntilMs = 0L
    private val priorityHoldSessions = linkedSetOf<Int>()
    val interrupted = kotlinx.coroutines.flow.MutableStateFlow(false)
    @Volatile var holderDescription: String? = null
        private set
    @Volatile var ownRecorderSilenced = false
    val shouldYield: Boolean get() = dictationRequested || interrupted.value

    fun registerOwnSession(sessionId: Int) = withRecorderLock {
        if (sessionId > 0) { ownSessions.add(sessionId); recentOwnSessions.remove(sessionId) }
    }
    fun unregisterOwnSession(sessionId: Int) = withRecorderLock {
        if (sessionId > 0 && ownSessions.remove(sessionId)) {
            recentOwnSessions.remove(sessionId)
            recentOwnSessions[sessionId] = Unit
            while (recentOwnSessions.size > MAX_RECENT_OWN_SESSIONS) recentOwnSessions.remove(recentOwnSessions.keys.first())
        }
    }
    fun pruneRecentOwnSessions(presentSessionIds: Set<Int>) = withRecorderLock {
        recentOwnSessions.keys.removeAll { it !in presentSessionIds }
    }
    fun ownSessionIds(): Set<Int> = withRecorderLock { ownSessions.toSet() + recentOwnSessions.keys }
    fun setHolderDescription(value: String?) { holderDescription = value }
    fun holderText(): String = holderDescription ?: "another recording"
    fun requestRecheck() { val listener = withRecorderLock { refresh }; listener?.invoke() }

    fun updateArbitrationState(foreign: List<RecordingConfigSnapshot>, communication: Boolean, muted: Boolean) = withRecorderLock {
        foreignHolders = foreign.toList()
        communicationHeld = communication
        mutedHeld = muted
        arbitrationUpdatedAtMs = System.currentTimeMillis()
        if (priorityHoldUntilMs > System.currentTimeMillis()) priorityHoldSessions.addAll(foreign.map { it.sessionId })
        priorityHoldSessions.retainAll(foreign.map { it.sessionId }.toSet())
    }
    fun arbitrationStateIsStale(maxAgeMs: Long = 2500L): Boolean = withRecorderLock {
        arbitrationUpdatedAtMs == 0L || System.currentTimeMillis() - arbitrationUpdatedAtMs > maxAgeMs
    }
    fun foreignHolders(): List<RecordingConfigSnapshot> = withRecorderLock { foreignHolders.toList() }
    fun toleratedSessionIds(): Set<Int> = withRecorderLock { toleratedSessions.toSet() }
    fun priorityHoldSessionIds(): Set<Int> = withRecorderLock { priorityHoldSessions.toSet() }
    fun priorityHoldActive(nowMs: Long = System.currentTimeMillis()): Boolean = withRecorderLock {
        nowMs < priorityHoldUntilMs || priorityHoldSessions.any { id -> foreignHolders.any { it.sessionId == id } }
    }
    fun priorityHoldFor(foreign: List<RecordingConfigSnapshot>, nowMs: Long = System.currentTimeMillis()): Boolean = withRecorderLock {
        nowMs < priorityHoldUntilMs || foreign.any { it.sessionId in priorityHoldSessions }
    }
    fun tolerateForeignSessions(ids: Set<Int>) = withRecorderLock {
        if (ids.isNotEmpty()) {
            toleratedSessions.addAll(ids)
            record("foreign_tolerated sessions=${ids.sorted()} all=${toleratedSessions.sorted()}")
            if (!dictationRequested && !communicationHeld && !mutedHeld && !priorityHoldActive()) interrupted.value = false
        }
    }
    fun revokeToleratedForeignSessions(ids: Set<Int>) = withRecorderLock { toleratedSessions.removeAll(ids) }
    fun pruneToleratedForeignSessions(presentForeignIds: Set<Int>) = withRecorderLock {
        toleratedSessions.retainAll(presentForeignIds)
    }

    suspend fun awaitAvailable(timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (interrupted.value) {
            if (System.currentTimeMillis() >= deadline) throw MicrophoneUnavailableException(
                "The microphone is still in use by ${holderText()} after waiting ${timeoutMs / 1000} seconds. End the recording and try again.")
            requestRecheck()
            withTimeoutOrNull(500) { interrupted.first { !it } }
        }
    }

    suspend fun awaitCallStart(timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            requestRecheck()
            val state = withRecorderLock {
                Triple(foreignHolders.toList(), communicationHeld, mutedHeld)
            }
            if (refresh != null && arbitrationStateIsStale()) {
                if (System.currentTimeMillis() >= deadline) throw MicrophoneUnavailableException(
                    "Faraday could not refresh microphone holder state after waiting ${timeoutMs / 1000} seconds. Try again and export diagnostics if this continues.")
                kotlinx.coroutines.delay(250)
                continue
            }
            val decision = MicrophoneArbitration.callStartDecision(
                state.first, state.second, dictationRequested, state.third, priorityHoldActive()
            )
            when (decision) {
                MicrophoneStartDecision.ATTEMPT -> {
                    if (state.first.isNotEmpty()) record("call_start_attempt_despite_holder holder=${MicrophoneArbitration.describeHolder(state.first)}")
                    return
                }
                MicrophoneStartDecision.PROCEED -> return
                MicrophoneStartDecision.FAIL_SILENCED -> throw MicrophoneUnavailableException("Android silenced Faraday's microphone. End the active recording and try again.")
                else -> if (System.currentTimeMillis() >= deadline) {
                    val holder = state.first.takeIf { it.isNotEmpty() }?.let { " (${MicrophoneArbitration.describeHolder(it)})" }.orEmpty()
                    val seconds = timeoutMs / 1000
                    val message = when (decision) {
                        MicrophoneStartDecision.YIELD_COMMUNICATION -> "A phone/communication call is using the microphone$holder. End that call and try again. (Waited $seconds seconds.)"
                        MicrophoneStartDecision.YIELD_DICTATION -> "Jarvis dictation is using the microphone$holder. Finish dictation and try again. (Waited $seconds seconds.)"
                        MicrophoneStartDecision.YIELD_MUTED -> "Android has muted Faraday's microphone$holder. Check microphone access and try again. (Waited $seconds seconds.)"
                        MicrophoneStartDecision.YIELD_PRIORITY -> "A higher-priority microphone action is active$holder. Finish it and try again. (Waited $seconds seconds.)"
                        else -> "Faraday could not start microphone capture. (Waited $seconds seconds.)"
                    }
                    throw MicrophoneUnavailableException(message)
                }
            }
            kotlinx.coroutines.delay(250)
        }
    }

    fun <T> withRecorderLock(block: () -> T): T = synchronized(recorderLock, block)
    fun registerRecorder(key: Any, recording: () -> Boolean, stop: () -> Unit, dictation: Boolean = false) = withRecorderLock {
        check(if (dictation) !priorityHoldActive() else !dictationRequested && !priorityHoldActive()) {
            "Microphone priority changed before capture started."
        }
        recorders[key] = Recorder(recording, stop, dictation)
        backgroundRecorders.set(recorders.size)
    }
    fun unregisterRecorder(key: Any) = withRecorderLock {
        recorders.remove(key)
        backgroundRecorders.set(recorders.size)
        if (recorders.isEmpty()) {
            ownRecorderSilenced = false
            if (toleratedSessions.isNotEmpty()) { record("foreign_tolerated_cleared sessions=${toleratedSessions.sorted()}"); toleratedSessions.clear() }
        }
        refresh?.invoke()
    }
    fun recordingCount(): Int = withRecorderLock { recorders.values.count { it.recording() } }
    fun installMonitor(listener: (() -> Unit)?) = withRecorderLock {
        refresh = listener
        if (listener == null) {
            pendingRequest = false
            interrupted.value = false
            toleratedSessions.clear()
            priorityHoldUntilMs = 0L
            priorityHoldSessions.clear()
            foreignHolders = emptyList(); communicationHeld = false; mutedHeld = false; arbitrationUpdatedAtMs = 0L
        }
    }
    fun consumeRequest(): Boolean = withRecorderLock { pendingRequest.also { pendingRequest = false } }
    fun requestInterruption(reason: String) = withRecorderLock {
        val explicit = reason == "keyboard_microphone_button" || reason == "duplex_audio_focus_lost"
        if (explicit) {
            priorityHoldUntilMs = System.currentTimeMillis() + PRIORITY_HOLD_MS
            priorityHoldSessions.addAll(foreignHolders.map { it.sessionId })
        }
        if (refresh != null) { pendingRequest = true; interrupted.value = true }
        // Dictation has priority over ordinary holder detection, but yields to explicit user/focus priority.
        recorders.values.filter { !it.dictation || explicit }.forEach { it.stop() }
        CommunicationAudioSession.releaseForInterruption()
        record("priority_request reason=$reason own=${recorders.size} dictation=${recorders.values.count { it.dictation }}")
        refresh?.invoke()
    }
    fun requestDictation(): Boolean {
        if (!requested.compareAndSet(false, true)) return false
        requestInterruption("jarvis_dictation")
        return true
    }
    fun finishDictation() { requested.set(false); withRecorderLock { refresh?.invoke() } }
    @Synchronized fun record(message: String) {
        events.addLast("atMs=${System.currentTimeMillis()} $message")
        while (events.size > 32) events.removeFirst()
    }
    @Synchronized fun clearDiagnostics() { events.clear() }
    fun diagnostics(): String {
        val state = withRecorderLock {
            "Microphone handoff: interrupted=${interrupted.value} silenced=$ownRecorderSilenced dictation=$dictationRequested ownRecorders=${recorders.values.count { it.recording() }} registeredRecorders=${backgroundRecorders.get()} tolerated=${toleratedSessions.sorted()} priorityHoldSessions=${priorityHoldSessions.sorted()} communication=$communicationHeld muted=$mutedHeld keyboardHelper=${keyboardHelperConnected.value}\n" +
                (holderDescription?.let { "holder: $it\n" } ?: "")
        }
        val history = synchronized(this) { events.joinToString("\n") }
        return state + history
    }
}
