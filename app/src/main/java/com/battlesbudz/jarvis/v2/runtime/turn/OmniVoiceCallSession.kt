package com.battlesbudz.jarvis.v2.runtime.turn

import android.os.SystemClock
import com.battlesbudz.jarvis.v2.voice.VoiceSessionController
import kotlinx.coroutines.CancellationException

/** Stable catalog identity for routing call turns away from the Gemma bridge. */
internal object OmniVoiceCallRoute {
    const val MODEL_ID = "LFM3-Omni-2B"
    fun isOmni(modelId: String): Boolean = modelId == MODEL_ID
}

/** Installed by runtime composition; owns the per-call loop and binds to VoiceSessionController. */
internal interface OmniVoiceCallOwner {
    fun start()
    fun stop(callId: String?)

    /** Model selection owns closing the runtime: cancel any call loop, then close the graphs. Never blocks the caller. */
    fun closeRuntime()

    /**
     * True while the call speech stack is built and resident. DESIGN section
     * 2, decision 5: the dream pass's engine slot must report Omni residency
     * truthfully, and the stack stays resident between calls, so this — not
     * the never-assigned text-engine slot — is the residency that matters.
     */
    fun isRuntimeResident(): Boolean
}

/**
 * Call-record ownership for the Omni route (build-1942 fix). The Gemma route
 * establishes its call record inside the voice-turn machinery
 * (VoiceTurnPreparation.beginOwnedCall); the Omni route bypasses that
 * machinery, so nothing ever called beginCall and the owner's start() found
 * no active call on every fresh session. The route therefore establishes the
 * record here, with the same ownership pattern: at most one active call,
 * begun under the controller's lock and bound to the open conversation, and
 * ended by the shared finishVoiceCall path (which also stops the owner).
 */
internal object OmniVoiceCallStart {
    /** Returns the active call id, beginning the call first when none exists. */
    fun ensureCallRecord(controller: VoiceSessionController, conversationId: String): String =
        synchronized(controller) {
            controller.currentCallId() ?: controller.beginCall(conversationId).id
        }
}

/**
 * Residency decision for an Omni call start (DESIGN section 2, decision 4:
 * exactly one model runtime resident at a time). A fresh call start sheds a
 * resident bridge conversation engine before the call stack builds — but
 * only when this really is a fresh start (no call already in progress) and
 * the engine is idle: no conversation work running and no model operation
 * holding the lease. The call UI already refuses to start a call over a
 * running reply; this is the same precondition at the runtime seam, and
 * every other state keeps the previous start behavior untouched.
 */
internal object OmniCallStartPolicy {
    fun shouldShedResidentEngine(
        engineResident: Boolean,
        callInProgress: Boolean,
        conversationWorkActive: Boolean,
        modelOperationActive: Boolean,
    ): Boolean = engineResident && !callInProgress && !conversationWorkActive && !modelOperationActive
}

/** A completed U3 audio turn. Samples are mono 16 kHz float PCM, ready for Omni's audio encoder. */
internal data class OmniCapturedTurn(
    val pcm16kMono: FloatArray,
    val endpointAtMs: Long,
    /** Optional text supplied by the call UI/input adapter; never produced by Whisper on this route. */
    val transcriptText: String? = null,
    /** Immutable source PCM for call-owned ASR; the float copy above is Omni's encoder input. */
    val pcm16kMonoBytes: ByteArray = byteArrayOf(),
    val turnId: String = "omni-$endpointAtMs",
    val endpointDecisionMs: Long = endpointAtMs,
)

/** U3 call-scoped capture seam. Implementations keep microphone capture alive between turns. */
internal interface OmniTurnCapture : AutoCloseable {
    suspend fun startCall()
    suspend fun awaitTurn(): OmniCapturedTurn
    fun submitTranscription(turn: OmniCapturedTurn, onResult: (String?) -> Unit) {}
    suspend fun awaitTranscriptions() {}
    suspend fun closeCall() { close() }
    override fun close()
}

