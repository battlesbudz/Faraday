package com.battlesbudz.jarvis.v2.runtime.turn

import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngine
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.voice.AsrEngine
import com.battlesbudz.jarvis.v2.voice.AudioInput
import com.battlesbudz.jarvis.v2.voice.AudioTurnCapture
import com.battlesbudz.jarvis.v2.voice.CallFinalInput
import com.battlesbudz.jarvis.v2.voice.CapturedVoiceTurn
import com.battlesbudz.jarvis.v2.voice.IncrementalVoiceInput
import com.battlesbudz.jarvis.v2.voice.PiperVoiceOutput
import com.battlesbudz.jarvis.v2.voice.TtsEngine
import com.battlesbudz.jarvis.v2.voice.VoiceModelSession
import java.io.File

/** Frozen selection and final typed input at turn admission; live drafts have no authority. */
internal data class VoiceTurnRequest(
    val queuedTypedInput: CallFinalInput?,
    val directAudioTurn: Boolean,
    val captionAsrEnabled: Boolean,
    val asrEngine: AsrEngine,
    val ttsEngine: TtsEngine,
    val asrTurnId: String,
)

/** Fully prepared resources. Their release owner is [VoiceTurnLifetime], not this value. */
internal data class PreparedVoiceTurn(
    val engine: LiteRtLmEngine,
    val selectedSpec: LocalModelSpec,
    val asrDirectory: File?,
    val ttsDirectory: File,
    val input: AudioInput,
    val expectedCallId: String,
    val models: VoiceModelSession,
    val voiceHistory: List<ChatEntry>,
    val output: PiperVoiceOutput,
    val incremental: IncrementalVoiceInput,
    val activeCapture: AudioTurnCapture,
    val correction: CapturedVoiceTurn?,
    val speakerGate: com.battlesbudz.jarvis.v2.voice.speaker.SpeakerGate,
    val speakerActionEligible: java.util.concurrent.atomic.AtomicBoolean,
    val directAudioTurn: Boolean,
    val replyAsrEnabled: Boolean,
    /** True when this turn answers on the live persistent call conversation,
     * so recognition stages may run on it without resetting it. */
    val callSessionReusable: Boolean = false
)

/** Final recognition evidence. Only this value may advance to phone or ordinary answer stages. */
internal data class FinalizedVoiceTurn(
    val transcript: String,
    val asrTranscript: String,
    val audioBytes: ByteArray,
    val audioIsComplete: Boolean,
    val recognitionIssue: String?,
    val preparedText: IncrementalVoiceInput?,
    val endpointAt: Long,
    val initialActionPlan: ActionTurnPlan,
    val sealedVoiceAudio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings? = null,
    val nativeAudioTiming: com.battlesbudz.jarvis.v2.voice.NativeAudioCaptureTiming? = null,
    val nativeSpeculation: com.battlesbudz.jarvis.v2.voice.NativeVoiceSpeculation? = null,
    val earlyPrep: com.battlesbudz.jarvis.v2.conversation.EarlyTurnPrepResult? = null,
    val provisionalAudioSession: com.battlesbudz.jarvis.v2.voice.VoicePrefillSession? = null,
    val provisionalAudioPrompt: String? = null,
    val provisionalAudioRowsFed: Int = 0,
    val provisionalAudioChunks: Int = 0,
    val provisionalAudioReason: String? = null,
    val provisionalAudioPreviewIsCurrent: () -> Boolean = { true },
    /** Full transcript of a just-dropped near-miss turn in this call, if any. */
    val recentTurnText: String? = null,
)

/** Sole admission decision between finalized recognition and either reply stage. */
internal data class VoiceSpeakerAdmission(
    val proceed: Boolean,
    val decision: com.battlesbudz.jarvis.v2.voice.speaker.SpeakerDecision?,
    val sessionAdmitted: Boolean = false,
)

/**
 * In-call speaker trust: short utterances score noisily around the chat
 * threshold (build 2317 alternated NO_MATCH 0.413/0.445 with MATCH
 * 0.570/0.472 in one call), so once a turn in this call session MATCHes,
 * later chat turns in the same session are admitted instead of silently
 * dropped. Trust is keyed by call id — a new call's first turn is gated
 * again. A MATCH also grants session action eligibility (see
 * [VoiceSpeakerAdmissionGate]); the per-turn 0.60 threshold alone blocked
 * every owner action on build 2328.
 */
