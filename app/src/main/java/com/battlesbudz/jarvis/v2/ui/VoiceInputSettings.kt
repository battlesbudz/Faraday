package com.battlesbudz.jarvis.v2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Switch
import com.battlesbudz.jarvis.v2.voice.solovoice.SoloVoiceEngine
import com.battlesbudz.jarvis.v2.voice.solovoice.SoloVoiceEnrollmentRecorder
import com.battlesbudz.jarvis.v2.voice.*
import kotlinx.coroutines.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceInputSettings(enabled: Boolean, onBusy: (Boolean) -> Unit) {
    val context = LocalContext.current
    var soloEnabled by remember { mutableStateOf(false) }
    var enrolled by remember { mutableStateOf(false) }
    var eqAlpha by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(context) {
        SoloVoiceEngine.initialize(context)
        soloEnabled = SoloVoiceEngine.enabled
        enrolled = SoloVoiceEngine.isEnrolled()
        eqAlpha = SoloVoiceEngine.currentEqAlpha()
    }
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
    var enrollmentRecording by remember { mutableStateOf(false) }
    var enrollmentElapsed by remember { mutableIntStateOf(0) }
    var enrollmentMessage by remember { mutableStateOf("") }
    var enrollmentRecorder by remember { mutableStateOf<SoloVoiceEnrollmentRecorder?>(null) }
    LaunchedEffect(busy) { onBusy(busy) }
    LaunchedEffect(enabled, busy, inputMode) {
        if (!enabled || busy || inputMode != VoiceInputMode.GEMMA_AUDIO) captionMenuOpen = false
    }
    DisposableEffect(Unit) { onDispose { onBusy(false) } }
    var task by remember { mutableStateOf<Job?>(null) }
    Column {
        Text("Voice input: ${inputMode.label}")
        VoiceInputMode.entries.forEach { mode ->
            TextButton(enabled = enabled && !busy && !enrollmentRecording && inputMode != mode, onClick = {
                VoiceInputMode.select(context, mode); inputMode = mode
                message = "${mode.label} will apply to the next captured turn."
            }) { Text("Use ${mode.label}") }
        }
        if (inputMode == VoiceInputMode.GEMMA_AUDIO) {
            Text("Experimental: Gemma answers from your recording. Use speech recognition mode for phone actions. Captions are display-only. Requests longer than 28 seconds are rejected with a request to speak in shorter parts.", style = MaterialTheme.typography.bodySmall)
            ExposedDropdownMenuBox(expanded = captionMenuOpen, onExpandedChange = { captionMenuOpen = enabled && !busy && !enrollmentRecording && it }) {
                OutlinedTextField(
                    value = captionEngine?.label ?: "Off",
                    onValueChange = {},
                    readOnly = true,
                    enabled = enabled && !busy && !enrollmentRecording,
                    label = { Text("Caption engine") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = captionMenuOpen) },
                    modifier = Modifier.testTag("gemma_caption_engine").menuAnchor(androidx.compose.material3.MenuAnchorType.PrimaryNotEditable)
                )
                ExposedDropdownMenu(expanded = captionMenuOpen, onDismissRequest = { captionMenuOpen = false }) {
                    (listOf<AsrEngine?>(null) + AsrEngine.entries).forEach { engine ->
                        DropdownMenuItem(
                            enabled = enabled && !busy && !enrollmentRecording,
                            modifier = Modifier.testTag("gemma_caption_${when (engine) {
                                null -> "off"
                                AsrEngine.WHISPER_NPU -> "whisper_npu"
                                AsrEngine.WHISPER -> "whisper"
                            }}"),
                            text = { Text(engine?.label ?: "Off") },
                            onClick = {
                                VoiceInputMode.captionEngine(context, engine); captionEngine = engine
                                captionMenuOpen = false
                                message = "${engine?.label ?: "Off"} captions will apply to the next captured turn."
                            }
                        )
                    }
                }
            }
            Text("Turn captions off to skip all Whisper loading and recognition.", style = MaterialTheme.typography.bodySmall)
        }
        Text("Speech recognition: ${selected.label}")
        AsrEngine.entries.forEach { engine ->
            TextButton(enabled = enabled && !busy && !enrollmentRecording && selected != engine, onClick = {
                busy = true
                task = scope.launch {
                    try {
                        engine.prepare(context) { value -> scope.launch { message = value } }
                        AsrEngine.select(context, engine); selected = engine
                        message = if (engine == AsrEngine.WHISPER_NPU) "Whisper will try Snapdragon NPU on the next call, with CPU fallback if unavailable."
                            else "${engine.label} will handle your next voice call."
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Throwable) { message = error.message ?: "Download failed" }
                    finally { busy = false }
                }
            }) { Text("Use ${engine.label}") }
        }
        Text("Whisper transcribes your voice on this phone; the Snapdragon NPU option falls back to CPU when acceleration is unavailable.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("SoloVoice probe", style = MaterialTheme.typography.titleSmall)
        Text(if (enrolled) "Enrolled · EQ alpha ${"%.2f".format(eqAlpha)}" else "Not enrolled",
            style = MaterialTheme.typography.bodySmall)
        Button(onClick = {
            if (!enrollmentRecording) {
                SoloVoiceEngine.initialize(context)
                val recorder = SoloVoiceEnrollmentRecorder()
                enrollmentRecorder = recorder
                enrollmentRecording = true
                enrollmentElapsed = 0
                enrollmentMessage = "Talk naturally for 15–20 seconds."
                task = scope.launch {
                    try {
                        val audio = withContext(Dispatchers.IO) {
                            recorder.record { seconds -> scope.launch { enrollmentElapsed = seconds } }
                        }
                        enrollmentRecording = false
                        enrollmentMessage = "Creating voice profile…"
                        val result = withContext(Dispatchers.IO) { SoloVoiceEngine.enroll(audio) }
                        result.fold(
                            { soloEnabled = SoloVoiceEngine.enabled; enrollmentMessage = "Enrollment complete. SoloVoice is on for calls." },
                            { enrollmentMessage = it.message ?: "Enrollment failed." }
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        enrollmentMessage = error.message ?: "Enrollment recording failed."
                    } finally {
                        enrollmentRecording = false
                        enrollmentRecorder = null
                    }
                }
            } else if (enrollmentElapsed >= 12) {
                enrollmentRecorder?.requestStop()
                enrollmentMessage = "Finishing recording…"
            } else enrollmentMessage = "Keep speaking; you can stop after 12 seconds."
        }, enabled = enabled && !busy && (!enrollmentRecording || enrollmentElapsed >= 12),
            modifier = Modifier.testTag("solovoice_enroll")) {
            Text(if (enrollmentRecording) "Stop enrollment ($enrollmentElapsed/20s)" else "Record enrollment (talk 15-20s)")
        }
        if (enrollmentRecording) Text("Recording · $enrollmentElapsed / 20 seconds", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("SoloVoice extraction", modifier = Modifier.weight(1f))
            Switch(checked = soloEnabled, onCheckedChange = {
                SoloVoiceEngine.setEnabled(it); soloEnabled = SoloVoiceEngine.enabled
            }, enabled = enrolled && enabled && !enrollmentRecording, modifier = Modifier.testTag("solovoice_toggle"))
        }
        Text("During a call, processing stays continuous while this switch selects raw or extracted audio.",
            style = MaterialTheme.typography.bodySmall)
        if (enrollmentMessage.isNotBlank()) Text(enrollmentMessage, style = MaterialTheme.typography.bodySmall)
        // Smart Turn endpointing and microphone noise reduction run
        // automatically and intentionally have no Settings presence
        // (2026-10-22 simplification: no status lines, toggles, or downloads).
        if (busy) TextButton(onClick = { task?.cancel(); message = "Stopped." }) { Text("Cancel") }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
}