/** U4 streaming sink. Each chunk is 24 kHz mono PCM and is played as generation produces it. */
internal interface OmniCallSpeechOutput : AutoCloseable {
    /** Actual first-audible timestamp in monotonic milliseconds for the active turn. */
    val firstSoundAtMonotonicMs: Long?
    /** Shorts written to the track since [beginTurn]; 0 when the output does not track writes. */
    val writtenShortsThisTurn: Long get() = 0L
    /** Speech frames the playback head has actually passed since [beginTurn]; 0 when the output cannot measure playback. */
    val playedFramesThisTurn: Long get() = 0L
    /** Playback starvations (AudioTrack underruns) observed so far this turn; 0 when the output cannot measure them. */
    val supplyGapsThisTurn: Int get() = 0
    val rebufferCountThisTurn: Int get() = 0
    val rebufferTotalMsThisTurn: Long get() = 0L
    val playCalledAtMs: Long? get() = null
    val firstWriteCompleteAtMs: Long? get() = null
    fun pauseForRebuffer() {}
    fun resumeAfterRebuffer() {}
    fun beginTurn()
    suspend fun playChunk(pcm24kMono: FloatArray)
    /** Generation for this turn has ended: start playback now if the pre-roll is still holding it. */
    suspend fun finishTurn() {}
    fun stopAndFlush()
    override fun close()
}

/** Holds Omni playback until enough audio has arrived to reduce starvation, or generation finishes for a short answer. */
internal class OmniPrerollGate(private val prerollFrames: Int = PREROLL_FRAMES) {
    var started: Boolean = false
        private set
    var arrivedFrames: Int = 0
        private set

    /** Call for every arriving chunk. Returns true only on the arrival that reaches the pre-roll threshold. */
    fun onChunkArrived(frames: Int): Boolean {
        arrivedFrames += frames
        if (!started && arrivedFrames >= prerollFrames) {
            started = true
            return true
        }
        return false
    }

    /** Starts short answers once generation is done, provided at least some audio arrived. */
    fun onGenerationFinished(): Boolean {
        if (!started && arrivedFrames > 0) {
            started = true
            return true
        }
        return false
    }

    fun reset() {
        started = false
        arrivedFrames = 0
    }

    companion object {
        const val PREROLL_FRAMES: Int = 2 * 23_040
    }
}

/** Pure arrival-driven policy. Frames arrive before blocking AudioTrack writes. */
internal class OmniPlaybackBufferPolicy(
    private val startFrames: Int = START_CHUNKS * OmniAudioTrackOutputFrames.CHUNK,
    private val rebufferFrames: Int = REBUFFER_CHUNKS * OmniAudioTrackOutputFrames.CHUNK,
) {
    var arrivedFrames = 0
        private set
    var started = false
        private set
    var generationFinished = false
        private set
    var rebuffering = false
        private set
    var stopped = false
        private set
    @Synchronized fun arrived(frames: Int): Boolean {
        if (stopped) return false
        arrivedFrames += frames
        if (!started && (arrivedFrames >= startFrames || generationFinished && arrivedFrames > 0)) {
            started = true
            return true
        }
        if (rebuffering && arrivedFrames >= rebufferFrames) {
            rebuffering = false
            arrivedFrames = 0
            return true
        }
        return false
    }
    @Synchronized fun finished(): Boolean {
        if (stopped) return false
        generationFinished = true
        if (!started && arrivedFrames > 0) { started = true; return true }
        if (rebuffering && arrivedFrames > 0) { rebuffering = false; return true }
        return false
    }
    @Synchronized fun underrun() { if (started && !generationFinished) { rebuffering = true; arrivedFrames = 0 } }
    @Synchronized fun stop() { stopped = true; arrivedFrames = 0; rebuffering = false }
    @Synchronized fun reset() { arrivedFrames = 0; started = false; generationFinished = false; rebuffering = false; stopped = false }

    companion object {
        const val START_CHUNKS = 2
        const val REBUFFER_CHUNKS = 4
    }
}

internal object OmniAudioTrackOutputFrames { const val CHUNK = 23_040 }

/** Narrow U2 runtime adapter used by the voice call. All methods run on OmniRuntime's worker. */
internal interface OmniCallEngine {
    /** Number of decoder positions currently occupied, including speech frames. */
    val contextPositions: Int

