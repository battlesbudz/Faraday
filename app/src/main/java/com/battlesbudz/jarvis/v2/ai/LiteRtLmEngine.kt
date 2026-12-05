package com.battlesbudz.jarvis.v2.ai

import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkSubmission
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkWarmState
import com.battlesbudz.jarvis.v2.diagnostics.EngineBackendLog
import com.google.ai.edge.litertlm.*
import com.battlesbudz.jarvis.v2.actions.ToolFolder
import com.battlesbudz.jarvis.v2.work.ProcessConversationAdmission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import android.os.Looper
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

internal enum class NativeConversationMode { FIXED_PREFACE_VOICE, TOOL_VOICE, DIRECT_AUDIO, ORDINARY_TEXT, CODE }
internal data class NativeConversationCertificate(
    val mode: NativeConversationMode,
    val toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL,
)
internal fun nativeModeTransitionRequired(current: NativeConversationMode?, requested: NativeConversationMode): Boolean =
    current != requested

internal enum class RequestedBackend { GPU, CPU, NONE }

internal data class RequestedEngineBackends(
    val text: RequestedBackend,
    val vision: RequestedBackend,
    val audio: RequestedBackend
)

internal fun requestedEngineBackends(useGpu: Boolean, visionEnabled: Boolean, audioEnabled: Boolean) =
    RequestedEngineBackends(
        text = if (useGpu) RequestedBackend.GPU else RequestedBackend.CPU,
        vision = if (visionEnabled) RequestedBackend.GPU else RequestedBackend.NONE,
        audio = if (audioEnabled) RequestedBackend.CPU else RequestedBackend.NONE
    )

/**
 * Real Android adapter for a .litertlm model.
 *
 * Initialization and generation must be called from a background coroutine.
 * The model file is supplied by setup/model delivery and is never committed
 * to the repository.
 */
