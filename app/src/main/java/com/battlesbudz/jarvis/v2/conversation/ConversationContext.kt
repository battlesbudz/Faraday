package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.ai.LastReplyRecall
import com.battlesbudz.jarvis.v2.ai.TurnKind
import com.battlesbudz.jarvis.v2.ai.TurnOrchestrator
import com.battlesbudz.jarvis.v2.chat.TurnContinuity
import com.battlesbudz.jarvis.v2.memory.ConversationMemoryResult
import com.battlesbudz.jarvis.v2.memory.MemoryCaptureAcknowledgment
import com.battlesbudz.jarvis.v2.memory.MemoryDeliveryFence
import com.battlesbudz.jarvis.v2.memory.MemoryTurnContext
import com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy
import com.battlesbudz.jarvis.v2.voice.IncrementalVoiceInput


/**
 * Explicit history budget for the persistent-conversation model (M7,
 * epic item 5 part 3). Faraday keeps one persistent LiteRT conversation
 * and rebuilds it from confirmed history, so the budget is enforced on
 * the history handed to prompt assembly / a confirmed-history rebuild —
 * never as a per-turn re-prefill cap.
 *
 * Budgets, enforced newest-first:
 * - at most [MAX_MESSAGES] entries;
 * - at most [MAX_CHARS] characters of entry text, the measurable proxy
 *   for tokens in this codebase (prompt limits are computed as
 *   contextTokens × [CHARS_PER_TOKEN] in
 *   [ConversationPrompt.contextLimit]), i.e. about [MAX_ESTIMATED_TOKENS]
 *   estimated tokens;
 * - the newest entry is always kept, even if it alone exceeds the char
 *   budget, so the latest exchange can never be windowed away.
 *
 * Heavy-payload windowing: within the window, an attached-payload
 * reference (a [ChatEntry.imageUri] or the persisted
 * "[image|audio attached to this message]" context marker written by
 * ConversationHistory) survives only on the newest entry that carries
 * one. Older payload entries continue as text with the reference
 * stripped, so a rebuild never re-pays the payload cost of every old
 * attachment. Returns the input instance unchanged when nothing is
 * trimmed or stripped.
 */
internal object HistoryBudget {
    const val MAX_MESSAGES = 32
    const val MAX_CHARS = 6_000
    const val CHARS_PER_TOKEN = 3
    const val MAX_ESTIMATED_TOKENS = MAX_CHARS / CHARS_PER_TOKEN

    private val ATTACHMENT_MARKER = Regex("\\[(?:image|audio) attached to this message\\]")
    private val ATTACHMENT_MARKER_LINE = Regex("\\n?\\[(?:image|audio) attached to this message\\]")

    /** Rough token estimate using the codebase's chars-per-token ratio. */
    fun estimatedTokens(history: List<ChatEntry>): Int =
        history.sumOf { it.text.length } / CHARS_PER_TOKEN

    fun window(history: List<ChatEntry>): List<ChatEntry> {
        if (history.isEmpty()) return history
        val selected = ArrayDeque<ChatEntry>()
        var chars = 0
        for (entry in history.asReversed()) {
            if (selected.isNotEmpty() &&
                (selected.size >= MAX_MESSAGES || chars + entry.text.length > MAX_CHARS)) break
            selected.addFirst(entry)
            chars += entry.text.length
        }
        val newestPayload = selected.indexOfLast { carriesPayload(it) }
        val trimmed = selected.size != history.size
        if (newestPayload < 0) return if (trimmed) selected.toList() else history
        var strippedAny = false
        val windowed = selected.mapIndexed { index, entry ->
            if (index < newestPayload && carriesPayload(entry)) {
                strippedAny = true
                textOnly(entry)
            } else entry
        }
        return if (trimmed || strippedAny) windowed else history
    }

    private fun carriesPayload(entry: ChatEntry): Boolean =
        entry.imageUri != null || ATTACHMENT_MARKER.containsMatchIn(entry.text)

