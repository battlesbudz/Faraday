package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.ai.InferenceProgress
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngine
import com.battlesbudz.jarvis.v2.ai.NativeConversationMode
import com.battlesbudz.jarvis.v2.actions.ToolFolder
import com.battlesbudz.jarvis.v2.ai.LocalModelEngine
import com.battlesbudz.jarvis.v2.ai.ToolCall
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkSubmission

/** Native inference boundary used by answer/recovery stages, with the same synchronous ownership. */
internal interface ConversationBackend : LocalModelEngine {
    var onPromptSubmitted: (String, Int) -> Unit
    var onInferenceProgress: (InferenceProgress) -> Unit
    var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit
    var benchmarkPurpose: PipelineBenchmarkPurpose
    /**
     * Current native tool policy, read-only. Callers that must decide whether
     * a transition (and the native conversation reset inside [setToolsEnabled])
     * is pending use this instead of mutating: a policy transition must never
     * run while a speculative owner is still draining.
     */
    val toolsEnabled: Boolean
    val liveConversationModeTag: NativeConversationMode? get() = null
    val certifiedConversationModeTag: NativeConversationMode? get() = liveConversationModeTag
    val liveToolFolder: ToolFolder? get() = null
    /** True only when the current native conversation can accept a correction message. */
    val canContinueCurrentConversation: Boolean get() = false
    val continuationBlockReason: String get() = "backend_does_not_support_continuation"
    /** Releases any backend-owned native conversation and model resources. */
    suspend fun closeBackend() {}
    /** Drops native conversation state while keeping the loaded model resident. */
    suspend fun resetBackend() {}

