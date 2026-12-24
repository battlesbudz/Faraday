package com.battlesbudz.jarvis.v2

import com.battlesbudz.jarvis.v2.conversation.ConversationPolicy
import com.battlesbudz.jarvis.v2.conversation.ConversationWork
import android.os.Bundle
import android.view.WindowManager
import android.Manifest
import android.content.pm.PackageManager
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.battlesbudz.jarvis.v2.ui.JarvisApp
import com.battlesbudz.jarvis.v2.presentation.ModelSetupOperations
import com.battlesbudz.jarvis.v2.presentation.ModelSetupSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val capsuleActivityVisible = MutableStateFlow(false)
    private val capsuleServiceAvailable = MutableStateFlow(false)

    private val runtime get() = JarvisRuntime.get(applicationContext)
    private val modelSetup by lazy {
        ModelSetupOperations(
            context = applicationContext,
            scope = lifecycleScope,
            store = runtime.modelStore,
            mainHandler = runtime.mainHandler,
            session = object : ModelSetupSession {
                override fun busy(): Boolean =
                    runtime.chatBusy.value || runtime.voiceSessionArmed ||
                        runtime.voiceSessionController.currentCallId() != null ||
                        runtime.voiceTurnJob?.isCompleted == false || ConversationWork.activeJobs.get() != 0

                override fun closeConversation(resetCharacters: Boolean) {
                    runtime.conversationEngine?.close()
                    runtime.conversationEngine = null
                    runtime.nativeConversationHasContext = false
                    if (resetCharacters) runtime.conversationCharacters = 0
                }

                override fun record(message: String) = runtime.diagnosticRecorder.recordImportant(message)
            },
        )
    }
    private var notificationPermissionAsked = false
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val voiceCallResumer by lazy {
        com.battlesbudz.jarvis.v2.voice.VoiceCallResumer(runtime.voiceSessionController)
    }
    private val activeVoiceOutput get() = runtime.activeVoiceOutput
    private data class PendingVoiceTurn(
        val start: Boolean,
        val report: (String) -> Unit,
        val onTranscript: (String, String, Boolean) -> Unit,
        val onFinished: (String) -> Unit
    )
    private var pendingVoiceTurn: PendingVoiceTurn? = null
    private val voicePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingVoiceTurn
        pendingVoiceTurn = null
        if (pending == null) return@registerForActivityResult
        if (granted) {
            runVoiceTurn(pending.start, pending.report, pending.onTranscript, pending.onFinished)
        } else {
            runtime.voiceSessionArmed = false
            com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.sessionAlive.value = false
            pending.report("Microphone permission is required for Voice Calls.")
            pending.onFinished("Voice Call could not start because microphone permission was denied.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Decision 2: battery whitelist default-on — ask once, by itself,
        // so background work is not killed; manual button stays in settings.
        if (savedInstanceState == null) BatteryWhitelist.maybePromptOnSetup(this)
        // Issue #19: every screen is laid out against window insets
        // (safeDrawingPadding / imePadding), which is only sound when the
        // window itself never resizes for the keyboard. Left implicit, some
        // devices resize the window AND deliver the IME inset, subtracting
        // the keyboard height twice and leaving a keyboard-sized empty gap
        // under the chat composer. Pin the insets model explicitly.
        enableEdgeToEdge()
        capsuleServiceAvailable.value = com.battlesbudz.jarvis.v2.actions.ScreenControlService.connectedInstance() != null
        val capsuleDictation = com.battlesbudz.jarvis.v2.voice.LocalChatDictation(applicationContext)
        com.battlesbudz.jarvis.v2.capsule.CapsuleOverlayController.start(applicationContext,
            com.battlesbudz.jarvis.v2.capsule.CapsuleOverlayPorts(
                journal = runtime.phoneTasks,
                busy = runtime.chatBusy,
                activityVisible = capsuleActivityVisible,
                serviceAvailable = capsuleServiceAvailable,
                operatedRun = com.battlesbudz.jarvis.v2.display.OperatedRunWatch.state,
                producers = runtime.capsuleProducers.snapshot,
                takeOver = runtime.capsuleProducers::takeOver,
                handBack = runtime::handBackCapsuleTakeover,
                cancelTakeover = runtime::cancelCapsuleTakeover,
                answer = runtime.capsuleProducers::answer,
                cancelQuestion = runtime.capsuleProducers::cancelQuestion,
                agentActivity = runtime.agentActivity,
                currentConversationId = { runtime.conversationHistory.current.value.id },
                sendCurrent = { text, attachment ->
                    runtime.sendToConversation(runtime.conversationHistory.current.value.id, text, attachment).also { error ->
                        if (error != null && attachment != null) com.battlesbudz.jarvis.v2.chat.ChatMediaStore.discard(applicationContext, attachment)
                    }
                },
                sendTargeted = runtime::sendToConversation,
                steer = runtime::acceptCapsuleSteer,
                taskAction = runtime::phoneTaskAction,
                cancelGroup = runtime::cancelPhoneTask,
                stopScreen = { com.battlesbudz.jarvis.v2.actions.ScreenControlService.sharedSession.requestStop() },
                stopOperated = com.battlesbudz.jarvis.v2.display.OperatedRunWatch::requestStop,
                handBackOperated = {
                    com.battlesbudz.jarvis.v2.display.OperatedRunWatch.state.value?.taskId?.let { taskId ->
                        com.battlesbudz.jarvis.v2.display.OperatedTaskControls.runner?.handBack(taskId)
                    }
                },
                captureScreenshot = {
                    com.battlesbudz.jarvis.v2.actions.ScreenControlService.captureScreenshot()?.let { bytes ->
                        runCatching { com.battlesbudz.jarvis.v2.chat.ChatMediaStore.prepareScreenshot(applicationContext, bytes) }.getOrNull()
                    }
                },
                thread = runtime.conversationHistory.current,
                recentThreads = runtime.conversationHistory::list,
                selectConversation = runtime.conversationHistory::select,
                newConversation = runtime.conversationHistory::newConversation,
                recordVoice = { onStatus ->
                    capsuleDictation.record(onStatus)
                },
                transcribeVoice = capsuleDictation::transcribe,
                finishVoice = capsuleDictation::finish,
                keptPage = runtime::keptBrowserPage,
                closeKeptPage = runtime::closeKeptBrowserPage,
            ))
        val interruptedSession = runtime.sessionPreferences.getBoolean("sending", false)
        if (!runtime.voiceSessionArmed) runtime.shortTermContext.restoreSummary(
            if (interruptedSession) null else {
                savedInstanceState?.getString(ConversationPolicy.SHORT_TERM_SUMMARY_KEY)
                    ?: runtime.sessionPreferences.getString(ConversationPolicy.SHORT_TERM_SUMMARY_KEY, null)
            }
        )
        if (interruptedSession) {
            // Do not reuse context captured while the native engine was being
            // torn down. The visible transcript remains recoverable.
            runtime.sessionPreferences.edit().remove(ConversationPolicy.SHORT_TERM_SUMMARY_KEY).apply()
        }
        // M2: refresh the saved-workflow settings projection and evaluate
        // past-due routine occurrences against current circumstances.
        runtime.refreshWorkflowSettings()
        runtime.evaluateMissedWorkflowRuns()
        // Incognito-only FLAG_SECURE: follow the current conversation. A
        // private conversation blocks screenshots and screen recordings;
        // switching to a normal conversation clears the flag again.
        lifecycleScope.launch {
            runtime.conversationHistory.current.collect { thread ->
                val flags = secureFlagsForPrivateChat(thread.isPrivate)
                if (flags != 0) window.addFlags(flags)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        setContent {
            JarvisApp(
                store = runtime.modelStore,
                conversationHistory = runtime.conversationHistory,
                chatBusy = runtime.chatBusy,
                agentActivity = runtime.agentActivity,
                phoneTasks = runtime.phoneTasks,
                phoneTaskError = runtime.phoneTaskError,
                onPhoneTaskAction = runtime::phoneTaskAction,
                onDiagnostic = runtime.diagnosticRecorder::record,
                // M1d explicit silent work (D21/T05).
                silentWork = runtime.silentWorkState,
                onSilentWork = runtime::setSilentWork,
                // M2 saved workflows (D36): settings lists them; chat stays the operating surface.
                workflowSettings = runtime.workflowSettings,
                onWorkflowSetEnabled = runtime::setWorkflowEnabled,
                // M3 guided MCP setup (D07): custom server URL from the settings dialog.
                onConnectMcpServer = runtime::connectMcpServer,
                onRecipeDoorChanged = { runtime.refreshRecipeDoor() },
                callState = runtime.voiceSessionController.state,
                onSendChat = runtime::sendChat,
                onSelectConversation = runtime::selectConversation,
                onDeleteConversation = runtime::deleteConversation,
                onNewPrivateConversation = runtime::newPrivateConversation,
                onSelectModel = modelSetup::select,
                onDeleteModel = modelSetup::delete,
                voicePlayback = runtime.voicePlayback,
                voiceModelStore = runtime.ttsModels,
                initialVoiceCalls = runtime.voiceCallStore.list(),
                onRunModelSmokeTest = { modelSetup.test(it) },
                onRunReliabilityCheck = modelSetup::runReliabilityCheck,
                onVoiceTurn = { start, report, onTranscript, onFinished ->
                    com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.paused.value = false
                    com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.report("Preparing microphone…")
                    runtime.audioRecoveryAttempts = 0
                    runtime.returnToWakeCuePending.set(false)
                    runtime.sessionReport = report
                    runVoiceTurn(start, report, onTranscript, onFinished)
                },
                onEndVoiceCall = { report -> endVoiceCall(report) },
                onResumeVoiceCall = { call, onComplete ->
                    lifecycleScope.launch {
                        val result = voiceCallResumer.resume(call) {
                            pendingVoiceTurn = null
                            activeVoiceOutput?.stopSpeaking()
                            val previousVoice = runtime.voiceTurnJob
                            val previousConversation = runtime.conversationJob
                            previousVoice?.cancel(kotlinx.coroutines.CancellationException("resuming_saved_voice_call"))
                            previousConversation?.cancel()
                            previousVoice?.join()
                            previousConversation?.join()
                        }
                        result.onSuccess {
                            runtime.conversationHistory.openCall(call)
                            runtime.voiceSessionController.linkConversation(runtime.conversationHistory.current.value.id)
                            startVoiceDiagnostics("Voice Call ${it.id} (resumed)")
                        }.onFailure {
                            runtime.diagnosticRecorder.record("Voice resume failed: ${it.stackTraceToString().take(4000)}")
                        }
                        onComplete(result.exceptionOrNull()?.let {
                            "Could not resume this call: ${it.message ?: "unknown error"}"
                        })
                    }
                },
                onDeleteVoiceCall = { callId -> runtime.voiceCallStore.delete(callId) },
                onRefreshVoiceCalls = { runtime.voiceCallStore.list() },
                onDownloadGemma = { spec, onProgress, onStatus, onFinished ->
                    modelSetup.download(spec, onProgress, onStatus, onFinished)
                },
                onCancelModelDownload = modelSetup::pauseDownload,
                onDiscardModelDownload = modelSetup::discardDownload,
                onImportModel = modelSetup::importModel,
                onCopyDiagnostics = { _ -> copyDiagnostics() },
                onSaveDiagnostics = { onResult -> saveDiagnostics(onResult) },
            )
        }
    }

    /**
     * Step 5: the camera permission prompt launched from the call screen's
     * video toggle ([com.battlesbudz.jarvis.v2.voice.CameraPermission.request])
     * lands here. A grant completes the pending enable — the runtime's
     * toggle collector starts the current call's capture; a denial leaves
     * the toggle off and the call audio-only, exactly like the previous
     * degrade. The pending flag is consumed either way.
     */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != com.battlesbudz.jarvis.v2.voice.CameraPermission.REQUEST_CODE) return
        val pending = com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnablePending
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnablePending = false
        if (pending && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnabled.value = true
        }
    }

    /** Streaming ASR -> speculative Gemma -> final validation -> tools and speech. */
    private fun runVoiceTurn(
        start: Boolean,
        report: (String) -> Unit,
        onTranscript: (String, String, Boolean) -> Unit,
        onFinished: (String) -> Unit
    ) {
        if (runtime.chatBusy.value || ConversationWork.activeJobs.get() != 0) {
            onFinished("Voice Call could not start: wait for the text response to finish.")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingVoiceTurn = PendingVoiceTurn(start, report, onTranscript, onFinished)
            voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!start || runtime.voiceTurnJob?.isActive == true) {
            val message = "Voice Call turn failed: the previous turn is still finishing."
            report(message)
            onFinished(message)
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 && !notificationPermissionAsked &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionAsked = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        runtime.attachUi(report, onTranscript, onFinished)
        runtime.arm()
        try {
            startForegroundService(android.content.Intent(this, com.battlesbudz.jarvis.v2.voice.VoiceCallService::class.java))
        } catch (error: Exception) {
            runtime.endVoiceCall(report)
            onFinished("Voice Call turn failed: background audio could not start: ${error.message}")
        }
    }

    private fun endVoiceCall(report: (String) -> Unit) {
        pendingVoiceTurn = null
        runtime.endVoiceCall(report)
    }

    private fun startVoiceDiagnostics(label: String) = runtime.startVoiceDiagnostics(label)

    private fun copyDiagnostics() {
        // The recorder section is the OPEN conversation's latest call — its
        // live call, or the snapshot retained when that call's session ended —
        // never whichever call happened most recently in another conversation.
        // A conversation with no recorded call gets the plain no-call line.
        // Comparison archives and full chat histories do not belong in a call failure report.
// Video-call step 2 persists its proof counters separately (the video
        // service owns them and this recorder cannot be shared safely), so
        // they are appended when a video service has ever written them.
        val serverVision = getSharedPreferences(
            com.battlesbudz.jarvis.v2.voice.ServerVisionDiagnostics.PREFS_NAME, MODE_PRIVATE)
            .getString(com.battlesbudz.jarvis.v2.voice.ServerVisionDiagnostics.KEY_LATEST_TEXT, null)
        // The microphone handoff block describes the live call only, so it
        // rides along only when the exported call is the live one.
        // The sandbox block (Phase 1 scope §12) rides along: install state,
        // run bookkeeping and the engine probe answer most sandbox reports.
        // The code block (code-and-export scope Unit 6) closes the paste:
        // project fingerprints and the round/fix/export counters.
        val conversationId = runtime.conversationHistory.current.value.id
        val recorder = runtime.diagnosticRecorder
        val handoff = if (recorder.isLiveCallFor(conversationId)) {
            "\n\n${com.battlesbudz.jarvis.v2.voice.MicrophoneHandoff.diagnostics()}"
        } else ""
        val diagnostics = "Jarvis OS V2 — Voice Call diagnostics for conversation $conversationId\n\n${recorder.exportForConversation(conversationId)}$handoff\n\n${com.battlesbudz.jarvis.v2.privilege.PrivilegeSupervisor.diagnosticsText(this)}\n\n${com.battlesbudz.jarvis.v2.sandbox.SandboxDiagnostics.snapshot(this)}\n\n${com.battlesbudz.jarvis.v2.code.CodeDiagnostics.snapshot(this)}" + (serverVision?.let { "\n\n$it" } ?: "")
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val safeDiagnostics = com.battlesbudz.jarvis.v2.diagnostics.TraceExport.traceExport(
            diagnostics, System.currentTimeMillis())
        clipboard.setPrimaryClip(ClipData.newPlainText("Faraday diagnostics", safeDiagnostics))
    }

    private fun saveDiagnostics(onResult: (String) -> Unit) {
        // Same content as Copy diagnostics, as a structured JSON file — written
        // to the phone's Downloads folder, not a share chooser (the chooser
        // never saved anything; Battles's device report on build 1666). The
        // diagnostics section shows the outcome line until the next action.
        val payload = com.battlesbudz.jarvis.v2.diagnostics.DiagnosticsDownloadsSave.payload(
            runtime.diagnosticRecorder,
            com.battlesbudz.jarvis.v2.voice.MicrophoneHandoff.diagnostics(),
            System.currentTimeMillis(),
            com.battlesbudz.jarvis.v2.privilege.PrivilegeSupervisor.diagnosticsText(this),
            com.battlesbudz.jarvis.v2.sandbox.SandboxDiagnostics.snapshot(this),
            com.battlesbudz.jarvis.v2.code.CodeDiagnostics.snapshot(this),
            getSharedPreferences(com.battlesbudz.jarvis.v2.voice.ServerVisionDiagnostics.PREFS_NAME, MODE_PRIVATE)
                .getString(com.battlesbudz.jarvis.v2.voice.ServerVisionDiagnostics.KEY_LATEST_TEXT, null))
        val buildNumber = runCatching {
            packageManager.getPackageInfo(packageName, 0).longVersionCode.toString()
        }.getOrDefault("unknown")
        val destination = com.battlesbudz.jarvis.v2.diagnostics.DiagnosticsDownloadsSave.downloads(this)
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                com.battlesbudz.jarvis.v2.diagnostics.DiagnosticsDownloadsSave.save(
                    destination, buildNumber, payload, System.currentTimeMillis())
            }
            onResult(com.battlesbudz.jarvis.v2.diagnostics.DiagnosticsDownloadsSave.message(outcome))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(ConversationPolicy.SHORT_TERM_SUMMARY_KEY, runtime.shortTermContext.summaryForDiagnostics())
        runtime.sessionPreferences.edit()
            .putString(ConversationPolicy.SHORT_TERM_SUMMARY_KEY, runtime.shortTermContext.summaryForDiagnostics())
            .apply()
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        capsuleActivityVisible.value = true
        capsuleServiceAvailable.value = com.battlesbudz.jarvis.v2.actions.ScreenControlService.connectedInstance() != null
        com.battlesbudz.jarvis.v2.capsule.CapsuleOverlayController.refresh()
        runtime.privilegeSupervisor.onForeground()
        runtime.activityVisible = true
        runtime.resumePhoneTasksAfterUnlock()
    }
    override fun onPause() {
        runtime.activityVisible = false
        capsuleActivityVisible.value = false
        com.battlesbudz.jarvis.v2.capsule.CapsuleOverlayController.refresh()
        super.onPause()
    }
    override fun onDestroy() {
        com.battlesbudz.jarvis.v2.capsule.CapsuleOverlayController.stop()
        runtime.detachUi()
        // Voice jobs and models belong to the service runtime, including during Activity recreation.
        super.onDestroy()
    }
}

/**
 * Incognito-only FLAG_SECURE: private conversations block screenshots and
 * screen recordings; normal conversations stay screenshottable.
 */
internal fun secureFlagsForPrivateChat(isPrivate: Boolean): Int =
    if (isPrivate) WindowManager.LayoutParams.FLAG_SECURE else 0
