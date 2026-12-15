package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.actions.ActionRequest
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.actions.ExecutionResult
import com.battlesbudz.jarvis.v2.actions.MobileActionExecutor
import com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder
import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.ai.InferenceProgress
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngine
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.ai.ToolCall
import com.battlesbudz.jarvis.v2.ai.TurnKind
import com.battlesbudz.jarvis.v2.ai.TurnPlan
import com.battlesbudz.jarvis.v2.chat.ShortTermConversationContext
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkCapture
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkProvenance
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkSubmission
import com.battlesbudz.jarvis.v2.memory.MemoryDeliveryFence
import com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy
import com.battlesbudz.jarvis.v2.voice.VoiceActionOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * The tool-intent regression from Battles's 2026-11-09 build 1771 call:
 * media_control play executed for a direct-audio request asking for Idaho's
 * capital. Both voice input modes now verify model calls against the resolved
 * request through FinalVoiceToolGuard; parity and fail-closed cases are pinned.
 */
class ToolIntentHardBlockTest {
    private class ToolCallBackend(private val firstCall: ToolCall, private val retryText: String = "A fresh answer.") : ConversationBackend {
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
        private fun result(prompt: String, emit: (String) -> Unit): GenerationResult {
            requests.add(prompt)
            return if (requests.size == 1) GenerationResult("", 1, null, toolCalls = listOf(firstCall))
            else GenerationResult(retryText, 1, null).also { emit(it.text) }
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit) = result(prompt, onToken)
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit) = result(prompt, onToken)
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult = error("Unexpected image input")
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult =
            error("Single-step plans must not submit tool results")
    }

    private class Harness(val draft: ConversationDraft, val backend: ToolCallBackend,
                          val executed: List<ActionRequest>, val summaries: List<String>,
                          val actionOutcomes: List<VoiceActionOutcome>)

    private fun run(firstCall: ToolCall, asrTranscript: String?, directAudio: Boolean = true,
                    verdict: FrontDoorVerdict? = null,
                    plan: ActionTurnPlan = ActionTurnPlan.NotAction,
                    retryText: String = "A fresh answer.",
                    recentTurnText: String? = null): Harness {
        val summaries = mutableListOf<String>()
        val diagnostics = ConversationDiagnostics({}, { summaries += it }, { summaries += it }, {})
        val executed = mutableListOf<ActionRequest>()
        val actionOutcomes = mutableListOf<VoiceActionOutcome>()
        val backend = ToolCallBackend(firstCall, retryText)
        val draft = runBlocking {
            val memory = MemoryDeliveryFence()
            val audio = byteArrayOf(1, 2, 3)
            // A direct-audio turn: the invocation prompt is the audio
            // boilerplate, exactly as production builds it; the recognized
            // request exists only as the turn's final ASR transcript.
            val input = ConversationInvocation(
                if (directAudio) GemmaAudioInputPolicy.REQUEST else asrTranscript.orEmpty(), emptyList(),
                voiceAudio = if (directAudio) audio else null, directVoiceAudio = directAudio,
                frozenActionPlan = plan as? ActionTurnPlan.Ready, asrTranscript = asrTranscript,
                recentTurnText = recentTurnText)
            val callbacks = ConversationCallbacks({}, {}, onActionResult = { name, message, succeeded ->
                actionOutcomes += VoiceActionOutcome(name, message, succeeded)
            })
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
            val references = object : ConversationReferences {
                override suspend fun fetch(query: String): String? = error("Generation must not fetch")
                override fun isInsufficientAnswer(answer: String) = false
            }
            val actions = ConversationActions(
                executor = { MobileActionExecutor { error("No Android executor") } },
                admit = { _, _ -> "group-1" },
                execute = { request, _, _, _ ->
                    executed += request
                    ExecutionResult(true, when (request.name) {
                        "media_control" -> "Sent play command to the active media session."
                        "read_battery" -> "Battery is at 76%."
                        else -> "Done."
                    })
                },
                cancelUnfinished = {}, conversationId = "conversation", onActionResult = { _, _, _ -> },
                mainDispatcher = Dispatchers.Unconfined,
                executionDispatcher = Dispatchers.Unconfined)
            val generation = ConversationGeneration(session, references, builder, { error("No attachment") }, diagnostics)
            generation.generate(input, 10_000,
                RoutedConversation(emptyList(), TurnPlan(TurnKind.NORMAL_CHAT), plan, null, verdict),
                PreparedConversation(emptyList(), null, null, null, false, false, null), emptyList(),
                ConversationPrompt(builder, true, { null }, { null }), backend, reply, actions,
                ConversationInferenceTelemetry(input, callbacks, reply, diagnostics))
        }
        return Harness(draft, backend, executed, summaries, actionOutcomes)
    }

    /** The verbatim specimen: build 1771, call 83164c01. */
    @Test fun idahoCapitalQuestionRejectsMediaPlayBeforeExecution() {
        val harness = run(ToolCall("media_control", "{\"action\":\"play\"}"),
            asrTranscript = "What is the capital of Idaho?")
        // Nothing executed: the unsupported model call fails closed.
        assertTrue(harness.executed.isEmpty())
        assertNull(harness.draft.actionName)
        assertNull(harness.draft.actionResultMessage)
        assertEquals("A fresh answer.", harness.draft.generated.text)
        assertEquals(2, harness.backend.requests.size)
        // The rejection is visible in diagnostics in the existing style, at
        // plan formation and again at the retry seam.
        assertTrue(harness.draft.toolRejections.single().basis.contains("media action does not match"))
        assertTrue(harness.summaries.any {
            it.startsWith("Audio-native tool plan rejected step=media_control reason=does_not_match_current_intent basis=") })
        assertTrue(harness.summaries.any {
            it == "Rejected tool response reason=does_not_match_current_intent retryToolsEnabled=true" })
    }

    @Test fun spokenMediaRequestExecutesMediaPlay() {
        val harness = run(ToolCall("media_control", "{\"action\":\"play\"}"),
            asrTranscript = "Play some music", verdict = positiveVerdict(),
            plan = ActionTurnPlan.Ready(listOf(ActionTurnPlan.Step(
                ActionRequest("media_control", mapOf("action" to "play")), "Play some music"))))
        assertEquals(listOf("media_control"), harness.executed.map { it.name })
        assertEquals("play", harness.executed.single().arguments["action"])
        assertEquals("media_control", harness.draft.actionName)
        assertEquals("Sent play command to the active media session.", harness.draft.actionResultMessage)
        assertTrue(harness.backend.tools.first())
        assertEquals(1, harness.backend.requests.size)
    }

    @Test fun directAudioWithoutRoutedPlanExecutesIntentMatchingCallFromReceipt() {
        val harness = run(ToolCall("media_control", "{\"action\":\"play\"}"),
            asrTranscript = "Play some music")
        assertEquals(listOf("media_control"), harness.executed.map { it.name })
        assertEquals("media_control", harness.draft.actionName)
        assertEquals("Sent play command to the active media session.", harness.draft.actionResultMessage)
        assertTrue(harness.summaries.any { it.contains("receipts=") && it.contains("Sent play command") })
        assertTrue(harness.summaries.any { it == "Audio-native tool plan steps=[media_control]" })
        assertEquals(1, harness.backend.requests.size)
    }

    @Test fun spokenBatteryRequestExecutesReadBattery() {
        val harness = run(ToolCall("read_battery", "{}"),
            asrTranscript = "What's my battery?",
            plan = ActionTurnPlan.Ready(listOf(ActionTurnPlan.Step(
                ActionRequest("read_battery", emptyMap()), "What's my battery?"))))
        assertEquals(listOf("read_battery"), harness.executed.map { it.name })
        assertEquals("read_battery", harness.draft.actionName)
        assertEquals("Battery is at 76%.", harness.draft.actionResultMessage)
        assertEquals(1, harness.backend.requests.size)
    }

    /** Build 2328: Whisper returned only "Open"; Gemma heard the full request. */
    @Test fun truncatedOpenFragmentAdmitsAudioIntentOpenApp() {
        val harness = run(ToolCall("open_app", "{\"app\":\"YouTube\"}"),
            asrTranscript = "Open", verdict = positiveVerdict())
        assertEquals(listOf("open_app"), harness.executed.map { it.name })
        assertEquals("YouTube", harness.executed.single().arguments["app"])
        assertTrue(harness.summaries.any { it.contains("basis=audio_intent_fragment") })
    }

    @Test fun fragmentRepeatUsesRetainedDroppedTurn() {
        val harness = run(ToolCall("open_app", "{\"app\":\"YouTube\"}"),
            asrTranscript = "Open", verdict = positiveVerdict(),
            recentTurnText = "Open YouTube and search for low-fi beats.")
        assertEquals(listOf("open_app"), harness.executed.map { it.name })
        assertTrue(harness.summaries.any { it.contains("basis=recent_dropped_turn") })
    }

    private fun positiveVerdict() = FrontDoorVerdict(
        FrontDoorDecision("ACT", .7, .1, .2, true, true, false, false, false),
        cold = false, source = "test")

    @Test fun sandboxProposalIsNeitherExecutedNorIntentDropped() {
        // Without a routed explicit sandbox request, a native command is not
        // verified by the recognized user text and fails closed.
        val harness = run(ToolCall("run_in_sandbox", "{\"command\":\"echo hello\"}"),
            asrTranscript = "What is the capital of Idaho?")
        assertTrue(harness.executed.isEmpty())
        assertNull(harness.draft.actionResultMessage)
    }

    @Test fun voiceCallWithoutRecognizedTextFailsClosedInBothModes() {
        for (directAudio in listOf(false, true)) {
            val harness = run(ToolCall("media_control", "{\"action\":\"play\"}"), null, directAudio)
            assertTrue(harness.executed.isEmpty())
            assertNull(harness.draft.actionResultMessage)
        }
    }

    @Test fun directAudioVerdictCannotRouteMismatchedApprovalCallThroughFrontDoorPlan() {
        val harness = run(ToolCall("post_notification", "{\"title\":\"Update\",\"text\":\"Done\"}"),
            asrTranscript = "What is the capital of Idaho?", verdict = positiveVerdict())
        assertTrue(harness.executed.isEmpty())
        assertNull(harness.draft.actionName)
        assertNull(harness.draft.actionResultMessage)
        assertEquals("A fresh answer.", harness.draft.generated.text)
        assertEquals(2, harness.backend.requests.size)
        assertTrue(harness.backend.tools.first())
        assertTrue(harness.summaries.any {
            it.startsWith("Audio-native tool plan rejected step=post_notification reason=does_not_match_current_intent basis=") })
        assertTrue(harness.summaries.none { it.startsWith("Front-door tool plan") })
    }

    @Test fun noTranscriptTurnWithoutRoutedPlanFormsNoActionPlan() {
        val harness = run(ToolCall("media_control", "{\"action\":\"play\"}"), asrTranscript = null)
        assertTrue(harness.executed.isEmpty())
        assertNull(harness.draft.actionName)
        assertNull(harness.draft.actionResultMessage)
    }

    @Test fun modelCallsUseTheSameFinalVoiceGuardForBothModes() {
        val allowed = ToolCall("media_control", "{\"action\":\"play\"}")
        val rejected = ToolCall("media_control", "{\"action\":\"play\"}")
        for (directAudio in listOf(false, true)) {
            val accepted = run(allowed, "Play some music", directAudio,
                plan = ActionTurnPlan.Ready(listOf(ActionTurnPlan.Step(
                    ActionRequest("media_control", mapOf("action" to "play")), "Play some music"))))
            assertEquals(listOf("media_control"), accepted.executed.map { it.name })
            val denied = run(rejected, "What is the capital of Idaho?", directAudio,
                plan = ActionTurnPlan.Ready(listOf(ActionTurnPlan.Step(
                    ActionRequest("media_control", mapOf("action" to "play")), "What is the capital of Idaho?"))))
            assertTrue(denied.executed.isEmpty())
            assertEquals("I couldn't verify the requested phone actions.", denied.draft.actionResultMessage)
        }
    }

    @Test fun spokenAppNameDropsUnspokenPackageBeforeExecution() {
        val harness = run(ToolCall("open_app", "{\"app\":\"Faraday\",\"package\":\"com.example.other\"}"),
            asrTranscript = "Open Faraday")
        assertEquals(listOf("open_app"), harness.executed.map { it.name })
        assertEquals("Faraday", harness.executed.single().arguments["app"])
        assertFalse(harness.executed.single().arguments.containsKey("package"))
        assertTrue(harness.draft.toolRejections.isEmpty())
    }

    @Test fun rejectionOutcomeFeedsClaimGuardRecordAndVoiceHistoryCallback() {
        val harness = run(ToolCall("media_control", "{\"action\":\"pause\"}"),
            asrTranscript = "What is the capital of Idaho?")
        assertEquals(1, harness.draft.toolRejections.size)
        assertTrue(harness.actionOutcomes.contains(VoiceActionOutcome("media_control",
            "Not executed: the media action does not match the spoken request", false)))
    }

    @Test fun rejectedCallRecordSurvivesInvalidRetryAndPersistentClaimFallsBack() {
        val claim = "I opened the app now."
        val harness = run(ToolCall("media_control", "{\"action\":\"pause\"}"),
            asrTranscript = "What is the capital of Idaho?", retryText = claim)
        assertEquals(ActionCompletionClaim.FALLBACK, harness.draft.generated.text)
        assertEquals(3, harness.backend.requests.size)
        assertTrue(harness.backend.requests[1].contains("Rejected tool call record"))
        assertTrue(harness.backend.requests[1].contains("the media action does not match the spoken request"))
        assertTrue(harness.backend.requests[2].contains(ActionCompletionClaim.CORRECTION))
        assertTrue(harness.backend.requests[2].contains("Rejected tool call record"))
        assertEquals(listOf(VoiceActionOutcome("media_control",
            "Not executed: the media action does not match the spoken request", false)), harness.actionOutcomes)
    }
}
