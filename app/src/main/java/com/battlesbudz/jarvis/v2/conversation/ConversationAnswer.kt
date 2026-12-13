package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.chat.AssistantStreamFilter
import com.battlesbudz.jarvis.v2.voice.VoiceRepetitionGuard
import com.battlesbudz.jarvis.v2.work.TurnOwnership

/** Exact assembled input and streaming authority transferred from generation to recovery. */
internal data class ConversationAnswer(
    val invocation: ConversationInvocation,
    val routed: RoutedConversation,
    val prepared: PreparedConversation,
    val promptHistory: List<ChatEntry>,
    val turnPrompt: ConversationPrompt,
    val engine: ConversationBackend,
    val reply: ConversationReply,
    val submittedPrompt: String,
    val imageBytes: ByteArray?,
    val directAudio: Boolean,
    val streamFilter: AssistantStreamFilter,
    val repetitionGuard: VoiceRepetitionGuard?,
    val telemetry: ConversationInferenceTelemetry,
    /**
     * True when a structured visual-context block was injected into this
     * turn's prompt. The no-vision honesty guard treats an attached image
     * or an injected visual-context block as visual input for the turn;
     * on main today the block exists only when a chat image was attached,
     * but the flag is the seam the video-call branch's live visual context
     * will use unchanged.
     */
    val visualContextInjected: Boolean = false,
    /**
     * Turn sequence ownership claimed at admission (M7). Recovery stages
     * check it before touching shared native/session state, so a
     * superseded turn's recovery can never reset or rewrite its
     * replacement's state. Null for direct generation/recovery tests that
     * run outside coordinator admission.
     */
    val turnOwnership: TurnOwnership? = null
) {
    /** Certified by the session owner before the turn prompt is assembled. */
    var certifiedNativeMode: com.battlesbudz.jarvis.v2.ai.NativeConversationMode =
        com.battlesbudz.jarvis.v2.ai.NativeConversationMode.ORDINARY_TEXT
    /** Folder is turn-scoped and must survive every recovery reset/retry. */
    var certifiedToolFolder: com.battlesbudz.jarvis.v2.actions.ToolFolder =
        com.battlesbudz.jarvis.v2.actions.ToolFolder.FAILOPEN_ALL
    /** The certified per-turn verdict. */
    var toolCallsAllowed: Boolean = false
    /** Audio refusal quarantine is created with the stream before this answer is assembled. */
    var audioRefusalStreamGate: AudioRefusalStreamGate? = null
}

/** One native draft, including whether its resident session still contains this user turn. */
internal class ConversationDraft(
    val answer: ConversationAnswer,
    var generated: GenerationResult,
    var containsCurrentTurn: Boolean,
    var actionName: String? = null,
    var actionResultMessage: String? = null,
    var runawayLoopStopped: Boolean = false
) {
    var toolRejections: List<ToolCallRejection> = emptyList()
    var rawControlOutput = false
    var cleanedResponse = ""
}

internal data class ToolCallRejection(val name: String, val argumentsSummary: String, val basis: String)
