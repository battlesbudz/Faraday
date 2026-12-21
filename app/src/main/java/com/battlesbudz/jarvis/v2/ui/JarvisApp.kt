package com.battlesbudz.jarvis.v2.ui

import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.WithPipelineDiagnostics
import com.battlesbudz.jarvis.v2.voice.VoiceCallRecord
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.Image
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.battlesbudz.jarvis.v2.ai.ModelCatalog
import com.battlesbudz.jarvis.v2.ai.ModelStore
import com.battlesbudz.jarvis.v2.code.CodeModeDriver
import com.battlesbudz.jarvis.v2.code.ConversationCodeController
import com.battlesbudz.jarvis.v2.memory.AndroidMemoryDream
import com.battlesbudz.jarvis.v2.memory.AndroidMemoryEmbeddings
import com.battlesbudz.jarvis.v2.memory.AndroidMemoryOs

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun JarvisApp(
    store: ModelStore,
    conversationHistory: com.battlesbudz.jarvis.v2.chat.ConversationHistory,
    chatBusy: kotlinx.coroutines.flow.StateFlow<Boolean>,
    callState: kotlinx.coroutines.flow.StateFlow<com.battlesbudz.jarvis.v2.voice.VoiceSessionState>,
    onSendChat: (String, com.battlesbudz.jarvis.v2.chat.ChatAttachment?) -> String?,
    onSelectConversation: (String?) -> String?,
    onDeleteConversation: (String) -> String? = { "Delete is unavailable right now." },
    onNewPrivateConversation: () -> String? = { "Private chat is unavailable right now." },
    onSelectModel: (com.battlesbudz.jarvis.v2.ai.LocalModelSpec) -> String?,
    onDeleteModel: (com.battlesbudz.jarvis.v2.ai.LocalModelSpec) -> String?,
    voicePlayback: kotlinx.coroutines.flow.StateFlow<com.battlesbudz.jarvis.v2.voice.VoicePlaybackFrame>,
    voiceModelStore: com.battlesbudz.jarvis.v2.voice.TtsModelStore,
    initialVoiceCalls: List<VoiceCallRecord>,
    onRunModelSmokeTest: ((String) -> Unit) -> Unit,
    onRunReliabilityCheck: (
        List<com.battlesbudz.jarvis.v2.ai.LocalModelSpec>,
        com.battlesbudz.jarvis.v2.eval.ReliabilityReportStore,
        suspend (com.battlesbudz.jarvis.v2.eval.ToolReliabilityBenchmark.Progress) -> Unit,
        (kotlin.Result<com.battlesbudz.jarvis.v2.eval.ToolReliabilityBenchmark.Result>) -> Unit
    ) -> Unit,
    onVoiceTurn: (Boolean, (String) -> Unit, (String, String, Boolean) -> Unit, (String) -> Unit) -> Unit,
    onEndVoiceCall: ((String) -> Unit) -> Unit,
    onResumeVoiceCall: (VoiceCallRecord, (String?) -> Unit) -> Unit,
    onDeleteVoiceCall: (String) -> Unit,
    onRefreshVoiceCalls: () -> List<VoiceCallRecord>,
    onDownloadGemma: (com.battlesbudz.jarvis.v2.ai.LocalModelSpec, (Long, Long) -> Unit, (String) -> Unit, (String) -> Unit) -> Unit,
    // Legacy name: this stops the transfer but keeps its saved progress —
    // the pause action. onDiscardModelDownload is the destructive cancel.
    onCancelModelDownload: () -> Unit,
    onDiscardModelDownload: (com.battlesbudz.jarvis.v2.ai.LocalModelSpec, (String) -> Unit) -> Unit = { _, _ -> },
    onImportModel: (Uri, com.battlesbudz.jarvis.v2.ai.LocalModelSpec, (String) -> Unit) -> Unit,
    onCopyDiagnostics: (List<ChatEntry>) -> Unit,
    onSaveDiagnostics: ((String) -> Unit) -> Unit = {},
    agentActivity: kotlinx.coroutines.flow.StateFlow<com.battlesbudz.jarvis.v2.presentation.AgentActivitySnapshot?>? = null,
    phoneTasks: kotlinx.coroutines.flow.StateFlow<com.battlesbudz.jarvis.v2.actions.ToolTaskJournal?>? = null,
    phoneTaskError: kotlinx.coroutines.flow.StateFlow<String?>? = null,
    onPhoneTaskAction: (String, Long, String) -> Unit = { _, _, _ -> },
    onDiagnostic: (String) -> Unit = {},
    silentWork: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
    onSilentWork: (Boolean) -> Unit = {},
    workflowSettings: kotlinx.coroutines.flow.StateFlow<com.battlesbudz.jarvis.v2.actions.WorkflowSettingsProjection?>? = null,
    onWorkflowSetEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onConnectMcpServer: (String, String, String, (String) -> Unit) -> Unit = { _, _, _, done -> done("MCP setup is unavailable right now.") },
    onRecipeDoorChanged: () -> Unit = {},
) {
    WithPipelineDiagnostics { benchmarkStore, callEvidence, codeAccess, recordDiagnostic ->
        val setup = rememberModelSetupState(store, ModelSetupActions(
            select = onSelectModel, delete = onDeleteModel, test = onRunModelSmokeTest,
            download = onDownloadGemma, pauseDownload = onCancelModelDownload,
            discardDownload = onDiscardModelDownload, importModel = onImportModel,
            runReliabilityCheck = onRunReliabilityCheck,
        ))
        var pickerModelId by rememberSaveable { mutableStateOf<String?>(null) }
        var showingVoiceCalls by rememberSaveable { mutableStateOf(false) }
        var showingMemory by rememberSaveable { mutableStateOf(false) }
        var showingCodePicker by rememberSaveable { mutableStateOf(false) }
        var showingCodePreview by rememberSaveable { mutableStateOf(false) }
        var memoryReturnToVoice by rememberSaveable { mutableStateOf(false) }
        var memoryReturnToChat by rememberSaveable { mutableStateOf(false) }
        var showingFullSetup by rememberSaveable { mutableStateOf(false) }
        var voiceCalls by remember { mutableStateOf(initialVoiceCalls) }
        var selectedVoiceCall by remember { mutableStateOf<VoiceCallRecord?>(null) }
        var resumedVoiceCall by remember { mutableStateOf<VoiceCallRecord?>(null) }

        val phoneContext = androidx.compose.ui.platform.LocalContext.current
        val memoryOs = remember(phoneContext.applicationContext) { AndroidMemoryOs.get(phoneContext.applicationContext) }
        val embeddingSetup = remember(phoneContext.applicationContext) { AndroidMemoryEmbeddings.setupController(phoneContext.applicationContext) }
        val activeVoiceCall by com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.armed.collectAsState()
        val activeVoiceStatus by com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.status.collectAsState()
        // Chat header state, hoisted out of ConversationScreen: the header
        // buttons now render beside the wisp in the frame's presence band
        // (ChatHeaderBand), while the settings surface, history dialog,
        // error line and benchmark dialog they drive stay in the screen.
        // Both sides share these holders, so behavior is unchanged.
        val chatSettingsOpen = remember { mutableStateOf(false) }
        val chatHistoryOpen = remember { mutableStateOf(false) }
        val chatHeaderError = remember { mutableStateOf<String?>(null) }
        val chatInputBusy = remember { mutableStateOf(false) }
        val chatBenchmarksOpen = remember { mutableStateOf(false) }
        val chatBenchmarkReply = remember { mutableStateOf<String?>(null) }
        val chatSending by chatBusy.collectAsState()
        // The band shows only while the chat destination is the visible
        // content (never over Memory, the voice-call list/detail, or setup).
        val chatDestination = setup.modelsReady && setup.smokeTestPassed &&
            selectedVoiceCall == null && !showingVoiceCalls && !showingMemory
        // Code mode in the conversation (Battles, 2026-11-09: the
        // separate code destination is reversed). The controller owns
        // the picked project; plain-text sends while a project is
        // picked become code rounds in the thread, everything else —
        // attachments, sends during a voice call (they belong to the
        // call), sends with nothing picked — takes the normal chat
        // path untouched.
        val codeScope = rememberCoroutineScope()
        val codeDriver = remember(codeAccess) {
            CodeModeDriver(codeAccess.store, codeAccess.statsStore, codeAccess.engineAccess)
        }
        val codeController = remember(codeAccess, conversationHistory) {
            ConversationCodeController(
                store = codeAccess.store,
                statsStore = codeAccess.statsStore,
                driver = codeDriver,
                engineAccess = codeAccess.engineAccess,
                history = conversationHistory,
                scope = codeScope,
            )
        }
        val onSendRouted: (String, com.battlesbudz.jarvis.v2.chat.ChatAttachment?) -> String? = { text, attachment ->
            if (attachment == null && text.isNotBlank() && !activeVoiceCall &&
                codeController.activeProjectId.value != null
            ) {
                codeController.sendDirection(text.trim())
            } else {
                onSendChat(text, attachment)
            }
        }
        val modelSelector: @Composable (Boolean) -> Unit = { enabled ->
            ModelSelectionSection(setup, enabled, benchmarkStore, onOpenMemory = { showingMemory = true })
        }
        // Settings-dialog variant (2026-10-22 simplification): no Memory
        // shortcut or reliability check in Settings; setup keeps both.
        val settingsModelSelector: @Composable (Boolean) -> Unit = { enabled ->
            ModelSelectionSection(setup, enabled, benchmarkStore, onOpenMemory = { showingMemory = true }, simplified = true)
        }
        val gemmaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            setup.importModel(uri, ModelCatalog.resolve(pickerModelId))
        }

        MaterialTheme(
            colorScheme = darkColorScheme()
        ) {
            Surface(modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                WispAppFrame(presence = {
                    val wispPresence: @Composable () -> Unit = {
                        WispPresence(conversationHistory, chatBusy, callState, voicePlayback, phoneTasks, phoneTaskError,
                            agentActivity, setupActivity = when {
                                setup.modelDownloadRunning -> WispPresentation(WispActivity.CONNECTING, "Installing model")
                                setup.modelImportRunning -> WispPresentation(WispActivity.CHECKING, "Importing model")
                                setup.smokeTestRunning -> WispPresentation(WispActivity.THINKING, "Testing model")
                                else -> null
                            })
                    }
                    if (chatDestination) {
                        ChatHeaderBand(
                            memoryEnabled = !chatInputBusy.value,
                            settingsEnabled = !chatInputBusy.value,
                            conversationsEnabled = !chatSending && !activeVoiceCall && !chatInputBusy.value,
                            privateEnabled = !chatSending && !activeVoiceCall && !chatInputBusy.value,
                            newEnabled = !chatSending && !activeVoiceCall && !chatInputBusy.value,
                            metricsVisible = true,
                            onOpenMemory = { showingMemory = true },
                            onOpenSettings = { chatSettingsOpen.value = true },
                            onOpenHistory = { chatHistoryOpen.value = true },
                            onNewPrivateConversation = { chatHeaderError.value = onNewPrivateConversation() },
                            onNewConversation = { chatHeaderError.value = onSelectConversation(null) },
                            onOpenMetrics = { chatBenchmarkReply.value = null; chatBenchmarksOpen.value = true },
                            presence = wispPresence,
                        )
                    } else {
                        wispPresence()
                    }
                }) {
                    if (setup.modelsReady && setup.smokeTestPassed) {
                        AssistantBannerPopupLayer(
                            bannerVisible = showingMemory,
                            content = {
                                when {
                                    selectedVoiceCall != null -> {
                                        val selected = requireNotNull(selectedVoiceCall)
                                        VoiceCallDetailScreen(
                                            call = selected,
                                            benchmarkStore = benchmarkStore,
                                            onBack = { selectedVoiceCall = null },
                                            onContinueChat = {
                                                conversationHistory.openCall(selected)
                                                onSelectConversation(conversationHistory.current.value.id)
                                                selectedVoiceCall = null
                                                showingVoiceCalls = false
                                            },
                                            onResume = { done ->
                                                onResumeVoiceCall(selected) { error ->
                                                    done(error)
                                                    if (error == null) {
                                                        resumedVoiceCall = selected
                                                        selectedVoiceCall = null
                                                        showingVoiceCalls = false
                                                    }
                                                }
                                            }
                                        )
                                    }
                                    showingVoiceCalls -> VoiceCallsScreen(
                                        calls = voiceCalls,
                                        onBack = { showingVoiceCalls = false },
                                        onSelect = { selectedVoiceCall = it },
                                        onDelete = {
                                            onDeleteVoiceCall(it)
                                            voiceCalls = onRefreshVoiceCalls()
                                        }
                                    )
                                    else -> ConversationScreen(
                                        history = conversationHistory, busy = chatBusy, callState = callState, onSend = onSendRouted,
                                        phoneTasks = phoneTasks, phoneTaskError = phoneTaskError, onPhoneTaskAction = onPhoneTaskAction,
                                        selectedModel = setup.selectedModel,
                                        onSelectConversation = onSelectConversation,
                                        onDeleteConversation = onDeleteConversation,
                                        onNewPrivateConversation = onNewPrivateConversation,
                                        onEndVoice = onEndVoiceCall,
                                        onOpenVoiceCalls = {
                                            voiceCalls = onRefreshVoiceCalls()
                                            showingVoiceCalls = true
                                        },
                                        resumedVoice = resumedVoiceCall != null,
                                        onOpenMemory = { showingMemory = true },
                                        forceVoiceDestination = memoryReturnToVoice,
                                        onForceVoiceConsumed = { memoryReturnToVoice = false },
                                        forceChatDestination = memoryReturnToChat,
                                        onForceChatConsumed = { memoryReturnToChat = false },
                                        pipelineBenchmarkStore = benchmarkStore,
                                        onDiagnostic = onDiagnostic,
                                        settingsOpenState = chatSettingsOpen,
                                        historyOpenState = chatHistoryOpen,
                                        headerErrorState = chatHeaderError,
                                        inputBusyState = chatInputBusy,
                                        benchmarksOpenState = chatBenchmarksOpen,
                                        benchmarkReplyState = chatBenchmarkReply,
                                        aboveComposer = {
                                            val operatedRun by com.battlesbudz.jarvis.v2.display.OperatedRunWatch.state.collectAsState()
                                            operatedRun?.let { OperatedRunWindow(it) }
                                            CodeConversationBar(
                                                controller = codeController,
                                                onOpenPicker = { showingCodePicker = true },
                                                onOpenPreview = { showingCodePreview = true },
                                            )
                                        }
                                    ) { visible, settingsOpen, dismissSettings, startRequest ->
                                        VoiceCallScreen(
                                            visible = visible, settingsOpen = settingsOpen, memoryOpen = showingMemory,
                                            onDismissSettings = dismissSettings, startRequest = startRequest,
                                            chatBusy = chatBusy, modelSelector = settingsModelSelector,
                                            resumedCall = resumedVoiceCall,
                                            onResumeConsumed = { resumedVoiceCall = null },
                                            voicePlayback = voicePlayback,
                                            onVoiceTurn = onVoiceTurn,
                                            onEndVoiceCall = onEndVoiceCall,
                                            onCopyDiagnostics = onCopyDiagnostics,
                                            onSaveDiagnostics = onSaveDiagnostics,
                                            silentWork = silentWork,
                                            onSilentWork = onSilentWork,
                                            workflowSettings = workflowSettings,
                                            onWorkflowSetEnabled = onWorkflowSetEnabled,
                                            onConnectMcpServer = onConnectMcpServer,
                                            callEvidenceActions = callEvidence,
                                            onOpenCodeProjects = { showingCodePicker = true },
                                            onRecipeDoorChanged = onRecipeDoorChanged,
                                            recordDiagnostic = recordDiagnostic,
                                        )
                                    }
                                }
                            },
                            banner = {
                                AssistantStatusBanner()
                            }
                        )
                        // Keep the conversation and voice controller composed beneath this review surface.
                        if (showingMemory) MemoryScreen(
                                memoryOs = memoryOs,
                                onBack = { showingMemory = false },
                                callActive = activeVoiceCall,
                                callStatus = activeVoiceStatus,
                                onEndCall = onEndVoiceCall,
                                onOpenChat = { memoryReturnToVoice = false; memoryReturnToChat = true; showingMemory = false },
                                onOpenVoice = { memoryReturnToChat = false; memoryReturnToVoice = true; showingMemory = false },
                                embeddingSetup = embeddingSetup,
                                dreamJournalProvider = { AndroidMemoryDream.journalState(phoneContext).entries },
                            )
                        // Code mode's picker and preview viewer overlay the
                        // same way; the working surface is the conversation
                        // itself (the bar above its composer and the turns
                        // in the thread), not a destination.
                        if (showingCodePicker) {
                            CodeProjectsPicker(
                                controller = codeController,
                                onDismiss = { showingCodePicker = false },
                            )
                        }
                        if (showingCodePreview) {
                            CodePreviewViewer(
                                controller = codeController,
                                onDismiss = { showingCodePreview = false },
                            )
                        }
                    } else if (showingMemory) {
                        MemoryScreen(
                            memoryOs = memoryOs,
                            onBack = { showingMemory = false },
                            callActive = activeVoiceCall,
                            callStatus = activeVoiceStatus,
                            onEndCall = onEndVoiceCall,
                            onOpenChat = { memoryReturnToVoice = false; memoryReturnToChat = true; showingMemory = false },
                            onOpenVoice = { memoryReturnToChat = false; memoryReturnToVoice = true; showingMemory = false },
                            embeddingSetup = embeddingSetup,
                            dreamJournalProvider = { AndroidMemoryDream.journalState(phoneContext).entries },
                        )
                    } else if (!setup.modelsReady && !showingFullSetup) {
                        // First run: no usable model on the device. One-tap install
                        // of the stock model (Gemma-4-E2B-it), no model picking or
                        // configuration. The automatic smoke test runs after the
                        // download, then the main app takes over. The screen's
                        // setup link flips showingFullSetup and lands on the full
                        // ModelSetup below instead.
                        // Honor the selection result: when a model operation
                        // (e.g. a local import) is already in progress,
                        // select() returns the gate error — do not schedule
                        // the download then; surface the error instead.
                        // Resume is the same action: download() re-enters the
                        // durable work and the transfer resumes from its
                        // saved checkpoints.
                        val startStockInstall: () -> Unit = {
                            val error = setup.select(ModelCatalog.gemma4E2b)
                            if (error == null) {
                                setup.download(ModelCatalog.gemma4E2b)
                            } else {
                                setup.setupStatus = error
                            }
                        }
                        OneTapInstall(
                            downloading = setup.modelDownloadRunning,
                            testing = setup.smokeTestRunning,
                            importing = setup.modelImportRunning,
                            downloadBytes = setup.downloadBytes,
                            downloadTotalBytes = setup.downloadTotalBytes,
                            status = setup.setupStatus,
                            paused = setup.selectedDownloadPaused,
                            partialBytes = setup.partialDownloadBytes,
                            onInstall = startStockInstall,
                            onChooseDifferentModel = { showingFullSetup = true },
                            onPause = setup::pauseDownload,
                            onResume = startStockInstall,
                            onDiscard = { setup.discardDownload(ModelCatalog.gemma4E2b) }
                        )
                    } else {
                        ModelSetup(
                            modelSelector = modelSelector,
                            ready = setup.modelInstalled,
                            gemmaReady = setup.modelInstalled,
                            downloadAvailable = !setup.selectedModel.requiresAccess,
                            testing = setup.smokeTestRunning,
                            importing = setup.modelImportRunning,
                            downloading = setup.modelDownloadRunning,
                            downloadBytes = setup.downloadBytes,
                            downloadTotalBytes = setup.downloadTotalBytes,
                            status = setup.setupStatus,
                            elapsedSeconds = setup.setupElapsedSeconds,
                            paused = setup.selectedDownloadPaused,
                            partialBytes = setup.partialDownloadBytes,
                            onDownload = { setup.download(setup.selectedModel) },
                            onPickGemma = { pickerModelId = setup.selectedModel.id; gemmaPicker.launch(arrayOf("*/*")) },
                            onTest = setup::test,
                            onPauseDownload = setup::pauseDownload,
                            onDiscardDownload = { setup.discardDownload(setup.selectedModel) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OperatedRunWindow(state: com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State) {
    var nowMs by remember(state.startedAtMs) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.startedAtMs) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            nowMs = System.currentTimeMillis()
        }
    }
    Column(Modifier.fillMaxWidth().focusProperties { canFocus = false }
        .padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${state.recipeName} · ${state.appLabel}", modifier = Modifier.weight(1f))
            Text("${((nowMs - state.startedAtMs).coerceAtLeast(0L) / 1000)} sec")
        }
        val bitmap = state.bitmap
        if (bitmap == null) {
            Text("Waiting for picture…", Modifier.padding(vertical = 8.dp))
        } else {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Operated screen",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
            )
        }
        TextButton(onClick = { com.battlesbudz.jarvis.v2.display.OperatedRunWatch.requestStop() },
            enabled = !state.stopRequested) {
            Text(if (state.stopRequested) "Stopping…" else "Stop")
        }
    }
}