    /** Number of positions system + transcript would use when re-prefilled as text only. */
    suspend fun estimateTextPositions(transcript: List<OmniCallMessage>): Int

    /** New call boundary: position zero and every host-owned state buffer zeroed. */
    suspend fun resetConversation()

    /** Clear the call conversation while retaining the selected model runtime in memory. */
    suspend fun endCall()

    /** Rebuild a fresh text-only prompt from the provided retained transcript. */
    suspend fun prefillText(transcript: List<OmniCallMessage>)

    /** U3 PCM enters the audio encoder and the U4 interleaved loop streams output to [output]. */
    suspend fun answerAudio(
        pcm16kMono: FloatArray,
        output: OmniCallSpeechOutput,
        shouldStop: () -> Boolean,
    ): OmniCallAnswer

    /** Immediately releases a producer suspended on the bounded PCM queue during teardown. */
    fun discardQueuedAudio() {}

}

internal enum class OmniCallRole { USER, ASSISTANT }

internal data class OmniCallMessage(val role: OmniCallRole, val text: String, val turnId: String? = null)

internal data class OmniCallAnswer(
    val text: String,
    /** Per-graph durations from U2/U4, in milliseconds. */
    val graphTimingsMs: Map<String, Long> = emptyMap(),
    /** Encoded audio rows the answer was conditioned on (0 when unknown). */
    val audioRows: Int = 0,
    /** Runner positions occupied right after this turn's prefill. */
    val positionsAfterPrefill: Int = 0,
    /** Non-control text tokens generated across the turn's rounds. */
    val textTokens: Int = 0,
    /** Speech frames generated across the turn's rounds. */
    val speechFrames: Int = 0,
    /** How the final generation round ended. */
    val finished: Boolean = false,
    val stopped: Boolean = false,
    /** PCM the generator offered the playback sink this turn. */
    val pcmChunks: Int = 0,
    val pcmSamples: Int = 0,
    val pcmPeak: Float = 0f,
    val maxChunkIntervalMs: Long = 0L,
    val firstChunkArrivalAtMs: Long? = null,
    val droppedChunks: Int = 0,
)

/** U6 duplex coordination, supplied by the call-scoped capture adapter. Null on non-duplex paths. */
internal interface OmniDuplexSessionHooks {
    /** True while Omni is generating or playing back an answer. */
    fun setAssistantActive(active: Boolean)
    /** True once a confirmed barge-in has asked the current answer to stop. */
    fun bargeInRequested(): Boolean
    /** Clear a consumed barge-in request before the next answer starts. */
    fun clearBargeInRequest()
}

/**
 * Owns one persistent Omni conversation for one Voice Call. The host transcript
 * survives runtime resets; at a boundary near 3,800 positions it is re-prefilled
 * as text, trimming oldest complete user/assistant pairs to fit the 4,096 cap.
 */
