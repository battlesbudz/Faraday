package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngine
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.ai.NativeConversationMode
import com.battlesbudz.jarvis.v2.actions.ToolFolder
import com.battlesbudz.jarvis.v2.ai.createResidentEngine
import com.battlesbudz.jarvis.v2.chat.ShortTermConversationContext

/** The voice owner and answer owner share this state under their existing single model lease. */
internal interface ConversationSessionState {
    var engine: LiteRtLmEngine?
    fun selectedConversationEngine(): ConversationEngine = ConversationEngine.LITERT
    var llamaBackend: LlamaBroConversationBackend?
        get() = null
        set(_) {}
    suspend fun createLlamaBackend(modelId: String, modelFilePath: String): LlamaBroConversationBackend =
        error("Llama Bro backend is not available in this runtime.")
    var hasContext: Boolean
    var characters: Int
}

/** Owns native conversation replacement, engine reuse, and persisted bounded summary updates. */
internal class ConversationModelSession(
    private val state: ConversationSessionState,
    val selectedModel: () -> LocalModelSpec,
    /**
     * The single atomic admission mechanism shared with the tool reliability
     * check: a conversation turn acquires the model gate before it marks
     * itself active (see admitConversationTurn), so the check's admission
     * window and the turn's check-and-mark cannot interleave. Reading the
     * gate's state without acquiring it leaves the race where the check
     * closes the idle engine after the read but before the turn starts.
     */
    val tryBeginModelOperation: () -> Boolean,
    val endModelOperation: () -> Unit,
    private val verifyModel: (LocalModelSpec) -> Boolean,
    private val modelPath: (LocalModelSpec) -> String,
    private val cachePath: String,
    private val shortTermContext: ShortTermConversationContext,
    private val persistSummary: (String?) -> Unit
) {
    private var callTextBaseline: Pair<String, Long>? = null
    /** Turn-local guard, installed only under Conversation's existing exclusive admission. */
    var beforeNativeMutation: suspend () -> Unit = {}
    var lastResetReason: String? = null
    /** Installed by the process composition owner; reset causes remain auditable. */
    var recordResetDiagnostic: (String) -> Unit = {}
    var hasContext: Boolean
        get() = state.hasContext
        set(value) { state.hasContext = value }
    val characters get() = state.characters
    /** Native quarantine guard: a quarantined engine must never be reused until restart. */
    val isNativeQuarantined: Boolean get() = state.engine?.isNativeQuarantined == true
    val residentBackend: ConversationBackend? get() = state.llamaBackend ?: state.engine?.let(::LiteRtConversationBackend)

    fun verifyIntegrity(): Boolean = verifyModel(selectedModel())
    fun clearContextAccounting() { state.hasContext = false; state.characters = 0 }
    fun addCharacters(count: Int) { state.characters += count }
    fun clearSummary() { shortTermContext.clear() }
    suspend fun close() {
        beforeNativeMutation()
        state.llamaBackend?.closeBackend()
        state.llamaBackend = null
        state.engine?.close()
        state.engine = null
        clearContextAccounting()
        clearCallTextBaseline()
    }
    suspend fun reset() = resetForConfirmedHistory("conversation_session_reset")

    suspend fun resetForConfirmedHistory(reason: String) {
        beforeNativeMutation()
        state.llamaBackend?.resetBackend() ?: state.engine?.resetConversation()
        clearContextAccounting()
        clearCallTextBaseline()
        lastResetReason = reason
        recordResetDiagnostic("Native conversation reset reason=$reason")
    }

    /** Reset once and re-certify before a retry that must rebuild confirmed history. */
    suspend fun resetForRetry(engine: ConversationBackend, mode: NativeConversationMode, reason: String,
                              toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL) {
        beforeNativeMutation()
        engine.resetForConfirmedHistoryAndEnsureMode(mode, reason, toolFolder)
        clearContextAccounting()
        clearCallTextBaseline()
        lastResetReason = reason
        recordResetDiagnostic("Native conversation reset reason=$reason certified=${mode.name.lowercase()}")
    }

    fun modeWillChange(engine: ConversationBackend, mode: NativeConversationMode,
                       toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL): Boolean {
        val liveTag = engine.certifiedConversationModeTag
        val desiredTools = selectedModel().supportsTools &&
            (mode == NativeConversationMode.TOOL_VOICE ||
                mode == NativeConversationMode.DIRECT_AUDIO && toolFolder != ToolFolder.CHAT)
        val folderMismatch = mode == NativeConversationMode.DIRECT_AUDIO &&
            engine.liveToolFolder?.let { it != toolFolder } == true
        return folderMismatch || liveTag != mode && (liveTag != null || engine.toolsEnabled != desiredTools ||
            mode == NativeConversationMode.DIRECT_AUDIO)
    }

    suspend fun ensureMode(engine: ConversationBackend, mode: NativeConversationMode,
                           toolFolder: ToolFolder = ToolFolder.FAILOPEN_ALL): Boolean {
        val liveTag = engine.liveConversationModeTag
        // A repeated direct-audio folder certification is not a native
        // mutation and must not drain/reset the resident call or matching
        // pause speculation.
        // Backends without a mode tag retain the same no-op guarantee when
        // their observable tool policy already matches.
        val modeMayChange = modeWillChange(engine, mode, toolFolder)
        if (modeMayChange) beforeNativeMutation()
        val liveMismatch = liveTag != null && liveTag != mode
        val changed = if (liveMismatch) engine.resetForConfirmedHistoryAndEnsureMode(mode,
            "owner_live_mode_mismatch", toolFolder) else engine.ensureMode(mode, toolFolder)
        if (changed || liveMismatch) {
            clearContextAccounting()
            clearCallTextBaseline()
            lastResetReason = if (liveMismatch)
                "owner_live_mode_mismatch:${liveTag?.name?.lowercase() ?: "uncreated"}_to_${mode.name.lowercase()}"
            else "mode_transition:${mode.name.lowercase()}"
            recordResetDiagnostic("Native conversation mode reset reason=$lastResetReason " +
                "certified=${mode.name.lowercase()} live=${liveTag?.name?.lowercase() ?: "uncreated"}")
        }
        return changed
    }

    /** First plain-text answer timing is a proxy baseline only within this call's live conversation. */
    fun rememberCallTextTtft(callIdentity: String?, ttftMs: Long) {
        if (!callIdentity.isNullOrBlank() && ttftMs >= 0 && callTextBaseline?.first != callIdentity)
            callTextBaseline = callIdentity to ttftMs
    }

    fun callTextTtft(callIdentity: String?): Long? = callIdentity?.let { id ->
        callTextBaseline?.takeIf { it.first == id }?.second
    }

    private fun clearCallTextBaseline() { callTextBaseline = null }

    suspend fun prepare(imageAttached: Boolean, audioAttached: Boolean, voiceAttached: Boolean,
                        reply: ConversationReply): ConversationBackend {
        if (state.selectedConversationEngine() == ConversationEngine.LLAMA_BRO)
            return prepareLlama(imageAttached, audioAttached, voiceAttached, reply)
        check(state.engine?.isNativeQuarantined != true) { "Native model is still quarantined; ownership cannot be reused" }
        if (state.llamaBackend != null) {
            state.llamaBackend?.closeBackend()
            clearContextAccounting()
            clearCallTextBaseline()
        }
        state.llamaBackend = null
        val selected = selectedModel()
        var rebuildReason: String? = null
        if (shouldReplaceResidentEngine(state.engine?.modelId, selected.id)) {
            rebuildReason = "model_mismatch"
            close()
        }
        if (state.engine?.requiresConfirmedHistoryRebuild == true) reset()
        if (!voiceAttached) {
            // A prior direct-audio child has a fixed system preface. Change modes before
            // prompt assembly so confirmed history is reseeded after replacing that child.
            val resident = state.engine
            if (resident?.hasFixedVoicePreface == true) {
                beforeNativeMutation()
                if (resident.prepareOrdinaryConversation()) {
                    clearContextAccounting()
                    clearCallTextBaseline()
                }
            }
        }
        if (imageAttached) {
            check(selected.supportsVision) {
                "${selected.id} is text-only. Select a model with image input."
            }
            if (state.engine?.visionEnabled != true) {
                if (state.engine != null) rebuildReason = rebuildReason ?: "vision_capability_missing"
                close()
            } else reset()
        }
        if (audioAttached) {
            check(selected.supportsAudio) { "This download does not support audio input." }
            if (state.engine?.audioEnabled != true) {
                if (state.engine != null) rebuildReason = rebuildReason ?: "audio_capability_missing"
                close()
            } else reset()
        }
        if (voiceAttached && selected.supportsAudio) {
            // Resident engines are built in the canonical profile (audio
            // wired in whenever the model supports it), so an audio-capable
            // resident is left untouched: direct-voice turns deliberately
            // retain their prepared conversation (no drain, no reseed).
            // This guard only fires for a resident built without audio,
            // which the profile no longer produces; it stays so a
            // mismatched resident can never be reused for a direct-audio
            // turn, whose generateAudio would fail on the missing encoder.
            val resident = state.engine
            if (resident != null && !resident.audioEnabled) {
                rebuildReason = rebuildReason ?: "audio_capability_missing"
                close()
            }
        }
        val started = System.nanoTime()
        reply.benchmark.mark("model_load_started")
        val wasLoaded = state.engine != null
        if (!wasLoaded) clearCallTextBaseline()
        val engine = state.engine ?: createResidentEngine(
            selected, modelPath(selected), cachePath,
            visionRequired = imageAttached
        ).also { state.engine = it; clearContextAccounting() }
        val outcome = when {
            wasLoaded -> "adopted_resident"
            rebuildReason != null -> "rebuilt"
            else -> "created"
        }
        val reason = rebuildReason ?: if (wasLoaded) "resident_satisfies_requirements" else "resident_empty"
        if (!wasLoaded) reply.loadMs += (System.nanoTime() - started) / 1_000_000
        recordResetDiagnostic("Engine residency: site=conversation outcome=$outcome reason=$reason " +
            "initializeMs=${reply.loadMs} model=${engine.modelId}")
        reply.benchmark.mark("model_load_finished")
        reply.benchmark.metric("reply_model_load_ms", reply.loadMs)
        return LiteRtConversationBackend(engine)
    }

    private suspend fun prepareLlama(imageAttached: Boolean, audioAttached: Boolean, voiceAttached: Boolean,
                                     reply: ConversationReply): ConversationBackend {
        check(!imageAttached) { "The selected Llama Bro model does not support image input." }
        check(!audioAttached) { "Llama Bro accepts transcript text only; native audio input is unsupported." }
        val replacingLiteRt = state.engine != null
        state.engine?.close()
        state.engine = null
        if (replacingLiteRt) {
            clearContextAccounting()
            clearCallTextBaseline()
        }
        val selected = selectedModel()
        check(selected.id == com.battlesbudz.jarvis.v2.ai.ModelCatalog.qwen25_3bGguf.id) {
            "Choose a GGUF model from the Llama Bro model list."
        }
        val active = state.llamaBackend
        val backend = if (active?.modelId == selected.id) active else {
            active?.closeBackend()
            if (active != null) {
                clearContextAccounting()
                clearCallTextBaseline()
            }
            state.createLlamaBackend(selected.id, modelPath(selected)).also { state.llamaBackend = it }
        }
        if (!verifyModel(selected)) throw IllegalStateException("${selected.id} is not installed or failed integrity verification.")
        if (!backend.hasLoadedModel) {
            val started = System.nanoTime()
            reply.benchmark.mark("model_load_started")
            backend.prepareModel()
            reply.loadMs += (System.nanoTime() - started) / 1_000_000
            reply.benchmark.mark("model_load_finished")
            reply.benchmark.metric("reply_model_load_ms", reply.loadMs)
            recordResetDiagnostic("Engine residency: site=conversation outcome=created model=${backend.modelId} " +
                "backend=NPU initializeMs=${reply.loadMs}")
        }
        return backend
    }

    suspend fun prepareHistory(history: List<ChatEntry>, memoryHistoryInvalidated: Boolean,
                               pendingRequestSize: Int, limit: Int): List<ChatEntry> {
        check(state.engine?.isNativeQuarantined != true) { "Native model is still quarantined; ownership cannot be reused" }
        if (state.engine?.requiresConfirmedHistoryRebuild == true) reset()
        var promptHistory = if (memoryHistoryInvalidated) emptyList() else history
        if (state.characters + pendingRequestSize + ConversationPolicy.GENERATION_HEADROOM > limit) {
            val compacted = shortTermContext.compactSnapshot(promptHistory.map { it.role to it.text })
            if (compacted.isNotBlank()) {
                shortTermContext.updateSummary(compacted)
                persistSummary(shortTermContext.summaryForDiagnostics())
            }
            // The new summary contains recent turns; never seed them into native context twice.
            promptHistory = emptyList()
            reset()
        }
        // M7 history budget: enforce the explicit message/token budget and
        // heavy-payload windowing (HistoryBudget) on whatever history a
        // (re)build would seed. A no-op instance-identical pass when the
        // history is already inside the budget.
        return HistoryBudget.window(promptHistory)
    }
}

/** A resident native engine belongs to the selected model identity, across every conversation mode. */
internal fun shouldReplaceResidentEngine(residentModelId: String?, selectedModelId: String): Boolean =
    residentModelId != null && residentModelId != selectedModelId
