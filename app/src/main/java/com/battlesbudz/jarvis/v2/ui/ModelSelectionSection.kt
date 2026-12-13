package com.battlesbudz.jarvis.v2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.ai.ModelCatalog
import com.battlesbudz.jarvis.v2.conversation.ConversationEngine
import com.battlesbudz.jarvis.v2.ai.PhoneCheck
import com.battlesbudz.jarvis.v2.ai.storage.downloadProgressLabel
import com.battlesbudz.jarvis.v2.ai.storage.formatBytes
import com.battlesbudz.jarvis.v2.eval.AndroidReliabilityReportStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Model browsing/storage UI reused by first-run setup and conversation settings.
 * [simplified] is the Settings-dialog variant (2026-10-22 simplification): it
 * omits the Memory shortcut and the tool reliability check, which stay on the
 * first-run setup surface only.
 */
@Composable
internal fun ModelSelectionSection(
    state: ModelSetupState,
    enabled: Boolean,
    benchmarkStore: com.battlesbudz.jarvis.v2.diagnostics.AndroidPipelineBenchmarkStore,
    onOpenMemory: () -> Unit,
    simplified: Boolean = false
) {
    val phoneContext = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var selectedEngine by remember(phoneContext) { mutableStateOf(ConversationEngine.selected(phoneContext)) }
    var phone by remember { mutableStateOf(PhoneCheck.read(phoneContext)) }
    Column {
        var expanded by remember { mutableStateOf(false) }
        var confirmingDelete by remember { mutableStateOf(false) }
        var discardTarget by remember { mutableStateOf<LocalModelSpec?>(null) }
        var detailsOpen by remember(state.selectedModel.id) { mutableStateOf(false) }
        var storageRevision by remember { mutableStateOf(0) }
        val reliabilityStore = remember(phoneContext) { AndroidReliabilityReportStore(phoneContext) }
        var reliabilityRunning by remember { mutableStateOf(false) }
        var reliabilityProgress by remember { mutableStateOf<String?>(null) }
        var reliabilityRevision by remember { mutableStateOf(0) }
        // reliabilityRevision is read to refresh scores after a run completes.
        val toolCapableInstalled = rememberToolCapableInstalled(state, storageRevision, reliabilityRevision)
        val canBrowse = !state.modelImportRunning
        val canManage = enabled && !state.smokeTestRunning && !state.modelImportRunning
        val storedBytes = remember(state.selectedModel, storageRevision, state.modelImportRunning, state.modelDownloadRunning) {
            state.store.storedBytes(state.selectedModel)
        }
        LaunchedEffect(canBrowse, canManage) {
            if (!canBrowse) expanded = false
            if (!canManage) { confirmingDelete = false; discardTarget = null }
        }
        Text("Conversation engine", style = MaterialTheme.typography.titleMedium)
        ConversationEngine.entries.forEach { engine ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                RadioButton(selected = selectedEngine == engine, enabled = enabled, onClick = {
                    ConversationEngine.select(phoneContext, engine)
                    selectedEngine = engine
                    state.refreshSelection()
                })
                Text(engine.label, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Text("Choose a model below for the active engine. Llama Bro runs GGUF models on the NPU.",
            style = MaterialTheme.typography.bodySmall)
        Text("AI model", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(
            enabled = canBrowse,
            onClick = { phone = PhoneCheck.read(phoneContext); expanded = true },
            modifier = Modifier.fillMaxWidth().testTag("model_browse")
        ) { Text("Browse model families · ${com.battlesbudz.jarvis.v2.ai.ModelGuide.family(state.selectedModel)}") }
        Text(state.selectedModel.id, style = MaterialTheme.typography.titleSmall)
        ModelCompatibilityLabel(state.selectedModel)
        if (expanded && canBrowse) ModelBrowser(
            phone = phone, selectedId = state.selectedModel.id,
            availableModels = if (selectedEngine == ConversationEngine.LLAMA_BRO)
                listOf(ModelCatalog.qwen25_3bGguf) else ModelCatalog.all.filterNot { it.id == ModelCatalog.qwen25_3bGguf.id },
            isInstalled = { state.store.hasModel(it) },
            benchmarkStore = benchmarkStore,
            selectionEnabled = canManage,
            downloadingId = state.downloadingModelId,
            downloadBytes = state.downloadBytes,
            downloadTotalBytes = state.downloadTotalBytes,
            downloadSpeedBytesPerSec = state.downloadSpeedBytesPerSec,
            downloadNotice = state.downloadNotice,
            onDownload = state::download,
            onDismiss = { expanded = false },
            onSelect = state::select,
            reliabilityStore = reliabilityStore,
            reliabilityFingerprint = { state.store.modelFingerprint(it) }
        )
        Text(if (state.store.hasModel(state.selectedModel)) "Installed" else "Not installed")
        if (state.downloadingModelId != null) {
            Text("Downloading ${state.downloadingModelId}", style = MaterialTheme.typography.bodySmall)
            Text(state.downloadNotice, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            Text(
                downloadProgressLabel(state.downloadBytes, state.downloadTotalBytes, state.downloadSpeedBytesPerSec),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("model_download_progress_detail")
            )
            if (state.downloadTotalBytes > 0L) androidx.compose.material3.LinearProgressIndicator(
                progress = { (state.downloadBytes.toFloat() / state.downloadTotalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth())
            Row {
                androidx.compose.material3.TextButton(onClick = state::pauseDownload,
                    modifier = Modifier.testTag("model_pause_download")) { Text("Pause") }
                androidx.compose.material3.TextButton(onClick = {
                    discardTarget = ModelCatalog.resolve(state.downloadingModelId)
                }, modifier = Modifier.testTag("model_cancel_download")) { Text("Cancel download") }
            }
            Text("Pause keeps the progress saved on this phone. Cancel removes it.",
                style = MaterialTheme.typography.bodySmall)
        } else {
            if (state.downloadNotice.isNotBlank()) Text(state.downloadNotice, style = MaterialTheme.typography.bodySmall)
            if (state.selectedDownloadPaused) {
                Text("Download paused · ${formatBytes(state.partialDownloadBytes)} saved on this phone",
                    style = MaterialTheme.typography.bodySmall)
                Row {
                    androidx.compose.material3.TextButton(onClick = { state.download(state.selectedModel) },
                        modifier = Modifier.testTag("model_resume_download")) { Text("Resume download") }
                    androidx.compose.material3.TextButton(onClick = { discardTarget = state.selectedModel },
                        modifier = Modifier.testTag("model_discard_download")) { Text("Cancel download") }
                }
            }
        }
        discardTarget?.let { target ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { discardTarget = null },
                title = { Text("Cancel the download of ${target.id}?") },
                text = { Text("This stops the download and removes the progress already saved on this phone. The model can be downloaded again later, starting over. Pausing instead keeps the saved progress.") },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        discardTarget = null
                        state.discardDownload(target)
                    }) { Text("Cancel download") }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { discardTarget = null }) { Text("Keep it") }
                }
            )
        }
        if (!simplified) OutlinedButton(
            enabled = !state.modelImportRunning,
            onClick = onOpenMemory,
            modifier = Modifier.fillMaxWidth().testTag("memory_open")
        ) { Text("Memory") }
        if (storedBytes > 0L) {
            OutlinedButton(enabled = canManage && !state.modelDownloadRunning, onClick = { confirmingDelete = true }) {
                Text("Delete model & cache · %.2f GB".format(java.util.Locale.US, storedBytes / 1_000_000_000.0))
            }
        }
        if (confirmingDelete && canManage) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmingDelete = false },
                title = { Text("Delete ${state.selectedModel.id}?") },
                text = { Text("Remove this model and its cache from Jarvis to free phone storage. You can download it again later. Any original file in Downloads stays there.") },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        confirmingDelete = false
                        val deletedId = state.selectedModel.id
                        state.deleteSelectedModel()
                        if (state.selectionError == null) {
                            // Deleting the weights invalidates its bound score.
                            reliabilityStore.clear(deletedId)
                            storageRevision++
                        }
                    }) { Text("Delete") }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { confirmingDelete = false }) { Text("Cancel") }
                }
            )
        }
        if (state.selectedModel.requiresAccess) {
            Text("Publisher approval required. Accept the model terms in your browser, download its file, then use Import below.",
                style = MaterialTheme.typography.bodySmall)
            androidx.compose.material3.TextButton(onClick = {
                state.selectedModel.downloadUrl?.substringBefore("/resolve/")?.let { url ->
                    runCatching { uriHandler.openUri(url) }.onFailure { state.selectionError = "Could not open the publisher page." }
                }
            }) { Text("Open publisher page") }
        }
        Text(com.battlesbudz.jarvis.v2.ai.ModelGuide.quickUse(state.selectedModel), style = MaterialTheme.typography.bodyMedium)
        Text(com.battlesbudz.jarvis.v2.ai.ModelGuide.inputsLabel(state.selectedModel), style = MaterialTheme.typography.labelSmall)
        com.battlesbudz.jarvis.v2.ai.ModelGuide.visibleLimitation(state.selectedModel)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        if (!state.store.hasModel(state.selectedModel)) state.selectedModel.downloadBytes?.let {
            Text("Download: ${com.battlesbudz.jarvis.v2.ai.ModelGuidance.gb(it)}", style = MaterialTheme.typography.bodySmall)
        }
        com.battlesbudz.jarvis.v2.ai.ModelGuidance.storageNotice(state.selectedModel, phone, state.store.hasModel(state.selectedModel))?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        androidx.compose.material3.TextButton(onClick = { detailsOpen = true }, modifier = Modifier.testTag("selected_model_details")) {
            Text("Model details")
        }
        if (detailsOpen) ModelDetails(state.selectedModel, phone, benchmarkStore, state.store.hasModel(state.selectedModel), reliabilityStore,
            reliabilityFingerprint = { state.store.modelFingerprint(it) }) { detailsOpen = false }
        // Tool-call reliability check (M8 early enabler). User-triggered only:
        // never runs on launch. Scores persist per model in the reliability
        // store and surface in the model browser cards and details above.
        // The check runs through the ModelSetupOperations ownership path:
        // exclusive admission, the idle chat engine closed before the
        // benchmark allocates its own native engine, model-file integrity
        // verified, gate released afterwards.
        if (!simplified && selectedEngine == ConversationEngine.LITERT) {
        OutlinedButton(
            enabled = canManage && !state.modelDownloadRunning && !reliabilityRunning && toolCapableInstalled.isNotEmpty(),
            onClick = {
                reliabilityRunning = true
                reliabilityProgress = "Starting reliability check…"
                state.runReliabilityCheck(
                    toolCapableInstalled,
                    reliabilityStore,
                    onProgress = { progress ->
                        withContext(Dispatchers.Main) {
                            reliabilityProgress =
                                "Checking ${progress.modelId}… ${progress.finishedFixtures}/${progress.totalFixtures} prompts " +
                                    "(model ${progress.finishedModels + 1} of ${progress.totalModels})"
                        }
                    },
                    onFinished = { result ->
                        result
                            .onSuccess { benchmarkResult ->
                                reliabilityProgress = buildString {
                                    append("Done: ")
                                    append(benchmarkResult.reports.entries.joinToString { (_, report) ->
                                        "${report.modelId} ${report.percent.roundToInt()}%"
                                    })
                                    if (benchmarkResult.skipped.isNotEmpty()) {
                                        append(" · skipped (busy): ${benchmarkResult.skipped.joinToString()}")
                                    }
                                }
                                reliabilityRevision++
                            }
                            .onFailure { error ->
                                reliabilityProgress =
                                    "Reliability check failed: ${(error.message ?: "unknown error").take(120)}"
                            }
                        reliabilityRunning = false
                    }
                )
            },
            modifier = Modifier.fillMaxWidth().testTag("tool_reliability_run")
        ) { Text(if (reliabilityRunning) "Running reliability check…" else "Run tool reliability check") }
        reliabilityProgress?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "Runs 32 prompts per installed tool-capable model and measures exact agreement with the fixture set " +
                "and tool schema — not proof that a requested phone action would succeed. " +
                "Takes several minutes; keep the app open.",
            style = MaterialTheme.typography.bodySmall
        )
        }
        state.selectionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

/**
 * Installed tool-capable models: a pure function of current installation
 * state, so download/import completion events refresh the list.
 */
internal fun toolCapableInstalledSpecs(
    specs: List<LocalModelSpec>,
    isInstalled: (LocalModelSpec) -> Boolean
): List<LocalModelSpec> = specs.filter { it.supportsTools && isInstalled(it) }

/**
 * Installed tool-capable models, recomputed whenever installation state may
 * have changed. Download/import completion flips
 * [ModelSetupState.downloadingModelId] and [ModelSetupState.modelImportRunning],
 * so newly installed models appear in the check's target list without a
 * manual refresh — they can no longer be silently skipped.
 */
@Composable
internal fun rememberToolCapableInstalled(
    state: ModelSetupState,
    storageRevision: Int,
    reliabilityRevision: Int
): List<LocalModelSpec> = remember(
    state.selectedModel, storageRevision, reliabilityRevision,
    state.downloadingModelId, state.modelImportRunning
) {
    toolCapableInstalledSpecs(ModelCatalog.all, state.store::hasModel)
}
