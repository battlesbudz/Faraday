package com.battlesbudz.jarvis.v2.adkspike

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.battlesbudz.jarvis.v2.ai.ModelCatalog
import com.battlesbudz.jarvis.v2.ai.ModelStore
import com.google.adk.kt.agents.Instruction
import com.google.adk.kt.agents.LlmAgent
import com.google.adk.kt.agents.RunConfig
import com.google.adk.kt.agents.StreamingMode
import com.google.adk.kt.litertlm.LiteRtLmModel
import com.google.adk.kt.runners.InMemoryRunner
import com.google.adk.kt.sessions.InMemorySessionService
import com.google.adk.kt.types.Content
import com.google.adk.kt.types.Part
import com.google.adk.kt.types.Role
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ADK fork-adoption spike surface (branch spike/adk-fork-adoption; see
 * adk-vendor/VENDOR.md). A standalone typed-chat screen that runs an ADK
 * [LlmAgent] on the fork's [LiteRtLmModel] over Faraday's already-downloaded
 * Gemma-4-E2B-it file, with Faraday's real `open_app` tool attached
 * ([OpenAppTool]). Nothing here touches the production chat or call paths:
 * the engine built below is this screen's own, created with the same
 * EngineConfig conventions as Faraday's engine (GPU backend per the model
 * catalog, the model's own compiled-cache directory) and closed when the
 * screen is destroyed. There is deliberately no CPU fallback: if GPU engine
 * creation fails, the failure is shown, per GPU-or-fail.
 *
 * Tool calls and tool results are rendered as their own lines as the ADK
 * events arrive, so a device test shows the agent calling the tool and the
 * tool's receipt coming back — not just a final answer that could have been
 * produced without any tool.
 */
class AdkSpikeActivity : ComponentActivity() {

