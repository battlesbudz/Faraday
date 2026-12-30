package com.battlesbudz.jarvis.v2.conversation

import android.net.Uri
import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.actions.ActionTurnRunner
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkCapture
import com.battlesbudz.jarvis.v2.diagnostics.TurnLatency
import com.battlesbudz.jarvis.v2.memory.ConversationMemoryResult
import com.battlesbudz.jarvis.v2.memory.MemoryDeliveryFence
import com.battlesbudz.jarvis.v2.memory.MemoryTurnContext
import com.battlesbudz.jarvis.v2.voice.IncrementalVoiceInput

/** Immutable accepted input; the call owner retains the model lease until its returned job joins. */
internal data class ConversationInvocation(
    val prompt: String,
    val history: List<ChatEntry>,
    val imageUri: Uri? = null,
    val incrementalVoice: IncrementalVoiceInput? = null,
    val voiceAudio: ByteArray? = null,
    val voiceAudioIsComplete: Boolean = true,
    val directVoiceAudio: Boolean = false,
    val replyIdentity: String? = null,
    val conversationIdentity: String? = null,
    val callIdentity: String? = null,
    val audioUri: Uri? = null,
    val frozenActionPlan: ActionTurnPlan.Ready? = null,
    val frozenVoiceFinal: Boolean = false,
    val callOwned: Boolean = false,
    val benchmarkCapture: PipelineBenchmarkCapture? = null,
    /** Immutable, complete native encoder result; never provisional action authority. */
    val sealedVoiceAudio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings? = null,
    /** Candidate output is still held until exact final prompt/input and ordinary routing match. */
    val nativeSpeculation: com.battlesbudz.jarvis.v2.voice.NativeVoiceSpeculation? = null,
    /**
     * This turn's final ASR transcript, when one exists. On a direct-audio
     * turn [prompt] is the audio boilerplate rather than the spoken words,
     * so this is the only text form of the recognized request the native
     * tool-intent gate can check a model-emitted plan against. Null or
     * blank when no transcript exists for the turn.
     */
    val asrTranscript: String? = null,
    val speakerActionEligible: Boolean = true,
    /** Full transcript of a just-dropped near-miss turn in this call, if any. */
    val recentTurnText: String? = null,
    /** Final sealed-capture timing belongs to this accepted turn, not process-global state. */
    val nativeAudioTiming: com.battlesbudz.jarvis.v2.voice.NativeAudioCaptureTiming? = null,
    val earlyPrep: EarlyTurnPrepResult? = null,
    val provisionalAudioSession: com.battlesbudz.jarvis.v2.voice.VoicePrefillSession? = null,
    val provisionalAudioPrompt: String? = null,
    val provisionalAudioRowsFed: Int = 0,
    val provisionalAudioChunks: Int = 0,
    val provisionalAudioReason: String? = null,
    val provisionalAudioPreviewIsCurrent: () -> Boolean = { true },
    val provisionalAudioOutcomeSink: (String) -> Unit = {},
    /** Called only when a native tool pass has returned and another model pass is required. */
    val joinUserSteering: () -> String? = { null },
    val responseLanguage: String = "en"
) {
    val userText: ConversationUserText
        get() = if (directVoiceAudio) ConversationUserText.AudioOnly(replyIdentity ?: "unknown_capture")
            else ConversationUserText.Text(prompt)
}

internal sealed interface ConversationUserText {
    data class Text(val value: String) : ConversationUserText
    data class AudioOnly(val captureId: String) : ConversationUserText
}

internal fun ConversationUserText.recordKey(): String = when (this) {
    is ConversationUserText.Text -> value
    is ConversationUserText.AudioOnly -> "[Audio-only request: $captureId]"
}

internal data class ConversationCallbacks(
    val onToken: (String) -> Unit,
    val onComplete: (String) -> Unit,
    val onLatency: (TurnLatency) -> Unit = {},
    val onLiveInference: (Long?, Long?, Double?, Boolean) -> Unit = { _, _, _, _ -> },
    val onActionResult: (String, String, Boolean) -> Unit = { _, _, _ -> },
    val onPhonePlanFinished: (ActionTurnRunner.Outcome) -> Unit = {},
    val onMemoryBound: (MemoryDeliveryFence.Ticket, MemoryTurnContext) -> Unit = { _, _ -> },
    /**
     * Discarded-turn signal (M7): fired exactly once when an admitted turn
     * ends with nothing persisted (cancelled, or superseded before it could
     * publish), so listeners on this existing callback channel can clear
     * any in-flight presentation state for the turn. Never fired for a turn
     * that published a reply or a failure message.
     */
    val onTurnDiscarded: () -> Unit = {}
)

/** Approved-memory authority only; no tools, Android state or model leases are exposed here. */
internal interface ConversationMemoryAccess {
    val deliveryFence: MemoryDeliveryFence
    fun approvedSnapshot(query: String, maxChars: Int): MemoryTurnContext?
    /** Snapshot with per-record content capped for direct-audio voice turns. */
    fun approvedSnapshotCapped(query: String, maxChars: Int, maxEntryChars: Int): MemoryTurnContext? =
        approvedSnapshot(query, maxChars)
    fun adopt(context: MemoryTurnContext): Boolean
    fun clearNativeToken()
    fun isCurrent(context: MemoryTurnContext): Boolean
    fun consumeHistoryCutoff(): Boolean
    fun takeCaptureReceipt(prompt: String): ConversationMemoryResult?
}

/** Reference evidence and answer-gap policy; generated text never authorizes a phone action. */
internal interface ConversationReferences {
    suspend fun fetch(query: String): String?
    fun isInsufficientAnswer(answer: String): Boolean
    /** True when the current conversation blocks reference lookups (private mode). */
    fun isPrivateLookupBlocked(): Boolean = false
}

internal class ConversationDiagnostics(
    val record: (String) -> Unit,
    val important: (String) -> Unit,
    val summary: (String) -> Unit,
    val inferencePrompt: (String) -> Unit
)