class LiteRtLmEngine(
    override val modelId: String,
    modelPath: String,
    cacheDir: String,
    useGpu: Boolean,
    private val tools: List<OpenApiTool> = emptyList(),
    val visionEnabled: Boolean = false,
    val audioEnabled: Boolean = false,
    private val speculativeDecoding: Boolean? = null
) : LocalModelEngine, Closeable, ToolCallEngine, CodeModeEngine {
    private companion object {
        val initializationLock = Any()
        val callbackDepth = ThreadLocal.withInitial { 0 }
        val quarantineLock = Any()
        val retainedNativeEngines = mutableSetOf<LiteRtLmEngine>()
        var quarantineAdmissionRetained = false
        fun checkNativeWorkerThread() {
            check(callbackDepth.get() == 0) { "Native lifecycle control is forbidden in model callbacks" }
            check(Looper.myLooper() != Looper.getMainLooper()) { "Native lifecycle control requires a worker thread" }
        }
        inline fun nativeCallback(block: () -> Unit) {
            callbackDepth.set(callbackDepth.get() + 1)
            try { block() } finally { callbackDepth.set(callbackDepth.get() - 1) }
        }
    }
    private val modelSpec = ModelCatalog.resolve(modelId)
    private val requestedBackends = requestedEngineBackends(useGpu, visionEnabled, audioEnabled)
    @OptIn(ExperimentalApi::class)
    private val engine = synchronized(initializationLock) {
        // The SDK reads this global flag while constructing the native engine.
        // Keep it scoped to our constructor and restore it on every exit.
        val previousBenchmark = ExperimentalFlags.enableBenchmark
        try {
            ExperimentalFlags.enableBenchmark = true
            // GPU-or-fail: a GPU request either builds on GPU or fails with the SDK error;
            // nothing retries on a slower backend. Audio is CPU because the shipped bundle
            // declares backend_constraint=cpu for tf_lite_audio_encoder_hw. Vision/audio
            // adapters run on CPU inside the SDK by construction.
            Engine(EngineConfig(
                modelPath = modelPath,
                cacheDir = java.io.File(cacheDir, modelId).apply { mkdirs() }.path,
                backend = if (requestedBackends.text == RequestedBackend.GPU) Backend.GPU() else Backend.CPU(),
                visionBackend = if (requestedBackends.vision == RequestedBackend.GPU) Backend.GPU() else null,
                audioBackend = if (requestedBackends.audio == RequestedBackend.CPU) Backend.CPU() else null,
                maxNumImages = if (visionEnabled) 1 else null,
                maxNumTokens = modelSpec.contextTokens
            ))
        } finally { ExperimentalFlags.enableBenchmark = previousBenchmark }
    }
    private val lifecycle = CheckedConversationLifecycle(
        createConversation = ::createConversation,
        cancelConversation = { it.cancelProcess() },
        awaitIdle = { it.awaitIdle() },
        closeConversation = { it.close() },
        closeEngine = { if (engine.isInitialized()) engine.close() },
        checkWorkerThread = ::checkNativeWorkerThread,
        onQuarantined = { retainProcessQuarantine() }
    )

    /**
     * Ordinary text jobs release their admission count in invokeOnCompletion too. Keep one
     * additional process reservation and the actual Engine strongly retained before that can
     * happen. This safety latch deliberately lasts until process exit, including after an
     * explicit disposal retry; it never permits a new inference or model-file replacement.
     */
    private fun retainProcessQuarantine() = synchronized(quarantineLock) {
        if (!quarantineAdmissionRetained) {
            ProcessConversationAdmission.activeJobs.incrementAndGet()
            quarantineAdmissionRetained = true
        }
        retainedNativeEngines.add(this)
        Unit
    }

    /** A terminal callback is never proof that the model lease can be released. */
    val nativeResourcesSafeToRelease: Boolean get() = lifecycle.safeToRelease
    val isNativeQuarantined: Boolean get() = lifecycle.isQuarantined
    /** True once engine close has been requested; a closed engine must not be reset or reused. */
    val isNativeClosed: Boolean get() = lifecycle.isClosed
    val requiresConfirmedHistoryRebuild: Boolean get() = lifecycle.requiresConfirmedHistoryRebuild
    /** True when the resident native conversation holds at least one accepted turn. */
    val hasNativeConversationHistory: Boolean get() = lifecycle.hasConversationHistory

    /** Reports actual submissions, including incremental input, retries and recognition fallback. */
    var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
    /** Native submission/raw-callback timing; intentionally carries no generated text. */
    var onInferenceProgress: (InferenceProgress) -> Unit = {}
    /** Classification and text-free completion observer; copied before every native submission. */
    var benchmarkPurpose: PipelineBenchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
    var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
    private val benchmarkNativeWorkStarted = AtomicBoolean(false)
    private var benchmarkInitializationMs: Long? = null
    private fun takeBenchmarkInitializationMs(): Long? = synchronized(this) {
        benchmarkInitializationMs.also { benchmarkInitializationMs = null }
    }

    private var nativeSession = 0L
    private var nativeSubmissions = 0
    private var lastConversationResetReason: String? = null
    private var liveConversationMode: NativeConversationMode? = null
    private var certifiedConversationMode: NativeConversationMode? = null
    internal val liveConversationModeTag: NativeConversationMode? get() = liveConversationMode
    internal val certifiedConversationModeTag: NativeConversationMode? get() = certifiedConversationMode
    /** Continuations require a real, healthy conversation with submitted turn history. */
    internal val canContinueCurrentConversation: Boolean
        get() = lifecycle.hasConversationHistory && !lifecycle.isQuarantined && !lifecycle.isClosed &&
            !lifecycle.requiresConfirmedHistoryRebuild && liveConversationMode != null
    internal val continuationBlockReason: String
        get() = when {
            lifecycle.isQuarantined -> "quarantined"
            lifecycle.isClosed -> "closed"
            lifecycle.requiresConfirmedHistoryRebuild -> "confirmed_history_rebuild_required"
            !lifecycle.hasConversationHistory -> "no_live_conversation_history"
            liveConversationMode == null -> "live_mode_unavailable"
            else -> "continuation_not_eligible"
        }
    fun inputContextDescription(): String =
        "nativeSession=$nativeSession nativePriorSubmissions=$nativeSubmissions toolsEnabled=$toolsEnabled " +
            "certifiedMode=${certifiedConversationMode ?: "unset"} toolFolder=${certifiedToolFolder.name.lowercase()} " +
            "liveMode=${liveConversationMode ?: "uncreated"} " +
                "promptShape=${if (nativeSubmissions == 0) "seed" else "delta"} " +
            "fixedVoicePreface=${if (fixedVoicePreface) GemmaVoicePreface.POLICY else "none"} " +
            "systemInstructionChars=${if (fixedVoicePreface) GemmaVoicePreface.systemInstruction(
                certifiedConversationMode == NativeConversationMode.DIRECT_AUDIO).length else 0} " +
            "resetReason=${lastConversationResetReason ?: "none"}"

    internal fun createVoicePrefillSession(): com.battlesbudz.jarvis.v2.voice.VoicePrefillSession {
        checkNativeWorkerThread()
        val purpose = benchmarkPurpose
        val sink = onBenchmarkSubmission
        val progressSink = onInferenceProgress
        if (!modelSpec.incrementalGemmaInput) {
            return TemplateVoiceSession { prompt, imageBytes, onToken ->
                setToolsEnabled(false)
                resetConversation()
                onPromptSubmitted(prompt, 0)
                // Snapshot synthesis: a buffered snapshot image rides the
                // same contents shape as the chat-photo route.
                if (imageBytes != null) generateWithContents(
                    Contents.of(Content.ImageBytes(imageBytes), Content.Text(prompt)), onToken,
                    prompt.length, "image_text", imageBytes = imageBytes.size, purpose = purpose, sink = sink)
                else generateWithContents(Contents.of(prompt), onToken, prompt.length, "text", purpose = purpose, sink = sink)
            }
        }
        // Voice owns this engine exclusively. Do not allocate a second idle KV cache.
        lifecycle.resetForConfirmedHistory()
        val child = lifecycle.createChild({ engine.createSession() }) { it.awaitIdle(); it.close() }
        val native = LiteRtNativeVoiceSession(child.child,
            checkWorkerThread = ::checkNativeWorkerThread,
            runCallback = { block -> nativeCallback(block) })
        return LiteRtVoicePrefillSession(
            session = object : VoiceNativeSession by native {
                override fun awaitIdle() {
                    try { native.awaitIdle() }
                    catch (error: Throwable) { lifecycle.quarantineChild(child, error); throw error }
                }
                override fun close() = lifecycle.closeChild(child)
            },
            benchmarkModelId = modelId,
            benchmarkPurpose = purpose,
            benchmarkSink = sink,
            benchmarkInitializationMs = takeBenchmarkInitializationMs(),
            onBenchmarkNativeWorkStarted = { benchmarkNativeWorkStarted.set(true) },
            onInferenceProgress = progressSink
        )
    }

    private var fixedVoicePreface = false
    private var certifiedToolFolder = ToolFolder.FAILOPEN_ALL
    internal val liveToolFolder: ToolFolder? get() =
        certifiedToolFolder.takeIf { certifiedConversationMode == NativeConversationMode.DIRECT_AUDIO }
    internal val hasFixedVoicePreface: Boolean get() = fixedVoicePreface
    private var toolsEnabled = false
    /** Read-only view of the native tool policy; never resets the conversation. */
    internal val toolsEnabledState: Boolean get() = toolsEnabled

    /** Synchronous SDK prefill; caller serializes encoder compute behind this operation. */
    internal suspend fun prepareVoiceConversation(isCurrent: () -> Boolean): Boolean {
        checkNativeWorkerThread()
        currentCoroutineContext().ensureActive()
        check(modelSpec.incrementalGemmaInput && audioEnabled)
        if (!fixedVoicePreface) {
            resetConversation()
            fixedVoicePreface = true
            certifiedConversationMode = NativeConversationMode.FIXED_PREFACE_VOICE
        }
        return try {
            val prepared = lifecycle.prepareConversation(isCurrent)
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) { resetConversation(); false } else prepared
        } catch (cancelled: CancellationException) {
            resetConversation()
            throw cancelled
        }
    }

    /** Never preserve a used history merely to save preparation time. */
    internal suspend fun resetForVoiceSpeculation(): Boolean {
        val retainedPreparedConversation = lifecycle.hasUnusedPreparedConversation
        if (!retainedPreparedConversation) resetConversation("voice_speculation_seed_required")
        return !retainedPreparedConversation
    }

    /** Called by the session owner before deciding whether to seed confirmed history. */
    internal suspend fun prepareOrdinaryConversation(): Boolean {
        if (codeMode) { releaseCodeConversation(); return true }
        if (!fixedVoicePreface) return false
        resetConversation()
        return true
    }

    private fun ordinaryPrompt(prompt: String): String {
        check(!fixedVoicePreface) { "Ordinary input mode must be prepared before prompt assembly" }
        return prompt
    }

    private suspend fun audioPrompt(prompt: String, mode: NativeConversationMode): String = when (mode) {
        NativeConversationMode.DIRECT_AUDIO -> {
            GemmaVoicePreface.directAudioUserText(prompt)
        }
        NativeConversationMode.FIXED_PREFACE_VOICE -> GemmaVoicePreface.userText(prompt) ?: prompt
        else -> prompt
    }

    internal suspend fun ensureConversationMode(mode: NativeConversationMode,
                                                toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL): Boolean {
        val wantsFixedPreface = mode == NativeConversationMode.FIXED_PREFACE_VOICE || mode == NativeConversationMode.DIRECT_AUDIO
        val wantsTools = mode == NativeConversationMode.TOOL_VOICE ||
            mode == NativeConversationMode.DIRECT_AUDIO && toolFolder != ToolFolder.CHAT
        val folderChanged = mode == NativeConversationMode.DIRECT_AUDIO &&
            certifiedConversationMode == NativeConversationMode.DIRECT_AUDIO && certifiedToolFolder != toolFolder
        if (!nativeModeTransitionRequired(certifiedConversationMode, mode) && !folderChanged &&
            fixedVoicePreface == wantsFixedPreface && toolsEnabled == wantsTools) return false
        val previousFolder = certifiedToolFolder
        resetConversation(if (folderChanged) "tool_folder:${previousFolder.name.lowercase()}_to_${toolFolder.name.lowercase()}"
            else "mode_transition:${mode.name.lowercase()}")
        fixedVoicePreface = wantsFixedPreface
        toolsEnabled = wantsTools
        codeMode = mode == NativeConversationMode.CODE
        certifiedConversationMode = mode
        certifiedToolFolder = toolFolder
        return true
    }

    /** Owner recovery when the live tag disagrees with its certified mode. */
    internal suspend fun resetAndEnsureConversationMode(mode: NativeConversationMode,
                                                        toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL): Boolean {
        resetConversation()
        fixedVoicePreface = mode == NativeConversationMode.FIXED_PREFACE_VOICE || mode == NativeConversationMode.DIRECT_AUDIO
        toolsEnabled = mode == NativeConversationMode.TOOL_VOICE ||
            mode == NativeConversationMode.DIRECT_AUDIO && toolFolder != ToolFolder.CHAT
        codeMode = mode == NativeConversationMode.CODE
        certifiedConversationMode = mode
        certifiedToolFolder = toolFolder
        return true
    }

    /** Owner reset already disposed the old child; certify the next lazy child without resetting twice. */
    internal fun certifyConversationModeAfterReset(mode: NativeConversationMode,
                                                   toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL) {
        checkNativeWorkerThread()
        fixedVoicePreface = mode == NativeConversationMode.FIXED_PREFACE_VOICE || mode == NativeConversationMode.DIRECT_AUDIO
        toolsEnabled = mode == NativeConversationMode.TOOL_VOICE ||
            mode == NativeConversationMode.DIRECT_AUDIO && toolFolder != ToolFolder.CHAT
        codeMode = mode == NativeConversationMode.CODE
        certifiedConversationMode = mode
        certifiedToolFolder = toolFolder
    }

    override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
        // Direct-audio declarations are certified as a folder for this turn;
        // generic boolean toggles cannot reshape that native session.
        if (certifiedConversationMode == NativeConversationMode.DIRECT_AUDIO) return false
        if (toolsEnabled == enabled && !(enabled && fixedVoicePreface)) return false
        resetConversation()
        if (enabled) fixedVoicePreface = false
        toolsEnabled = enabled
        return true
    }

    private var codeMode = false
    /** Read-only view of code-mode preparation; never resets the conversation. */
    override val codeModeActive: Boolean get() = codeMode
    /** Native conversation sessions so far; the code reuse rule keys on this count. */
    override val conversationGeneration: Long get() = nativeSession

    /**
     * Prepares the shared conversation for code mode (code-and-export
     * scope sections 3.5 and 4.2): a reset, after which the next
     * conversation is created from [codeConversationConfig] — tools
     * disabled, the code prompt as system instruction, the code sampler.
     * Always prepares fresh. The reset itself clears the flag (see
     * [resetConversation]); the flag is set after it, so the conversation
     * created lazily by the next turn is the code one.
     */
    override suspend fun prepareCodeConversation(): Boolean {
        resetConversation()
        codeMode = true
        return true
    }

    /** Leaving code mode releases the conversation; chat rebuilds from confirmed history. */
    override suspend fun releaseCodeConversation() {
        if (!codeMode) return
        codeMode = false
        resetConversation()
    }

    private fun createConversation() = engine.createConversation(
        if (codeMode) codeConversationConfig(modelSpec)
        else modelConversationConfig(modelSpec, tools, toolsEnabled, fixedVoicePreface,
            audioRequestInstruction = certifiedConversationMode == NativeConversationMode.DIRECT_AUDIO,
            toolFolder = certifiedToolFolder)
    ).also { liveConversationMode = when {
        codeMode -> NativeConversationMode.CODE
        certifiedConversationMode == NativeConversationMode.DIRECT_AUDIO -> NativeConversationMode.DIRECT_AUDIO
        fixedVoicePreface -> NativeConversationMode.FIXED_PREFACE_VOICE
        toolsEnabled -> NativeConversationMode.TOOL_VOICE
        else -> NativeConversationMode.ORDINARY_TEXT
    } }

    @OptIn(ExperimentalApi::class)
    override suspend fun initialize() {
        val initializationBeganAt = System.nanoTime()
        try {
            currentCoroutineContext().ensureActive()
            lifecycle.initialize {
                // initialize(), rather than Engine's constructor, reads this process-global flag.
                synchronized(initializationLock) {
                    val previous = ExperimentalFlags.enableSpeculativeDecoding
                    try {
                        ExperimentalFlags.enableSpeculativeDecoding = speculativeDecoding
                        engine.initialize()
                    } finally { ExperimentalFlags.enableSpeculativeDecoding = previous }
                }
            }
        } catch (error: Throwable) {
            runCatching {
                EngineBackendLog.record(modelId, requestedBackends.text.name, requestedBackends.vision.name,
                    requestedBackends.audio.name, EngineBackendLog.Outcome.FAILED, error)
            }
            throw error
        }
        benchmarkInitializationMs = (System.nanoTime() - initializationBeganAt) / 1_000_000
        runCatching {
            EngineBackendLog.record(modelId, requestedBackends.text.name, requestedBackends.vision.name,
                requestedBackends.audio.name, EngineBackendLog.Outcome.INITIALIZED)
        }
    }

    /** The next prompt must be rebuilt from confirmed history and actual tool receipts. */
    override suspend fun resetConversation() = resetConversation(null)

    internal suspend fun resetConversation(reason: String?) = withContext(NonCancellable) {
        lifecycle.resetForConfirmedHistory()
        fixedVoicePreface = false
        toolsEnabled = false
        liveConversationMode = null
        certifiedConversationMode = null
        certifiedToolFolder = ToolFolder.FAILOPEN_ALL
        // A reset is how every mode change already happens; it always
        // leaves code mode too, so a stale code conversation can never be
        // mistaken for a chat or voice one (scope section 3.5).
        codeMode = false
        nativeSession++
        nativeSubmissions = 0
        lastConversationResetReason = reason
    }

    override suspend fun generate(
        prompt: String,
        onToken: (String) -> Unit
    ): GenerationResult {
        val userPrompt = ordinaryPrompt(prompt)
        onPromptSubmitted(userPrompt, 0)
        return generateWithContents(Contents.of(userPrompt), onToken, userPrompt.length, "text")
    }

    /** Conversation submissions carry the session owner's certified native mode explicitly. */
    internal suspend fun generate(
        prompt: String,
        mode: NativeConversationMode,
        onToken: (String) -> Unit
    ): GenerationResult {
        val userPrompt = prompt
        onPromptSubmitted(userPrompt, 0)
        return generateWithContents(Contents.of(userPrompt), onToken, userPrompt.length,
            "text:${mode.name.lowercase()}")
    }

    suspend fun generate(
        prompt: String,
        imageBytes: ByteArray,
        onToken: (String) -> Unit
    ): GenerationResult {
        require(visionEnabled && modelSpec.supportsVision) { "$modelId does not support image input. Select a vision model." }
        val userPrompt = ordinaryPrompt(prompt)
        onPromptSubmitted(userPrompt, 0)
        return generateWithContents(Contents.of(Content.ImageBytes(imageBytes), Content.Text(userPrompt)), onToken,
            userPrompt.length, "image_text", imageBytes = imageBytes.size)
    }

    internal suspend fun generate(
        prompt: String,
        imageBytes: ByteArray,
        mode: NativeConversationMode,
        onToken: (String) -> Unit
    ): GenerationResult {
        require(visionEnabled && modelSpec.supportsVision) { "$modelId does not support image input. Select a vision model." }
        onPromptSubmitted(prompt, 0)
        return generateWithContents(Contents.of(Content.ImageBytes(imageBytes), Content.Text(prompt)), onToken,
            prompt.length, "image_text:${mode.name.lowercase()}", imageBytes = imageBytes.size)
    }

    /**
     * Sends audio directly to the multimodal Gemma conversation.
     * The byte array should contain a supported audio file, preferably a
     * 16 kHz mono WAV for predictable on-device preprocessing.
     */
    /** Mode is certified by ConversationModelSession before this submission is assembled. */
    internal suspend fun generateAudio(
        prompt: String,
        audioBytes: ByteArray,
        mode: NativeConversationMode,
        onToken: (String) -> Unit
    ): GenerationResult {
        require(audioEnabled && modelSpec.supportsAudio) { "$modelId requires Whisper for speech recognition." }
        val userPrompt = audioPrompt(prompt, mode)
        onPromptSubmitted(userPrompt, audioBytes.size)
        return generateWithContents(audioMessageContents(userPrompt, audioBytes), onToken,
            userPrompt.length, "audio_text:${mode.name.lowercase()}", audioBytes = audioBytes.size)
    }

    /** Mode is certified by the session owner before this combined submission is assembled. */
    internal suspend fun generateAudioWithImage(
        prompt: String,
        audioBytes: ByteArray,
        imageBytes: ByteArray,
        mode: NativeConversationMode,
        onToken: (String) -> Unit
    ): GenerationResult {
        require(audioEnabled && modelSpec.supportsAudio) { "$modelId requires Whisper for speech recognition." }
        require(visionEnabled && modelSpec.supportsVision) { "$modelId does not support image input. Select a vision model." }
        val userPrompt = audioPrompt(prompt, mode)
        onPromptSubmitted(userPrompt, audioBytes.size)
        return generateWithContents(audioImageMessageContents(userPrompt, audioBytes, imageBytes), onToken,
            userPrompt.length, "audio_image_text:${mode.name.lowercase()}",
            audioBytes = audioBytes.size, imageBytes = imageBytes.size)
    }

    /** Sealed audio follows the same explicit mode certificate as byte audio. */
    internal suspend fun generateSealedAudio(
        prompt: String,
        artifact: Content.SealedAudioEmbeddings,
        onToken: (String) -> Unit,
        mode: NativeConversationMode,
        maxPendingCallbacks: Int = Channel.UNLIMITED
    ): GenerationResult {
        require(audioEnabled && modelSpec.supportsAudio) { "$modelId does not support native audio input." }
        val pcmBytes = artifact.pcmSampleCount * 2
        val userPrompt = audioPrompt(prompt, mode)
        onPromptSubmitted(userPrompt, pcmBytes)
        return generateWithContents(Contents.of(Content.Text(userPrompt), artifact), onToken,
            userPrompt.length, "sealed_audio_text:${mode.name.lowercase()}", audioBytes = pcmBytes,
            maxPendingCallbacks = maxPendingCallbacks)
    }

    /** Sealed audio and its frame share one mode-certified native user message. */
    internal suspend fun generateSealedAudioWithImage(
        prompt: String,
        artifact: Content.SealedAudioEmbeddings,
        imageBytes: ByteArray,
        onToken: (String) -> Unit,
        mode: NativeConversationMode,
        maxPendingCallbacks: Int = Channel.UNLIMITED
    ): GenerationResult {
        require(audioEnabled && modelSpec.supportsAudio) { "$modelId does not support native audio input." }
        require(visionEnabled && modelSpec.supportsVision) { "$modelId does not support image input. Select a vision model." }
        val pcmBytes = artifact.pcmSampleCount * 2
        val userPrompt = audioPrompt(prompt, mode)
        onPromptSubmitted(userPrompt, pcmBytes)
        return generateWithContents(sealedAudioImageMessageContents(userPrompt, artifact, imageBytes), onToken,
            userPrompt.length, "sealed_audio_image_text:${mode.name.lowercase()}",
            audioBytes = pcmBytes, imageBytes = imageBytes.size, maxPendingCallbacks = maxPendingCallbacks)
    }

    private suspend fun generateWithContents(
        contents: Contents,
        onToken: (String) -> Unit,
        promptChars: Int,
        mode: String,
        audioBytes: Int = 0,
        imageBytes: Int = 0,
        purpose: PipelineBenchmarkPurpose = benchmarkPurpose,
        sink: (PipelineBenchmarkSubmission) -> Unit = onBenchmarkSubmission,
        maxPendingCallbacks: Int = Channel.UNLIMITED
    ): GenerationResult = generateWithMessage(Message.user(contents), onToken,
        promptChars, mode, audioBytes, imageBytes, purpose, sink, maxPendingCallbacks)

    suspend fun sendToolResult(
        call: ToolCall,
        resultMessage: String,
        onToken: (String) -> Unit
    ): GenerationResult = generateWithMessage(
        Message.tool(Contents.of(Content.ToolResponse(call.name, resultMessage))),
        onToken, resultMessage.length, "tool_response", purpose = PipelineBenchmarkPurpose.TOOL
    )

    /** Keep a batch in one native tool message so no call/result is discarded. */
    suspend fun sendToolResults(
        results: List<Pair<ToolCall, String>>,
        onToken: (String) -> Unit
    ): GenerationResult = generateWithMessage(
        Message.tool(Contents.of(*results.map { Content.ToolResponse(it.first.name, it.second) }.toTypedArray())),
        onToken, results.sumOf { it.second.length }, "tool_response", purpose = PipelineBenchmarkPurpose.TOOL
    )

    private suspend fun generateWithMessage(
        message: Message,
        onToken: (String) -> Unit,
        promptChars: Int,
        mode: String,
        audioBytes: Int = 0,
        imageBytes: Int = 0,
        purpose: PipelineBenchmarkPurpose = benchmarkPurpose,
        sink: (PipelineBenchmarkSubmission) -> Unit = onBenchmarkSubmission,
        maxPendingCallbacks: Int = Channel.UNLIMITED
    ): GenerationResult {
        require(maxPendingCallbacks == Channel.UNLIMITED || maxPendingCallbacks in 1..128)
        checkNativeWorkerThread()
        currentCoroutineContext().ensureActive()
        val startedAt = System.nanoTime()
        val progressSink = onInferenceProgress
        val benchmark = NativeInferenceBenchmark(modelId, purpose,
            if (benchmarkNativeWorkStarted.compareAndSet(false, true)) PipelineBenchmarkWarmState.COLD else PipelineBenchmarkWarmState.WARM,
            mode, audioBytes, imageBytes, takeBenchmarkInitializationMs(), sink)
        var firstTokenAt: Long? = null
        val output = StringBuilder()
        val toolCalls = mutableListOf<ToolCall>()
        var streamEvents = 0
        val firstCallbackAt = java.util.concurrent.atomic.AtomicLong()
        val firstRawTextReported = java.util.concurrent.atomic.AtomicBoolean(false)
        var nativeSubmitMs: Long? = null
        var benchmarkOutcome = PipelineBenchmarkOutcome.ERROR
        var benchmarkError: Throwable? = null
        var nativeTokens: NativeTokenTelemetry? = null

        val responses = Channel<Message>(maxPendingCallbacks)
        val preparationStartedAt = System.nanoTime()
        val wasEarlyPrepared = lifecycle.hasUnusedPreparedConversation
        val nativeTurn = lifecycle.beginTurn()
        benchmark.measurement.conversationReady(preparationStartedAt, wasEarlyPrepared)
        val activeConversation = nativeTurn.conversation
        val ownerJob = currentCoroutineContext()[Job]
        nativeSubmissions++
        var completed = false
        var emptyCompletion = false
        try {
            try {
            currentCoroutineContext().ensureActive()
            val submittedAt = System.nanoTime() / 1_000_000
            progressSink(InferenceProgress(submittedAtMs = submittedAt))
            val nativeSubmitBeganAt = System.nanoTime()
            benchmark.measurement.submissionStarted(nativeSubmitBeganAt)
            try { activeConversation.sendMessageAsync(message, object : MessageCallback {
                override fun onMessage(message: Message) = nativeCallback {
                    val hasText = message.toString().isNotEmpty()
                    val callbackAt = benchmark.measurement.callback(hasText)
                    firstCallbackAt.compareAndSet(0L, callbackAt)
                    if (hasText && firstRawTextReported.compareAndSet(false, true))
                        progressSink(InferenceProgress(firstRawTokenAtMs = callbackAt / 1_000_000))
                    if (responses.trySend(message).isFailure)
                        responses.close(IllegalStateException("native_response_queue_capacity"))
                }
                override fun onDone() = nativeCallback {
                    try { benchmark.measurement.terminal() } finally { responses.close() }
                }
                override fun onError(throwable: Throwable) = nativeCallback {
                    try { benchmark.measurement.terminal() } finally { responses.close(throwable) }
                }
            }) } finally {
                benchmark.measurement.submitted(nativeSubmitBeganAt)
                nativeSubmitMs = (System.nanoTime() - nativeSubmitBeganAt) / 1_000_000
            }
            } catch (error: Throwable) {
                benchmark.measurement.terminal()
                throw error
            }
            for (response in responses) {
                val messageText = response.toString()
                benchmark.measurement.consumed(messageText.isNotEmpty())
                response.toolCalls.forEach {
                    toolCalls += ToolCall(it.name, JSONObject(it.arguments).toString())
                }
                if (messageText.isNotEmpty()) {
                    benchmark.measurement.visibleText()
                    firstTokenAt = firstTokenAt ?: System.nanoTime()
                    streamEvents++
                    output.append(messageText)
                    onToken(messageText)
                }
            }
            benchmark.measurement.consumerDrained()
            completed = true
            emptyCompletion = output.isBlank() && toolCalls.isEmpty()
        } catch (error: Throwable) {
            benchmarkError = error
            benchmarkOutcome = if (error is CancellationException) PipelineBenchmarkOutcome.CANCELLED else PipelineBenchmarkOutcome.ERROR
            throw error
        } finally {
            try {
                // This blocking SDK call includes the last native callback returning. Never
                // replace it with a callback latch, coroutine timeout, or unchecked destructor.
                val accepted = withContext(NonCancellable) {
                    lifecycle.finishTurn(nativeTurn,
                        successful = { completed && !emptyCompletion && ownerJob?.isActive != false },
                        onDrained = { nativeTokens = readNativeTelemetry(it) })
                }
                if (accepted || emptyCompletion) benchmarkOutcome = PipelineBenchmarkOutcome.COMPLETE
                else if (benchmarkError == null) {
                    throw CancellationException("Native turn cancelled while draining")
                }
            } catch (cleanupError: Throwable) {
                if (benchmarkError != null) {
                    if (cleanupError !== benchmarkError) benchmarkError.addSuppressed(cleanupError)
                } else {
                    benchmarkError = cleanupError
                    benchmarkOutcome = if (cleanupError is CancellationException)
                        PipelineBenchmarkOutcome.CANCELLED else PipelineBenchmarkOutcome.ERROR
                    throw cleanupError
                }
            } finally {
                responses.cancel()
                benchmark.finish(benchmarkOutcome, output.length, promptChars, streamEvents, error = benchmarkError,
                    nativeTokens = nativeTokens)
            }
        }

        val finishedAt = System.nanoTime()
        val firstTokenMs = firstTokenAt?.let { (it - startedAt) / 1_000_000 } ?: -1L
        val totalMs = (finishedAt - startedAt) / 1_000_000
        // LiteRT-LM currently exposes streamed text rather than token IDs on
        // Android. Four characters per token is a useful English estimate;
        // keep streamEvents separately so diagnostics remain honest.
        val estimatedTokens = output.toString().estimateTokenCount()
        val decodeMs = firstTokenAt?.let { finishedAt - it } ?: 0L
        return GenerationResult(
            text = output.toString(),
            timeToFirstTokenMs = firstTokenMs,
            decodeTokensPerSecond = if (decodeMs > 0 && estimatedTokens > 0) {
                estimatedTokens * 1_000.0 / (decodeMs / 1_000_000.0)
            } else null,
            outputTokens = estimatedTokens,
            totalGenerationTimeMs = totalMs,
            streamEvents = streamEvents,
            toolCalls = toolCalls,
            nativeSubmitMs = nativeSubmitMs,
            firstCallbackMs = firstCallbackAt.get().takeIf { it != 0L }?.let { (it - startedAt) / 1_000_000 }
        )
    }

    private fun String.estimateTokenCount(): Int =
        if (isBlank()) 0 else ((trim().length + 3) / 4).coerceAtLeast(streamEventsFallback())

    private fun String.streamEventsFallback(): Int =
        trim().split(Regex("\\s+")).count().coerceAtLeast(1)

    @OptIn(ExperimentalApi::class)
    private fun readNativeTelemetry(active: com.google.ai.edge.litertlm.Conversation): NativeTokenTelemetry? {
        val began = System.nanoTime()
        return runCatching {
            val measured = active.getBenchmarkInfo()
            NativeTokenTelemetry.checked(measured.lastPrefillTokenCount, measured.lastDecodeTokenCount,
                measured.timeToFirstTokenInSecond, measured.lastPrefillTokensPerSecond,
                measured.lastDecodeTokensPerSecond, (System.nanoTime() - began) / 1_000_000.0)
        }.getOrNull()
    }

    /** Must be called by the resource owner after child jobs join, off UI and callbacks. */
    override fun close() = lifecycle.close()

    /** Explicit recovery only; a failed attempt keeps both native resources and leases retained. */
    fun retryQuarantinedClose() = lifecycle.retryQuarantinedClose()
}

