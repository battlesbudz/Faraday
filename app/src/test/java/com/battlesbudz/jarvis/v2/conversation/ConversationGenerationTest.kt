package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.actions.ActionRequest
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.actions.ToolFolders
import com.battlesbudz.jarvis.v2.actions.describeForOverlay
import com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder
import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.ai.InferenceProgress
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngine
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.ai.ToolCall
import com.battlesbudz.jarvis.v2.ai.TurnKind
import com.battlesbudz.jarvis.v2.ai.TurnPlan
import com.battlesbudz.jarvis.v2.chat.AssistantText
import com.battlesbudz.jarvis.v2.chat.ShortTermConversationContext
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkCapture
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkProvenance
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkSubmission
import com.battlesbudz.jarvis.v2.memory.MemoryDeliveryFence
import com.battlesbudz.jarvis.v2.voice.CallVisualContext
import com.battlesbudz.jarvis.v2.voice.NativeAudioCaptureTiming
import com.battlesbudz.jarvis.v2.voice.NativePauseCertificate
import com.battlesbudz.jarvis.v2.voice.NativePauseProposal
import com.battlesbudz.jarvis.v2.voice.NativeSpeculationDriver
import com.battlesbudz.jarvis.v2.voice.NativeVoicePromptPreview
import com.battlesbudz.jarvis.v2.voice.NativeVoiceSpeculation
import com.battlesbudz.jarvis.v2.voice.WavEncoder
import com.battlesbudz.jarvis.v2.voice.pcmHash
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.NativeAudioTimingPhase
import com.google.ai.edge.litertlm.NativeAudioTimingReceipt
import com.google.ai.edge.litertlm.NativeNanoInterval
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ConversationGenerationTest {
    private class Backend(private val events: MutableList<String> = mutableListOf(),
                          private val emitToolCallWhenDisabled: Boolean = true,
                          private val toolCallWithAnswer: Boolean = false,
                          private val emitCalls: Boolean = true,
                          private val scriptedResults: List<GenerationResult>? = null,
                          private val continuable: Boolean = false,
                          private val blockReason: String = "confirmed_history_rebuild_required",
                          private val failContinuationBeforeOutput: Boolean = false) : ConversationBackend {
        data class Request(val prompt: String, val audio: ByteArray?, val purpose: PipelineBenchmarkPurpose)
        val requests = mutableListOf<Request>()
        val tools = mutableListOf<Boolean>()
        val nativeHistory = mutableListOf<String>()
        val continuationPrompts = mutableListOf<String>()
        val continuationModes = mutableListOf<com.battlesbudz.jarvis.v2.ai.NativeConversationMode>()
        override val modelId = "fake"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
        override fun inputContextDescription() = "fake"
        // Real flip semantics: a transition returns true, a no-op returns false.
        override var toolsEnabled = false
        override var liveConversationModeTag: com.battlesbudz.jarvis.v2.ai.NativeConversationMode? = null
        override var liveToolFolder: com.battlesbudz.jarvis.v2.actions.ToolFolder? = null
        override val canContinueCurrentConversation get() = continuable
        override val continuationBlockReason get() = blockReason
        override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
            tools.add(enabled)
            events.add("tools:$enabled")
            val changed = toolsEnabled != enabled
            toolsEnabled = enabled
            return changed
        }
        override suspend fun ensureMode(mode: com.battlesbudz.jarvis.v2.ai.NativeConversationMode,
                                        toolFolder: com.battlesbudz.jarvis.v2.actions.ToolFolder): Boolean {
            val desiredTools = mode == com.battlesbudz.jarvis.v2.ai.NativeConversationMode.TOOL_VOICE ||
                mode == com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO &&
                toolFolder != com.battlesbudz.jarvis.v2.actions.ToolFolder.CHAT
            if (liveConversationModeTag == mode && liveToolFolder == toolFolder) return false
            setToolsEnabled(desiredTools)
            liveConversationModeTag = mode
            liveToolFolder = toolFolder
            return true
        }
        private fun result(prompt: String, audio: ByteArray?, emit: (String) -> Unit): GenerationResult {
            requests.add(Request(prompt, audio, benchmarkPurpose))
            events.add("generate")
            val result = scriptedResults?.getOrNull(requests.size - 1) ?: if (requests.size == 1 && emitCalls &&
                (toolsEnabled || emitToolCallWhenDisabled)) {
                val text = if (toolCallWithAnswer) "A fresh answer." else ""
                GenerationResult(text, 1, null, toolCalls = listOf(ToolCall("open_app", "{}")))
            } else GenerationResult("A fresh answer.", 1, null)
            if (result.completion == com.battlesbudz.jarvis.v2.ai.GenerationCompletion.COMPLETE) nativeHistory += result.text
            if (result.text.isNotBlank()) emit(result.text)
            return result
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit) = result(prompt, null, onToken)
        override suspend fun continueWithUserMessage(mode: com.battlesbudz.jarvis.v2.ai.NativeConversationMode,
                                                     prompt: String, onToken: (String) -> Unit): GenerationResult {
            continuationPrompts += prompt
            continuationModes += mode
            if (failContinuationBeforeOutput) error("continuation_submit_failed")
            return result(prompt, null, onToken)
        }
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit) = result(prompt, audioBytes, onToken)
        override suspend fun generateSealedAudio(prompt: String, audio: Content.SealedAudioEmbeddings,
                                                 onToken: (String) -> Unit) =
            result(prompt, ByteArray(audio.pcmSampleCount * 2), onToken)
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult = error("Unexpected image input")
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult = error("Unrequested tools must not execute")
    }

    private class ParseFailingBackend(private val firstError: Throwable) : ConversationBackend {
        val requests = mutableListOf<String>()
        val tools = mutableListOf<Boolean>()
        override val modelId = "fake"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
        override fun inputContextDescription() = "fake"
        override var toolsEnabled = false
        override var liveConversationModeTag: com.battlesbudz.jarvis.v2.ai.NativeConversationMode? = null
        override var liveToolFolder: com.battlesbudz.jarvis.v2.actions.ToolFolder? = null
        override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
            tools.add(enabled)
            val changed = toolsEnabled != enabled
            toolsEnabled = enabled
            return changed
        }
        override suspend fun ensureMode(mode: com.battlesbudz.jarvis.v2.ai.NativeConversationMode,
                                        toolFolder: com.battlesbudz.jarvis.v2.actions.ToolFolder): Boolean {
            val desiredTools = mode == com.battlesbudz.jarvis.v2.ai.NativeConversationMode.TOOL_VOICE ||
                mode == com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO &&
                toolFolder != com.battlesbudz.jarvis.v2.actions.ToolFolder.CHAT
            if (liveConversationModeTag == mode && liveToolFolder == toolFolder) return false
            setToolsEnabled(desiredTools)
            liveConversationModeTag = mode
            liveToolFolder = toolFolder
            return true
        }
        private fun result(prompt: String, emit: (String) -> Unit): GenerationResult {
            requests.add(prompt)
            if (requests.size == 1) throw firstError
            return GenerationResult("A fresh answer.", 1, null).also { emit(it.text) }
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit) = result(prompt, onToken)
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit) = result(prompt, onToken)
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult = error("Unexpected image input")
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult = error("Unrequested tools must not execute")
    }

    private suspend fun generate(audio: ByteArray? = null,
                             nativeSpeculation: NativeVoiceSpeculation? = null,
                             backend: Backend = Backend(),
                             supportsTools: Boolean = true,
                             asrTranscript: String? = null,
                             frontDoor: FrontDoorVerdict? = null,
                             speakerActionEligible: Boolean = true,
                             recognizedText: String? = null,
                             sealedAudio: Content.SealedAudioEmbeddings? = null,
                             nativeAudioTiming: NativeAudioCaptureTiming? = null,
                             callIdentity: String? = null,
                             textTtftBaseline: Long? = null,
                             summaryLog: MutableList<String> = mutableListOf()): Pair<ConversationDraft, Backend> {
        val diagnostics = ConversationDiagnostics({}, {}, summaryLog::add, {})
        val memory = MemoryDeliveryFence()
        val input = ConversationInvocation("Hello", emptyList(), voiceAudio = audio, directVoiceAudio = audio != null,
            asrTranscript = recognizedText ?: asrTranscript, nativeSpeculation = nativeSpeculation,
            callIdentity = callIdentity, sealedVoiceAudio = sealedAudio, nativeAudioTiming = nativeAudioTiming,
            speakerActionEligible = speakerActionEligible)
        val callbacks = ConversationCallbacks({}, {})
        val reply = ConversationReply("generation", PipelineBenchmarkCapture("generation", "text", 0,
            PipelineBenchmarkProvenance("test", 1)), true, memory, { it() }, {}, {}, {}, {}, { _, _, _ -> })
        val shortTerm = ShortTermConversationContext()
        val builder = ConversationPromptBuilder(shortTerm)
        val state = object : ConversationSessionState {
            override var engine: LiteRtLmEngine? = null
            override var hasContext = false
            override var characters = 0
        }
        val model = LocalModelSpec("test", "test.litertlm", recommendedGpu = false, supportsTools = supportsTools)
        val session = ConversationModelSession(state, { model }, { true }, { }, { true }, { "unused" },
            "unused", shortTerm, {})
        val references = object : ConversationReferences {
            override suspend fun fetch(query: String): String? = error("Generation must not fetch")
            override fun isInsufficientAnswer(answer: String) = false
        }
        val actions = ConversationActions({ error("No Android executor") }, { _, _ -> error("No action admission") },
            { _, _, _, _ -> error("No action dispatch") }, {}, "conversation", { _, _, _ -> })
        val generation = ConversationGeneration(session, references, builder, { error("No attachment") }, diagnostics)
        val draft = generation.generate(input, 10_000,
            RoutedConversation(emptyList(), TurnPlan(TurnKind.NORMAL_CHAT), ActionTurnPlan.NotAction, null, frontDoor),
            PreparedConversation(emptyList(), null, null, null, false, false, null), emptyList(),
            ConversationPrompt(builder, audio != null, { null }, { null }), backend, reply, actions,
            ConversationInferenceTelemetry(input, callbacks, reply, diagnostics,
                callTextTtft = { id -> if (id == callIdentity) textTtftBaseline else null }))
        return draft to backend
    }

    private suspend fun generateWithBackend(backend: ConversationBackend, audio: ByteArray?,
                                              phoneActions: ConversationActions? = null,
                                              plan: ActionTurnPlan = ActionTurnPlan.NotAction,
                                              callVisualContext: (Boolean) -> CallVisualContext.Decision =
                                                  { CallVisualContext.INACTIVE },
                                              summaryLog: MutableList<String>? = null,
                                              importantLog: MutableList<String>? = null,
                                              directAudio: Boolean = true,
                                              onNeedsApproval: (suspend (ActionRequest) -> com.battlesbudz.jarvis.v2.actions.ExecutionResult)? = null,
                                              frontDoor: FrontDoorVerdict? = null,
                                              promptText: String = "Hello",
                                              recognizedText: String? = null,
                                              turnKind: TurnKind = TurnKind.NORMAL_CHAT,
                                              sessionProbe: (ConversationModelSession) -> Unit = {},
                                              speakerActionEligible: Boolean = true): ConversationDraft {
        val diagnostics = ConversationDiagnostics({}, { line -> importantLog?.add(line) },
            { line -> summaryLog?.add(line) }, {})
        val memory = MemoryDeliveryFence()
        val input = ConversationInvocation(promptText, emptyList(), voiceAudio = audio,
            directVoiceAudio = audio != null && directAudio, asrTranscript = recognizedText,
            speakerActionEligible = speakerActionEligible)
        val callbacks = ConversationCallbacks({}, {})
        val reply = ConversationReply("generation", PipelineBenchmarkCapture("generation", "text", 0,
            PipelineBenchmarkProvenance("test", 1)), true, memory, { it() }, {}, {}, {}, {}, { _, _, _ -> })
        val shortTerm = ShortTermConversationContext()
        val builder = ConversationPromptBuilder(shortTerm)
        val state = object : ConversationSessionState {
            override var engine: LiteRtLmEngine? = null
            override var hasContext = false
            override var characters = 0
        }
        val model = LocalModelSpec("test", "test.litertlm", recommendedGpu = false, supportsTools = true)
        val session = ConversationModelSession(state, { model }, { true }, { }, { true }, { "unused" },
            "unused", shortTerm, {})
        sessionProbe(session)
        val references = object : ConversationReferences {
            override suspend fun fetch(query: String): String? = error("Generation must not fetch")
            override fun isInsufficientAnswer(answer: String) = false
        }
        val actions = phoneActions ?: ConversationActions({ error("No Android executor") },
            { _, _ -> error("No action admission") }, { _, _, _, _ -> error("No action dispatch") },
            {}, "conversation", { _, _, _ -> })
        val generation = ConversationGeneration(session, references, builder, { error("No attachment") }, diagnostics,
            callVisualContext = callVisualContext,
            onNeedsApproval = onNeedsApproval)
        return generation.generate(input, 10_000,
            RoutedConversation(emptyList(), TurnPlan(turnKind, lookupQuery = "resolved subject"), plan, null, frontDoor),
            PreparedConversation(emptyList(), null, null, null, false, false, null), emptyList(),
            ConversationPrompt(builder, audio != null, { null }, { null }), backend, reply, actions,
            ConversationInferenceTelemetry(input, callbacks, reply, diagnostics))
    }

    @Test fun sealedInferenceInputReportsMeasuredEncoderSpanAndSealDuration() = runBlocking {
        val audio = Content.SealedAudioEmbeddings.fromSealedAudio(FloatArray(1536), 160, 1536,
            "diagnostics-test", "d5c50b140ace235717e6713d287e73ccfa4f32d0090e1cceb9d00714da850a1b")
        val timing = NativeAudioCaptureTiming(
            receipt = NativeAudioTimingReceipt(NativeAudioTimingPhase.SEALED, 1, 49_221, 7, 77,
                true, true, true, interval(1000), interval(1500), interval(4000), interval(5000), 100),
            sealCalledAtNs = 4_600_000_000, sealReturnedAtNs = 5_200_000_000,
            checkedCloseCalledAtNs = 5_200_000_000, checkedCloseAtNs = 5_400_000_000,
            endpointDecisionAtNs = 4_500_000_000)
        val summaries = mutableListOf<String>()
        generate(audio = byteArrayOf(1, 0), backend = Backend(scriptedResults = listOf(
            GenerationResult("Answer", 10, null))), sealedAudio = audio, nativeAudioTiming = timing,
            summaryLog = summaries)

        val line = summaries.single { it.startsWith("Inference input:") }
        assertTrue(line.contains("nativeAudioEncodeMs=3100.0"))
        assertTrue(line.contains("audioEncodeStepsMs=2500.0"))
        assertTrue(line.contains("audioSealMs=600.0"))
    }

    @Test fun rawInferenceInputLabelsNativeCostUnavailableAndProxyNeedsSameSessionTextBaseline() = runBlocking {
        val summaries = mutableListOf<String>()
        val raw = GenerationResult("Answer", 40, null, firstCallbackMs = 400)
        generate(audio = byteArrayOf(1, 0), backend = Backend(scriptedResults = listOf(raw)),
            callIdentity = "call-1", summaryLog = summaries)
        assertTrue(summaries.single { it.startsWith("Inference input:") }
            .contains("nativeAudioEncodeMs=unavailable_in_engine"))
        val noBaseline = summaries.single { it.startsWith("Inference\nstage=answer") }
        assertTrue(noBaseline.contains("audioEncodeProxyMs=unavailable"))
        assertTrue(noBaseline.contains("audioEncodeProxyReason=no_same_session_text_ttft"))
        assertFalse(noBaseline.contains("audioEncodeProxyBasis="))

        val matched = mutableListOf<String>()
        generate(audio = byteArrayOf(1, 0), backend = Backend(scriptedResults = listOf(raw)),
            callIdentity = "call-1", textTtftBaseline = 125, summaryLog = matched)
        val proxy = matched.single { it.startsWith("Inference\nstage=answer") }
        assertTrue(proxy.contains("audioEncodeProxyMs=275"))
        assertTrue(proxy.contains("audioEncodeProxyBasis=text_ttft_same_session"))
    }

    private fun interval(ms: Long) = NativeNanoInterval(ms * 1_000_000 - 100, ms * 1_000_000 + 100)

    /**
     * Models the real lifecycle contract after a failed generation: the
     * native conversation was disposed and its history marked for rebuild,
     * so a tool-results submission is rejected until the session is reset.
     * The test installs its reset probe on the model session (on a session
     * with no resident engine, a reset is what invokes beforeNativeMutation)
     * and shares the event log, letting [sendToolResults] enforce the same
     * gate CheckedConversationLifecycle.beginTurn enforces natively. The
     * first generation throws the parse failure; a later generation — the
     * tool-less regeneration — answers as plain text.
     */
    private class SalvagePlanBackend(private val events: MutableList<String>,
                                     private val firstError: Throwable) : ConversationBackend {
        val requests = mutableListOf<String>()
        val tools = mutableListOf<Boolean>()
        var toolResultsCalls = 0
            private set
        override val modelId = "fake"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
        override fun inputContextDescription() = "fake"
        override var toolsEnabled = false
        override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
            tools.add(enabled)
            val changed = toolsEnabled != enabled
            toolsEnabled = enabled
            return changed
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit): GenerationResult {
            requests.add(prompt)
            if (requests.size == 1) throw firstError
            return GenerationResult("A fresh answer.", 1, null).also { onToken(it.text) }
        }
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
            error("Text path only")
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
            error("Unexpected image input")
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult {
            toolResultsCalls++
            events.add("toolResults")
            check("reset" in events) { "Failed native history must be rebuilt from confirmed history" }
            return GenerationResult("", 1, null, toolCalls = listOf(ToolCall("read_battery", "{}")))
        }
    }

    /** Returns scripted text results in order; the last one repeats. */
    private class TextScriptBackend(vararg results: String) : ConversationBackend {
        private val scripted = results.toList()
        val requests = mutableListOf<String>()
        val tools = mutableListOf<Boolean>()
        override val modelId = "fake"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
        override fun inputContextDescription() = "fake"
        override var toolsEnabled = false
        override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
            tools.add(enabled)
            val changed = toolsEnabled != enabled
            toolsEnabled = enabled
            return changed
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit): GenerationResult {
            requests.add(prompt)
            val text = scripted.getOrElse(requests.size - 1) { scripted.last() }
            return GenerationResult(text, 1, null).also { onToken(it.text) }
        }
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
            generate(prompt, onToken)
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
            error("Unexpected image input")
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult =
            error("Unrequested tools must not execute")
    }

    private class ProposedCallsBackend(private val calls: List<ToolCall>) : ConversationBackend {
        val tools = mutableListOf<Boolean>()
        override val modelId = "fake"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
        override fun inputContextDescription() = "fake"
        override var toolsEnabled = false
        override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
            tools += enabled
            val changed = toolsEnabled != enabled
            toolsEnabled = enabled
            return changed
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit) =
            GenerationResult("", 1, null, toolCalls = calls)
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult = error("Text path only")
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult = error("Unexpected image input")
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult =
            error("Approval fixture completes in one native pass")
    }

    /** The exact SDK rejection from Battles's build-1563 diagnostics dump. */
    private fun dumpParseError() = RuntimeException(
        "Failed to parse tool calls from code block: call:open_app{app:<|\"|>Facebook<|\"|>Facebook<|\"|>}")

    private fun frontDoorVerdict(
        toolsOffered: Boolean = true,
        actIntended: Boolean = true,
        vetoConfident: Boolean = false,
        cold: Boolean = false,
    ) = FrontDoorVerdict(
        FrontDoorDecision(if (cold) "cold" else "ACT", if (cold) 0.0 else .7,
            if (cold) 0.0 else .1, if (cold) 0.0 else .2, toolsOffered, if (cold) false else actIntended,
            false, vetoConfident, false), cold, if (cold) "cold_fail_open" else "classifier")

    private fun fakeActions(dispatched: MutableList<ActionRequest>) = ConversationActions(
        executor = { com.battlesbudz.jarvis.v2.actions.MobileActionExecutor { error("No Android executor") } },
        admit = { _, _ -> "test-group" },
        execute = { request, _, _, _ ->
            dispatched += request
            com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Executed ${request.name}.")
        },
        cancelUnfinished = {}, conversationId = "conversation", onActionResult = { _, _, _ -> },
        mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        executionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)

    @Test fun frontDoorOffersTextToolCallsToExistingApprovalGate() = runBlocking {
        val calls = listOf(ToolCall("post_notification", "{\"title\":\"Update\",\"text\":\"Testing\"}"))
        val backend = ProposedCallsBackend(calls)
        val parked = mutableListOf<ActionRequest>()
        val dispatched = mutableListOf<ActionRequest>()
        val draft = generateWithBackend(backend, null, phoneActions = fakeActions(dispatched), directAudio = false,
            frontDoor = frontDoorVerdict(), promptText = "Send an update", onNeedsApproval = { request ->
            parked += request
            com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Parked for approval.")
        })
        assertEquals(listOf(true), backend.tools)
        assertEquals(listOf(ActionRequest("post_notification", mapOf("title" to "Update", "text" to "Testing"))), parked)
        assertEquals("Parked for approval.", draft.actionResultMessage)
    }

    @Test fun emptyDirectAudioCompletionDoesNotAdvanceNativeHistoryAndOneResubmissionAnswers() = runBlocking {
        val empty = GenerationResult("", 1, null)
        val backend = Backend(scriptedResults = listOf(empty, GenerationResult("Paris.", 2, null)))
        val (draft, observed) = generate(audio = byteArrayOf(1, 2, 3), backend = backend,
            supportsTools = false)
        assertEquals(2, observed.requests.size)
        assertEquals(listOf("Paris."), observed.nativeHistory)
        assertEquals("Paris.", draft.generated.text)
        assertFalse(draft.generated.text.isBlank())
        assertTrue(observed.requests[0].audio!!.contentEquals(byteArrayOf(1, 2, 3)))
        assertTrue(observed.requests[1].audio!!.contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test fun referenceEligibleEmptyGenerationsResubmitUntilThirdProducesNonblankDraft() = runBlocking {
        val backend = Backend(scriptedResults = listOf(
            GenerationResult("", 1, null),
            GenerationResult("", 1, null),
            GenerationResult("The answer is 42.", 2, null)
        ))
        val draft = generateWithBackend(backend, null, directAudio = false,
            plan = ActionTurnPlan.NotAction,
            frontDoor = frontDoorVerdict(), promptText = "What is the answer?",
            turnKind = TurnKind.FACTUAL_LOCAL_FIRST)

        assertEquals("The answer is 42.", draft.generated.text)
        assertFalse(draft.generated.text.isBlank())
        assertEquals(3, backend.requests.size)
        assertTrue(backend.requests.all { it.prompt == backend.requests.first().prompt })
        assertEquals(listOf("The answer is 42."), backend.nativeHistory)
    }

    @Test fun discussionVetoAndNoPlanGuardDropAllProposals() = runBlocking {
        val calls = listOf(
            ToolCall("open_app", "{\"app\":\"Calendar\"}"),
            ToolCall("post_notification", "{\"title\":\"Update\",\"text\":\"Testing\"}"))
        val backend = ProposedCallsBackend(calls)
        val parked = mutableListOf<ActionRequest>()
        val dispatched = mutableListOf<ActionRequest>()
        val diagnostics = mutableListOf<String>()
        generateWithBackend(backend, null, phoneActions = fakeActions(dispatched), directAudio = false,
            frontDoor = frontDoorVerdict(vetoConfident = true), summaryLog = diagnostics, onNeedsApproval = { parked += it
            com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Parked.")
        })
        assertTrue(parked.isEmpty())
        assertTrue(dispatched.isEmpty())
        assertTrue(diagnostics.any { it.contains("Front-door veto step=post_notification") })
        assertTrue(diagnostics.any { it.contains("Front-door guard step=open_app reason=no_deterministic_plan") })
    }

    @Test fun frontDoorMessageRequestCannotSubstituteOpenApp() = runBlocking {
        val sentence = "Send a message to Andrea saying testing"
        assertTrue(ActionTurnPlan.parse(sentence) is ActionTurnPlan.NotAction)
        assertNotNull(com.battlesbudz.jarvis.v2.actions.OperatedTaskFormation.form(sentence))
        val dispatched = mutableListOf<ActionRequest>()
        val parked = mutableListOf<ActionRequest>()
        val diagnostics = mutableListOf<String>()
        generateWithBackend(ProposedCallsBackend(listOf(
            ToolCall("open_app", "{\"app\":\"messaging\"}"))), null,
            phoneActions = fakeActions(dispatched), directAudio = false,
            frontDoor = frontDoorVerdict(), promptText = sentence,
            summaryLog = diagnostics, onNeedsApproval = { parked += it
                com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Parked.")
            })
        assertTrue(dispatched.isEmpty())
        assertTrue(parked.isEmpty())
        assertTrue(diagnostics.any { it.contains("Front-door guard step=open_app reason=no_deterministic_plan") })
    }

    @Test fun completionClaimRegeneratesOnFrontDoorActionTurnWithoutReceipt() = runBlocking {
        val backend = TextScriptBackend(
            "Sending a message to Andrea saying \"testing\" now.",
            "I need the message text before I can help.")
        val draft = generateWithBackend(backend, null, directAudio = false,
            frontDoor = frontDoorVerdict(), promptText = "Send a message to Andrea saying testing")
        assertEquals("I need the message text before I can help.", draft.generated.text)
        assertEquals(2, backend.requests.size)
        assertTrue(backend.requests.last().contains(ActionCompletionClaim.CORRECTION))
    }

    @Test fun coldFrontDoorStillOffersToolsWithoutParserPlan() = runBlocking {
        val backend = ProposedCallsBackend(listOf(
            ToolCall("post_notification", "{\"title\":\"Update\",\"text\":\"Testing\"}")))
        val parked = mutableListOf<ActionRequest>()
        generateWithBackend(backend, null, phoneActions = fakeActions(mutableListOf()), directAudio = false,
            frontDoor = frontDoorVerdict(actIntended = false, cold = true), promptText = "Notify me",
            onNeedsApproval = { request ->
            parked += request
            com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Parked for approval.")
        })
        assertEquals(listOf(true), backend.tools)
        assertEquals(1, parked.size)
    }

    @Test fun dumpParseFailureSalvagesTheValidatedCallAndCompletesTheTurn() = runBlocking {
        val backend = ParseFailingBackend(dumpParseError())
        val actions = ConversationActions(
            executor = { com.battlesbudz.jarvis.v2.actions.MobileActionExecutor { error("No Android executor") } },
            admit = { _, _ -> "group-1" },
            execute = { _, _, _, _ -> com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Opened Facebook.") },
            cancelUnfinished = {}, conversationId = "conversation", onActionResult = { _, _, _ -> },
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            executionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), actions, recognizedText = "Open Facebook")
        // No regeneration was needed and no second generation ran: the
        // salvaged call went through the normal action path exactly once.
        assertEquals(1, backend.requests.size)
        assertEquals(listOf(true), backend.tools)
        assertEquals("open_app", draft.actionName)
        assertEquals("Opened Facebook.", draft.actionResultMessage)
    }

    @Test fun duplicatedYoutubeOpenAppCallWithSdkSuffixSalvagesAndExecutesOnce() = runBlocking {
        val error = RuntimeException("Failed to parse tool calls from code block: " +
            "call:open_app{app:<|\"|>YouTube<|\"|>YouTube<|\"|>} | full response: malformed")
        val backend = ParseFailingBackend(error)
        var executions = 0
        val actions = ConversationActions(
            executor = { com.battlesbudz.jarvis.v2.actions.MobileActionExecutor { error("No Android executor") } },
            admit = { _, _ -> "group-1" },
            execute = { _, _, _, _ ->
                executions++
                com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Opened YouTube.")
            },
            cancelUnfinished = {}, conversationId = "conversation", onActionResult = { _, _, _ -> },
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            executionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)
        val draft = generateWithBackend(backend, null, actions, promptText = "Open YouTube", recognizedText = "Open YouTube")
        assertEquals(1, backend.requests.size)
        assertEquals(1, executions)
        assertEquals("open_app", draft.actionName)
        assertEquals("Opened YouTube.", draft.actionResultMessage)
    }

    @Test fun salvagedParseFailureOnAMultiStepPlanRegeneratesWithoutExecuting() = runBlocking {
        val events = mutableListOf<String>()
        val backend = SalvagePlanBackend(events, dumpParseError())
        val plan = ActionTurnPlan.Ready(listOf(
            ActionTurnPlan.Step(ActionRequest("open_app", mapOf("app" to "Facebook")), "Open Facebook"),
            ActionTurnPlan.Step(ActionRequest("read_battery"), "Read the battery")))
        val actions = ConversationActions(
            executor = { com.battlesbudz.jarvis.v2.actions.MobileActionExecutor { error("No Android executor") } },
            admit = { _, _ -> "group-1" },
            execute = { request, _, _, _ ->
                events.add("execute:${request.name}")
                com.battlesbudz.jarvis.v2.actions.ExecutionResult(true,
                    if (request.name == "open_app") "Opened Facebook." else "Battery is at 80%.")
            },
            cancelUnfinished = {}, conversationId = "conversation", onActionResult = { _, _, _ -> },
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            executionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)
        val draft = generateWithBackend(backend, null, actions, plan, sessionProbe = { session ->
            session.beforeNativeMutation = { events.add("reset") }
        }, promptText = "Open Facebook")
        // The salvaged first call validates, but standing it up would execute
        // open_app and then submit its result into the rebuilt conversation,
        // which holds neither the user turn nor the assistant tool-call
        // message the result answers — a bare reset replays neither. The
        // turn therefore regenerates with an explicit no-call correction:
        // the certified folder stays fixed, nothing executes, no tool results are submitted, and the draft reports
        // that the requested actions did not run. On the pre-fix code the
        // salvaged call executes and its results are submitted, so every
        // assertion below fails there.
        assertEquals(0, backend.toolResultsCalls)
        assertTrue(events.none { it.startsWith("execute:") })
        assertEquals(2, backend.requests.size)
        assertTrue(backend.requests.last().contains("could not be read"))
        // The failed multi-step action turn keeps its certified tool policy
        // across the reset; the malformed call is still never executed.
        assertTrue(backend.tools.all { it })
        assertEquals("A fresh answer.", draft.generated.text)
        assertEquals("I couldn't verify the requested phone actions.", draft.actionResultMessage)
        assertNull(draft.actionName)
    }

    @Test fun salvagedParseFailureCompletingASingleStepPlanStillExecutesTheCall() = runBlocking {
        val backend = ParseFailingBackend(dumpParseError())
        val plan = ActionTurnPlan.Ready(listOf(
            ActionTurnPlan.Step(ActionRequest("open_app", mapOf("app" to "Facebook")), "Open Facebook")))
        val actions = ConversationActions(
            executor = { com.battlesbudz.jarvis.v2.actions.MobileActionExecutor { error("No Android executor") } },
            admit = { _, _ -> "group-1" },
            execute = { _, _, _, _ -> com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Opened Facebook.") },
            cancelUnfinished = {}, conversationId = "conversation", onActionResult = { _, _, _ -> },
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            executionDispatcher = kotlinx.coroutines.Dispatchers.Unconfined)
        val draft = generateWithBackend(backend, null, actions, plan, promptText = "Open Facebook")
        // The salvaged call is the whole plan: executing it completes the
        // turn, no tool-results submission follows it, and no regeneration
        // runs — the multi-step decline does not apply.
        assertEquals(1, backend.requests.size)
        assertEquals(listOf(true), backend.tools)
        assertEquals("open_app", draft.actionName)
        assertEquals("Opened Facebook.", draft.actionResultMessage)
    }

    @Test fun unsalvageableParseFailureRegeneratesWithoutToolsAndCompletesTheTurn() = runBlocking {
        val backend = ParseFailingBackend(RuntimeException(
            "Failed to parse tool calls from code block: call:open_app{app:<|\"|>Facebook<|\"|>Twitter<|\"|>}"))
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3))
        assertEquals(2, backend.requests.size)
        assertTrue(backend.requests.last().contains("could not be read"))
        assertEquals(listOf(true), backend.tools)
        assertEquals("A fresh answer.", draft.generated.text)
        assertNull(draft.actionResultMessage)
    }

    @Test fun nonParseGenerationFailureStillPropagates() = runBlocking {
        val backend = ParseFailingBackend(RuntimeException("native engine exploded"))
        try {
            generateWithBackend(backend, byteArrayOf(1, 2, 3))
            fail("A non-parse failure must not be swallowed by the parse recovery")
        } catch (error: RuntimeException) {
            assertEquals("native engine exploded", error.message)
        }
    }

    @Test fun invalidToolDraftRetriesAsReadOnlyTextWithOriginalPromptBoundary() = runBlocking {
        val (draft, backend) = generate()
        assertEquals(2, backend.requests.size)
        assertTrue(backend.requests.last().prompt.startsWith(backend.requests.first().prompt + "\nThe previous output"))
        assertEquals(listOf(false), backend.tools) // One ordinary-text mode certification covers the retry.
        assertEquals(PipelineBenchmarkPurpose.RETRY, backend.requests.last().purpose)
        assertEquals("A fresh answer.", draft.generated.text)
        assertNull(draft.actionResultMessage)
    }

    @Test fun rejectedToolVoiceRetryKeepsToolsEnabledInsteadOfDowngradingToText() = runBlocking {
        // Build 2328: the rejected-tool retry ran with tools disabled and
        // the model narrated a success that never happened. A TOOL_VOICE
        // turn's retry must retain the certified tool mode so a corrected
        // call can actually execute.
        val backend = Backend(scriptedResults = listOf(
            GenerationResult("", 1, null, toolCalls = listOf(
                ToolCall("open_app", "{\"app\":\"Twitter\"}"))),
            GenerationResult("A fresh answer.", 1, null)))
        val summaries = mutableListOf<String>()
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = false,
            frontDoor = frontDoorVerdict(toolsOffered = true),
            promptText = "Open Facebook", recognizedText = "Open Facebook",
            summaryLog = summaries)
        assertEquals(2, backend.requests.size)
        assertEquals(listOf(true), backend.tools)
        assertEquals(com.battlesbudz.jarvis.v2.ai.NativeConversationMode.TOOL_VOICE,
            backend.liveConversationModeTag)
        assertTrue(summaries.any {
            it == "Rejected tool response reason=does_not_match_current_intent retryToolsEnabled=true" })
        assertEquals("A fresh answer.", draft.generated.text)
        assertNull(draft.actionResultMessage)
    }

    @Test fun invalidDirectAudioToolCallWithoutRecognizedIntentRetriesAsTextWithoutDispatch() = runBlocking {
        val audio = byteArrayOf(1, 2, 3)
        val (draft, backend) = generate(audio)
        assertEquals(2, backend.requests.size)
        assertSame(audio, backend.requests.first().audio)
        assertSame(audio, backend.requests.last().audio)
        assertEquals(listOf(true), backend.tools)
        assertTrue(backend.requests.last().prompt.contains("The previous output contained an invalid tool call."))
        assertTrue(draft.generated.toolCalls.isEmpty())
        assertNull(draft.actionResultMessage)
    }

    @Test fun speakerIneligibleTurnDiscardsModelToolCallAndKeepsGeneratedAnswer() = runBlocking {
        val backend = Backend(emitToolCallWhenDisabled = true, toolCallWithAnswer = true)
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), speakerActionEligible = false)
        assertEquals("A fresh answer.", draft.generated.text)
        assertTrue(draft.generated.toolCalls.isEmpty())
        assertNull(draft.actionResultMessage)
        assertEquals("A fresh answer.", ConversationFinalizer.resolve(
            AssistantText.forDisplay(draft.generated.text), null, draft.actionResultMessage, false, null).text)
    }

    @Test fun eligibleDirectAudioWithoutTranscriptFormsNoPlanAndKeepsAnswer() = runBlocking {
        val backend = Backend(emitToolCallWhenDisabled = true, toolCallWithAnswer = true)
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), speakerActionEligible = true)
        assertEquals("A fresh answer.", draft.generated.text)
        assertNull(draft.actionResultMessage)
        assertEquals("A fresh answer.", ConversationFinalizer.resolve(
            AssistantText.forDisplay(draft.generated.text), null, draft.actionResultMessage, false, null).text)
    }

    @Test fun armedEligibleActionWithoutEmittedCallsKeepsExistingHandback() = runBlocking {
        val backend = Backend(emitToolCallWhenDisabled = false, emitCalls = false)
        val plan = ActionTurnPlan.Ready(listOf(
            ActionTurnPlan.Step(ActionRequest("open_app", mapOf("app" to "Facebook")), "Open Facebook")))
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), plan = plan, speakerActionEligible = true)
        assertEquals("I couldn't verify the requested phone actions.", draft.actionResultMessage)
        assertEquals("I couldn't verify the requested phone actions.", ConversationFinalizer.resolve(
            AssistantText.forDisplay(draft.generated.text), null, draft.actionResultMessage, true, draft.actionName).text)
    }

    @Test fun speakerDowngradeConjoinsFrontDoorOfferForDirectAudioAndFailOpen() = runBlocking {
        val offer = frontDoorVerdict(toolsOffered = true)
        val (downgradedDraft, downgradedOffer) = generate(audio = byteArrayOf(1), asrTranscript = "Play music",
            frontDoor = offer, speakerActionEligible = false)
        assertFalse("the authoritative generation must have tools disabled", downgradedOffer.tools.last())
        assertEquals(1, downgradedOffer.requests.size)
        assertTrue("speaker downgrade must discard model calls", downgradedDraft.generated.toolCalls.isEmpty())
        assertNull(downgradedDraft.actionResultMessage)
        val (_, eligibleOffer) = generate(audio = byteArrayOf(1), asrTranscript = "Play music",
            frontDoor = offer, speakerActionEligible = true)
        assertEquals(listOf(true), eligibleOffer.tools)
        val (_, downgradedFailOpen) = generate(audio = byteArrayOf(1), asrTranscript = "Play music",
            frontDoor = null, speakerActionEligible = false)
        assertEquals(listOf(false), downgradedFailOpen.tools)
    }

    @Test fun invalidDirectAudioDraftRetriesTheSameAuthoritativeAudioWithoutActionDispatch() = runBlocking {
        val audio = byteArrayOf(1, 2, 3)
        val (_, backend) = generate(audio)
        assertEquals(2, backend.requests.size)
        assertSame(audio, backend.requests.first().audio)
        assertSame(audio, backend.requests.last().audio)
        // Direct-audio uses one system-plus-tools native configuration for the
        // entire call. App authorization stays verdict-bound after decoding.
        assertEquals(listOf(true), backend.tools)
        assertTrue("No-transcript direct audio keeps tools on for its first authoritative generation",
            backend.tools.first())
        assertEquals(PipelineBenchmarkPurpose.RETRY, backend.requests.last().purpose)
    }

    @Test fun rejectedDirectAudioToolContinuesOnSameSessionWithCorrectionOnly() = runBlocking {
        val audio = byteArrayOf(1, 2, 3)
        val backend = Backend(continuable = true)
        val diagnostics = mutableListOf<String>()
        val draft = generateWithBackend(backend, audio, summaryLog = diagnostics)
        assertEquals(2, backend.requests.size)
        assertEquals(1, backend.continuationPrompts.size)
        val correction = backend.continuationPrompts.single()
        assertTrue(correction.startsWith("\nThe previous output contained an invalid tool call."))
        assertEquals(listOf(com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO),
            backend.continuationModes)
        assertFalse(correction.contains(com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST))
        assertSame(audio, backend.requests.first().audio)
        assertEquals(correction, backend.requests.last().prompt)
        assertTrue(diagnostics.contains("Rejected tool retry path=continuation"))
        assertEquals("A fresh answer.", draft.generated.text)
    }

    @Test fun nonContinuableRejectedToolRetryRecordsReasonAndReseedsCertifiedMode() = runBlocking {
        val diagnostics = mutableListOf<String>()
        val backend = Backend(continuable = false, blockReason = "confirmed_history_rebuild_required")
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), summaryLog = diagnostics)
        assertTrue(diagnostics.any { it ==
            "Rejected tool retry path=reset_reseed reason=confirmed_history_rebuild_required" })
        assertTrue(backend.continuationPrompts.isEmpty())
        assertTrue(backend.requests.last().prompt.contains("The previous output contained an invalid tool call."))
        assertTrue(backend.requests.last().audio?.contentEquals(byteArrayOf(1, 2, 3)) == true)
        assertEquals(com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO,
            backend.liveConversationModeTag)
        assertEquals("A fresh answer.", draft.generated.text)
    }

    @Test fun continuationFailureBeforeOutputFallsBackToVisibleResetAndReseed() = runBlocking {
        val diagnostics = mutableListOf<String>()
        val backend = Backend(continuable = true, failContinuationBeforeOutput = true)
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), summaryLog = diagnostics)
        assertTrue(diagnostics.contains("Rejected tool retry path=continuation"))
        assertTrue(diagnostics.any { it ==
            "Rejected tool retry path=reset_reseed reason=continuation_failed_before_output:IllegalStateException" })
        assertTrue(backend.requests.last().prompt.contains("invalid tool call"))
        assertEquals("A fresh answer.", draft.generated.text)
    }

    @Test fun directAudioReadTurnUsesChatFolderAndDoesNotSubmitTheSupersededNoToolsSentence() = runBlocking {
        val events = mutableListOf<String>()
        val (draft, backend) = generate(audio = byteArrayOf(1, 2, 3),
            backend = Backend(events, emitToolCallWhenDisabled = false,
                scriptedResults = listOf(GenerationResult("A fresh answer.", 1, null))),
            asrTranscript = "Hello there", frontDoor = frontDoorVerdict(toolsOffered = false,
                actIntended = false))
        assertEquals("A fresh answer.", draft.generated.text)
        assertEquals(1, backend.requests.size)
        assertEquals(listOf(false), backend.tools)
        assertFalse(draft.answer.toolCallsAllowed)
        assertFalse(backend.requests.single().prompt.contains("Answer the user's current message directly as normal text. Do not call a tool."))
        assertEquals(listOf("tools:false", "generate"), events)
    }

    @Test fun directAudioColdVerdictDoesNotAuthorizeTools() = runBlocking {
        val (draft, backend) = generate(audio = byteArrayOf(1, 2, 3),
            asrTranscript = "What time is it?", frontDoor = frontDoorVerdict(cold = true))
        assertFalse(backend.tools.first())
        assertFalse(draft.answer.toolCallsAllowed)
        assertFalse(backend.requests.first().prompt.contains("Answer the user's current message directly as normal text. Do not call a tool."))
    }

    @Test fun directAudioFolderReplacesTheSupersededNoToolsInstructionPolicy() {
        val read = frontDoorVerdict(toolsOffered = false, actIntended = false)
        val chatFolder = ToolFolders.pick(true, read.label, read.actIntended, read.toolsOffered,
            null, false, "Tell me about Saturn")
        assertEquals(com.battlesbudz.jarvis.v2.actions.ToolFolder.CHAT, chatFolder)
        assertTrue(ToolFolders.declaredNames(chatFolder).isEmpty())
        val ready = ActionTurnPlan.Ready(listOf(
            ActionTurnPlan.Step(ActionRequest("open_app", mapOf("app" to "Maps")), "Open Maps")))
        val actionFolder = ToolFolders.pick(true, read.label, read.actIntended, read.toolsOffered,
            ready.steps.first().request.name, false, "Open Maps")
        assertEquals(com.battlesbudz.jarvis.v2.actions.ToolFolder.PHONE, actionFolder)
        assertTrue("open_app" in ToolFolders.declaredNames(actionFolder))
    }

    @Test fun directAudioSubmissionDoesNotCarryTheRequestBoilerplateAsUserPromptText() = runBlocking {
        val (draft, backend) = generate(audio = byteArrayOf(1, 2, 3), asrTranscript = null)
        assertFalse(backend.requests.first().prompt.contains(
            com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST))
        assertFalse(backend.requests.first().prompt.contains("Answer the user's current message directly as normal text. Do not call a tool."))
        assertTrue(draft.answer.invocation.userText is ConversationUserText.AudioOnly)
    }

    private fun speculationDriver(resets: () -> Unit, submittedPrompt: (String) -> Unit = {}) = object : NativeSpeculationDriver {
        override suspend fun generate(proposal: NativePauseProposal, exactPrompt: String,
            onToken: (String) -> Unit, onProgress: (InferenceProgress) -> Unit): GenerationResult {
            submittedPrompt(exactPrompt)
            onToken("Prepared."); return GenerationResult("Prepared.", 20, null)
        }
        override suspend fun rollback() { resets() }
        override fun requestCancel() {}
        override fun safeToRelease() = true
        override fun timing(): NativeAudioCaptureTiming? = null
    }

    @Test fun certifiedDirectAudioPromotesMatchingNativeSpeculationForChatFolder() = runBlocking {
        // A READ/chat verdict keeps the fixed CHAT folder while the native
        // session is still certified as DIRECT_AUDIO. A matching preview is
        // eligible for promotion because this turn has no tool declarations.
        val probePrompt = ConversationPrompt(ConversationPromptBuilder(ShortTermConversationContext()), true, { null }, { null })
        val submitted = probePrompt.assemble("", null, emptyList(), true, null, null, null, 10_000).text
        val promotionText = com.battlesbudz.jarvis.v2.ai.GemmaVoicePreface.directAudioUserText(submitted)
        var resets = 0
        var speculativeSubmission: String? = null
        val pcm = byteArrayOf(1, 0, 2, 0)
        val full = pcm + byteArrayOf(0, 0)
        val wav = WavEncoder.pcm16Mono(full, 16000)
        val candidate = NativeVoiceSpeculation(this, "call", "turn", 1,
            speculationDriver({ resets++ }, { speculativeSubmission = it }),
            NativeVoicePromptPreview(promotionText) { true }, { true }, { true })
        val proposal = NativePauseProposal("turn", 1, 1, 2, 300, pcm)
        assertTrue(candidate.onProposal(proposal))
        assertTrue(candidate.confirmCapture(NativePauseCertificate(proposal, full.size / 2, pcmHash(full), 1, 3, 650), wav))
        // The preview can only run after the native owner has already been
        // certified for this direct-audio chat turn. An untagged backend here
        // would correctly trigger a mode transition and drain the candidate
        // before the final prompt reaches the promotion boundary.
        val backend = Backend().apply {
            liveConversationModeTag = com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO
            liveToolFolder = com.battlesbudz.jarvis.v2.actions.ToolFolder.CHAT
        }
        val (draft, _) = generate(wav, candidate, backend = backend, supportsTools = true,
            frontDoor = frontDoorVerdict(toolsOffered = false, actIntended = false))
        assertEquals("Prepared.", draft.generated.text)
        assertTrue("promoted speculation must not fall through to the backend", backend.requests.isEmpty())
        assertEquals("speculative submission must use the exact promotion key", promotionText, speculativeSubmission)
        assertEquals(com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO,
            backend.liveConversationModeTag)
        assertEquals(com.battlesbudz.jarvis.v2.actions.ToolFolder.CHAT, backend.liveToolFolder)
        assertFalse(draft.containsCurrentTurn)
        assertTrue(candidate.closeAndDrain())
    }

    @Test fun directAudioWithToolsEnabledDoesNotPromoteSpeculation() = runBlocking {
        // Regression: a spoken action turn with an otherwise promotable
        // tool-free draft must NOT promote. The speculative draft can never
        // carry tool calls, so promoting it would publish prose and skip
        // the tools-enabled authoritative pass that can emit the action.
        // The turn must drain the speculation and run that pass instead.
        val probePrompt = ConversationPrompt(ConversationPromptBuilder(ShortTermConversationContext()), true, { null }, { null })
        val submitted = probePrompt.assemble("", null, emptyList(), true, null, null, null, 10_000).text
        val promotionText = com.battlesbudz.jarvis.v2.ai.GemmaVoicePreface.directAudioUserText(submitted)
        var resets = 0
        val pcm = byteArrayOf(1, 0, 2, 0)
        val full = pcm + byteArrayOf(0, 0)
        val wav = WavEncoder.pcm16Mono(full, 16000)
        val candidate = NativeVoiceSpeculation(this, "call", "turn", 1, speculationDriver(resets = { resets++ }),
            NativeVoicePromptPreview(promotionText) { true }, { true }, { true })
        val proposal = NativePauseProposal("turn", 1, 1, 2, 300, pcm)
        assertTrue(candidate.onProposal(proposal))
        assertTrue(candidate.confirmCapture(NativePauseCertificate(proposal, full.size / 2, pcmHash(full), 1, 3, 650), wav))
        val (draft, backend) = generate(wav, candidate, recognizedText = "Hello")
        assertEquals(1, resets)
        assertEquals("A fresh answer.", draft.generated.text)
        assertEquals("promoted prose must never stand in for the authoritative tools-enabled pass",
            2, backend.requests.size)
        assertTrue(backend.requests.all { it.audio === wav })
        assertEquals(listOf(true), backend.tools)
        assertTrue(candidate.closeAndDrain())
    }

    @Test fun toolPhaseSettlesOutstandingSpeculationBeforeMutation() = runBlocking {
        var resets = 0
        val pcm = byteArrayOf(1, 0, 2, 0)
        val candidate = NativeVoiceSpeculation(this, "call", "turn", 1, speculationDriver(resets = { resets++ }),
            NativeVoicePromptPreview("unused") { true }, { true }, { true })
        assertTrue(candidate.onProposal(NativePauseProposal("turn", 1, 1, 2, 300, pcm)))
        // Never confirmed or promoted: the speculation is still outstanding
        // when the tool phase starts, so it must be settled (rolled back) there.
        val (draft, _) = generate(null, candidate)
        assertEquals(1, resets)
        assertEquals("A fresh answer.", draft.generated.text)
        assertTrue(candidate.closeAndDrain())
    }

    @Test fun blockedDriverDrainsBeforeAnyToolsPolicyTransition() = runBlocking {
        withTimeout(10_000) {
            val events = mutableListOf<String>()
            val backend = Backend(events)
            val probePrompt = ConversationPrompt(ConversationPromptBuilder(ShortTermConversationContext()), true, { null }, { null })
            val submitted = probePrompt.assemble("", null, emptyList(), true, null, null, null, 10_000).text
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var rollbacks = 0
            // Blocked rollback: the speculative draft is still draining when
            // the ordinary turn starts. Nothing may mutate the native
            // conversation (notably the tool-policy reset inside
            // setToolsEnabled) until this rollback has drained. Promotion is
            // ineligible on this tools-enabled turn, so the drain runs
            // through promote's rejection path (invalidate + awaitIdle).
            val driver = object : NativeSpeculationDriver {
                override suspend fun generate(proposal: NativePauseProposal, exactPrompt: String,
                    onToken: (String) -> Unit, onProgress: (InferenceProgress) -> Unit): GenerationResult {
                    events.add("driver_entered")
                    onToken("Prepared.")
                    return GenerationResult("Prepared.", 20, null)
                }
                override suspend fun rollback() {
                    events.add("rollback_entered")
                    entered.complete(Unit)
                    release.await()
                    events.add("rollback_returned")
                    rollbacks++
                }
                override fun requestCancel() {}
                override fun safeToRelease() = true
                override fun timing(): NativeAudioCaptureTiming? = null
            }
            val pcm = byteArrayOf(1, 0, 2, 0)
            val full = pcm + byteArrayOf(0, 0)
            val wav = WavEncoder.pcm16Mono(full, 16000)
            val candidate = NativeVoiceSpeculation(this, "call", "turn", 1, driver,
                NativeVoicePromptPreview(submitted) { true }, { true }, { true })
            val proposal = NativePauseProposal("turn", 1, 1, 2, 300, pcm)
            assertTrue(candidate.onProposal(proposal))
            assertTrue(candidate.confirmCapture(NativePauseCertificate(proposal, full.size / 2, pcmHash(full), 1, 3, 650), wav))
            val generation = async { generate(wav, candidate, backend, recognizedText = "Hello") }
            try {
                entered.await()
                // Let the ordinary turn start: with the old ordering it calls
                // setToolsEnabled at the top, before promote ever drains the
                // blocked rollback. With the fix, promote rejects the
                // ineligible draft and blocks on the drain, so no policy
                // transition has happened yet. 500ms is far beyond the
                // dispatch time of the generation coroutine.
                delay(500)
                assertTrue("tool policy must not transition while the speculation rollback is blocked",
                    backend.tools.isEmpty())
                assertTrue(events.none { it.startsWith("tools:") })
            } finally {
                release.complete(Unit)
            }
            val (draft, _) = generation.await()
            assertEquals("A fresh answer.", draft.generated.text)
            assertEquals("rejected speculation must fall through to the authoritative tools-enabled pass",
                2, backend.requests.size)
            // The policy transition runs only after the blocked rollback drained.
            assertEquals(listOf(true), backend.tools)
            assertTrue(events.indexOf("rollback_returned") < events.indexOf("tools:true"))
            assertEquals(1, rollbacks)
            assertTrue(candidate.closeAndDrain())
        }
    }

    /** Plain-text backend for the step-4 wiring tests: records prompts, never calls tools. */
    private class PlainTextBackend : ConversationBackend {
        val requests = mutableListOf<String>()
        override val modelId = "fake"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
        override fun inputContextDescription() = "fake"
        override var toolsEnabled = false
        override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
            val changed = toolsEnabled != enabled
            toolsEnabled = enabled
            return changed
        }
        private fun result(prompt: String, emit: (String) -> Unit): GenerationResult {
            requests.add(prompt)
            return GenerationResult("A fresh answer.", 1, null).also { emit(it.text) }
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit) = result(prompt, onToken)
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit) =
            result(prompt, onToken)
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
            error("Unexpected image input")
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult =
            error("Unrequested tools must not execute")
    }

    @Test fun callVisualBlockReachesVoicePromptAndDiagnostics() = runBlocking {
        val backend = PlainTextBackend()
        val summaries = mutableListOf<String>()
        var consultations = 0
        generateWithBackend(backend, byteArrayOf(1, 2, 3),
            callVisualContext = {
                consultations++
                CallVisualContext.Decision("VISUAL BLOCK TEXT",
                    "Call visual context: injected=true chars=17 snapshotAgeMs=700")
            },
            summaryLog = summaries)
        assertEquals(1, consultations)
        assertEquals(1, backend.requests.size)
        assertTrue(backend.requests.single().contains("VISUAL BLOCK TEXT"))
        assertTrue(summaries.any { it == "Call visual context: injected=true chars=17 snapshotAgeMs=700" })
    }

    @Test fun callVisualProviderIsNotConsultedForTextTurns() = runBlocking {
        val backend = PlainTextBackend()
        val summaries = mutableListOf<String>()
        var consultations = 0
        generateWithBackend(backend, null,
            callVisualContext = {
                consultations++
                CallVisualContext.Decision("VISUAL BLOCK TEXT",
                    "Call visual context: injected=true chars=17 snapshotAgeMs=700")
            },
            summaryLog = summaries)
        assertEquals(0, consultations)
        assertFalse(backend.requests.single().contains("VISUAL BLOCK TEXT"))
        assertTrue(summaries.none { it.contains("Call visual context") })
    }

    @Test fun inactiveCallVisualDecisionLeavesVoicePromptAndDiagnosticsUntouched() = runBlocking {
        val backend = PlainTextBackend()
        val summaries = mutableListOf<String>()
        generateWithBackend(backend, byteArrayOf(1, 2, 3),
            callVisualContext = { CallVisualContext.INACTIVE }, summaryLog = summaries)
        assertFalse(backend.requests.single().contains("Current visual context"))
        assertTrue(summaries.none { it.contains("Call visual context") })
    }

    /** Snapshot synthesis: records which route each generation took. */
    private class SnapshotBackend : ConversationBackend {
        data class CombinedRequest(val prompt: String, val audioBytes: ByteArray, val imageBytes: ByteArray)
        data class SealedCombinedRequest(val prompt: String, val audio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings,
                                         val imageBytes: ByteArray)
        val textPrompts = mutableListOf<String>()
        val imageRequests = mutableListOf<Pair<String, ByteArray>>()
        val audioRequests = mutableListOf<String>()
        val audioImageRequests = mutableListOf<CombinedRequest>()
        val sealedAudioImageRequests = mutableListOf<SealedCombinedRequest>()
        var failImageGenerate = false
        var failImageGenerateAfterToken = false
        var failCombinedGenerate = false
        var failCombinedGenerateAfterToken = false
        override val modelId = "fake"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
        override fun inputContextDescription() = "fake"
        override var toolsEnabled = false
        override val imageInputCapable = true
        override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
            val changed = toolsEnabled != enabled
            toolsEnabled = enabled
            return changed
        }
        private fun result(prompt: String, emit: (String) -> Unit): GenerationResult =
            GenerationResult("A fresh answer.", 1, null).also { emit(it.text) }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit): GenerationResult {
            textPrompts += prompt
            return result(prompt, onToken)
        }
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            audioRequests += prompt
            return result(prompt, onToken)
        }
        override suspend fun generateAudioWithImage(mode: com.battlesbudz.jarvis.v2.ai.NativeConversationMode,
            prompt: String, audioBytes: ByteArray, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            if (failCombinedGenerate) throw IllegalStateException("native combined reject")
            if (failCombinedGenerateAfterToken) {
                onToken("Partial combined answer.")
                throw IllegalStateException("combined inference died mid-stream")
            }
            audioImageRequests += CombinedRequest(prompt, audioBytes, imageBytes)
            return result(prompt, onToken)
        }
        override suspend fun generateSealedAudioWithImage(mode: com.battlesbudz.jarvis.v2.ai.NativeConversationMode,
            prompt: String, audio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings,
            imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            if (failCombinedGenerate) throw IllegalStateException("native combined reject")
            if (failCombinedGenerateAfterToken) {
                onToken("Partial combined answer.")
                throw IllegalStateException("combined inference died mid-stream")
            }
            sealedAudioImageRequests += SealedCombinedRequest(prompt, audio, imageBytes)
            return result(prompt, onToken)
        }
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            if (failImageGenerate) throw IllegalStateException("native image reject")
            if (failImageGenerateAfterToken) {
                onToken("Partial sight answer.")
                throw IllegalStateException("inference died mid-stream")
            }
            imageRequests += prompt to imageBytes
            return result(prompt, onToken)
        }
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult =
            error("Unrequested tools must not execute")
    }

    private fun snapshotDecision(image: ByteArray) = CallVisualContext.Decision(
        "SNAPSHOT BLOCK TEXT",
        "Call visual context: injected=true mode=snapshot chars=19",
        snapshot = CallVisualContext.SnapshotAttachment(image, frameAgeMs = 300L, tracksIncluded = 2, tracksOmitted = 0),
        snapshotLine = "Call snapshot: attached=true frameAgeMs=300 frameBytes=${image.size} tracks=2 windowMs=15000 omitted=0",
    )

    @Test fun snapshotDecisionAttachesItsImageOnANonDirectVoiceTurn() = runBlocking {
        val backend = SnapshotBackend()
        val summaries = mutableListOf<String>()
        val image = byteArrayOf(9, 8, 7)
        var consultedCapability: Boolean? = null
        generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = false,
            callVisualContext = { capable ->
                consultedCapability = capable
                snapshotDecision(image)
            },
            summaryLog = summaries)
        assertEquals(true, consultedCapability)
        assertEquals(1, backend.imageRequests.size)
        assertTrue(image.contentEquals(backend.imageRequests.single().second))
        assertTrue(backend.imageRequests.single().first.contains("SNAPSHOT BLOCK TEXT"))
        assertTrue(backend.textPrompts.isEmpty())
        assertTrue(backend.audioRequests.isEmpty())
        // The outcome fields are recorded after the submission attempt:
        // submitted=true proves the model received the image on this turn,
        // where build 1624's attached=true line only proved the decision.
        assertTrue(summaries.any {
            it == "Call snapshot: attached=true frameAgeMs=300 frameBytes=3 tracks=2 windowMs=15000 omitted=0 submitted=true"
        })
    }

    @Test fun snapshotDecisionAttachesItsImageOnADirectAudioTurn() = runBlocking {
        val backend = SnapshotBackend()
        val summaries = mutableListOf<String>()
        val image = byteArrayOf(9, 8, 7)
        generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = true,
            callVisualContext = { snapshotDecision(image) },
            summaryLog = summaries)
        assertEquals(1, backend.audioImageRequests.size)
        assertTrue(image.contentEquals(backend.audioImageRequests.single().imageBytes))
        assertTrue(backend.audioImageRequests.single().prompt.contains("SNAPSHOT BLOCK TEXT"))
        assertTrue(backend.imageRequests.isEmpty())
        assertTrue(backend.audioRequests.isEmpty())
        assertTrue(summaries.any { it == "Call snapshot: attached=true frameAgeMs=300 frameBytes=3 tracks=2 windowMs=15000 omitted=0 submitted=true" })
        assertTrue(summaries.none { it.contains("direct_audio_turn") })
    }

    @Test fun directAudioTurnGetsTheSnapshotBlockWithItsImage() = runBlocking {
        val backend = SnapshotBackend()
        val summaries = mutableListOf<String>()
        val image = byteArrayOf(9, 8, 7)
        val consultations = mutableListOf<Boolean>()
        generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = true,
            callVisualContext = { capable ->
                consultations += capable
                if (capable) snapshotDecision(image) else CallVisualContext.Decision(
                    "SUMMARY BLOCK TEXT",
                    "Call visual context: injected=true mode=summary chars=18")
            },
            summaryLog = summaries)
        assertEquals(listOf(true), consultations)
        assertEquals(1, backend.audioImageRequests.size)
        assertTrue(backend.audioImageRequests.single().prompt.contains("SNAPSHOT BLOCK TEXT"))
        assertFalse(backend.audioImageRequests.single().prompt.contains("SUMMARY BLOCK TEXT"))
    }

    @Test fun snapshotTurnWhoseImageSubmissionFailsEverywhereGetsTheDisclosureNotALabelsAnswer() = runBlocking {
        val backend = SnapshotBackend().apply { failImageGenerate = true }
        val summaries = mutableListOf<String>()
        val image = byteArrayOf(9, 8, 7)
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = false,
            callVisualContext = { snapshotDecision(image) },
            summaryLog = summaries)
        // No route delivered the image: the spoken answer is the honest
        // disclosure, never a scene description generated from the block's
        // detector labels, and the diagnostics line proves the failure.
        assertEquals(CallVisualContext.SNAPSHOT_DISCLOSURE, draft.generated.text)
        assertTrue(backend.imageRequests.isEmpty())
        assertTrue(summaries.any {
            it == "Call snapshot: attached=true frameAgeMs=300 frameBytes=3 tracks=2 windowMs=15000 omitted=0" +
                " submitted=false submitError=IllegalStateException: native image reject"
        })
    }

    @Test fun imageInferenceFailureAfterOutputPropagatesInsteadOfDisclosure() = runBlocking {
        val backend = SnapshotBackend().apply { failImageGenerateAfterToken = true }
        val summaries = mutableListOf<String>()
        val image = byteArrayOf(9, 8, 7)
        // The image was accepted and output already streamed when
        // inference died: that is an inference failure, not an
        // image-delivery failure, so the original error propagates to
        // the normal failure handling. Substituting the "couldn't see"
        // disclosure here would contradict output the user already
        // saw or heard.
        val thrown = try {
            generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = false,
                callVisualContext = { snapshotDecision(image) },
                summaryLog = summaries)
            null
        } catch (error: IllegalStateException) {
            error
        }
        assertEquals("inference died mid-stream", thrown?.message)
        assertTrue(summaries.none { it.contains("disclosure substituted") })
    }

    @Test fun directAudioSnapshotTurnWhoseCombinedSubmissionFailsGetsTheDisclosure() = runBlocking {
        val backend = SnapshotBackend().apply { failCombinedGenerate = true }
        val summaries = mutableListOf<String>()
        val image = byteArrayOf(9, 8, 7)
        val draft = generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = true,
            callVisualContext = { snapshotDecision(image) }, summaryLog = summaries)
        assertEquals(CallVisualContext.SNAPSHOT_DISCLOSURE, draft.generated.text)
        assertTrue(backend.audioImageRequests.isEmpty())
        assertTrue(backend.sealedAudioImageRequests.isEmpty())
        assertTrue(backend.imageRequests.isEmpty())
        assertTrue(backend.audioRequests.isEmpty())
        assertTrue(summaries.any {
            it == "Call snapshot: attached=true frameAgeMs=300 frameBytes=3 tracks=2 windowMs=15000 omitted=0" +
                " submitted=false submitError=IllegalStateException: native combined reject"
        })
    }

    @Test fun directAudioSnapshotFailureAfterOutputPropagatesInsteadOfDisclosure() = runBlocking {
        val backend = SnapshotBackend().apply { failCombinedGenerateAfterToken = true }
        val summaries = mutableListOf<String>()
        val image = byteArrayOf(9, 8, 7)
        val thrown = try {
            generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = true,
                callVisualContext = { snapshotDecision(image) }, summaryLog = summaries)
            null
        } catch (error: IllegalStateException) { error }
        assertEquals("combined inference died mid-stream", thrown?.message)
        assertTrue(summaries.none { it.contains("disclosure substituted") })
    }

    @Test fun unattachedSnapshotDecisionRecordsSubmittedFalse() = runBlocking {
        val backend = SnapshotBackend()
        val summaries = mutableListOf<String>()
        val decision = CallVisualContext.Decision(null,
            "Call visual context: injected=false reason=video_off",
            snapshotLine = "Call snapshot: attached=false reason=video_off")
        generateWithBackend(backend, byteArrayOf(1, 2, 3), directAudio = false,
            callVisualContext = { decision },
            summaryLog = summaries)
        assertTrue(backend.imageRequests.isEmpty())
        assertTrue(summaries.any { it == "Call snapshot: attached=false reason=video_off submitted=false" })
    }

    @Test fun legacyMarkupSandboxCallOnATextTurnParksForApproval() = runBlocking {
        // Build 1771, session 903e25c2 shape: a text turn with no armed
        // plan whose model emits the sandbox call as legacy text markup
        // instead of a native call. The emission converts to the call and
        // parks for exact approval through the normal machinery — the
        // markup itself never becomes the turn's answer.
        val parked = mutableListOf<ActionRequest>()
        val backend = TextScriptBackend("call:run_in_sandbox{command:<|\"|>cat note.txt<|\"|>}")
        val draft = generateWithBackend(backend, null, onNeedsApproval = { request ->
            parked += request
            com.battlesbudz.jarvis.v2.actions.ExecutionResult(true, "Parked for approval: cat note.txt")
        })
        assertEquals(listOf(ActionRequest("run_in_sandbox", mapOf("command" to "cat note.txt"))), parked)
        assertEquals(1, backend.requests.size)
        assertEquals("run_in_sandbox", draft.actionName)
        assertEquals("Parked for approval: cat note.txt", draft.actionResultMessage)
        val final = ConversationFinalizer.resolve(AssistantText.forDisplay(draft.generated.text),
            null, draft.actionResultMessage, true, draft.actionName).text
        assertEquals("Parked for approval: cat note.txt", final)
        assertFalse(final.contains("call:"))
    }

    @Test fun dictatedSandboxLiteralParksWithoutCallingTheModel() = runBlocking {
        val command = "faraday-phone recipe probe-send-shape dedupe_key=a recipient=A surface=com.facebook.orca text=hi --surface operated"
        val plan = ActionTurnPlan.Ready(listOf(ActionTurnPlan.Step(
            ActionRequest("run_in_sandbox", mapOf("command" to "")),
            "Run $command in the sandbox.")))
        val parked = mutableListOf<ActionRequest>()
        val important = mutableListOf<String>()
        val backend = TextScriptBackend("call:run_recipe{slots:garbled}")
        val draft = generateWithBackend(backend, null, plan = plan,
            importantLog = important,
            onNeedsApproval = { request ->
                parked += request
                com.battlesbudz.jarvis.v2.actions.ExecutionResult(true,
                    "Approve \"${request.describeForOverlay()}\" to continue.")
            })

        assertTrue("dictated sandbox command bypasses model inference", backend.requests.isEmpty())
        assertEquals(listOf(ActionRequest("run_in_sandbox", mapOf("command" to command))), parked)
        assertEquals("run_in_sandbox", draft.actionName)
        assertEquals("Approve \"Run in the sandbox: $command\" to continue.", draft.actionResultMessage)
        assertTrue(important.any { it.contains("command=<redacted chars=${command.length}>") })
        assertFalse(important.any { it.contains(command) })
    }

    @Test fun directAudioFlashlightExecutesTranscriptPlanEvenWhenModelEmitsNoToolCall() = runBlocking {
        val transcript = "Turn on the flashlight"
        val plan = ActionTurnPlan.parse(transcript)
        val dispatched = mutableListOf<ActionRequest>()
        val draft = generateWithBackend(TextScriptBackend(""), byteArrayOf(1),
            phoneActions = fakeActions(dispatched), plan = plan, recognizedText = transcript)
        assertEquals("dispatched=$dispatched; actionName=${draft.actionName}; actionResultMessage=${draft.actionResultMessage}; generated.text=${draft.generated.text}",
            listOf(ActionRequest("run_recipe", mapOf(
                "recipe" to "flashlight", "slots" to "{\"state\":\"on\"}"))), dispatched)
        assertEquals("dispatched=$dispatched; actionName=${draft.actionName}; actionResultMessage=${draft.actionResultMessage}; generated.text=${draft.generated.text}",
            "run_recipe", draft.actionName)
        assertTrue("dispatched=$dispatched; actionName=${draft.actionName}; actionResultMessage=${draft.actionResultMessage}; generated.text=${draft.generated.text}",
            draft.actionResultMessage.orEmpty().contains("Executed run_recipe"))
    }

    @Test fun voiceNoteFlashlightExecutesFinalTranscriptPlanWithoutModelToolCall() = runBlocking {
        val transcript = "Turn the flashlight off"
        val dispatched = mutableListOf<ActionRequest>()
        val draft = generateWithBackend(TextScriptBackend(""), byteArrayOf(1),
            phoneActions = fakeActions(dispatched), plan = ActionTurnPlan.parse(transcript),
            directAudio = false, recognizedText = transcript, promptText = transcript)
        assertEquals(listOf(ActionRequest("run_recipe", mapOf(
            "recipe" to "flashlight", "slots" to "{\"state\":\"off\"}"))), dispatched)
        assertEquals("run_recipe", draft.actionName)
        assertTrue(draft.actionResultMessage.orEmpty().contains("Executed run_recipe"))
    }

    @Test fun unparseableLegacyMarkupRegeneratesWithinCertifiedFolderAndNeverSurfaces() = runBlocking {
        // The build-1771 specimen emission itself: a hallucinated
        // namespaced tool in the wrapped legacy form. It parses to no
        // known tool, so no plan forms; the turn regenerates once without
        // tools and the plain answer — never the markup — ends the turn.
        val backend = TextScriptBackend(
            "<|tool_call>call:sandbox:read_file{file_path:note.txt}<tool_call|>",
            "The note says hello.")
        val draft = generateWithBackend(backend, null)
        assertEquals(2, backend.requests.size)
        assertTrue(backend.requests.last().contains("tool-call markup"))
        assertTrue(backend.tools.none { it }) // CHAT's certified folder remains tool-free across the retry.
        assertEquals("The note says hello.", draft.generated.text)
        assertNull(draft.actionResultMessage)
        val final = ConversationFinalizer.resolve(AssistantText.forDisplay(draft.generated.text),
            null, draft.actionResultMessage, false, draft.actionName).text
        assertEquals("The note says hello.", final)
        assertFalse(final.contains("call:"))
    }

    @Test fun markupForAnotherToolFormsNoPlanAndEndsInTheHonestFallback() = runBlocking {
        // A well-formed legacy call for a non-sandbox tool never forms a
        // plan from markup alone (only run_in_sandbox may, because it can
        // only park). When the regeneration emits it again, the draft is
        // emptied so the finalizer's blank-answer fallback ends the turn.
        val backend = TextScriptBackend("call:open_app{app:<|\"|>Facebook<|\"|>}")
        val draft = generateWithBackend(backend, null)
        assertEquals(2, backend.requests.size)
        assertEquals("", draft.generated.text)
        assertNull(draft.actionName)
        assertNull(draft.actionResultMessage)
        val final = ConversationFinalizer.resolve(AssistantText.forDisplay(draft.generated.text),
            null, draft.actionResultMessage, false, draft.actionName).text
        assertEquals("I couldn't generate a response. Please try that again.", final)
    }

    @Test fun ordinaryProseAboutACallIsNotMarkupAndPassesUntouched() = runBlocking {
        val backend = TextScriptBackend("I'll call the office tomorrow and ask about the note.")
        val draft = generateWithBackend(backend, null)
        assertEquals(1, backend.requests.size)
        assertEquals("I'll call the office tomorrow and ask about the note.", draft.generated.text)
        assertNull(draft.actionResultMessage)
    }
}
