package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.actions.ToolFolder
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
import com.battlesbudz.jarvis.v2.voice.VoiceResponsePolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * Persistent voice-call conversation (build 1771 latency fix): a direct-audio
 * turn whose native conversation already holds the call's context submits
 * only the current request, while a fresh turn — and every guard retry, which
 * resets first — still submits the full prompt.
 */
class ConversationCallSessionReuseTest {
    private class Backend(script: List<GenerationResult>) : ConversationBackend {
        val requests = mutableListOf<String>()
        val recordedPrompts = mutableListOf<String>()
        val audioInputs = mutableListOf<ByteArray>()
        val tools = mutableListOf<Boolean>()
        val foldersAtSubmission = mutableListOf<ToolFolder?>()
        val folderConfigurationSubmissionCounts = mutableListOf<Int>()
        override var liveToolFolder: ToolFolder? = null
        private val results = ArrayDeque(script)
        override val modelId = "fake"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
        override fun inputContextDescription() = "fake"
        override var toolsEnabled = false
        override var liveConversationModeTag: com.battlesbudz.jarvis.v2.ai.NativeConversationMode? = null
        override suspend fun ensureMode(mode: com.battlesbudz.jarvis.v2.ai.NativeConversationMode,
                                        toolFolder: ToolFolder): Boolean {
            val nextTools = mode == com.battlesbudz.jarvis.v2.ai.NativeConversationMode.TOOL_VOICE ||
                mode == com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO && toolFolder != ToolFolder.CHAT
            val changed = liveConversationModeTag != mode || liveToolFolder != toolFolder || toolsEnabled != nextTools
            if (changed) {
                tools.add(nextTools)
                folderConfigurationSubmissionCounts.add(requests.size)
            }
            liveConversationModeTag = mode
            liveToolFolder = toolFolder
            toolsEnabled = nextTools
            return changed
        }
        override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
            tools.add(enabled)
            val changed = toolsEnabled != enabled
            toolsEnabled = enabled
            return changed
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit): GenerationResult {
            requests.add(prompt); return results.removeFirst()
        }
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            foldersAtSubmission.add(liveToolFolder)
            requests.add(prompt); recordedPrompts.add(prompt); onPromptSubmitted(prompt, audioBytes.size)
            audioInputs.add(audioBytes); return results.removeFirst()
        }
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
            error("Unexpected image input")
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult =
            error("Unrequested tools must not execute")
    }

    private class Harness(val backend: Backend, resident: Boolean, toolsOn: Boolean) {
        val state = object : ConversationSessionState {
            override var engine: LiteRtLmEngine? = null
            override var hasContext = resident
            override var characters = 0
        }
        var resets = 0
        val session: ConversationModelSession
        val generation: ConversationGeneration
        init {
            val model = LocalModelSpec("test", "test.litertlm", recommendedGpu = false, supportsTools = true)
            val shortTerm = ShortTermConversationContext()
            session = ConversationModelSession(state, { model }, { true }, { }, { true }, { "unused" },
                "unused", shortTerm, {})
            session.beforeNativeMutation = { resets++ }
            backend.toolsEnabled = toolsOn
            val references = object : ConversationReferences {
                override suspend fun fetch(query: String): String? = error("Generation must not fetch")
                override fun isInsufficientAnswer(answer: String) = false
            }
            generation = ConversationGeneration(session, references, ConversationPromptBuilder(shortTerm),
                { error("No attachment") }, ConversationDiagnostics({}, {}, {}, {}))
        }
        suspend fun generate(prompt: String, audio: ByteArray?, history: List<ChatEntry> = emptyList(),
                             frontDoor: FrontDoorVerdict? = null,
                             transcript: String? = null): ConversationDraft {
            if (state.hasContext && audio != null) {
                backend.liveConversationModeTag = com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO
                backend.liveToolFolder = ToolFolder.FAILOPEN_ALL
            }
            val diagnostics = ConversationDiagnostics({}, {}, {}, {})
            val input = ConversationInvocation(prompt, history, voiceAudio = audio, directVoiceAudio = audio != null,
                asrTranscript = transcript)
            val callbacks = ConversationCallbacks({}, {})
            val reply = ConversationReply("reuse", PipelineBenchmarkCapture("reuse", "text", 0,
                PipelineBenchmarkProvenance("test", 1)), true, MemoryDeliveryFence(), { it() }, {}, {}, {}, {}, { _, _, _ -> })
            val builder = ConversationPromptBuilder(ShortTermConversationContext())
            return generation.generate(input, 10_000,
                RoutedConversation(history, TurnPlan(TurnKind.NORMAL_CHAT), ActionTurnPlan.NotAction, null, frontDoor),
                PreparedConversation(history, null, null, null, false, false, null), history,
                ConversationPrompt(builder, audio != null, { null }, { null }), backend, reply,
                ConversationActions({ error("No Android executor") }, { _, _ -> error("No action admission") },
                    { _, _, _, _ -> error("No action dispatch") }, {}, "conversation", { _, _, _ -> }),
                ConversationInferenceTelemetry(input, callbacks, reply, diagnostics))
        }
    }

    @Test fun residentDirectAudioTurnSubmitsAudioWithoutUserRoleBoilerplate() = runBlocking {
        val backend = Backend(listOf(GenerationResult("A fresh answer.", 1, null)))
        val h = Harness(backend, resident = true, toolsOn = true)
        val history = listOf(ChatEntry("You", "Tell me a joke."), ChatEntry("Jarvis", "A joke about a lake."))
        val draft = h.generate(GemmaAudioInputPolicy.REQUEST, byteArrayOf(1, 2, 3), history)
        // The whole submission is the current request: persona, dialogue and
        // the call-start supporting context already live in the resident
        // native conversation and are not re-prefilled.
        assertEquals(listOf(""), backend.requests)
        assertArrayEquals(byteArrayOf(1, 2, 3), backend.audioInputs.single())
        // The same certified folder is reused without reset.
        assertTrue(backend.tools.isEmpty())
        assertEquals(0, h.resets)
        assertTrue(h.state.hasContext)
        assertTrue(draft.containsCurrentTurn)
        assertEquals("A fresh answer.", draft.generated.text)
    }

    @Test fun freshDirectAudioTurnRecordsUserTextWithoutPersonaOrRequestBoilerplate() = runBlocking {
        val backend = Backend(listOf(GenerationResult("A fresh answer.", 1, null)))
        val h = Harness(backend, resident = false, toolsOn = false)
        h.generate(GemmaAudioInputPolicy.REQUEST, byteArrayOf(1, 2, 3))
        val prompt = backend.requests.single()
        assertFalse(prompt.contains(VoiceResponsePolicy.instructions))
        assertFalse(prompt.contains(VoiceResponsePolicy.instructions.lineSequence().first()))
        assertFalse(prompt.contains(GemmaAudioInputPolicy.REQUEST))
        assertTrue(prompt.startsWith("Current user message:"))
        assertEquals(listOf(prompt), backend.recordedPrompts)
        assertEquals(listOf(true), backend.tools)
    }

    @Test fun fixedPrefaceAsrTextKeepsItsExistingPromptShape() = runBlocking {
        val backend = Backend(listOf(GenerationResult("A clear answer.", 1, null)))
        val asrPrompt = VoiceResponsePolicy.instructions + "\n\nCurrent user message:\nTurn left at the next street."
        val input = ConversationInput(byteArrayOf(1, 2, 3), directAudio = false,
            textInput = null, imageBytes = null, attachedAudio = null).apply {
            certificate = com.battlesbudz.jarvis.v2.ai.NativeConversationCertificate(
                com.battlesbudz.jarvis.v2.ai.NativeConversationMode.FIXED_PREFACE_VOICE)
        }
        input.generateFallback(backend, asrPrompt, {}, {})
        assertEquals(asrPrompt, backend.requests.single())
    }

    @Test fun residentTurnAudioRefusalRetryReseedsTheFullPrompt() = runBlocking {
        val refusal = "I cannot respond to the audio as I do not have access to the audio content."
        val backend = Backend(listOf(
            GenerationResult(refusal, 1, null),
            GenerationResult("A clear answer.", 1, null)))
        val h = Harness(backend, resident = true, toolsOn = true)
        val draft = h.generate(GemmaAudioInputPolicy.REQUEST, byteArrayOf(1, 2, 3))
        assertEquals(2, backend.requests.size)
        assertEquals("", backend.requests[0])
        // The system instruction remains system-side through the retry.
        assertFalse(backend.requests[1].contains(VoiceResponsePolicy.instructions))
        assertFalse(backend.requests[1].contains(GemmaAudioInputPolicy.REQUEST))
        assertTrue(backend.requests[1].endsWith(AudioAccessRefusal.CORRECTION))
        assertEquals(1, h.resets)
        assertEquals("A clear answer.", draft.generated.text)
    }

    @Test fun residentTurnInvalidToolDraftRetryReseedsTheFullPrompt() = runBlocking {
        val backend = Backend(listOf(
            GenerationResult("", 1, null, toolCalls = listOf(ToolCall("no_such_tool", "{}"))),
            GenerationResult("A plain answer.", 1, null)))
        val h = Harness(backend, resident = true, toolsOn = true)
        val draft = h.generate(GemmaAudioInputPolicy.REQUEST, byteArrayOf(1, 2, 3))
        assertEquals(2, backend.requests.size)
        assertEquals("", backend.requests[0])
        assertFalse(backend.requests[1].contains(VoiceResponsePolicy.instructions))
        assertTrue(backend.requests[1].contains("The previous output contained an invalid tool call."))
        assertEquals(1, h.resets)
        assertEquals("A plain answer.", draft.generated.text)
    }

    @Test fun textTurnWithResidentContextNeverUsesTheCallDelta() = runBlocking {
        val backend = Backend(listOf(GenerationResult("Hello.", 1, null)))
        val h = Harness(backend, resident = true, toolsOn = false)
        h.generate("Hello", null)
        val prompt = backend.requests.single()
        // Resident assembly is scoped to direct-audio call turns: a text turn
        // keeps the full chat prompt even when a conversation is resident.
        assertTrue(prompt.contains("You are Jarvis, a private local assistant"))
        assertTrue(prompt.contains("Current user message:\nHello"))
    }

    @Test fun directAudioFolderChangesOnceAtTurnBoundaryBeforeItsSubmission() = runBlocking {
        val backend = Backend(List(3) { GenerationResult("A fresh answer.", 1, null) })
        val h = Harness(backend, resident = false, toolsOn = true)
        fun verdict(label: String) = FrontDoorVerdict(
            FrontDoorDecision(label, .7, .1, .2, toolsOffered = label == "ACT",
                actIntended = label == "ACT", discussionConfident = false, vetoConfident = false,
                windowUpgraded = false), cold = false, source = "test")
        h.generate("Tell me about Saturn", byteArrayOf(1), frontDoor = verdict("READ"), transcript = "Tell me about Saturn")
        h.generate("Tell me about Saturn again", byteArrayOf(1), frontDoor = verdict("READ"), transcript = "Tell me about Saturn again")
        h.generate("Open YouTube", byteArrayOf(1), frontDoor = verdict("ACT"), transcript = "Open YouTube")
        assertEquals(listOf(ToolFolder.CHAT, ToolFolder.CHAT, ToolFolder.PHONE), backend.foldersAtSubmission)
        assertEquals(listOf(0, 2), backend.folderConfigurationSubmissionCounts)
    }
}