    private data class Line(val author: String, val text: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lines = mutableStateListOf<Line>()
    private var status by mutableStateOf("Starting…")
    private var inputEnabled by mutableStateOf(false)
    private var input by mutableStateOf("")

    private var model: LiteRtLmModel? = null
    private var runner: InMemoryRunner? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("ADK spike — fork agent on Faraday's model", style = MaterialTheme.typography.titleMedium)
                        Text(status, style = MaterialTheme.typography.bodySmall)
                        LazyColumn(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(lines) { line ->
                                Text(
                                    "${line.author}: ${line.text}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = input,
                                onValueChange = { input = it },
                                enabled = inputEnabled,
                                modifier = Modifier.weight(1f),
                                label = { Text("Message") },
                            )
                            Button(
                                onClick = { send() },
                                enabled = inputEnabled && input.isNotBlank(),
                            ) { Text("Send") }
                        }
                    }
                }
            }
        }
        scope.launch { startAgent() }
    }

    override fun onDestroy() {
        // Mirror the fork example's release discipline: cancel first, then
        // close the native engine off the main thread once no turn can be
        // running; closing is slow and a failure here must not crash exit.
        val created = model
        scope.coroutineContext.job.invokeOnCompletion {
            if (created != null) {
                thread(name = "adk-spike-close") {
                    try {
                        created.close()
                    } catch (_: Throwable) {
                        // The screen is gone; there is nothing to report to.
                    }
                }
            }
        }
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun startAgent() {
        val store = ModelStore(applicationContext)
        val spec = ModelCatalog.gemma4E2b
        if (!store.hasModel(spec)) {
            status = "Gemma-4-E2B-it is not downloaded yet. Download it from the main " +
                "Faraday setup first, then reopen this screen."
            addLine(SYSTEM, status)
            return
        }
        status = "Loading ${spec.fileName} on the " +
            (if (spec.recommendedGpu) "GPU" else "CPU") + " backend…"
        try {
            // Dispatchers.IO: engine creation reads the weights and blocks
            // for seconds. The config mirrors Faraday's own engine
            // (ai/LiteRtLmEngine.kt): catalog-driven backend, the model's
            // compiled-cache directory, the catalog context size.
            val created = withContext(Dispatchers.IO) {
                val config = EngineConfig(
                    modelPath = store.fileFor(spec).absolutePath,
                    backend = if (spec.recommendedGpu) Backend.GPU() else Backend.CPU(),
                    cacheDir = File(store.engineCacheRoot(), spec.id)
                        .apply { mkdirs() }.absolutePath,
                    maxNumTokens = spec.contextTokens,
                )
                LiteRtLmModel.create(config, name = spec.id).also { it.engine.initialize() }
            }
            model = created
            val agent = LlmAgent(
                name = AGENT_NAME,
                model = created,
                instruction = Instruction(
                    """
                    You are a test agent for Faraday running entirely on this phone.
                    Keep replies to one or two short sentences. When the user asks to
                    open an app, call the open_app tool with the app's name, then tell
                    the user exactly what the tool reported.
                    """.trimIndent()
                ),
                tools = listOf(OpenAppTool(applicationContext)),
            )
            runner = InMemoryRunner(
                agent = agent,
                appName = APP_NAME,
                sessionService = InMemorySessionService(),
            )
            status = "Ready. Try: \"Open YouTube\" — the agent should call the open_app tool."
            inputEnabled = true
        } catch (error: Throwable) {
            status = "Could not start the ADK agent: ${error.message ?: error::class.simpleName}"
            addLine(SYSTEM, status)
        }
    }

    private fun send() {
        val activeRunner = runner ?: return
        val text = input.trim()
        if (text.isEmpty()) return
        input = ""
        addLine(USER, text)
        // The engine holds one conversation at a time; lock input per turn.
        inputEnabled = false
        scope.launch {
            try {
                val events = withContext(Dispatchers.IO) {
                    activeRunner.runAsync(
                        userId = USER_ID,
                        sessionId = SESSION_ID,
                        newMessage = Content(role = Role.USER, parts = listOf(Part(text = text))),
                        runConfig = RunConfig(
                            streamingMode = StreamingMode.SSE,
                            // A small model can loop on a tool; bound the turn.
                            maxLlmCalls = MAX_LLM_CALLS,
                        ),
                    )
                }
                val partial = StringBuilder()
                var bubbleOpen = false
                events.collect { event ->
                    val chunk = event.content?.parts.orEmpty()
                        .mapNotNull { it.text }.joinToString("")
                    if (event.author == AGENT_NAME && chunk.isNotEmpty()) {
                        if (event.partial) {
                            partial.append(chunk)
                            if (bubbleOpen) {
                                lines[lines.lastIndex] = Line(AGENT, partial.toString())
                            } else {
                                addLine(AGENT, partial.toString())
                                bubbleOpen = true
                            }
                        } else {
                            val finalText = chunk.ifBlank { partial.toString() }.trim()
                            if (finalText.isNotEmpty()) {
                                if (bubbleOpen) {
                                    lines[lines.lastIndex] = Line(AGENT, finalText)
                                } else {
                                    addLine(AGENT, finalText)
                                }
                            }
                            partial.setLength(0)
                            bubbleOpen = false
                        }
                    }
                    if (!event.partial) {
                        event.errorMessage?.let { addLine(SYSTEM, "Model error: $it") }
                        for (part in event.content?.parts.orEmpty()) {
                            part.functionCall?.let { call ->
                                addLine(TOOL, "call ${call.name}(${call.args})")
                            }
                            part.functionResponse?.let { response ->
                                addLine(TOOL, "result ${response.name}: ${response.response}")
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                addLine(SYSTEM, "Error: ${error.message ?: error::class.simpleName}")
            } finally {
                inputEnabled = true
            }
        }
    }

    private fun addLine(author: String, text: String) {
        lines.add(Line(author, text))
    }

    private companion object {
        const val APP_NAME = "faraday_adk_spike"
        const val AGENT_NAME = "faraday_adk_spike_agent"
        const val USER_ID = "battles"
        const val SESSION_ID = "adk-spike"
        const val MAX_LLM_CALLS = 6
        const val USER = "You"
        const val AGENT = "Faraday (ADK)"
        const val SYSTEM = "System"
        const val TOOL = "Tool"
    }
}
