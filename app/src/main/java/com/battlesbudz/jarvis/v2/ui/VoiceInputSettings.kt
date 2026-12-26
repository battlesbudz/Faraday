package com.battlesbudz.jarvis.v2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.battlesbudz.jarvis.v2.voice.*
import kotlinx.coroutines.*

internal fun reportPhononStatus(value: String, updateProgress: (String) -> Unit) {
    updateProgress(value)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceInputSettings(
    enabled: Boolean,
    onBusy: (Boolean) -> Unit,
    prepareOverride: (suspend (AsrEngine, (String) -> Unit) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var inputMode by remember { mutableStateOf(VoiceInputMode.selected(context)) }
    var captionEngine by remember { mutableStateOf(VoiceInputMode.captionEngine(context)) }
    var captionMenuOpen by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(AsrEngine.selected(context)) }
    // Reading the capture profile performs its legacy-preference migration
    // as a side effect; that behavior is part of the fixed processing and
    // stays even though the profile itself no longer renders in Settings.
    remember { SpeechCaptureProfile.selected(context) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val phononStore = remember(context) { PhononModelStore(context) }
    var phononReady by remember { mutableStateOf(phononStore.isReady()) }
    var phononProgress by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<Job?>(null) }
    fun prepareEngine(engine: AsrEngine) {
        busy = true
        task = scope.launch {
            if (engine == AsrEngine.PHONON) {
                phononReady = phononStore.isReady()
                phononProgress = ""
            }
            try {
                val onStatus: (String) -> Unit = { value ->
                    scope.launch {
                        message = value
                        if (engine == AsrEngine.PHONON) reportPhononStatus(value) { phononProgress = it }
                    }
                }
                if (prepareOverride != null) prepareOverride(engine, onStatus) else engine.prepare(context, onStatus)
                phononReady = engine != AsrEngine.PHONON || phononStore.isReady()
                if (engine == AsrEngine.PHONON) phononProgress = "Phonon-2.5 English: ready"
                message = "${engine.label} is ready for the next voice turn."
            } catch (cancelled: CancellationException) {
                if (engine == AsrEngine.PHONON) {
                    phononReady = phononStore.isReady()
                    phononProgress = "Phonon-2.5 English: setup stopped; tap Retry"
                }
                throw cancelled
            } catch (error: Throwable) {
                if (engine == AsrEngine.PHONON) {
                    phononReady = phononStore.isReady()
                    phononProgress = "Phonon-2.5 English: setup failed; tap Retry"
                }
                message = error.message ?: "${engine.label} setup failed. Tap Retry to continue."
            } finally { busy = false }
        }
    }
    LaunchedEffect(busy) { onBusy(busy) }
    LaunchedEffect(enabled, busy, inputMode) {
        if (!enabled || busy || inputMode != VoiceInputMode.GEMMA_AUDIO) captionMenuOpen = false
    }
    DisposableEffect(Unit) { onDispose { onBusy(false) } }
    Column {
        Text("Voice input: ${inputMode.label}")
        VoiceInputMode.entries.forEach { mode ->
            TextButton(enabled = enabled && !busy && inputMode != mode, onClick = {
                VoiceInputMode.select(context, mode); inputMode = mode
                message = "${mode.label} will apply to the next captured turn."
            }) { Text("Use ${mode.label}") }
        }
        if (inputMode == VoiceInputMode.GEMMA_AUDIO) {
            Text("Experimental: Gemma answers from your recording. Use speech recognition mode for phone actions. Captions are display-only. Requests longer than 28 seconds are rejected with a request to speak in shorter parts.", style = MaterialTheme.typography.bodySmall)
            ExposedDropdownMenuBox(expanded = captionMenuOpen, onExpandedChange = { captionMenuOpen = enabled && !busy && it }) {
                OutlinedTextField(
                    value = captionEngine?.label ?: "Off",
                    onValueChange = {},
                    readOnly = true,
                    enabled = enabled && !busy,
                    label = { Text("Caption engine") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = captionMenuOpen) },
                    modifier = Modifier.testTag("gemma_caption_engine").menuAnchor(androidx.compose.material3.MenuAnchorType.PrimaryNotEditable)
                )
                ExposedDropdownMenu(expanded = captionMenuOpen, onDismissRequest = { captionMenuOpen = false }) {
                    (listOf<AsrEngine?>(null) + AsrEngine.entries).forEach { engine ->
                        DropdownMenuItem(
                            enabled = enabled && !busy,
                            modifier = Modifier.testTag("gemma_caption_${when (engine) {
                                null -> "off"
                                AsrEngine.WHISPER_NPU -> "whisper_npu"
                                AsrEngine.WHISPER -> "whisper"
                                AsrEngine.PHONON -> "phonon"
                            }}"),
                            text = { Text(engine?.label ?: "Off") },
                            onClick = {
                                VoiceInputMode.captionEngine(context, engine); captionEngine = engine
                                captionMenuOpen = false
                                if (engine == AsrEngine.PHONON && !phononReady) {
                                    message = "Phonon-2.5 English captions are selected but not ready yet. Tap Retry to continue."
                                    prepareEngine(engine)
                                } else message = "${engine?.label ?: "Off"} captions will apply to the next captured turn."
                            }
                        )
                    }
                }
            }
            Text("Turn captions off to skip speech-recognition model loading and transcription.", style = MaterialTheme.typography.bodySmall)
            if (captionEngine == AsrEngine.PHONON && !phononReady) {
                TextButton(enabled = enabled && !busy, onClick = { prepareEngine(AsrEngine.PHONON) }) {
                    Text("Retry Phonon captions")
                }
            }
        }
        Text("Speech recognition now: ${selected.label}")
        Text(if (phononReady) "Phonon-2.5 English: ready" else phononProgress.ifBlank { "Phonon-2.5 English: not downloaded" }, style = MaterialTheme.typography.bodySmall)
        Text("Phonon-2.5 English is English-only and runs on this phone. Its download is about 164 MB; installed files use about 178 MB.", style = MaterialTheme.typography.bodySmall)
        AsrEngine.entries.forEach { engine ->
            val ready = engine != AsrEngine.PHONON || phononReady
            TextButton(enabled = enabled && !busy && (selected != engine || !ready), onClick = {
                val wasSelected = selected == engine
                try {
                    AsrEngine.select(context, engine)
                    selected = engine
                    message = if (wasSelected) "${engine.label} is selected but not ready yet. Tap Retry to continue."
                        else "${engine.label} selected. Preparing it now…"
                    if (!wasSelected || !ready) prepareEngine(engine)
                    else message = when (engine) {
                        AsrEngine.WHISPER_NPU -> "Whisper will try Snapdragon NPU on the next call, with CPU fallback if unavailable."
                        else -> "${engine.label} will handle your next voice call."
                    }
                } catch (error: Throwable) { message = "Could not save ${engine.label} selection. ${error.message.orEmpty()}" }
            }) { Text(if (selected == engine && !ready) "Retry ${engine.label}" else "Use ${engine.label}") }
        }
        Text("Recognition runs on this phone. Phonon-2.5 is English-only; the Snapdragon NPU Whisper option falls back to CPU when acceleration is unavailable.", style = MaterialTheme.typography.bodySmall)
        // Smart Turn endpointing and microphone noise reduction run
        // automatically and intentionally have no Settings presence
        // (2026-10-22 simplification: no status lines, toggles, or downloads).
        if (busy) TextButton(onClick = { task?.cancel(); message = "Stopped." }) { Text("Cancel") }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
}