    private fun textOnly(entry: ChatEntry): ChatEntry =
        entry.copy(text = ATTACHMENT_MARKER_LINE.replace(entry.text, "").trimEnd(), imageUri = null)
}

internal data class PreparedConversation(
    val history: List<ChatEntry>,
    val memoryContext: MemoryTurnContext?,
    val captureReceipt: ConversationMemoryResult?,
    val referenceContext: String?,
    val personalMemoryRecall: Boolean,
    val memoryHistoryInvalidated: Boolean,
    val textInput: IncrementalVoiceInput?
)

/** Reads approved memory and reference evidence at the persistent transcript boundary. */
internal class ConversationContextPreparation(
    private val historyAfterCutoff: () -> List<ChatEntry>,
    val memory: ConversationMemoryAccess,
    private val turnOrchestrator: TurnOrchestrator,
    private val modelSession: ConversationModelSession,
    private val references: ConversationReferences,
    private val diagnostics: ConversationDiagnostics
) {
    companion object {
        /** Direct-audio memory is supporting evidence and stays smaller than the general packet. */
        const val VOICE_MEMORY_BUDGET_MAX_CHARS = 800
        /** Per-record quoted-content cap for direct-audio voice turns. */
        const val VOICE_MEMORY_ENTRY_MAX_CHARS = 240
    }

    private fun approvedSnapshot(query: String, contextLimit: Int): MemoryTurnContext? =
        memory.approvedSnapshot(query, (contextLimit / 5).coerceIn(240, 1_200))

    /** Pure preview for direct audio only: no routing effects, token adoption,
     * receipt consumption, history cutoff, memory capture, lookup or native reset. */
    fun previewDirectAudio(builder: com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder):
        com.battlesbudz.jarvis.v2.voice.NativeVoicePromptPreview? {
        val limit = ConversationPrompt.contextLimit(modelSession.selectedModel().contextTokens, false)
        val context = memory.approvedSnapshot("", (limit / 5).coerceIn(240, 1_200)) ?: return null
        if (!context.isCurrent()) return null
        val history = historyAfterCutoff().filterNot {
            GemmaAudioInputPolicy.isPendingTranscript(it.role, it.text)
        }
        val preview = ConversationPrompt(builder, true, { modelSession.selectedModel().contextTokens }, { context })
        preview.continuityContext = TurnContinuity.section("[Audio-only request]", history.map { it.role to it.text },
            maxChars = (limit / 6).coerceIn(300, 1600))
        // Direct audio does not capture provisional text into memory. Preserve
        // the ordinary null-receipt instruction without consuming any receipt.
        preview.captureContext = ""
        // The authoritative direct-audio route assembles an empty user-text
        // slot: the audio request belongs to the native system instruction.
        // Store precisely the user text that route submits after stripping
        // its fixed persona and any legacy request boilerplate.
        val exact = preview.assemble("", null, history, true, null, null, null, limit).text
        return com.battlesbudz.jarvis.v2.voice.NativeVoicePromptPreview(
            com.battlesbudz.jarvis.v2.ai.GemmaVoicePreface.directAudioUserText(exact), context::isCurrent)
    }

    suspend fun prepare(request: ConversationTurnRequest, routed: RoutedConversation,
                        reply: ConversationReply, turnPrompt: ConversationPrompt, contextLimit: Int,
                        onMemoryBound: (MemoryDeliveryFence.Ticket, MemoryTurnContext) -> Unit): PreparedConversation? {
        val prompt = request.prompt
        val memoryQuery = if (request.directVoiceAudio) request.asrTranscript.orEmpty() else prompt
        val evidencePrompt = if (request.directVoiceAudio) "[Audio-only request]" else prompt
        val benchmark = reply.benchmark
        val postFinish = reply::postFinish
        var memoryTurnContext: MemoryTurnContext? = null
        var safeHistory = routed.history
        val turnPlan = routed.plan
        val requestedActionPlan = routed.actionPlan
        var preparedTextInput = routed.textInput
        // A direct-audio turn whose call conversation is already resident:
        // its memory packet was frozen into that conversation at call start.
        val persistentCallTurn = request.directVoiceAudio && modelSession.hasContext
        var adoptedMemoryChange = false
        // Read one approved snapshot only for an ordinary answer, after raw action routing
        // and before lookup or any prompt-size/retry calculation. Pending proposals never
        // invalidate it; an approved mutation fences later tokens and forces a fresh context.
        if (requestedActionPlan !is ActionTurnPlan.Ready) {
            val memoryBudget = if (request.directVoiceAudio)
                (contextLimit / 5).coerceIn(240, VOICE_MEMORY_BUDGET_MAX_CHARS)
            else (contextLimit / 5).coerceIn(240, 1_200)
            val memoryStarted = System.nanoTime()
            benchmark.mark("memory_retrieval_started")
            val earlyPrep = request.earlyPrep
            val earlyMemoryMatches = earlyPrep?.memoryContext != null &&
                EarlyPrepMatch.matches(earlyPrep.partialText, memoryQuery)
            memoryTurnContext = if (earlyMemoryMatches) {
                benchmark.metric("early_prep_retrieval_ms", earlyPrep!!.retrievalMs)
                benchmark.configuration("early_prep_memory", "used")
                earlyPrep.memoryContext
            } else {
                if (earlyPrep != null &&
                    !EarlyPrepMatch.matches(earlyPrep.partialText, memoryQuery)) {
                    benchmark.configuration("early_prep_memory", "discarded_diverged")
                }
                if (request.directVoiceAudio)
                    memory.approvedSnapshotCapped(memoryQuery, memoryBudget, VOICE_MEMORY_ENTRY_MAX_CHARS)
                else memory.approvedSnapshot(memoryQuery, memoryBudget)
            }
            benchmark.mark("memory_retrieval_finished")
            benchmark.metric("memory_retrieval_ms", (System.nanoTime() - memoryStarted) / 1_000_000)
            if (memoryTurnContext == null) {
                // A failed store read must not reuse a resident native conversation seeded
                // with an earlier approved packet. Keep the user-visible failure explicit.
                preparedTextInput?.close()
                preparedTextInput = null
                memory.deliveryFence.invalidate()
                memory.clearNativeToken()
                modelSession.reset()
                postFinish("Memory context is unavailable right now; please try again after storage recovers.")
                return null
            }
            if (memory.adopt(memoryTurnContext!!)) {
                adoptedMemoryChange = true
                preparedTextInput?.close()
                preparedTextInput = null
                // A persistent call conversation keeps its call-start packet
                // resident: a token change driven by this call's own captures
                // or a record expiring mid-call does not rebuild it. The fresh
                // snapshot still binds this turn's delivery fence above; the
                // new packet takes effect from the next call (or any reset).
                if (!persistentCallTurn) modelSession.reset()
                // Expiry-token adoption can publish a fresh persistent cutoff. Reload
                // before any recall/retry prompt observes retained dialogue.
                safeHistory = historyAfterCutoff().filterNot {
                    request.directVoiceAudio && GemmaAudioInputPolicy.isPendingTranscript(it.role, it.text)
                }
            }
            val memoryDeliveryTicket = memory.deliveryFence.ticket(memoryTurnContext!!.expiresAtMs)
            reply.bindMemory(memoryTurnContext!!, memoryDeliveryTicket)
            onMemoryBound(memoryDeliveryTicket, memoryTurnContext!!)
            val repeatReply = if (!request.imageAttached && !request.audioAttached && !request.voiceAttached)
                LastReplyRecall.resolve(prompt, safeHistory.map { it.role to it.text }) else null
            if (repeatReply != null) {
                modelSession.reset()
                turnOrchestrator.recordResponse(prompt, repeatReply, turnPlan)
                diagnostics.record("Dialogue recall: source=latest_visible_reply chars=${repeatReply.length}")
                postFinish(repeatReply)
                return null
            }
        }
        turnPrompt.continuityContext = TurnContinuity.section(evidencePrompt, safeHistory.map { it.role to it.text },
            maxChars = (contextLimit / 6).coerceIn(300, 1600))
        val captureReceipt = memory.takeCaptureReceipt(prompt)
        // Storage receipts are diagnostics. Only an explicit remember request
        // may put a plain acknowledgment into the user-visible answer path.
        val explicitMemoryRequest = MemoryCaptureAcknowledgment.explicitRequest(prompt)
        turnPrompt.captureContext = MemoryCaptureAcknowledgment.promptSection(prompt, captureReceipt)
        if (explicitMemoryRequest &&
            requestedActionPlan !is ActionTurnPlan.Ready && !request.imageAttached && !request.audioAttached) {
            preparedTextInput?.close()
            modelSession.reset()
            val acknowledgment = captureReceipt?.let(MemoryCaptureAcknowledgment::reply)
                ?: "I couldn't verify that a memory proposal was saved. Please try again."
            turnOrchestrator.recordResponse(prompt, acknowledgment, turnPlan)
            postFinish(acknowledgment)
            return null
        }
        if (TurnContinuity.isCorrection(prompt)) {
            preparedTextInput?.close(); preparedTextInput = null
            modelSession.reset()
        }
        if (TurnContinuity.explicitlyCorrectsPreviousAnswer(prompt)) {
            val markedHistory = TurnContinuity.historyWithSupersededAnswers(
                prompt, safeHistory.map { it.role to it.text })
            safeHistory = safeHistory.mapIndexed { index, entry ->
                if (entry.role == markedHistory[index].first) entry
                else entry.copy(role = markedHistory[index].first)
            }
        }
        diagnostics.summary("Turn continuity entries=${safeHistory.size} chars=${turnPrompt.continuityContext.length} correction=${TurnContinuity.isCorrection(prompt)} capture=${captureReceipt?.outcome ?: "unavailable"}")
        // Preserve the destination branch's local personal-recall route without
        // suppressing explicit lookup/confirmation or granting tools memory authority.
        val personalMemoryRecall = MemoryTurnContext.shouldUseLocalRecall(
            prompt, memoryTurnContext?.hasApprovedMemories == true,
            explicitLookup = turnPlan.kind == TurnKind.EXPLICIT_LOOKUP ||
                turnPlan.kind == TurnKind.LOOKUP_CONFIRMATION,
            phoneAction = requestedActionPlan is ActionTurnPlan.Ready
        )
        // FACTUAL_LOCAL_FIRST means what it says: the local model drafts
        // first, and the model-driven factuality pass decides afterwards
        // whether a lookup is warranted. Do not prefetch (or dead-end on an
        // empty prefetch) before that draft exists. A supplied source URL is
        // different: its contents are an input to the turn, so fetch it now.
        val suppliedSourceLookup = turnPlan.lookupQuery?.contains("https://") == true
        val automaticLocalFirst = turnPlan.kind == TurnKind.FACTUAL_LOCAL_FIRST && !suppliedSourceLookup
        val lookupAttempted = turnPlan.lookupQuery != null && !personalMemoryRecall && !automaticLocalFirst
        val lookupStarted = System.nanoTime()
        if (lookupAttempted) benchmark.mark("reference_lookup_started")
        val referenceContext = if (lookupAttempted) {
            references.fetch(turnPlan.lookupQuery!!)
        } else null
        // Private mode: an attempted lookup was skipped (no network call).
        // Say so honestly instead of inventing a retrieval failure.
        if (lookupAttempted && references.isPrivateLookupBlocked()) {
            diagnostics.record(
                "Private reference lookup blocked\\n" +
                    "user=${prompt.take(1_000)}\\n" +
                    "lookupQuery=${turnPlan.lookupQuery?.take(1_000)}"
            )
            postFinish("Web search, Wikipedia, and Wikidata lookups are turned off in private chats to keep this conversation fully offline.")
            return null
        }
        if (lookupAttempted) diagnostics.summary(
            "Voice lookup durationMs=${(System.nanoTime() - lookupStarted) / 1_000_000} success=${!referenceContext.isNullOrBlank()}")

        if (lookupAttempted) {
            benchmark.mark("reference_lookup_finished")
            benchmark.metric("reference_lookup_ms", (System.nanoTime() - lookupStarted) / 1_000_000)
            benchmark.metric("reference_lookup_evidence_found", if (referenceContext.isNullOrBlank()) 0 else 1)
        }
        reply.lookupMs += if (lookupAttempted) (System.nanoTime() - lookupStarted) / 1_000_000 else 0L

        // An attempted lookup that returns no usable evidence splits by
        // turn kind: a supplied source or an explicitly requested lookup
        // is a retrieval failure (below), while a question that never
        // asked for a lookup still answers from local knowledge.
        if (lookupAttempted && referenceContext.isNullOrBlank()) {
            if (suppliedSourceLookup) {
                // A supplied source is the turn's input, not a fact the
                // model can recall instead: with nothing retrieved there
                // is no document to summarize or answer from, and falling
                // through would let generation invent its contents. End
                // the turn with an honest retrieval failure, the same
                // shape as the private-mode lookup block above.
                diagnostics.record(
                    "Supplied source lookup returned no evidence; retrieval failed\\n" +
                        "user=${prompt.take(1_000)}\\n" +
                        "lookupQuery=${turnPlan.lookupQuery?.take(1_000)}"
                )
                postFinish("I couldn't retrieve the page at that link, so I don't have its contents to work from. Please check the link and try again.")
                return null
            }
            if (turnPlan.kind == TurnKind.EXPLICIT_LOOKUP ||
                turnPlan.kind == TurnKind.LOOKUP_CONFIRMATION) {
                // The user explicitly asked for a lookup (or confirmed
                // one): with nothing retrieved there is no evidence to
                // answer from, and falling through would present the
                // model's own knowledge as if the lookup had happened.
                // End the turn with an honest retrieval failure, the
                // same shape as the supplied-source block above; this
                // restores the retrieval-failure response this path
                // returned before the local-knowledge fallback.
                diagnostics.record(
                    "Explicit lookup returned no evidence; retrieval failed\n" +
                        "user=${prompt.take(1_000)}\n" +
                        "lookupQuery=${turnPlan.lookupQuery?.take(1_000)}"
                )
                postFinish("I couldn't find relevant reference evidence for that lookup, so I can't verify the answer yet.")
                return null
            }
            // An attempted lookup that returns no usable evidence is not a
            // dead end for an ordinary question. Generation proceeds and
            // answers from the model's own knowledge; the assembled prompt
            // handles how (and whether) the empty lookup may be mentioned
            // for this kind of turn.
            diagnostics.record(
                "Reference lookup returned no evidence; answering locally\\n" +
                    "user=${prompt.take(1_000)}\\n" +
                    "lookupQuery=${turnPlan.lookupQuery?.take(1_000)}"
            )
        }

        val cutoffFired = requestedActionPlan !is ActionTurnPlan.Ready &&
            memory.consumeHistoryCutoff()
        // A cutoff this prepare's own adopt explains (a capture- or
        // expiry-driven token change) is not a dialogue invalidation: the
        // resident call packet is frozen at call start, so a persistent call
        // turn keeps its native context. A cutoff from a real memory boundary
        // publication (this prepare's adopt did not fire) invalidates exactly
        // as before.
        val memoryHistoryInvalidated = cutoffFired && !(persistentCallTurn && adoptedMemoryChange)
        if (cutoffFired && !memoryHistoryInvalidated)
            diagnostics.summary("Memory token changed during call; resident call-start packet retained policy=frozen_at_call_start")
        if (memoryHistoryInvalidated) {
            preparedTextInput?.close()
            preparedTextInput = null
            modelSession.reset()
        }
        val textInput = preparedTextInput
        val effectiveHistory = safeHistory
        return PreparedConversation(effectiveHistory, memoryTurnContext, captureReceipt, referenceContext,
            personalMemoryRecall, memoryHistoryInvalidated, textInput)
    }
}