    /**
     * Snapshot synthesis: whether [generate] with image bytes can succeed
     * on this backend right now — the engine was built with its vision
     * backend AND the model supports image input. Call turns consult this
     * before attaching the retained call frame, so a non-vision engine
     * takes the honest text fallback instead of failing the turn.
     */
    val imageInputCapable: Boolean get() = false
    fun inputContextDescription(): String
    suspend fun setToolsEnabled(enabled: Boolean): Boolean
    suspend fun ensureMode(mode: NativeConversationMode, toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL): Boolean = setToolsEnabled(
        mode == NativeConversationMode.TOOL_VOICE ||
            mode == NativeConversationMode.DIRECT_AUDIO && toolFolder != ToolFolder.CHAT)
    /** Restore the certificate after the owner has already reset the native conversation. */
    suspend fun certifyAfterOwnerReset(mode: NativeConversationMode, toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL) { ensureMode(mode, toolFolder) }
    suspend fun resetForConfirmedHistoryAndEnsureMode(mode: NativeConversationMode, reason: String,
                                                      toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL): Boolean = ensureMode(mode, toolFolder)
    suspend fun generate(mode: NativeConversationMode, prompt: String, onToken: (String) -> Unit): GenerationResult =
        generate(prompt, onToken)
    /** Submit a correction as the next user message on the existing conversation. */
    suspend fun continueWithUserMessage(mode: NativeConversationMode, prompt: String,
                                        onToken: (String) -> Unit): GenerationResult =
        generate(mode, prompt, onToken)
    suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult
    suspend fun generate(mode: NativeConversationMode, prompt: String, imageBytes: ByteArray,
                         onToken: (String) -> Unit): GenerationResult = generate(prompt, imageBytes, onToken)
    suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult
    /** Certified by the session owner before prompt assembly for this turn. */
    suspend fun generateAudio(mode: NativeConversationMode, prompt: String, audioBytes: ByteArray,
                              onToken: (String) -> Unit): GenerationResult = generateAudio(prompt, audioBytes, onToken)
    suspend fun generateAudioWithImage(mode: NativeConversationMode, prompt: String, audioBytes: ByteArray,
                                       imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
        error("Combined audio+image generation is unsupported by this backend")
    suspend fun generateSealedAudio(prompt: String, audio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings,
                                    onToken: (String) -> Unit): GenerationResult = error("Sealed native audio is unsupported by this backend")
    suspend fun generateSealedAudio(mode: NativeConversationMode, prompt: String,
                                    audio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings,
                                    onToken: (String) -> Unit): GenerationResult = generateSealedAudio(prompt, audio, onToken)
    suspend fun generateSealedAudioWithImage(mode: NativeConversationMode, prompt: String,
                                             audio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings,
                                             imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
        error("Combined sealed-audio+image generation is unsupported by this backend")
    suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult
}

/** Wraps the resident engine; creating this adapter never creates/replaces another native model. */
internal class LiteRtConversationBackend(private val engine: LiteRtLmEngine) : ConversationBackend {
    override val modelId get() = engine.modelId
    override var onPromptSubmitted: (String, Int) -> Unit
        get() = engine.onPromptSubmitted
        set(value) { engine.onPromptSubmitted = value }
    override var onInferenceProgress: (InferenceProgress) -> Unit
        get() = engine.onInferenceProgress
        set(value) { engine.onInferenceProgress = value }
    override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit
        get() = engine.onBenchmarkSubmission
        set(value) { engine.onBenchmarkSubmission = value }
    override var benchmarkPurpose: PipelineBenchmarkPurpose
        get() = engine.benchmarkPurpose
        set(value) { engine.benchmarkPurpose = value }
    override fun inputContextDescription() = engine.inputContextDescription()
    override val toolsEnabled: Boolean get() = engine.toolsEnabledState
    override val liveConversationModeTag: NativeConversationMode? get() = engine.liveConversationModeTag
    override val certifiedConversationModeTag: NativeConversationMode? get() = engine.certifiedConversationModeTag
    override val liveToolFolder get() = engine.liveToolFolder
    override val canContinueCurrentConversation: Boolean get() = engine.canContinueCurrentConversation
    override val continuationBlockReason: String get() = engine.continuationBlockReason
    override val imageInputCapable: Boolean
        get() = engine.visionEnabled &&
            com.battlesbudz.jarvis.v2.ai.ModelCatalog.resolve(engine.modelId).supportsVision
    override suspend fun closeBackend() = engine.close()
    override suspend fun resetBackend() = engine.resetConversation()
    override suspend fun setToolsEnabled(enabled: Boolean) = engine.setToolsEnabled(enabled)
    override suspend fun ensureMode(mode: NativeConversationMode, toolFolder: ToolFolder) = engine.ensureConversationMode(mode, toolFolder)
    override suspend fun certifyAfterOwnerReset(mode: NativeConversationMode, toolFolder: ToolFolder) =
        engine.certifyConversationModeAfterReset(mode, toolFolder)
    override suspend fun resetForConfirmedHistoryAndEnsureMode(mode: NativeConversationMode, reason: String,
                                                               toolFolder: ToolFolder) =
        engine.resetAndEnsureConversationMode(mode, toolFolder)
    override suspend fun generate(prompt: String, onToken: (String) -> Unit): GenerationResult =
        error("Conversation generation requires an explicit session-owner mode")
    override suspend fun generate(mode: NativeConversationMode, prompt: String, onToken: (String) -> Unit) =
        engine.generate(prompt, mode, onToken)
    override suspend fun continueWithUserMessage(mode: NativeConversationMode, prompt: String,
                                                 onToken: (String) -> Unit) =
        engine.generate(prompt, mode, onToken)
    override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
        error("Image conversation generation requires an explicit session-owner mode")
    override suspend fun generate(mode: NativeConversationMode, prompt: String, imageBytes: ByteArray,
                                  onToken: (String) -> Unit) = engine.generate(prompt, imageBytes, mode, onToken)
    override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
        error("Audio generation requires an explicit session-owner mode")
    override suspend fun generateAudio(mode: NativeConversationMode, prompt: String, audioBytes: ByteArray,
                                       onToken: (String) -> Unit) = engine.generateAudio(prompt, audioBytes, mode, onToken)
    override suspend fun generateAudioWithImage(mode: NativeConversationMode, prompt: String, audioBytes: ByteArray,
                                                imageBytes: ByteArray, onToken: (String) -> Unit) =
        engine.generateAudioWithImage(prompt, audioBytes, imageBytes, mode, onToken)
    override suspend fun generateSealedAudio(prompt: String, audio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings,
                                            onToken: (String) -> Unit): GenerationResult =
        error("Sealed-audio generation requires an explicit session-owner mode")
    override suspend fun generateSealedAudio(mode: NativeConversationMode, prompt: String,
                                            audio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings,
                                            onToken: (String) -> Unit) = engine.generateSealedAudio(prompt, audio, onToken, mode)
    override suspend fun generateSealedAudioWithImage(mode: NativeConversationMode, prompt: String,
                                                      audio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings,
                                                      imageBytes: ByteArray, onToken: (String) -> Unit) =
        engine.generateSealedAudioWithImage(prompt, audio, imageBytes, onToken, mode)
    override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit) = engine.sendToolResults(results, onToken)
}