internal class OmniVoiceCallSession(
    private val engine: OmniCallEngine,
    private val capture: OmniTurnCapture,
    private val output: OmniCallSpeechOutput,
    private val diagnostics: (Event) -> Unit,
    private val isCallActive: () -> Boolean,
    private val duplexHooks: OmniDuplexSessionHooks? = null,
    // Injected monotonic clock (repo pattern: DownloadSpeedTracker, CallServerVisionObserver):
    // SystemClock.elapsedRealtime() is not mocked on the JVM, so unit tests pass a fake.
    // Production call site (OmniVoiceCallOwner) uses named args; no instrumentation
    // test constructs this class, so a defaulted param is safe here (same as duplexHooks).
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
) {
    sealed interface Event {
        data class Turn(
            val endpointAtMs: Long,
            val firstSoundAtMs: Long?,
            val graphTimingsMs: Map<String, Long>,
            val answer: OmniCallAnswer? = null,
            val writtenShorts: Long = 0,
            val supplyGaps: Int = 0,
            val totalMs: Long = 0,
            val turnId: String = "",
            val endpointDecisionMs: Long = endpointAtMs,
            val generationRealtimeFactor: Double? = null,
            val maxChunkIntervalMs: Long = 0,
            val rebufferCount: Int = 0,
            val rebufferTotalMs: Long = 0,
            val droppedChunks: Int = 0,
            val firstChunkArrivalMs: Long? = null,
            val gateReleaseMs: Long? = null,
            val playCalledAtMs: Long? = null,
            val firstWriteCompleteAtMs: Long? = null,
            val transcriptText: String? = null,
        ) : Event
        data class TranscriptUpdated(val turnId: String, val text: String) : Event
        data class TranscriptStale(val turnId: String) : Event
        /** The sealed user audio for this turn: its duration and peak amplitude. */
        data class CapturedSpeech(val seconds: Float, val peak: Float) : Event
        /** U8: a rollover has begun; prefill has not run yet, so prefillMs is unknown here. */
        data class ContextRolloverStarted(val position: Int, val transcriptTokens: Int) : Event
        data class ContextRollover(val oldPositions: Int, val prefilledPositions: Int, val droppedPairs: Int, val prefillMs: Long) : Event
        data class MissingInputTranscript(val endpointAtMs: Long) : Event
    }

    private val transcript = mutableListOf<OmniCallMessage>()
    private val recognizedTexts = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val submittedTurnIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var started = false
    private var closed = false

    suspend fun start() {
        check(!closed) { "omni_call_session_closed" }
        check(!started) { "omni_call_session_already_started" }
        engine.resetConversation()
        capture.startCall()
        started = true
    }

    /** Runs one turn. With U6 wired, the capture runs for the whole call and a
     * confirmed barge-in stops the answer at its next step boundary; the
     * interrupting turn is then the next turn. A barged-in answer is recorded
     * as the assistant message only up to what was actually played (the engine
     * trims a stopped turn's text to the played frames), so the history never
     * contains words the user did not hear. */
    suspend fun runTurn(): OmniCallAnswer {
        check(started && !closed) { "omni_call_session_not_active" }
        if (!isCallActive()) throw CancellationException("omni_voice_call_ended")
        capture.awaitTranscriptions()
        rolloverIfNeeded()
        val captured = capture.awaitTurn()
        if (!isCallActive()) throw CancellationException("omni_voice_call_ended")
        val capturePeak = captured.pcm16kMono.fold(0f) { peak, sample -> maxOf(peak, kotlin.math.abs(sample)) }
        diagnostics(Event.CapturedSpeech(captured.pcm16kMono.size / 16_000f, capturePeak))

        output.beginTurn()
        submittedTurnIds += captured.turnId
        capture.submitTranscription(captured) { text ->
            if (closed || !isCallActive() || captured.turnId !in submittedTurnIds) {
                diagnostics(Event.TranscriptStale(captured.turnId))
                return@submitTranscription
            }
            if (text.isNullOrBlank()) {
                diagnostics(Event.MissingInputTranscript(captured.endpointAtMs))
            } else {
                recognizedTexts[captured.turnId] = text
                synchronized(transcript) {
                    val index = transcript.indexOfFirst { it.role == OmniCallRole.USER && it.turnId == captured.turnId }
                    if (index >= 0) transcript[index] = transcript[index].copy(text = text)
                }
                diagnostics(Event.TranscriptUpdated(captured.turnId, text))
            }
        }
        duplexHooks?.setAssistantActive(true)
        val answer = try {
            engine.answerAudio(captured.pcm16kMono, output, shouldStop = {
                !isCallActive() || engine.contextPositions >= MAX_CONTEXT_POSITIONS ||
                    // A barge-in stops only an answer that has become audible;
                    // follow-on speech never discards a submitted turn.
                    (duplexHooks?.bargeInRequested() == true && output.firstSoundAtMonotonicMs != null)
            })
        } catch (cancelled: CancellationException) {
            engine.discardQueuedAudio()
            output.stopAndFlush()
            throw cancelled
        } finally {
            duplexHooks?.setAssistantActive(false)
            duplexHooks?.clearBargeInRequest()
        }
        if (!isCallActive()) {
            output.stopAndFlush()
            throw CancellationException("omni_voice_call_ended")
        }
        output.finishTurn()
        val userText = captured.transcriptText?.takeIf { it.isNotBlank() }
            ?: recognizedTexts[captured.turnId]?.takeIf { it.isNotBlank() }
        synchronized(transcript) {
            transcript += OmniCallMessage(OmniCallRole.USER, userText.orEmpty(), captured.turnId)
            transcript += OmniCallMessage(OmniCallRole.ASSISTANT, answer.text, captured.turnId)
        }
        diagnostics(Event.Turn(
            captured.endpointAtMs,
            output.firstSoundAtMonotonicMs,
            answer.graphTimingsMs,
            answer,
            output.writtenShortsThisTurn,
            output.supplyGapsThisTurn,
            (clockMs() - captured.endpointAtMs).coerceAtLeast(0),
            captured.turnId,
            captured.endpointDecisionMs,
            answer.graphTimingsMs["speech_generate_ms"]?.takeIf { it > 0 }?.let {
                (answer.pcmSamples.toDouble() / 24_000.0) / (it / 1000.0)
            },
            answer.maxChunkIntervalMs, output.rebufferCountThisTurn, output.rebufferTotalMsThisTurn, answer.droppedChunks,
            answer.firstChunkArrivalAtMs?.let { (it - captured.endpointDecisionMs).coerceAtLeast(0) },
            output.playCalledAtMs?.let { (it - captured.endpointDecisionMs).coerceAtLeast(0) },
            output.playCalledAtMs,
            output.firstWriteCompleteAtMs,
            synchronized(transcript) { transcript.lastOrNull { it.role == OmniCallRole.USER && it.turnId == captured.turnId }?.text?.takeIf { it.isNotBlank() } },
        ))
        return answer
    }

    private suspend fun rolloverIfNeeded() {
        val occupied = engine.contextPositions
        if (occupied < ROLLOVER_AT) return
        // U8: report the rollover as it begins (prefill not yet run) so a
        // long re-prefill is visible in diagnostics, then report completion
        // with the elapsed prefill time. Rollover runs only between turns,
        // never mid-answer; only complete turn pairs are ever dropped.
        diagnostics(Event.ContextRolloverStarted(occupied, engine.estimateTextPositions(transcript)))
        val prefillStart = clockMs()
        var retained = transcript.toMutableList()
        var droppedPairs = 0
        while (retained.isNotEmpty() && engine.estimateTextPositions(retained) > MAX_CONTEXT_POSITIONS) {
            // History is always appended as complete user/assistant pairs.
            if (retained.size >= 2) retained = retained.drop(2).toMutableList() else retained.clear()
            droppedPairs++
        }
        engine.resetConversation()
        engine.prefillText(retained)
        val prefillMs = clockMs() - prefillStart
        check(engine.contextPositions <= MAX_CONTEXT_POSITIONS) { "omni_text_rollover_exceeded_context" }
        transcript.clear()
        transcript.addAll(retained)
        diagnostics(Event.ContextRollover(occupied, engine.contextPositions, droppedPairs, prefillMs))
    }

    suspend fun closeCall() {
        if (closed) return
        closed = true
        output.stopAndFlush()
        runCatching { capture.closeCall() }
        runCatching { output.close() }
        // Model residency follows selection, not call duration. Clear only the
        // host-owned conversation; the model setup owner closes OmniRuntime on swap.
        try {
            engine.endCall()
        } finally {
            transcript.clear()
            recognizedTexts.clear()
            submittedTurnIds.clear()
        }
    }

    internal fun transcriptSnapshot(): List<OmniCallMessage> = synchronized(transcript) { transcript.toList() }

    companion object {
        const val MAX_CONTEXT_POSITIONS = 4096
        const val ROLLOVER_AT = 3800
    }
}

/** Sequential call-duration driver; the installed owner supplies call identity and cancellation. */
internal class OmniVoiceCallLoop(
    private val session: OmniVoiceCallSession,
    private val isCallActive: () -> Boolean,
    private val onAnswer: (OmniCallAnswer) -> Unit,
) {
    suspend fun run() {
        try {
            session.start()
            while (isCallActive()) onAnswer(session.runTurn())
        } finally {
            session.closeCall()
        }
    }
}
