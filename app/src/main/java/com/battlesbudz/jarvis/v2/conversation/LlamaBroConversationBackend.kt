package com.battlesbudz.jarvis.v2.conversation

import android.content.Context
import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.ai.InferenceProgress
import com.battlesbudz.jarvis.v2.ai.LocalModelEngine
import com.battlesbudz.jarvis.v2.ai.NativeConversationMode
import com.battlesbudz.jarvis.v2.ai.ToolCall
import com.battlesbudz.jarvis.v2.actions.ToolFolder
import com.battlesbudz.jarvis.v2.actions.ToolFolders
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkSubmission
import com.suhel.llamabro.*
import com.suhel.llamabro.chat.ChatEvent
import com.suhel.llamabro.conversation.Conversation
import kotlinx.coroutines.flow.collect
import com.suhel.llamabro.typed.tool
import kotlinx.serialization.json.JsonObject
import java.io.File

/** Llama Bro adapter. The GGUF model is loaded only when the first text turn arrives. */
internal class LlamaBroConversationBackend(
    private val context: Context,
    private val modelFile: File,
    override val modelId: String
) : ConversationBackend, LocalModelEngine {
    private var llama: LlamaBro? = null
    private var model: Model? = null
    private var chat: Conversation? = null
    private var enabledTools = false
    private var toolFolder: ToolFolder = ToolFolder.CHAT

    override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
    override var onInferenceProgress: (InferenceProgress) -> Unit = {}
    override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
    override var benchmarkPurpose: PipelineBenchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN
    override val toolsEnabled: Boolean get() = enabledTools
    override val canContinueCurrentConversation: Boolean get() = chat != null
    val hasLoadedModel: Boolean get() = model != null
    override val imageInputCapable: Boolean get() = false
    override val continuationBlockReason: String get() = ""

    override fun inputContextDescription() = "Llama Bro GGUF text input; audio and image input are unsupported."

    private fun instance(): LlamaBro = llama ?: LlamaBro.create(
        context.applicationContext,
        LlamaBroConfig {}
    ).also { llama = it }

    private suspend fun conversation(): Conversation {
        chat?.let { return it }
        check(modelFile.isFile) { "${modelFile.name} is not downloaded yet. Download the Llama Bro model first." }
        val loaded = instance().loadModel(ModelSource.file(modelFile.absolutePath)) {
            devicePolicy = DevicePolicy.Only(DeviceKind.Npu)
            contextSize = ContextSize.UpTo(4096)
            ramCacheMib = 0
            checkpointsPerSlot = 0
            memoryReserveMib = 128
            memoryCheck = MemoryCheck.Warn
            batchSize = 512
            microBatchSize = 512
            parallelSlots = 1
            threads = 6
            speculative = Speculative.Off
        }
        model = loaded
        return loaded.conversation(system = "You are a concise on-device assistant. Use the available Jarvis tools when useful; Jarvis validates and executes every request.") {
            defaults {
                sampling { temperature = 0.2f }
                reasoning { enableThinking = false }
            }
            maxTurns = 6
            if (enabledTools) {
                ToolFolders.filter(toolFolder).forEach { definition ->
                    tool<JsonObject, JsonObject>(definition.name, definition.description) { args ->
                        // SDK handlers only capture a request. Jarvis's normal strict decoder,
                        // guards, approval UI and executor own all effects.
                        JsonObject(mapOf("queued" to kotlinx.serialization.json.JsonPrimitive(true)))
                    }
                }
            }
        }.also { chat = it }
    }

    suspend fun prepareModel() { conversation() }

    override suspend fun generate(prompt: String, onToken: (String) -> Unit): GenerationResult = stream(prompt, onToken)

    override suspend fun generate(mode: NativeConversationMode, prompt: String, onToken: (String) -> Unit): GenerationResult {
        check(mode != NativeConversationMode.TOOL_VOICE && mode != NativeConversationMode.DIRECT_AUDIO) {
            "Llama Bro accepts transcript text only; direct audio and native tool voice are unsupported."
        }
        return stream(prompt, onToken)
    }

    override suspend fun continueWithUserMessage(mode: NativeConversationMode, prompt: String,
                                                  onToken: (String) -> Unit): GenerationResult = stream(prompt, onToken)

    private suspend fun stream(prompt: String, onToken: (String) -> Unit): GenerationResult {
        val activeChat = conversation()
        val journal = com.battlesbudz.jarvis.v2.voice.AlwaysListeningTranscriptStore(
            File(context.filesDir, "always-listening/transcripts.json"))
        val memory = com.battlesbudz.jarvis.v2.voice.TranscriptMemoryRetrieval.retrieve(
            journal.recent(), prompt, limit = 4)
        val submittedPrompt = if (memory.isEmpty()) prompt else buildString {
            appendLine("Relevant transcript memory (keyword matches from always-listening; text only, use only when relevant):")
            memory.forEach { appendLine("- [capturedAtMs=${it.capturedAtMs}] ${it.text.take(600)}") }
            appendLine("Current request:")
            append(prompt)
        }
        val started = System.nanoTime()
        var firstTokenMs: Long? = null
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        onPromptSubmitted(submittedPrompt, submittedPrompt.length)
        activeChat.send(submittedPrompt).collect { event ->
            when (event) {
                is ChatEvent.ContentDelta -> {
                    if (firstTokenMs == null && event.delta.isNotBlank())
                        firstTokenMs = (System.nanoTime() - started) / 1_000_000
                    text.append(event.delta)
                    onToken(event.delta)
                }
                is ChatEvent.ToolCallReceived -> calls += ToolCall(event.call.name, event.call.argumentsJson)
                else -> Unit
            }
        }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        val tokens = text.toString().trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        return GenerationResult(text.toString(), firstTokenMs ?: -1L,
            if (elapsed > 0) tokens * 1000.0 / elapsed else null,
            outputTokens = tokens, totalGenerationTimeMs = elapsed, streamEvents = 1, toolCalls = calls)
    }

    override suspend fun setToolsEnabled(enabled: Boolean): Boolean {
        if (enabledTools == enabled && (!enabled || toolFolder == ToolFolder.FAILOPEN_ALL)) return false
        enabledTools = enabled
        toolFolder = if (enabled) ToolFolder.FAILOPEN_ALL else ToolFolder.CHAT
        chat = null
        return true
    }

    override suspend fun ensureMode(mode: NativeConversationMode, toolFolder: ToolFolder): Boolean {
        val wantsTools = mode == NativeConversationMode.TOOL_VOICE ||
            mode == NativeConversationMode.DIRECT_AUDIO && toolFolder != ToolFolder.CHAT
        val changed = enabledTools != wantsTools || wantsTools && this.toolFolder != toolFolder
        if (changed) {
            enabledTools = wantsTools
            this.toolFolder = if (wantsTools) toolFolder else ToolFolder.CHAT
            chat = null
        }
        return changed
    }

    override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
        unsupported("Image input")
    override suspend fun generate(mode: NativeConversationMode, prompt: String, imageBytes: ByteArray,
                                  onToken: (String) -> Unit): GenerationResult = unsupported("Image input")
    override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
        unsupported("Native audio input; send the Whisper transcript as text")
    override suspend fun generateAudio(mode: NativeConversationMode, prompt: String, audioBytes: ByteArray,
                                       onToken: (String) -> Unit): GenerationResult =
        unsupported("Native audio input; send the Whisper transcript as text")
    override suspend fun generateAudioWithImage(mode: NativeConversationMode, prompt: String, audioBytes: ByteArray,
                                                imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
        unsupported("Combined audio and image input")
    override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult {
        val activeChat = conversation()
        val prompt = buildString {
            appendLine("Tool results for your previous requests (continue the answer to the user):")
            results.forEach { (call, result) -> appendLine("${call.name}: $result") }
        }
        // Sending on the same Conversation preserves the SDK's turn history.
        return stream(prompt, onToken)
    }

    suspend fun close() {
        chat = null
        model?.let { runCatching { it.closeAndJoin() } }
        model = null
    }

    suspend fun reset() {
        close()
    }

    override suspend fun closeBackend() = close()
    override suspend fun resetBackend() = reset()

    private fun unsupported(capability: String): Nothing =
        throw UnsupportedOperationException("$capability is unsupported by the selected Llama Bro model.")
}