internal class SpeakerSessionTrust {
    @Volatile private var trustedCallId: String? = null
    @Volatile private var droppedCallId: String? = null
    @Volatile private var droppedText: String? = null
    @Volatile private var droppedAtMs: Long = 0L

    fun isTrusted(callId: String?): Boolean = callId != null && trustedCallId == callId

    fun recordMatch(callId: String?) {
        if (callId != null) trustedCallId = callId
    }

    /** Retain a dropped turn's full transcript so a fragment repeat can use it. */
    fun recordDropped(callId: String?, text: String?, atMs: Long = System.currentTimeMillis()) {
        if (callId == null || text.isNullOrBlank()) return
        droppedCallId = callId; droppedText = text; droppedAtMs = atMs
    }

    fun recentDropped(callId: String?, nowMs: Long = System.currentTimeMillis()): String? =
        droppedText?.takeIf { callId != null && droppedCallId == callId && nowMs - droppedAtMs in 0..120_000L }

    fun clear() { trustedCallId = null; droppedCallId = null; droppedText = null; droppedAtMs = 0L }
}

internal object VoiceSpeakerAdmissionGate {
    // A session-admitted turn whose score is still in the owner's observed
    // range keeps action eligibility; far-below scores (garble/other
    // speakers, 0.04-0.29 on build 2328) stay chat-only and any action
    // request gets an explicit spoken refusal downstream, never silence.
    const val SESSION_ACTION_FLOOR = 0.30f

    fun evaluate(
        spoken: Boolean,
        wav: ByteArray,
        callId: String? = null,
        sessionTrust: SpeakerSessionTrust? = null,
        evaluate: (ByteArray) -> com.battlesbudz.jarvis.v2.voice.speaker.SpeakerDecision,
    ): VoiceSpeakerAdmission {
        if (!spoken) return VoiceSpeakerAdmission(true, null)
        val decision = evaluate(wav)
        val wasTrusted = sessionTrust?.isTrusted(callId) == true
        if (decision.state == com.battlesbudz.jarvis.v2.voice.speaker.SpeakerState.MATCH)
            sessionTrust?.recordMatch(callId)
        val sessionAdmitted = !decision.admitted &&
            decision.state == com.battlesbudz.jarvis.v2.voice.speaker.SpeakerState.NO_MATCH &&
            wasTrusted
        if (!decision.admitted && !sessionAdmitted)
            return VoiceSpeakerAdmission(false, decision)
        // Session admission carries action eligibility: a MATCH turn is the
        // verified owner in this call, and later session turns in the
        // owner's score range inherit it. The old per-turn 0.60 action
        // threshold blocked every action on build 2328 (best score 0.541)
        // while tools were still offered, ending in a hallucinated success.
        val score = decision.score
        val actionEligible = decision.actionEligible ||
            decision.state == com.battlesbudz.jarvis.v2.voice.speaker.SpeakerState.MATCH ||
            decision.state == com.battlesbudz.jarvis.v2.voice.speaker.SpeakerState.NOT_ENROLLED ||
            (wasTrusted && score != null && score >= SESSION_ACTION_FLOOR) ||
            (wasTrusted && decision.state == com.battlesbudz.jarvis.v2.voice.speaker.SpeakerState.UNVERIFIABLE)
        return VoiceSpeakerAdmission(
            proceed = true,
            decision = decision.copy(admitted = true, actionEligible = actionEligible),
            sessionAdmitted = sessionAdmitted,
        )
    }
}

/** Intentional quiet/echo/control exits are distinct from stage exceptions/cancellation. */
internal sealed interface VoiceStageResult<out T> {
    data class Ready<T>(val value: T) : VoiceStageResult<T>
    data class Finished(val message: String) : VoiceStageResult<Nothing>
}

internal sealed interface AcceptedVoiceStageResult {
    data object NotApplicable : AcceptedVoiceStageResult
    data class Handled(val message: String) : AcceptedVoiceStageResult
}
