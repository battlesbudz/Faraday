package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngine
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.ai.ReferenceGroundingClient
import com.battlesbudz.jarvis.v2.ai.TurnKind
import com.battlesbudz.jarvis.v2.ai.TurnOrchestrator
import com.battlesbudz.jarvis.v2.ai.TurnPlan
import com.battlesbudz.jarvis.v2.chat.ShortTermConversationContext
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkCapture
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkProvenance
import com.battlesbudz.jarvis.v2.memory.ConversationMemoryResult
import com.battlesbudz.jarvis.v2.memory.MemoryDeliveryFence
import com.battlesbudz.jarvis.v2.memory.MemoryTurnContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ConversationContextPreparationTest {
    private class Memory : ConversationMemoryAccess {
        override val deliveryFence = MemoryDeliveryFence()
        var available = true
        var changed = false
        var cutoff = false
        var tokenCleared = false
        var adoptions = 0
        var captureReads = 0
        var cutoffReads = 0
        var packet = "approved packet"
        val cappedCalls = mutableListOf<Triple<String, Int, Int>>()
        val snapshotBudgets = mutableListOf<Int>()
        var snapshotCalls = 0
        override fun approvedSnapshot(query: String, maxChars: Int): MemoryTurnContext? {
            snapshotBudgets.add(maxChars)
            snapshotCalls++
            return if (available) MemoryTurnContext(packet, "token", query, null, 1,
                hasApprovedMemories = true, currentEpoch = { 1 }) else null
        }
        override fun approvedSnapshotCapped(query: String, maxChars: Int, maxEntryChars: Int): MemoryTurnContext? {
            cappedCalls.add(Triple(query, maxChars, maxEntryChars))
            return approvedSnapshot(query, maxChars)
        }
        override fun adopt(context: MemoryTurnContext) = changed.also { adoptions++ }
        override fun clearNativeToken() { tokenCleared = true }
        override fun isCurrent(context: MemoryTurnContext) = context.isCurrent()
        override fun consumeHistoryCutoff() = cutoff.also { cutoff = false; cutoffReads++ }
        override fun takeCaptureReceipt(prompt: String): ConversationMemoryResult? { captureReads++; return null }
    }
    private class Fixture {
        val memory = Memory()
        var currentHistory = listOf(ChatEntry("You", "new topic"))
        val terminal = mutableListOf<String>()
        val queries = mutableListOf<String>()
        val bound = mutableListOf<MemoryDeliveryFence.Ticket>()
        val state = object : ConversationSessionState {
            override var engine: LiteRtLmEngine? = null
            override var hasContext = true
            override var characters = 800
        }
        val model = LocalModelSpec("test", "test.litertlm", recommendedGpu = false)
        val context = ShortTermConversationContext()
        val models = ConversationModelSession(state, { model }, { true }, { }, { true }, { "unused" },
            "unused", context, {})
        var evidence: String? = "reference evidence"
        val references = object : ConversationReferences {
            override suspend fun fetch(query: String): String? { queries.add(query); return evidence }
            override fun isInsufficientAnswer(answer: String) = answer.isBlank()
        }
        val reply = ConversationReply("context", PipelineBenchmarkCapture("context", "text", 0,
            PipelineBenchmarkProvenance("test", 1)), true, memory.deliveryFence,
            { it() }, {}, terminal::add, {}, {}, { _, _, _ -> })
        val prompt = ConversationPrompt(ConversationPromptBuilder(context), false, { null }, { reply.memoryContext })
        val stage = ConversationContextPreparation({ currentHistory }, memory,
            TurnOrchestrator(ReferenceGroundingClient()), models, references, ConversationDiagnostics({}, {}, {}, {}))
        suspend fun actualDirectVoicePrompt(): String {
            val requestText = com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST
            val builder = ConversationPromptBuilder(context)
            val finalPrompt = ConversationPrompt(builder, true, { model.contextTokens }, { reply.memoryContext })
            val request = ConversationTurnRequest(requestText, null,
                listOf(ChatEntry("You", "nominal voice seed that is not post-cutoff authority")),
                "conversation", false, false, true, true, null, null, false)
            val router = ConversationRouting({ currentHistory }, TurnOrchestrator(ReferenceGroundingClient()),
                models, { null }, {}, ConversationDiagnostics({}, {}, {}, {}))
            val actions = ConversationActions({ error("No action executor in direct audio") },
                { _, _ -> error("No action admission") }, { _, _, _, _ -> error("No action execution") },
                {}, "conversation", { _, _, _ -> })
            val routed = requireNotNull(router.route(request, reply, actions) {})
            val limit = ConversationPrompt.contextLimit(model.contextTokens, false)
            val prepared = requireNotNull(stage.prepare(request, routed, reply, finalPrompt, limit) { ticket, _ -> bound.add(ticket) })
            val history = models.prepareHistory(prepared.history, prepared.memoryHistoryInvalidated,
                finalPrompt.pendingSize(requestText, null, prepared.history, prepared.referenceContext), limit)
            val assembled = finalPrompt.assemble("", null, history, !models.hasContext,
                routed.plan.activeSubject, routed.plan.resolvedQuestion, prepared.referenceContext, limit).text
            // Match ConversationInput's direct-audio native submission: the
            // preview is compared to submitted user text, not the full
            // persona/system prompt that the engine strips before inference.
            return com.battlesbudz.jarvis.v2.ai.GemmaVoicePreface.directAudioUserText(assembled)
        }
        suspend fun prepare(text: String, plan: TurnPlan = TurnPlan(TurnKind.NORMAL_CHAT),
                            history: List<ChatEntry> = listOf(ChatEntry("You", "old retained context"))) = stage.prepare(
            ConversationTurnRequest(text, null, emptyList(), "conversation", false, false, false,
                false, null, null, false),
            RoutedConversation(history, plan, ActionTurnPlan.NotAction, null),
            reply, prompt, 10_000, { ticket, _ -> bound.add(ticket) })
    }

    @Test fun failedApprovedReadFencesResidentMemoryAndStopsBeforeLookup() = runBlocking {
        val f = Fixture()
        val prior = f.memory.deliveryFence.ticket()
        f.memory.available = false
        assertNull(f.prepare("A normal request", TurnPlan(TurnKind.EXPLICIT_LOOKUP, "lookup")))
        assertFalse(f.memory.deliveryFence.isValid(prior))
        assertTrue(f.memory.tokenCleared)
        assertFalse(f.state.hasContext)
        assertEquals(0, f.state.characters)
        assertTrue(f.queries.isEmpty())
        assertTrue(f.bound.isEmpty())
        assertEquals(listOf("Memory context is unavailable right now; please try again after storage recovers."), f.terminal)
    }

    @Test fun notActionTextRoutePassesPriorUserMessageAndColdFailOpenVerdict() = runBlocking {
        val f = Fixture()
        val seen = mutableListOf<Pair<String, String?>>()
        val cold = FrontDoorVerdict(
            FrontDoorDecision("cold", 0.0, 0.0, 0.0, true, false, false, false, false),
            cold = true, source = "cold_fail_open")
        val router = ConversationRouting({ f.currentHistory }, TurnOrchestrator(ReferenceGroundingClient()),
            f.models, { null }, {}, ConversationDiagnostics({}, {}, {}, {}),
            frontDoor = { current, previous -> seen.add(current to previous); cold })
        val request = ConversationTurnRequest("Send a message to Andrea saying testing", null, emptyList(),
            "conversation", false, false, false, false, null, null, false)
        val actions = ConversationActions({ error("No Android executor") }, { _, _ -> error("No action admission") },
            { _, _, _, _ -> error("No action dispatch") }, {}, "conversation", { _, _, _ -> })
        val routed = requireNotNull(router.route(request, f.reply, actions) {})
        assertTrue(routed.actionPlan is ActionTurnPlan.NotAction)
        assertSame(cold, routed.frontDoor)
        assertEquals(listOf(request.prompt to "new topic"), seen)
    }

    @Test fun matchingEarlyFrontDoorIsConsumedAndDivergedEarlyVerdictIsReclassified() = runBlocking {
        val f = Fixture()
        val early = FrontDoorVerdict(FrontDoorDecision("CHAT", .1, .1, .8,
            false, false, true, false, false), false, "early")
        val seen = mutableListOf<String>()
        val router = ConversationRouting({ f.currentHistory }, TurnOrchestrator(ReferenceGroundingClient()),
            f.models, { null }, {}, ConversationDiagnostics({}, {}, {}, {}),
            frontDoor = { current, _ -> seen += current; early })
        val actions = ConversationActions({ error("No Android executor") }, { _, _ -> error("No action admission") },
            { _, _, _, _ -> error("No action dispatch") }, {}, "conversation", { _, _, _ -> })
        suspend fun route(text: String, partial: String) = router.route(
            ConversationTurnRequest(text, null, emptyList(), "conversation", false, false, false, false,
                null, null, false, EarlyTurnPrepResult(partial, null, early, 0, 7, 1)),
            f.reply, actions) {}

        val matching = requireNotNull(route("what is the weather please", "what is the weather"))
        assertSame(early, matching.frontDoor)
        assertTrue(seen.isEmpty())
        val diverged = requireNotNull(route("what is tomorrow's weather", "what is the weather"))
        assertSame(early, diverged.frontDoor)
        assertEquals(listOf("what is tomorrow's weather"), seen)

        val direct = ConversationTurnRequest(com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST,
            "what is the weather please", emptyList(), "conversation", false, false, true, true,
            null, null, false, EarlyTurnPrepResult("what is the weather", null, early, 0, 7, 1))
        val reusedDirect = requireNotNull(router.route(direct, f.reply, actions) {})
        assertSame(early, reusedDirect.frontDoor)
        assertEquals(listOf("what is tomorrow's weather"), seen)
        val divergedDirect = direct.copy(asrTranscript = "what is tomorrow's weather",
            earlyPrep = EarlyTurnPrepResult("what is the weather", null, early, 0, 7, 1))
        router.route(divergedDirect, f.reply, actions) {}
        assertEquals(listOf("what is tomorrow's weather", "what is tomorrow's weather"), seen)
    }

    @Test fun matchingEarlyMemorySkipsSnapshotAndDivergedMemoryFetchesAgain() = runBlocking {
        val f = Fixture()
        val earlyContext = MemoryTurnContext("early approved", "early-token", "what is the weather",
            null, 1, hasApprovedMemories = true, currentEpoch = { 1 })
        suspend fun prepare(text: String, partial: String) {
            val request = ConversationTurnRequest(text, null, emptyList(), "conversation", false, false,
                false, false, null, null, false,
                EarlyTurnPrepResult(partial, earlyContext, null, 3, 0, 1))
            f.stage.prepare(request, RoutedConversation(emptyList(), TurnPlan(TurnKind.NORMAL_CHAT),
                ActionTurnPlan.NotAction, null), f.reply, f.prompt, 10_000) { ticket, _ -> f.bound.add(ticket) }
        }
        prepare("what is the weather?", "what is the weather")
        assertEquals(0, f.memory.snapshotCalls)
        prepare("what will the weather be?", "what is the weather")
        assertEquals(1, f.memory.snapshotCalls)
    }

    @Test fun matchingDirectAudioMemoryUsesEarlySnapshotAndDivergenceReadsFinalTranscript() = runBlocking {
        val f = Fixture()
        val earlyContext = MemoryTurnContext("early approved", "early-token", "what is the weather",
            null, 1, hasApprovedMemories = true, currentEpoch = { 1 })
        suspend fun prepare(transcript: String, partial: String) {
            val request = ConversationTurnRequest(com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST,
                transcript, emptyList(), "conversation", false, false, true, true, null, null, false,
                EarlyTurnPrepResult(partial, earlyContext, null, 3, 0, 1))
            f.stage.prepare(request, RoutedConversation(emptyList(), TurnPlan(TurnKind.NORMAL_CHAT),
                ActionTurnPlan.NotAction, null), f.reply, f.prompt, 10_000) { ticket, _ -> f.bound.add(ticket) }
        }
        prepare("what is the weather?", "what is the weather")
        assertEquals(0, f.memory.snapshotCalls)
        prepare("what will the weather be?", "what is the weather")
        assertEquals(1, f.memory.snapshotCalls)
        assertEquals("what will the weather be?", f.memory.cappedCalls.last().first)
    }

    @Test fun directAudioFrontDoorUsesOnlyFinalAsrAndOrdinaryTurnsKeepPromptRouting() = runBlocking {
        val f = Fixture()
        val seen = mutableListOf<Pair<String, String?>>()
        val summaries = mutableListOf<String>()
        val cold = FrontDoorVerdict(
            FrontDoorDecision("cold", 0.0, 0.0, 0.0, true, false, false, false, false),
            cold = true, source = "cold_fail_open")
        val router = ConversationRouting({ f.currentHistory }, TurnOrchestrator(ReferenceGroundingClient()),
            f.models, { null }, {}, ConversationDiagnostics({}, {}, { summaries += it }, {}),
            frontDoor = { current, previous -> seen.add(current to previous); cold })
        val actions = ConversationActions({ error("No Android executor") }, { _, _ -> error("No action admission") },
            { _, _, _, _ -> error("No action dispatch") }, {}, "conversation", { _, _, _ -> })
        fun request(prompt: String, asr: String?, direct: Boolean) = ConversationTurnRequest(
            prompt, asr, emptyList(), "conversation", false, false, direct, direct,
            null, null, false)

        val voice = request("audio request boilerplate", "Play some music", direct = true)
        val voiceRouted = requireNotNull(router.route(voice, f.reply, actions) {})
        assertSame(cold, voiceRouted.frontDoor)
        assertEquals(listOf("Play some music" to "new topic"), seen)
        assertTrue(summaries.single().startsWith("Front door verdict label=cold toolsOffered=false"))

        val blank = request("audio request boilerplate", "  ", direct = true)
        val blankVerdict = requireNotNull(router.route(blank, f.reply, actions) {}).frontDoor
        assertEquals("caption_gate", blankVerdict?.source)
        assertFalse(requireNotNull(blankVerdict).toolsOffered)
        assertEquals(1, seen.size)
        val absent = request("audio request boilerplate", null, direct = true)
        assertNull(requireNotNull(router.route(absent, f.reply, actions) {}).frontDoor)
        assertEquals(1, seen.size)

        val ordinary = request("What is the weather?", "ignored transcript", direct = false)
        val ordinaryRouted = requireNotNull(router.route(ordinary, f.reply, actions) {})
        assertSame(cold, ordinaryRouted.frontDoor)
        assertEquals(listOf("Play some music" to "new topic", "What is the weather?" to "new topic"), seen)
    }

    @Test fun routeGatesUnverifiedMachineOutputBeforeClassifierAndPassesWordCaptionVerbatim() = runBlocking {
        val f = Fixture()
        val seen = mutableListOf<String>()
        val classifierVerdict = FrontDoorVerdict(
            FrontDoorDecision("CHAT", .1, .1, .8, false, false, true, false, false),
            cold = false, source = "classifier")
        val router = ConversationRouting({ f.currentHistory }, TurnOrchestrator(ReferenceGroundingClient()),
            f.models, { null }, {}, ConversationDiagnostics({}, {}, {}, {}),
            frontDoor = { current, _ -> seen += current; classifierVerdict })
        val actions = ConversationActions({ error("No Android executor") }, { _, _ -> error("No action admission") },
            { _, _, _, _ -> error("No action dispatch") }, {}, "conversation", { _, _, _ -> })
        suspend fun route(unverifiedMachineOutput: String): RoutedConversation = requireNotNull(router.route(
            ConversationTurnRequest("audio-only", unverifiedMachineOutput, emptyList(), "conversation",
                false, false, true, true, null, null, false), f.reply, actions) {})

        for (unverifiedMachineOutput in listOf("[ [ [ [ [", "[SOUND]", "")) {
            val routed = route(unverifiedMachineOutput)
            assertEquals("unverified machine output: $unverifiedMachineOutput", "caption_gate", routed.frontDoor?.source)
            assertFalse(routed.frontDoor?.toolsOffered ?: true)
            assertFalse(routed.frontDoor?.actIntended ?: true)
        }
        assertTrue("non-word captions must not reach the classifier", seen.isEmpty())
        val wordCaption = "What's the capital of France?"
        assertSame(classifierVerdict, route(wordCaption).frontDoor)
        assertEquals(listOf(wordCaption), seen)
    }

    @Test fun adoptedMemoryReloadsPostCutoffHistoryBeforeBuildingPrompt() = runBlocking {
        val f = Fixture()
        f.memory.changed = true
        f.memory.cutoff = true
        val prepared = f.prepare("A normal request")!!
        assertEquals(f.currentHistory, prepared.history)
        assertFalse(prepared.history.any { it.text == "old retained context" })
        assertTrue(prepared.memoryHistoryInvalidated)
        assertEquals(1, f.bound.size)
        assertFalse(f.state.hasContext)
        assertTrue(f.prompt.build("A normal request", null, emptyList(), false).contains("approved packet"))
    }

    @Test fun explicitCorrectionMarksPreparedHistoryBeforeACompactedPromptCanCarryItForward() = runBlocking {
        val f = Fixture()
        val history = listOf(ChatEntry("You", "What's my name?"), ChatEntry("Jarvis", "Your name is Justin Lee."))
        val prepared = f.prepare("That's not my name.", history = history)!!
        assertEquals("You", prepared.history[0].role)
        assertTrue(prepared.history[1].role.contains("superseded"))
        val compacted = f.context.compactSnapshot(prepared.history.map { it.role to it.text })
        assertTrue(compacted.contains("Jarvis (superseded by user's correction): Your name is Justin Lee."))
    }

    @Test fun personalRecallUsesApprovedLocalEvidenceWithoutExternalQuery() = runBlocking {
        val f = Fixture()
        val prepared = f.prepare("What is my name?", TurnPlan(TurnKind.FACTUAL_LOCAL_FIRST, "external"))!!
        assertTrue(prepared.personalMemoryRecall)
        assertNull(prepared.referenceContext)
        assertTrue(f.queries.isEmpty())
        assertTrue(f.terminal.isEmpty())
    }

    @Test fun automaticFactualTurnIsLocalFirstAndNeverPrefetchesOrDeadEnds() = runBlocking {
        val f = Fixture()
        f.evidence = null
        val prepared = f.prepare("Who was Harry J. Anslinger?",
            TurnPlan(TurnKind.FACTUAL_LOCAL_FIRST, "automatic query"))!!
        // Local-first: preparation must not fetch before a draft exists, and
        // an empty result must never become a terminal dead-end message.
        assertTrue(f.queries.isEmpty())
        assertNull(prepared.referenceContext)
        assertTrue(f.terminal.isEmpty())
    }

    @Test fun explicitLookupWithNoEvidenceEndsWithRetrievalFailure() = runBlocking {
        val f = Fixture()
        f.evidence = null
        assertNull(f.prepare("Use Wikipedia to find who Harry J. Anslinger was",
            TurnPlan(TurnKind.EXPLICIT_LOOKUP, "explicit query")))
        // The user explicitly requested this lookup: with nothing
        // retrieved the turn must end in a retrieval failure instead of
        // generating an unverified answer from the model's knowledge.
        assertEquals(listOf("explicit query"), f.queries)
        assertEquals(listOf("I couldn't find relevant reference evidence for that lookup, so I can't verify the answer yet."), f.terminal)
    }

    @Test fun ordinaryQuestionWithNoEvidenceStillProceedsToLocalGeneration() = runBlocking {
        val f = Fixture()
        f.evidence = null
        val prepared = f.prepare("Who was Harry J. Anslinger?",
            TurnPlan(TurnKind.NORMAL_CHAT, "ordinary query"))!!
        // No lookup was explicitly requested for this turn, so the
        // existing local-knowledge fallback stays unchanged.
        assertEquals(listOf("ordinary query"), f.queries)
        assertNull(prepared.referenceContext)
        assertTrue(f.terminal.isEmpty())
    }

    @Test fun suppliedSourceLookupWithNoEvidenceEndsWithRetrievalFailure() = runBlocking {
        val f = Fixture()
        f.evidence = null
        val query = "Summarize the supplied document\\nhttps://example.com/article"
        assertNull(f.prepare("https://example.com/article",
            TurnPlan(TurnKind.FACTUAL_LOCAL_FIRST, query)))
        // The fetch was attempted, but with nothing retrieved the turn must
        // end honestly instead of generating a summary of a document the
        // model never received.
        assertEquals(listOf(query), f.queries)
        assertEquals(listOf("I couldn't retrieve the page at that link, so I don't have its contents to work from. Please check the link and try again."), f.terminal)
    }

    @Test fun suppliedSourceLookupWithEvidenceProceedsWithFetchedContents() = runBlocking {
        val f = Fixture()
        val query = "Summarize the supplied document\\nhttps://example.com/article"
        val prepared = f.prepare("https://example.com/article",
            TurnPlan(TurnKind.FACTUAL_LOCAL_FIRST, query))!!
        assertEquals(listOf(query), f.queries)
        assertEquals("reference evidence", prepared.referenceContext)
        assertTrue(f.terminal.isEmpty())
    }

    @Test fun lookupConfirmationWithNoEvidenceEndsWithRetrievalFailure() = runBlocking {
        val f = Fixture()
        f.evidence = null
        assertNull(f.prepare("yes",
            TurnPlan(TurnKind.LOOKUP_CONFIRMATION, "confirmation query")))
        // A confirmed lookup is still an explicitly requested lookup:
        // no evidence means a retrieval failure, not local generation.
        assertEquals(listOf("confirmation query"), f.queries)
        assertEquals(listOf("I couldn't find relevant reference evidence for that lookup, so I can't verify the answer yet."), f.terminal)
    }

    @Test fun lookupConfirmationWithEvidenceProceedsWithFetchedContents() = runBlocking {
        val f = Fixture()
        val prepared = f.prepare("yes",
            TurnPlan(TurnKind.LOOKUP_CONFIRMATION, "confirmation query"))!!
        assertEquals(listOf("confirmation query"), f.queries)
        assertEquals("reference evidence", prepared.referenceContext)
        assertTrue(f.terminal.isEmpty())
    }

    @Test fun explicitLookupKeepsRequestedReferenceRouteWithApprovedMemoryPresent() = runBlocking {
        val f = Fixture()
        val prepared = f.prepare("Look up my name", TurnPlan(TurnKind.EXPLICIT_LOOKUP, "explicit query"))!!
        assertFalse(prepared.personalMemoryRecall)
        assertEquals(listOf("explicit query"), f.queries)
        assertEquals("reference evidence", prepared.referenceContext)
    }
    @Test fun recognizedTextProducesTheSameRoutePlanForBothVoiceModes() = runBlocking {
        val f = Fixture()
        val utterance = "What is the capital of Idaho?"
        val router = ConversationRouting({ f.currentHistory }, TurnOrchestrator(ReferenceGroundingClient()),
            f.models, { null }, {}, ConversationDiagnostics({}, {}, {}, {}))
        val actions = ConversationActions({ error("No action executor expected") },
            { _, _ -> error("No action admission expected") }, { _, _, _, _ -> error("No action execution expected") },
            {}, "conversation", { _, _, _ -> })
        suspend fun plan(prompt: String, direct: Boolean): TurnPlan = requireNotNull(router.route(
            ConversationTurnRequest(prompt, utterance, emptyList(), "conversation", false, false, true,
                direct, null, null, false, null, utterance), f.reply, actions) {}).plan
        assertEquals(plan(utterance, false), plan(com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST, true))
    }

    @Test fun directAudioFlashlightRoutingUsesTranscriptInsteadOfAudioPlaceholder() = runBlocking {
        val f = Fixture()
        val transcript = "Turn on the flashlight"
        val router = ConversationRouting({ f.currentHistory }, TurnOrchestrator(ReferenceGroundingClient()),
            f.models, { null }, {}, ConversationDiagnostics({}, {}, {}, {}))
        val actions = ConversationActions({ error("No action executor expected") },
            { _, _ -> error("No action admission expected") }, { _, _, _, _ -> error("No action execution expected") },
            {}, "conversation", { _, _, _ -> })
        val routed = requireNotNull(router.route(ConversationTurnRequest(
            com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST, transcript,
            emptyList(), "conversation", false, false, true, true, null, null, false,
            null, transcript), f.reply, actions) {})
        val plan = routed.actionPlan as ActionTurnPlan.Ready
        assertEquals("run_recipe", plan.steps.single().request.name)
        assertEquals("flashlight", plan.steps.single().request.arguments["recipe"])
        assertEquals("on", org.json.JSONObject(plan.steps.single().request.arguments.getValue("slots")).getString("state"))
    }

    @Test fun nativePreviewDoesNotAdoptMemoryAndFinalAdoptionDrainsBeforeNativeReset() = runBlocking {
        val f = Fixture(); f.state.hasContext = false; f.state.characters = 0
        f.memory.changed = true
        var drains = 0
        f.models.beforeNativeMutation = { drains++ }
        val preview = requireNotNull(f.stage.previewDirectAudio(ConversationPromptBuilder(f.context)))
        assertEquals(0, drains); assertEquals(0, f.memory.adoptions)
        assertEquals(preview.exactPrompt, f.actualDirectVoicePrompt())
        assertEquals(1, drains) // Equality alone cannot bypass required adoption/reset.
        assertEquals(1, f.memory.adoptions)
    }

    private fun directAudioRequest() = ConversationTurnRequest(
        com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST, null,
        emptyList(), "conversation", false, false, true, true, null, null, false)

    private fun directAudioRouted() = RoutedConversation(emptyList(), TurnPlan(TurnKind.NORMAL_CHAT),
        ActionTurnPlan.NotAction, null)

    @Test fun directAudioTurnUsesTheCappedVoiceMemoryBudget() = runBlocking {
        val f = Fixture()
        val prompt = ConversationPrompt(ConversationPromptBuilder(f.context), true, { null }, { f.reply.memoryContext })
        val prepared = f.stage.prepare(directAudioRequest(), directAudioRouted(), f.reply, prompt, 10_000) { _, _ -> }
        assertNotNull(prepared)
        // Voice turns cap the packet total and each record; other turns keep
        // the general snapshot (asserted by every pre-existing test here,
        // whose fixtures record no capped call).
        assertEquals(listOf(Triple("",
            ConversationContextPreparation.VOICE_MEMORY_BUDGET_MAX_CHARS,
            ConversationContextPreparation.VOICE_MEMORY_ENTRY_MAX_CHARS)), f.memory.cappedCalls)
        assertEquals(800, ConversationContextPreparation.VOICE_MEMORY_BUDGET_MAX_CHARS)
        assertEquals(240, ConversationContextPreparation.VOICE_MEMORY_ENTRY_MAX_CHARS)
    }

    @Test fun persistentCallTurnKeepsResidentContextWhenItsOwnCaptureChangesTheToken() = runBlocking {
        val f = Fixture() // state.hasContext = true, characters = 800: a resident call conversation.
        f.memory.changed = true; f.memory.cutoff = true
        val prompt = ConversationPrompt(ConversationPromptBuilder(f.context), true, { null }, { f.reply.memoryContext })
        val prepared = requireNotNull(f.stage.prepare(directAudioRequest(), directAudioRouted(), f.reply, prompt, 10_000) { _, _ -> })
        // The token change is explained by this prepare's own adopt (the
        // call's captures / a mid-call expiry): the call-start packet stays
        // resident, no reset, and the cutoff is not a history invalidation.
        assertTrue(f.state.hasContext)
        assertEquals(800, f.state.characters)
        assertFalse(prepared.memoryHistoryInvalidated)
    }

    @Test fun persistentCallTurnStillResetsOnARealMemoryBoundary() = runBlocking {
        val f = Fixture()
        f.memory.changed = false; f.memory.cutoff = true
        val prompt = ConversationPrompt(ConversationPromptBuilder(f.context), true, { null }, { f.reply.memoryContext })
        val prepared = requireNotNull(f.stage.prepare(directAudioRequest(), directAudioRouted(), f.reply, prompt, 10_000) { _, _ -> })
        // A cutoff this prepare's adopt does not explain is a real memory
        // boundary publication: it invalidates and resets exactly as before.
        assertFalse(f.state.hasContext)
        assertEquals(0, f.state.characters)
        assertTrue(prepared.memoryHistoryInvalidated)
    }

    @Test fun changedMemoryCutoffMakesNativePreviewIneligibleBeforeFinalPromptReuse() = runBlocking {
        val f = Fixture(); f.state.hasContext = false; f.state.characters = 0
        f.currentHistory = listOf(ChatEntry("You", "I like old apples."))
        val preview = requireNotNull(f.stage.previewDirectAudio(ConversationPromptBuilder(f.context)))
        f.currentHistory = listOf(ChatEntry("You", "I prefer pears now."))
        f.memory.packet = "corrected approved packet"
        f.memory.changed = true; f.memory.cutoff = true
        var drains = 0; f.models.beforeNativeMutation = { drains++ }
        val actual = f.actualDirectVoicePrompt()
        assertNotEquals(preview.exactPrompt, actual)
        assertFalse(actual.contains("old apples")); assertTrue(actual.contains("corrected approved packet"))
        assertTrue(drains >= 1)
    }

}
