package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngine
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.ai.NativeConversationMode
import com.battlesbudz.jarvis.v2.ai.createResidentEngine
import com.battlesbudz.jarvis.v2.chat.ShortTermConversationContext

/** The voice owner and answer owner share this state under their existing single model lease. */
internal interface ConversationSessionState {
    var engine: LiteRtLmEngine?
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
    val residentBackend: ConversationBackend? get() = state.engine?.let(::LiteRtConversationBackend)

    fun verifyIntegrity(): Boolean = verifyModel(selectedModel())
    fun clearContextAccounting() { state.hasContext = false; state.characters = 0 }
    fun addCharacters(count: Int) { state.characters += count }
    fun clearSummary() { shortTermContext.clear() }
    suspend fun close() { beforeNativeMutation(); state.engine?.close(); state.engine = null; clearContextAccounting() }
    suspend fun reset() = resetForConfirmedHistory("conversation_session_reset")

    suspend fun resetForConfirmedHistory(reason: String) {
        beforeNativeMutation()
        state.engine?.resetConversation()
        clearContextAccounting()
        lastResetReason = reason
        recordResetDiagnostic("Native conversation reset reason=$reason")
    }

    fun modeWillChange(engine: ConversationBackend, mode: NativeConversationMode): Boolean {
        val liveTag = engine.liveConversationModeTag
        val desiredTools = selectedModel().supportsTools &&
            (mode == NativeConversationMode.TOOL_VOICE || mode == NativeConversationMode.DIRECT_AUDIO)
        return liveTag != mode && (liveTag != null || engine.toolsEnabled != desiredTools)
    }

    suspend fun ensureMode(engine: ConversationBackend, mode: NativeConversationMode): Boolean {
        val liveTag = engine.liveConversationModeTag
        // Unified direct-audio mode keeps its native tool declarations across
        // turns. A repeated certification is not a native mutation and must
        // not drain/reset the resident call or a matching pause speculation.
        // Backends without a mode tag retain the same no-op guarantee when
        // their observable tool policy already matches.
        val modeMayChange = modeWillChange(engine, mode)
        if (modeMayChange) beforeNativeMutation()
        val liveMismatch = liveTag != null && liveTag != mode
        val changed = if (liveMismatch) engine.resetForConfirmedHistoryAndEnsureMode(mode,
            "owner_live_mode_mismatch") else engine.ensureMode(mode)
        if (changed || liveMismatch) {
            clearContextAccounting()
            lastResetReason = if (liveMismatch)
                "owner_live_mode_mismatch:${liveTag?.name?.lowercase() ?: "uncreated"}_to_${mode.name.lowercase()}"
            else "mode_transition:${mode.name.lowercase()}"
            recordResetDiagnostic("Native conversation mode reset reason=$lastResetReason " +
                "certified=${mode.name.lowercase()} live=${liveTag?.name?.lowercase() ?: "uncreated"}")
        }
        return changed
    }

    suspend fun prepare(imageAttached: Boolean, audioAttached: Boolean, voiceAttached: Boolean,
                        reply: ConversationReply): ConversationBackend {
        check(state.engine?.isNativeQuarantined != true) { "Native model is still quarantined; ownership cannot be reused" }
        val selected = selectedModel()
        if (shouldReplaceResidentEngine(state.engine?.modelId, selected.id)) close()
        if (state.engine?.requiresConfirmedHistoryRebuild == true) reset()
        if (!voiceAttached) {
            // A prior direct-audio child has a fixed system preface. Change modes before
            // prompt assembly so confirmed history is reseeded after replacing that child.
            val resident = state.engine
            if (resident?.hasFixedVoicePreface == true) {
                beforeNativeMutation()
                if (resident.prepareOrdinaryConversation()) clearContextAccounting()
            }
        }
        if (imageAttached) {
            check(selected.supportsVision) {
                "${selected.id} is text-only. Select a model with image input."
            }
            if (state.engine?.visionEnabled != true) close() else reset()
        }
        if (audioAttached) {
            check(selected.supportsAudio) { "This download does not support audio input." }
            if (state.engine?.audioEnabled != true) close() else reset()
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
            if (resident != null && !resident.audioEnabled) close()
        }
        val started = System.nanoTime()
        reply.benchmark.mark("model_load_started")
        val wasLoaded = state.engine != null
        val engine = state.engine ?: createResidentEngine(
            selected, modelPath(selected), cachePath,
            visionRequired = imageAttached
        ).also { state.engine = it; clearContextAccounting() }
        if (!wasLoaded) reply.loadMs += (System.nanoTime() - started) / 1_000_000
        reply.benchmark.mark("model_load_finished")
        reply.benchmark.metric("reply_model_load_ms", reply.loadMs)
        return LiteRtConversationBackend(engine)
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