/** One construction and initialization attempt; failed initialized engines are always closed. */
internal suspend fun <T> runSingleBackendAttempt(
    gpuRequested: Boolean,
    construct: suspend (useGpu: Boolean) -> T,
    initialize: suspend (T) -> Unit,
    close: (T) -> Unit
): T {
    val value = construct(gpuRequested)
    try {
        initialize(value)
    } catch (error: Throwable) {
        runCatching { close(value) }
        throw error
    }
    return value
}

/** Creates [LiteRtLmEngine] instances on the caller's requested backend. */
internal object LiteRtLmEngineFactory {
    /** Construct only; the caller initializes (and owns closing) the engine. */
    suspend fun create(
        modelId: String,
        modelPath: String,
        cacheDir: String,
        useGpu: Boolean,
        tools: List<OpenApiTool> = emptyList(),
        visionEnabled: Boolean = false,
        audioEnabled: Boolean = false,
        speculativeDecoding: Boolean? = null
    ): LiteRtLmEngine = LiteRtLmEngine(modelId, modelPath, cacheDir, useGpu, tools, visionEnabled, audioEnabled, speculativeDecoding)

    /**
     * Construct and initialize once; initialization failure closes the engine
     * and propagates the same error without changing the requested backend.
     */
    suspend fun createInitialized(
        modelId: String,
        modelPath: String,
        cacheDir: String,
        useGpu: Boolean,
        tools: List<OpenApiTool> = emptyList(),
        visionEnabled: Boolean = false,
        audioEnabled: Boolean = false,
        speculativeDecoding: Boolean? = null
    ): LiteRtLmEngine = runSingleBackendAttempt(
        gpuRequested = useGpu,
        construct = { gpu -> LiteRtLmEngine(modelId, modelPath, cacheDir, gpu, tools, visionEnabled, audioEnabled, speculativeDecoding) },
        initialize = { it.initialize() },
        close = { it.close() }
    )
}
