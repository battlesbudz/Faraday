package com.battlesbudz.jarvis.v2

import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.actions.AndroidMobileActionExecutor
import com.battlesbudz.jarvis.v2.actions.ToolTaskLedger
import com.battlesbudz.jarvis.v2.ai.CodeModeEngine
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngine
import com.battlesbudz.jarvis.v2.ai.LiteRtLmEngineFactory
import com.battlesbudz.jarvis.v2.ai.LocalModelEngine
import com.battlesbudz.jarvis.v2.ai.LocalModelSpec
import com.battlesbudz.jarvis.v2.ai.ModelCatalog
import com.battlesbudz.jarvis.v2.ai.createResidentEngine
import com.battlesbudz.jarvis.v2.ai.ModelStore
import com.battlesbudz.jarvis.v2.ai.ReferenceGroundingClient
import com.battlesbudz.jarvis.v2.chat.ShortTermConversationContext
import com.battlesbudz.jarvis.v2.code.CodeEngineAccess
import com.battlesbudz.jarvis.v2.code.CodeProjectStore
import com.battlesbudz.jarvis.v2.code.CodeStatsStore
import com.battlesbudz.jarvis.v2.conversation.ConversationActions
import com.battlesbudz.jarvis.v2.conversation.ConversationCallbacks
import com.battlesbudz.jarvis.v2.conversation.ConversationContextPreparation
import com.battlesbudz.jarvis.v2.conversation.ConversationPrompt
import com.battlesbudz.jarvis.v2.ui.description
import com.battlesbudz.jarvis.v2.conversation.ConversationCoordinator
import com.battlesbudz.jarvis.v2.conversation.ConversationDiagnostics
import com.battlesbudz.jarvis.v2.conversation.ConversationGeneration
import com.battlesbudz.jarvis.v2.conversation.ConversationInvocation
import com.battlesbudz.jarvis.v2.conversation.ConversationMemoryAccess
import com.battlesbudz.jarvis.v2.conversation.ConversationModelSession
import com.battlesbudz.jarvis.v2.conversation.ConversationPolicy
import com.battlesbudz.jarvis.v2.conversation.ConversationRecovery
import com.battlesbudz.jarvis.v2.conversation.ConversationReferences
import com.battlesbudz.jarvis.v2.conversation.ConversationRouting
import com.battlesbudz.jarvis.v2.conversation.ConversationSessionState
import com.battlesbudz.jarvis.v2.conversation.openConversationAttachment
import com.battlesbudz.jarvis.v2.conversation.ConversationWork
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkCapture
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkInput
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarks
import com.battlesbudz.jarvis.v2.diagnostics.ReplyCaptureBenchmark
import com.battlesbudz.jarvis.v2.memory.AndroidMemoryOs
import com.battlesbudz.jarvis.v2.memory.AutoMemorySource
import com.battlesbudz.jarvis.v2.memory.CandidateInput
import com.battlesbudz.jarvis.v2.memory.ConversationMemory
import com.battlesbudz.jarvis.v2.memory.HeuristicMemoryEvaluator
import com.battlesbudz.jarvis.v2.memory.NoCancel
import com.battlesbudz.jarvis.v2.memory.ConversationMemorySource
import com.battlesbudz.jarvis.v2.memory.MemoryTurnContext
import com.battlesbudz.jarvis.v2.presentation.AgentActivityMonitor
import com.battlesbudz.jarvis.v2.runtime.AcceptedActionConversation
import com.battlesbudz.jarvis.v2.runtime.AcceptedVoiceActionCoordinator
import com.battlesbudz.jarvis.v2.runtime.AcceptedVoiceInvocation
import com.battlesbudz.jarvis.v2.runtime.PhoneTaskCoordinator
import com.battlesbudz.jarvis.v2.runtime.RuntimeMemoryCoordinator
import com.battlesbudz.jarvis.v2.runtime.RuntimeVoiceResources
import com.battlesbudz.jarvis.v2.runtime.WorkflowCoordinator
import com.battlesbudz.jarvis.v2.runtime.turn.AcceptedVoiceFollowupStage
import com.battlesbudz.jarvis.v2.runtime.turn.OrdinaryVoiceReplyStage
import com.battlesbudz.jarvis.v2.runtime.turn.TypedVoiceInputStage
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceCallAccess
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceCallEvents
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceCallState
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceConversationAccess
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceConversationDispatch
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceDialogueContext
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceMemoryAccess
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceMemoryDeliveryOwner
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceTurnFinalizer
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceTurnModelLease
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceTurnObservation
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceTurnPreparation
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceTurnRecognition
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceTurnRequest
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceTurnRunner
import com.battlesbudz.jarvis.v2.runtime.turn.VoiceTypedInputOwnership
import com.battlesbudz.jarvis.v2.vision.VisionServerSettings
import com.battlesbudz.jarvis.v2.sandbox.SandboxStore
import com.battlesbudz.jarvis.v2.voice.AudioTurnCapture
import com.battlesbudz.jarvis.v2.voice.PiperVoiceOutput
import com.battlesbudz.jarvis.v2.voice.SharedPreferencesVoiceCallStore
import com.battlesbudz.jarvis.v2.voice.VoiceSessionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Application-context runtime. The foreground service owns voice execution; UI only observes. */
internal class JarvisRuntime private constructor(context: android.content.Context) : android.content.ContextWrapper(context),
    com.battlesbudz.jarvis.v2.actions.ReminderScheduling {
    internal val capsuleProducers = com.battlesbudz.jarvis.v2.capsule.CapsuleProducers()

    /** Explicit browser keep seam for the browser runtime/tool owner. */
    internal fun keepCurrentBrowserPage(conversationId: String, runKey: String?, goal: String,
                                        page: com.battlesbudz.jarvis.v2.actions.BrowserPage,
                                        preview: android.graphics.Bitmap?): Boolean {
        capsuleProducers.keptPage { browserRuntime.closePage() }
        val host = com.battlesbudz.jarvis.v2.actions.BrowserNavigationPolicy.hostOf(page.url) ?: return false
        capsuleProducers.keepPage(conversationId, runKey, goal, host, page.url, page.title, preview)
        return true
    }
    internal fun keptBrowserPage(): com.battlesbudz.jarvis.v2.capsule.KeptPageState? {
        capsuleProducers.keptPage { browserRuntime.closePage() } ?: return null
        browserRuntime.captureKeptPreview()?.let(capsuleProducers::updateKeptPreview)
        return capsuleProducers.keptPage { browserRuntime.closePage() }
    }
    internal fun closeKeptBrowserPage(): Boolean =
        capsuleProducers.closeKept(com.battlesbudz.jarvis.v2.capsule.KeptPageClose.User) { browserRuntime.closePage() }
    internal fun handBackCapsuleTakeover(id: String): Boolean {
        val wait = capsuleProducers.snapshot.value.takeovers.firstOrNull { it.id == id } ?: return false
        if (wait.runKey.startsWith("browser:") && !browserRuntime.reconcileAfterTakeover()) return false
        return capsuleProducers.handBack(id)
    }
    internal fun cancelCapsuleTakeover(id: String): Boolean {
        val wait = capsuleProducers.snapshot.value.takeovers.firstOrNull { it.id == id } ?: return false
        val cancelled = capsuleProducers.cancelTakeover(id)
        if (cancelled && wait.runKey.startsWith("browser:")) browserRuntime.closePage()
        return cancelled
    }
    internal val mainHandler = Handler(Looper.getMainLooper())
    internal val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private data class HeldOperatedRecipe(
        val session: com.battlesbudz.jarvis.v2.recipes.AndroidRecipeSession,
        val taskId: String,
        val runner: com.battlesbudz.jarvis.v2.display.OperatedTaskControls.Runner,
        val previousRunner: com.battlesbudz.jarvis.v2.display.OperatedTaskControls.Runner?,
        val framePump: Job,
    )
    private val operatedKeepAliveLock = Any()
    @Volatile private var heldOperatedRecipe: HeldOperatedRecipe? = null

    internal fun prepareForOperatedTaskStart() {
        closeHeldOperatedRecipe(reason = "replaced")
    }

    private fun closeHeldOperatedRecipe(expected: HeldOperatedRecipe? = null, reason: String) {
        val held = synchronized(operatedKeepAliveLock) {
            val current = heldOperatedRecipe ?: return
            if (expected != null && current !== expected) return
            heldOperatedRecipe = null
            current
        }
        held.framePump.cancel()
        runCatching { held.session.close() }.onFailure { failure ->
            diagnosticRecorder.recordImportant("OperatedTask session_close_failed error=${failure.javaClass.simpleName}:${failure.message ?: "none"}")
        }
        try {
            com.battlesbudz.jarvis.v2.display.OperatedTaskService.end(applicationContext, held.taskId)
        } catch (failure: Exception) {
            diagnosticRecorder.recordImportant("OperatedTask service_end_failed error=${failure.javaClass.simpleName}:${failure.message ?: "none"}")
        }
        if (com.battlesbudz.jarvis.v2.display.OperatedTaskControls.runner === held.runner)
            com.battlesbudz.jarvis.v2.display.OperatedTaskControls.runner = held.previousRunner
        com.battlesbudz.jarvis.v2.display.OperatedRunWatch.clear()
        diagnosticRecorder.recordImportant("Piece1 keepalive_${reason} displayId=${held.session.operatedDisplayId ?: -1} package=${held.session.lastLaunchPackage ?: "unknown"}")
    }
    internal val privilegeSupervisor = com.battlesbudz.jarvis.v2.privilege.PrivilegeSupervisor.get(applicationContext)
    private val voiceCallState = VoiceCallState()
    private val voiceMemoryDelivery = VoiceMemoryDeliveryOwner()
    private val acceptedActionCoordinator by lazy {
        AcceptedVoiceActionCoordinator(
            scope = runtimeScope,
            acquireModelLease = { modelStore.tryBeginModelOperation() },
            releaseModelLease = { modelStore.endModelOperation() },
            controllerProvider = { voiceSessionController },
            callStoreProvider = { voiceCallStore },
            benchmarkStoreProvider = { pipelineBenchmarkStore },
            newBenchmark = { id, channel -> newPipelineBenchmark(id, channel) },
            finishBenchmarkResources = { finishPipelineResources(it) },
            bindPromptRecorder = { task ->
                val accepted = task.value
                conversationEngine?.onPromptSubmitted = { submitted, audioSize ->
                    diagnosticRecorder.recordInferencePrompt(
                        "acceptedTask=${task.id} replyId=${accepted.replyId} utteranceId=${accepted.utteranceId} " +
                            "callId=${accepted.callId} audioBytes=$audioSize\nsource=${accepted.prompt}\nsubmitted=$submitted")
                }
            },
            recordDiagnostic = { diagnosticRecorder.recordImportant(it) },
            conversation = AcceptedActionConversation { accepted, benchmark, callbacks ->
                runConversationInternal(
                    prompt = accepted.prompt, history = accepted.history, imageUri = null,
                    onToken = {}, onComplete = callbacks.onComplete,
                    onActionResult = callbacks.onActionResult,
                    onLiveInference = callbacks.onLiveInference,
                    onPhonePlanFinished = callbacks.onPhonePlanFinished,
                    frozenActionPlan = accepted.plan, frozenVoiceFinal = true,
                    benchmarkCapture = benchmark)
            })
    }
    private val acceptedVoiceActions get() = acceptedActionCoordinator.queue
    private var activeContinuousActionSession: com.battlesbudz.jarvis.v2.voice.ContinuousActionSession<AcceptedVoiceInvocation>?
        get() = voiceCallState.acceptedSession
        set(value) { voiceCallState.acceptedSession = value }
    internal lateinit var modelStore: ModelStore
    internal var conversationEngine: LiteRtLmEngine? = null

    /** The code projects' store (code-and-export Unit 1), rooted in the sandbox workspace. */
    internal val codeProjectStore: CodeProjectStore by lazy {
        CodeProjectStore(SandboxStore(applicationContext).workspaceDir)
    }

    /** The code-mode counters the Copy Diagnostics block reads (Unit 6). */
    internal val codeStatsStore: CodeStatsStore by lazy {
        CodeStatsStore(SandboxStore(applicationContext).workspaceDir)
    }

    /** The Code screen's borrow of the shared engine; see [withCodeModeEngine]. */
    internal val codeEngineAccess: CodeEngineAccess = object : CodeEngineAccess {
        override suspend fun <T> withEngine(
            block: suspend (engine: CodeModeEngine, contextTokens: Int?) -> T
        ): T? = withCodeModeEngine(block)
    }

    /**
     * Borrows the one shared model engine for a single code-mode
     * operation (code-and-export Unit 6), under the same
     * model-operation lease chat replies, voice turns, and the tool
     * reliability check already respect — so a code round can never
     * interleave with a chat reply or a call. The resident engine is
     * used as-is; when none is resident, one is created for the
     * selected model under the same canonical resident profile a
     * plain conversation turn creates it with (the voice
     * configuration: audio wired in for audio models, no vision
     * without an image turn) and becomes the resident engine, with
     * the context accounting cleared the way
     * `ConversationModelSession` clears it on creation. Returns
     * null when the lease is held, the selected model is not usable,
     * or engine creation fails; the lease is released on every path.
     *
     * Sharing is safe in the other direction too: the engine's own
     * reset discipline exits code mode before any ordinary
     * generation, so chat can never generate into a code
     * conversation a code round left behind.
     */
    internal suspend fun <T> withCodeModeEngine(
        block: suspend (engine: CodeModeEngine, contextTokens: Int?) -> T
    ): T? {
        if (!modelStore.tryBeginModelOperation()) return null
        try {
            // The conversation layer's quarantine guard, mirrored: a
            // quarantined engine is never reused until restart.
            if (conversationEngine?.isNativeQuarantined == true) return null
            val engine = conversationEngine ?: run {
                val spec = modelStore.selectedModel()
                if (!modelStore.isUsable(spec)) return null
                val created = withContext(Dispatchers.IO) {
                    runCatching {
                        createResidentEngine(
                            spec,
                            modelStore.fileFor(spec).path,
                            modelStore.engineCacheRoot().path,
                        )
                    }.getOrNull()
                } ?: return null
                conversationEngine = created
                nativeConversationHasContext = false
                conversationCharacters = 0
                created
            }
            return block(engine, ModelCatalog.resolve(engine.modelId).contextTokens)
        } finally {
            modelStore.endModelOperation()
        }
    }

    internal var conversationJob: Job? = null
    private data class QueuedChatTurn(val threadId: String, val text: String,
        val attachment: com.battlesbudz.jarvis.v2.chat.ChatAttachment?, val userMessageId: String,
        val replyId: String = java.util.UUID.randomUUID().toString())
    private val chatTurnLock = Any()
    private val targetedTurns = com.battlesbudz.jarvis.v2.capsule.ConversationTurnQueue<QueuedChatTurn>()
    @Volatile private var activeChatThreadId: String? = null
    private var waitingForRuntimeIdle = false
    internal var conversationCharacters = 0
    // The full transcript and rolling summary live in the app. This flag only
    // describes whether the current native Conversation has received that
    // app-managed context capsule.
    internal var nativeConversationHasContext = false
    /** Editable harness files with the shipped v1 assets as the bundled fallback. */
    internal val harnessStore: com.battlesbudz.jarvis.v2.harness.HarnessStore by lazy {
        com.battlesbudz.jarvis.v2.harness.HarnessStore(
            java.io.File(applicationContext.filesDir, "harness"),
            bundled = { name ->
                runCatching {
                    applicationContext.assets.open("harness/v1/$name")
                        .bufferedReader().use { it.readText() }
                }.getOrNull()
            })
    }
    /** Structured replay records, retained by the Phase 1 store's rolling policy. */
    internal val replayTaskStore: com.battlesbudz.jarvis.v2.harness.ReplayTaskStore by lazy {
        com.battlesbudz.jarvis.v2.harness.ReplayTaskStore(
            java.io.File(applicationContext.filesDir, "replay-tasks"))
    }
    internal val shortTermContext = ShortTermConversationContext(
        policyProvider = { harnessStore.current().historyPolicy })
    private val agentActivityMonitor = AgentActivityMonitor()
    internal val agentActivity = agentActivityMonitor.state
    private fun showAgentFailure(conversationId: String) {
        val lease = agentActivityMonitor.beginFailure(conversationId)
        runtimeScope.launch {
            try { kotlinx.coroutines.delay(5_000) } finally { lease.close() }
        }
    }
    internal val referenceGrounding = ReferenceGroundingClient(
        isPrivate = { conversationHistory.isCurrentPrivate() },
        onReadStarted = { publicActivity ->
            val lease = agentActivityMonitor.beginTurnReferences(conversationHistory.current.value.id, publicActivity)
            val finish: () -> Unit = { lease.close() }
            finish
        },
        pdfText = { bytes -> com.battlesbudz.jarvis.v2.ai.ReferencePdfText.read(applicationContext, bytes) },
    )
    internal val factualityVerifier = com.battlesbudz.jarvis.v2.ai.FactualityVerifier()
    internal val turnOrchestrator = com.battlesbudz.jarvis.v2.ai.TurnOrchestrator(referenceGrounding)
    internal val promptBuilder = com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder(
        shortTermContext, harness = { harnessStore.current() })
    private val conversationMemory by lazy {
        ConversationMemory(AndroidMemoryOs.get(applicationContext), AndroidMemoryOs.sources(applicationContext))
    }
    private val memoryCoordinator by lazy {
        RuntimeMemoryCoordinator(
            memory = { conversationMemory },
            currentConversationId = { conversationHistory.current.value.id },
            persistHistoryCutoff = { conversationHistory.markMemoryContextCutoff(durable = true) },
            clearSummary = {
                shortTermContext.clear()
                sessionPreferences.edit().remove(ConversationPolicy.SHORT_TERM_SUMMARY_KEY).commit()
            },
            readStateToken = { sessionPreferences.getString("approved_memory_context_token", null) },
            persistStateToken = { token ->
                val edit = sessionPreferences.edit()
                if (token == null) edit.remove("approved_memory_context_token")
                else edit.putString("approved_memory_context_token", token)
                edit.commit()
            },
            recordDiagnostic = { diagnosticRecorder.recordImportant(it) })
    }
    internal val memoryDeliveryFence get() = memoryCoordinator.deliveryFence
    internal var nativeMemoryStateToken: String?
        get() = memoryCoordinator.stateToken
        set(value) { memoryCoordinator.stateToken = value }
    internal val actionIntentRouter = com.battlesbudz.jarvis.v2.actions.ActionIntentRouter()
    internal val frontDoorClassifier = com.battlesbudz.jarvis.v2.conversation.FrontDoorClassifier(
        serviceProvider = { runCatching { com.battlesbudz.jarvis.v2.memory.AndroidMemoryEmbeddings.embeddingService(applicationContext) }.getOrNull() },
        assetOpener = { applicationContext.assets.open("frontdoor/head_v1.json") })
    /** Decision 19: bounded sub-agent registry (spawn seam, intent gate, interjections, usage meter).
     * The spawn_agent recipe step queues agents here after class-C approval; no model runner starts them yet. Events carry ids/counts only. */
    internal val subAgents = com.battlesbudz.jarvis.v2.agents.SubAgentRegistry(
        onEvent = { diagnosticRecorder.recordImportant(it) })
    /**
     * M1d explicit silent work (D21/T05). [com.battlesbudz.jarvis.v2.voice.ContinuousActionSession]
     * classifies final captures through this controller: ordinary speech is ignored while silent,
     * the wake phrase reopens conversation, and a required question may temporarily open an
     * answer window. Tasks continue unaffected in every case.
     */
    internal val silentWork = com.battlesbudz.jarvis.v2.voice.SilentWorkController()

    /** Puts Jarvis into (or out of) explicit silent work. Returns true when the mode changed. */
    fun setSilentWork(enabled: Boolean): Boolean {
        val changed = if (enabled) silentWork.enterSilentWork() else silentWork.exitSilentWork()
        if (changed) {
            silentWorkState.value = silentWork.isSilent
            diagnosticRecorder.recordImportant("Silent work ${if (enabled) "entered" else "exited"} by user request.")
        }
        return changed
    }

    /** Observable silent-work posture for the UI toggle. */
    val silentWorkState = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Shared durable store for the phone-task journal and the workflow ledger. */
    private val durableTaskRecovery = com.battlesbudz.jarvis.v2.runtime.DurableTaskRecovery()
    internal val taskRecoveryReady get() = durableTaskRecovery.ready
    private val phoneActionStore by lazy {
        com.battlesbudz.jarvis.v2.actions.FileToolTaskStore(java.io.File(noBackupFilesDir, "phone-action-attempts.json"))
    }
    /**
     * M4: the shared browser runtime path — session owner, WebView bridge,
     * and the browse dispatch decorator. The model-visible browse tools open
     * exactly when this runtime is installed in the production executor
     * factories below (see [com.battlesbudz.jarvis.v2.actions.MobileToolCatalog.BrowserRuntimeGate]).
     */
    private val browserRuntime by lazy {
        com.battlesbudz.jarvis.v2.actions.BrowserRuntime(
            this, diagnosticRecorder::recordImportant,
            onKeepPage = { page, preview ->
                val thread = conversationHistory.current.value
                val goal = thread.messages.lastOrNull { it.role == "You" }?.text.orEmpty().ifBlank { page.title.ifBlank { "Kept browser page" } }
                keepCurrentBrowserPage(thread.id, null, goal, page, preview)
            },
            onUserTakeover = { page ->
                val thread = conversationHistory.current.value
                val goal = thread.messages.lastOrNull { it.role == "You" }?.text.orEmpty().ifBlank { "Use the internal browser" }
                val evidence = listOf(page?.title.orEmpty(), page?.textExcerpt.orEmpty()).joinToString(" ")
                val reason = when {
                    Regex("captcha|robot check|verify you are human", RegexOption.IGNORE_CASE).containsMatchIn(evidence) ->
                        com.battlesbudz.jarvis.v2.capsule.TakeoverReason.Captcha
                    page?.hasLoginForm() == true -> com.battlesbudz.jarvis.v2.capsule.TakeoverReason.Login
                    else -> com.battlesbudz.jarvis.v2.capsule.TakeoverReason.Physical
                }
                runtimeScope.launch {
                    capsuleProducers.parkTakeover("browser:${page?.let { com.battlesbudz.jarvis.v2.actions.BrowserNavigationPolicy.hostOf(it.url) } ?: "session"}",
                        thread.id, reason, goal)
                }
            },
            isHandedOver = { capsuleProducers.snapshot.value.takeovers.any { it.runKey.startsWith("browser:") } })
    }
    private val phoneTaskCoordinator by lazy {
        PhoneTaskCoordinator(
            scope = runtimeScope,
            appContext = this,
            ledgerFactory = {
                com.battlesbudz.jarvis.v2.actions.ToolTaskLedger(phoneActionStore)
            },
            isDeviceLocked = { getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true },
            createExecutor = {
                browserRuntime.decorate(AndroidMobileActionExecutor(this, canLaunchDirectly = { activityVisible },
                    onDiagnostic = diagnosticRecorder::recordImportant,
                    sandboxRun = ::runSandboxToolCommand, recipeRun = ::runRecipeToolCommand))
            },
            conversationExists = { id -> conversationHistory.list().any { it.id == id } },
            projectReply = { conversationId, replyId, text, receipts ->
                conversationHistory.updateReply(conversationId, replyId, text, true, receipts)
            },
            silentWork = silentWork,
            recordDiagnostic = diagnosticRecorder::recordImportant,
            browserSession = browserRuntime.session,
            isPrivate = { conversationHistory.isCurrentPrivate() })
    }
    internal val phoneTasks get() = phoneTaskCoordinator.tasks

    internal val phoneTaskError get() = phoneTaskCoordinator.error
    internal fun admitPhoneTask(plan: ActionTurnPlan.Ready, conversationId: String): String? {
        val privilege = privilegeSupervisor.refreshForOperation()
        if (!privilege.present) return com.battlesbudz.jarvis.v2.actions.ActionControlPolicy.privilegeLossMessage()
        return phoneTaskCoordinator.admitPhoneTask(plan, conversationId)
    }
    internal fun refreshPhoneTasks() = phoneTaskCoordinator.refreshPhoneTasks()
    internal fun cancelPhoneTask(groupId: String) {
        phoneTasks.value?.groups?.firstOrNull { it.id == groupId }?.let { capsuleProducers.cancelSteers(it.conversationId, groupId) }
        phoneTaskCoordinator.cancelPhoneTask(groupId)
    }
    internal fun executePhoneAction(
        request: com.battlesbudz.jarvis.v2.actions.ActionRequest,
        executor: com.battlesbudz.jarvis.v2.actions.MobileActionExecutor,
        groupId: String? = null,
        stepIndex: Int = 0
    ): com.battlesbudz.jarvis.v2.actions.ExecutionResult {
        val privilege = privilegeSupervisor.refreshForOperation()
        if (!privilege.present) return com.battlesbudz.jarvis.v2.actions.ExecutionResult(
            false, com.battlesbudz.jarvis.v2.actions.ActionControlPolicy.privilegeLossMessage())
        return phoneTaskCoordinator.executePhoneAction(request, executor, groupId, stepIndex)
    }
    internal fun resumePhoneTasksAfterUnlock() = phoneTaskCoordinator.resumePhoneTasksAfterUnlock()
    internal fun phoneTaskAction(id: String, generation: Long, command: String) =
        phoneTaskCoordinator.phoneTaskAction(id, generation, command)
    internal fun enableScreenControlServiceThroughHelper(): Boolean =
        privilegeSupervisor.enableAccessibilityService()
    /**
     * M1d: a model-proposed screen mutation never auto-dispatches (D23). Park
     * it in the ledger awaiting the user's explicit approval.
     */
    internal fun parkScreenTaskForApproval(request: com.battlesbudz.jarvis.v2.actions.ActionRequest):
        com.battlesbudz.jarvis.v2.actions.ExecutionResult =
        phoneTaskCoordinator.parkScreenTaskForApproval(request, conversationHistory.current.value.id)
    /**
     * M4: a model-proposed browse_submit never auto-dispatches (D11). Park
     * it in the ledger awaiting the user's explicit approval.
     */
    internal fun parkBrowseSubmitForApproval(request: com.battlesbudz.jarvis.v2.actions.ActionRequest,
        conversationId: String): com.battlesbudz.jarvis.v2.actions.ExecutionResult =
        phoneTaskCoordinator.parkBrowseSubmitForApproval(request, conversationId)
    /**
     * Sandbox Phase 2: a model-proposed run_in_sandbox command never
     * auto-dispatches. Park it in the ledger awaiting the user's explicit
     * approval of the exact command text.
     */
    internal fun parkSandboxRunForApproval(request: com.battlesbudz.jarvis.v2.actions.ActionRequest,
        conversationId: String): com.battlesbudz.jarvis.v2.actions.ExecutionResult =
        phoneTaskCoordinator.parkSandboxRunForApproval(request, conversationId)

    /** Runs a formed operated task and parks send authority in the shared chat journal. */
    private suspend fun runOperatedTask(
        request: com.battlesbudz.jarvis.v2.actions.OperatedTaskRequest,
        conversationId: String
    ): com.battlesbudz.jarvis.v2.actions.OperatedTaskOutcome {
        val display = com.battlesbudz.jarvis.v2.display.HelperOperatedDisplay()
        val approvalStore = com.battlesbudz.jarvis.v2.actions.ActionApprovalStore(phoneActionStore)
        var approvalAttempt: com.battlesbudz.jarvis.v2.actions.ToolTaskAttempt? = null
        lateinit var runner: com.battlesbudz.jarvis.v2.display.OperatedTaskRunner
        runner = com.battlesbudz.jarvis.v2.display.OperatedTaskRunner(
            context = applicationContext,
            display = display,
            observations = com.battlesbudz.jarvis.v2.actions.OperatedObservationReader(
                com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService::observeCurrent),
            liveNodes = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService::observeLiveNodes,
            injector = com.battlesbudz.jarvis.v2.actions.HelperOperatedInputInjector {
                val binder = com.battlesbudz.jarvis.v2.privilege.PrivilegeHandoffState.helper.get()
                    ?.takeIf { it.isBinderAlive } ?: return@HelperOperatedInputInjector null
                com.battlesbudz.jarvis.v2.privilege.IPrivilegeHelper.Stub.asInterface(binder)
            },
            launcher = com.battlesbudz.jarvis.v2.display.AndroidOperatedAppLauncher(applicationContext),
            approvals = com.battlesbudz.jarvis.v2.display.SendApprovalGate { taskId, action ->
                val ledger = com.battlesbudz.jarvis.v2.actions.ToolTaskLedger(phoneActionStore)
                val attempt = ledger.createOperatedApproval(action, conversationId)
                approvalAttempt = attempt
                try {
                    val approval = approvalStore.request(attempt.groupId ?: attempt.id, attempt.stepId, "native", action,
                        com.battlesbudz.jarvis.v2.actions.MobileToolCatalog.VERSION)
                    phoneActionStore.updateJournal { journal ->
                        val waiting = attempt.copy(approvalId = approval.id, actionRevision = approval.revision)
                        journal.copy(attempts = journal.attempts.map { if (it.id == attempt.id) waiting else it },
                            events = journal.events + com.battlesbudz.jarvis.v2.actions.ToolTaskEvent(
                                attempt.id, waiting.generation, com.battlesbudz.jarvis.v2.actions.ToolTaskEventKind.APPROVAL_REQUESTED,
                                System.currentTimeMillis()))
                    }
                    approvalStore.presentQuestion(approval.id)
                    phoneTaskCoordinator.refreshPhoneTasks()
                    com.battlesbudz.jarvis.v2.display.OperatedApprovalNotifier.post(
                        applicationContext, "Send message", "send to ${action.arguments["destination"].orEmpty()}")
                    while (true) {
                        runner.awaitControl()
                        val decision = approvalStore.get(approval.id)
                        if (decision?.consumed == true) return@SendApprovalGate (decision.decision
                            ?: com.battlesbudz.jarvis.v2.actions.ApprovalDecision.STALE)
                        kotlinx.coroutines.delay(150)
                    }
                    throw IllegalStateException("The approval wait ended without a decision.")
                } catch (failure: Exception) {
                    attempt.groupId?.let(ledger::cancelGroup)
                    throw failure
                } finally { com.battlesbudz.jarvis.v2.display.OperatedApprovalNotifier.withdraw(applicationContext) }
            },
            diagnostics = diagnosticRecorder::recordImportant,
            resolvePackage = { operatedRequest ->
                if (operatedRequest.kind == com.battlesbudz.jarvis.v2.actions.OperatedTaskRequest.Kind.APP_SEARCH) {
                    (com.battlesbudz.jarvis.v2.actions.InstalledAppResolver(applicationContext)
                        .resolve(operatedRequest.appName)
                        as? com.battlesbudz.jarvis.v2.actions.AppResolution.Found)?.app?.packageName
                } else {
                    android.provider.Telephony.Sms.getDefaultSmsPackage(applicationContext)
                        ?: (com.battlesbudz.jarvis.v2.actions.InstalledAppResolver(applicationContext).resolve("Messages")
                            as? com.battlesbudz.jarvis.v2.actions.AppResolution.Found)?.app?.packageName
                }
            },
            taskLocation = com.battlesbudz.jarvis.v2.display.AccessibilityTaskLocationProvider(
                ownDisplayId = { display.current()?.displayId }),
            screenSize = {
                val metrics = android.util.DisplayMetrics()
                applicationContext.getSystemService(android.view.WindowManager::class.java)
                    .defaultDisplay.getRealMetrics(metrics)
                Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            },
            onBeforeStart = { prepareForOperatedTaskStart() })
        val outcome = runner.run(request)
        approvalAttempt?.let { created ->
            val ledger = com.battlesbudz.jarvis.v2.actions.ToolTaskLedger(phoneActionStore)
            val current = ledger.get(created.id)
            if (current != null && current.state !in setOf(
                    com.battlesbudz.jarvis.v2.actions.ToolTaskState.SUCCEEDED,
                    com.battlesbudz.jarvis.v2.actions.ToolTaskState.FAILED,
                    com.battlesbudz.jarvis.v2.actions.ToolTaskState.CANCELLED,
                    com.battlesbudz.jarvis.v2.actions.ToolTaskState.UNKNOWN_OUTCOME)) {
                val completed = outcome is com.battlesbudz.jarvis.v2.actions.OperatedTaskOutcome.Completed
                ledger.transition(current.id, current.generation,
                    if (completed) com.battlesbudz.jarvis.v2.actions.ToolTaskState.SUCCEEDED
                    else com.battlesbudz.jarvis.v2.actions.ToolTaskState.FAILED,
                    outcome.message,
                    if (completed) com.battlesbudz.jarvis.v2.actions.ExecutionResult.Outcome.SUCCEEDED
                    else com.battlesbudz.jarvis.v2.actions.ExecutionResult.Outcome.FAILED)
            }
            phoneTaskCoordinator.refreshPhoneTasks()
        }
        return outcome
    }

    /**
     * Phone Recipe Engine bridge behind run_recipe and the local recipe
     * door. Main/forefront screen first (Battles 2026-12-17, vendored
     * droid-mcp primitives); the operated virtual display session remains
     * available as surface="operated" for the later target. Class C uses
     * the same durable approval gate the operated send path uses: exact
     * recipient + exact text on an approval card, every run.
     */
    internal fun runRecipeToolCommand(
        recipeName: String,
        slots: Map<String, String>,
    ): com.battlesbudz.jarvis.v2.actions.ExecutionResult {
        val result = runRecipeBlocking(recipeName, slots, surface = "main")
        val succeeded = result.outcome is com.battlesbudz.jarvis.v2.recipes.RecipeOutcome.Verified ||
            result.outcome is com.battlesbudz.jarvis.v2.recipes.RecipeOutcome.DispatchedUnverified
        return com.battlesbudz.jarvis.v2.actions.ExecutionResult(succeeded, result.outcome.message)
    }

    @Synchronized
    internal fun runRecipeBlocking(
        recipeName: String,
        slots: Map<String, String>,
        surface: String,
    ): com.battlesbudz.jarvis.v2.recipes.RecipeRunResult {
        if (surface == "operated") {
            // Release a previously held display before any task-location checks for the new run.
            closeHeldOperatedRecipe(reason = "replaced")
            val display = com.battlesbudz.jarvis.v2.display.HelperOperatedDisplay()
            val registry = com.battlesbudz.jarvis.v2.recipes.mergedRecipeRegistry(recipeImportStore.loadAll())
            val recipe = registry.firstOrNull { it.name == recipeName }
            val firstLaunchFields = recipe?.steps?.firstOrNull { it.type == "launch_app" }?.fields
            val registryTarget = (firstLaunchFields?.get("value") ?: firstLaunchFields?.get("app")
                ?: firstLaunchFields?.get("package"))?.takeIf {
                    it.contains('.') && it.none(Char::isWhitespace)
                }
            val target = registryTarget
            val mainBefore = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService
                .displayForegroundPackages()[0]
            val whitelist = try {
                getSystemService(android.os.PowerManager::class.java)
                    ?.isIgnoringBatteryOptimizations(packageName) ?: "ABSENT"
            } catch (_: Exception) { "ABSENT" }
            val startMs = System.currentTimeMillis()
            val appLabel = target ?: recipeName
            fun record(line: String) = diagnosticRecorder.recordImportant("Piece1 $line")
            val imeControl = com.battlesbudz.jarvis.v2.recipes.MainScreenRecipeDevice(
                applicationContext, diagnosticRecorder::recordImportant)
            val imeContainMutex = Mutex()
            fun configuredImePackage(): String? = try {
                android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
                    ?.substringBefore('/')?.takeIf { com.battlesbudz.jarvis.v2.recipes.RecipeFences.validPackageName(it) }
            } catch (_: Exception) { null }
            suspend fun containMainIme(reason: String): Boolean {
                return imeContainMutex.withLock {
                    val imePackage = configuredImePackage()
                    val foreground = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService
                        .displayForegroundPackages()[0]
                    if (!com.battlesbudz.jarvis.v2.recipes.ImeSpillDecision.isImeForeground(foreground, imePackage)) return@withLock true
                    record("ime_spill_detected displayId=0 package=$foreground reason=$reason")
                    val maxRetries = 3
                    for (attempt in 1..maxRetries) {
                        val before = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService
                            .displayForegroundPackages()[0]
                        if (!com.battlesbudz.jarvis.v2.recipes.ImeSpillDecision.isImeForeground(before, imePackage)) {
                            record("ime_spill_contained displayId=0 package=$foreground attempt=${attempt - 1} action=already_gone")
                            return@withLock true
                        }
                        val accepted = runCatching { imeControl.globalAction("back") }.getOrDefault(false)
                        kotlinx.coroutines.delay(120)
                        val after = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService
                            .displayForegroundPackages()[0]
                        val gone = !com.battlesbudz.jarvis.v2.recipes.ImeSpillDecision.isImeForeground(after, imePackage)
                        when (com.battlesbudz.jarvis.v2.recipes.ImeSpillDecision.decide(
                            imeDetected = true, imeGoneAfterDismiss = gone, retries = attempt, maxRetries = maxRetries)) {
                            com.battlesbudz.jarvis.v2.recipes.ImeSpillDecision.Result.CONTAINED -> {
                                record("ime_spill_contained displayId=0 package=$foreground attempt=$attempt action=back accepted=$accepted")
                                return@withLock true
                            }
                            com.battlesbudz.jarvis.v2.recipes.ImeSpillDecision.Result.ESCALATE -> break
                            else -> Unit
                        }
                    }
                    record("ime_spill_uncontained displayId=0 package=$imePackage retries=$maxRetries")
                    false
                }
            }
            record("start recipe=$recipeName surface=operated app=${target ?: "unknown"} batteryWhitelist=$whitelist")
            record("main_before displayId=0 foreground=${mainBefore ?: "none"}")

            val session = com.battlesbudz.jarvis.v2.recipes.AndroidRecipeSession(
                context = applicationContext,
                display = display,
                observations = com.battlesbudz.jarvis.v2.actions.OperatedObservationReader(
                    com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService::observeCurrent),
                liveNodes = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService::observeLiveNodes,
                injector = com.battlesbudz.jarvis.v2.actions.HelperOperatedInputInjector {
                    val binder = com.battlesbudz.jarvis.v2.privilege.PrivilegeHandoffState.helper.get()
                        ?.takeIf { it.isBinderAlive } ?: return@HelperOperatedInputInjector null
                    com.battlesbudz.jarvis.v2.privilege.IPrivilegeHelper.Stub.asInterface(binder)
                },
                launcher = com.battlesbudz.jarvis.v2.display.AndroidOperatedAppLauncher(applicationContext),
                taskLocation = com.battlesbudz.jarvis.v2.display.AccessibilityTaskLocationProvider(
                    ownDisplayId = { display.current()?.displayId }),
                screenSize = {
                    val metrics = android.util.DisplayMetrics()
                    applicationContext.getSystemService(android.view.WindowManager::class.java)
                        .defaultDisplay.getRealMetrics(metrics)
                    Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
                },
                diagnostics = diagnosticRecorder::recordImportant,
                prepareMainIme = { containMainIme("before_type_text") },
                onDisplayCreated = { id, width, height, dpi ->
                    com.battlesbudz.jarvis.v2.display.OperatedRunWatch.update { it.copy(displayId = id) }
                    record("display_created displayId=$id width=$width height=$height densityDpi=$dpi")
                },
            )
            val executor = com.battlesbudz.jarvis.v2.recipes.RecipeExecutor(
                device = session, approvals = recipeApprovalGate(), dedupe = recipeDedupeStore,
                evidenceSink = diagnosticRecorder::recordImportant, registry = registry,
                producerHandler = com.battlesbudz.jarvis.v2.capsule.StoreRecipeProducerHandler(capsuleProducers),
                conversationId = { conversationHistory.current.value.id })
            val watch = com.battlesbudz.jarvis.v2.display.OperatedRunWatch
            val taskId = "$recipeName-$startMs"
            watch.publish(com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State(
                recipeName, appLabel, -1, null, startMs, false, taskId = taskId))
            val previousRunner = com.battlesbudz.jarvis.v2.display.OperatedTaskControls.runner
            val runner = object : com.battlesbudz.jarvis.v2.display.OperatedTaskControls.Runner {
                override fun pause(taskId: String) {
                    watch.update { it.copy(paused = true, handedOver = true) }
                    diagnosticRecorder.recordImportant("OperatedTask paused taskId=$taskId")
                }
                override fun handBack(taskId: String) {
                    if (capsuleProducers.handBackFront()) watch.update { it.copy(paused = false, handedOver = false) }
                    else diagnosticRecorder.recordImportant("OperatedTask hand_back_noop taskId=$taskId")
                }
                override fun stop(taskId: String) { watch.requestStop() }
            }
            com.battlesbudz.jarvis.v2.display.OperatedTaskControls.runner = runner
            var result: com.battlesbudz.jarvis.v2.recipes.RecipeRunResult? = null
            var spilled = false
            var spillChecks = 0
            val frameCount = java.util.concurrent.atomic.AtomicLong(0)
            val frameBytes = java.util.concurrent.atomic.AtomicLong(0)
            val maxFrameBytes = java.util.concurrent.atomic.AtomicLong(0)
            var lastBitmap: android.graphics.Bitmap? = null
            val framePump = runtimeScope.launch {
                var lastAdSkipCheckMs = 0L
                while (isActive) {
                    val bitmap = session.currentFrameBitmap()
                    if (bitmap != null && bitmap !== lastBitmap) {
                        lastBitmap = bitmap
                        val bytes = bitmap.width.toLong() * bitmap.height.toLong() * 4L
                        frameCount.incrementAndGet()
                        frameBytes.addAndGet(bytes)
                        maxFrameBytes.updateAndGet { maxOf(it, bytes) }
                        watch.update { it.copy(bitmap = bitmap) }
                    }
                    val isHeldSession = synchronized(operatedKeepAliveLock) {
                        heldOperatedRecipe?.session === session
                    }
                    val nowMs = System.currentTimeMillis()
                    if (isHeldSession && nowMs - lastAdSkipCheckMs >= 2_000L) {
                        lastAdSkipCheckMs = nowMs
                        val observation = runCatching { session.observe() }.getOrNull()
                        if (observation?.foregroundPackage == "com.google.android.youtube") {
                            val skipLabel = observation.nodes.asSequence()
                                .map { it.text }
                                .firstOrNull(com.battlesbudz.jarvis.v2.recipes.YouTubeAdSkipMatcher::matches)
                            if (skipLabel != null && runCatching {
                                    session.tapIfPresent(null, skipLabel)
                                }.getOrDefault(false)) {
                                record("ad_skip_clicked")
                            }
                        }
                    }
                    delay(200)
                }
            }
            var keepAliveHeld = false
            var displayId = -1
            var foregroundReported = false
            val spillFlag = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                try {
                    com.battlesbudz.jarvis.v2.display.OperatedTaskService.start(
                        applicationContext, taskId, appLabel, recipeName)
                } catch (failure: Exception) {
                    diagnosticRecorder.recordImportant("OperatedTask service_start_failed error=${failure.javaClass.simpleName}:${failure.message ?: "none"}")
                }
                watch.onStop = {
                    watch.update { it.copy(stopRequested = true) }
                }
                result = kotlinx.coroutines.runBlocking {
                    coroutineScope {
                        val job = async { executor.run(recipeName, slots) }
                        watch.onStop = {
                            watch.update { it.copy(stopRequested = true) }
                            job.cancel()
                        }
                        if (watch.state.value?.stopRequested == true) job.cancel()
                        val spillWatch = launch {
                            while (isActive) {
                                delay(500)
                                spillChecks++
                                val foregrounds = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService
                                    .displayForegroundPackages()
                                val currentTarget = session.lastLaunchPackage ?: target
                                val main = foregrounds[0]
                                val id = session.operatedDisplayId ?: -1
                                displayId = id
                                if (id >= 0 && !foregroundReported) {
                                    record("foreground displayId=$id package=${foregrounds[id] ?: "none"} mainForeground displayId=0 package=${main ?: "none"}")
                                    foregroundReported = true
                                }
                                val imePackage = configuredImePackage()
                                if (com.battlesbudz.jarvis.v2.recipes.ImeSpillDecision
                                        .isImeForeground(main, imePackage)) {
                                    if (!containMainIme("spill_watch")) {
                                        spilled = true
                                        spillFlag.set(true)
                                        record("spill displayId=0 package=$main reason=ime_uncontained")
                                        job.cancel()
                                        break
                                    }
                                    continue
                                }
                                if (session.launchBlockReason != "open_on_main_screen" && mainBefore != currentTarget &&
                                    watch.isSpill(currentTarget, main)) {
                                    spilled = true
                                    spillFlag.set(true)
                                    record("spill displayId=0 package=$main")
                                    job.cancel()
                                    break
                                }
                            }
                        }
                        try {
                            try { job.await() } catch (_: kotlinx.coroutines.CancellationException) {
                                com.battlesbudz.jarvis.v2.recipes.RecipeRunResult(
                                    com.battlesbudz.jarvis.v2.recipes.RecipeOutcome.Failed("Stopped by you."),
                                    listOf("Piece1 stop requested=true stepReached=none"))
                            }
                        } finally {
                            spillWatch.cancel()
                        }
                    }
                }
            } finally {
                runCatching { imeControl.close() }
                spilled = spilled || spillFlag.get()
                displayId = session.operatedDisplayId ?: displayId
                val mainAfter = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService
                    .displayForegroundPackages()[0]
                val pkg = session.lastLaunchPackage
                val outcome = result?.outcome
                if (pkg != null) {
                    val ok = session.lastLaunchSucceeded == true
                    record("launch displayId=${if (session.launchBlockReason == "open_on_main_screen") 0 else session.operatedDisplayId ?: -1} package=$pkg ok=$ok error=${session.lastLaunchError ?: "none"}")
                }
                if (displayId >= 0 && !foregroundReported) {
                    val foregrounds = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService.displayForegroundPackages()
                    record("foreground displayId=$displayId package=${foregrounds[displayId] ?: "none"} mainForeground displayId=0 package=${mainAfter ?: "none"}")
                }
                record("spill_check displayId=0 foreground=${mainAfter ?: "none"} spilled=$spilled checks=$spillChecks")
                val duration = System.currentTimeMillis() - startMs
                val framesSeen = frameCount.get()
                record("frames displayId=${displayId} count=$framesSeen avgBytes=${if (framesSeen == 0L) 0 else frameBytes.get() / framesSeen} maxBytes=${maxFrameBytes.get()} durationMs=$duration")
                val stopped = watch.state.value?.stopRequested == true
                record("stop requested=$stopped stepReached=none")
                record("main_after displayId=0 foreground=${mainAfter ?: "none"}")
                val kind = when {
                    spilled -> "spilled"
                    stopped -> "stopped"
                    session.launchBlockReason == "open_on_main_screen" -> "refused"
                    outcome is com.battlesbudz.jarvis.v2.recipes.RecipeOutcome.Verified ||
                        outcome is com.battlesbudz.jarvis.v2.recipes.RecipeOutcome.DispatchedUnverified -> "finished"
                    else -> "failed"
                }
                val pass = kind == "finished" || kind == "stopped" || kind == "refused"
                record("done pass=$pass outcome=$kind failedStep=${if (kind == "failed") "none" else "none"}")
                keepAliveHeld = com.battlesbudz.jarvis.v2.display.OperatedKeepAliveDecision.shouldHold(
                    successfulOutcome = outcome is com.battlesbudz.jarvis.v2.recipes.RecipeOutcome.Verified ||
                        outcome is com.battlesbudz.jarvis.v2.recipes.RecipeOutcome.DispatchedUnverified,
                    spilled = spilled,
                    stopped = stopped,
                    launchSucceeded = session.lastLaunchSucceeded == true,
                )
                if (keepAliveHeld) {
                    val held = HeldOperatedRecipe(session, taskId, runner, previousRunner, framePump)
                    synchronized(operatedKeepAliveLock) { heldOperatedRecipe = held }
                    session.startAdSkipKeepAliveChecks()
                    watch.onStop = {
                        watch.update { it.copy(stopRequested = true) }
                        closeHeldOperatedRecipe(expected = held, reason = "stopped")
                    }
                    record("keepalive_held displayId=${session.operatedDisplayId ?: -1} package=${session.lastLaunchPackage ?: "unknown"}")
                } else {
                    framePump.cancel()
                    runCatching { session.close() }.onFailure { failure ->
                        diagnosticRecorder.recordImportant("OperatedTask session_close_failed error=${failure.javaClass.simpleName}:${failure.message ?: "none"}")
                    }
                    try {
                        com.battlesbudz.jarvis.v2.display.OperatedTaskService.end(applicationContext, taskId)
                    } catch (failure: Exception) {
                        diagnosticRecorder.recordImportant("OperatedTask service_end_failed error=${failure.javaClass.simpleName}:${failure.message ?: "none"}")
                    }
                    if (com.battlesbudz.jarvis.v2.display.OperatedTaskControls.runner === runner)
                        com.battlesbudz.jarvis.v2.display.OperatedTaskControls.runner = previousRunner
                    watch.clear()
                }
            }
            return checkNotNull(result)
        }
        val device: com.battlesbudz.jarvis.v2.recipes.RecipeDevice = if (surface == "operated") {
            val display = com.battlesbudz.jarvis.v2.display.HelperOperatedDisplay()
            com.battlesbudz.jarvis.v2.recipes.AndroidRecipeSession(
                context = applicationContext,
                display = display,
                observations = com.battlesbudz.jarvis.v2.actions.OperatedObservationReader(
                    com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService::observeCurrent),
                liveNodes = com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService::observeLiveNodes,
                injector = com.battlesbudz.jarvis.v2.actions.HelperOperatedInputInjector {
                    val binder = com.battlesbudz.jarvis.v2.privilege.PrivilegeHandoffState.helper.get()
                        ?.takeIf { it.isBinderAlive } ?: return@HelperOperatedInputInjector null
                    com.battlesbudz.jarvis.v2.privilege.IPrivilegeHelper.Stub.asInterface(binder)
                },
                launcher = com.battlesbudz.jarvis.v2.display.AndroidOperatedAppLauncher(applicationContext),
                taskLocation = com.battlesbudz.jarvis.v2.display.AccessibilityTaskLocationProvider(
                    ownDisplayId = { display.current()?.displayId }),
                screenSize = {
                    val metrics = android.util.DisplayMetrics()
                    applicationContext.getSystemService(android.view.WindowManager::class.java)
                        .defaultDisplay.getRealMetrics(metrics)
                    Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
                },
                subAgents = subAgents,
                diagnostics = diagnosticRecorder::recordImportant)
        } else {
            com.battlesbudz.jarvis.v2.recipes.MainScreenRecipeDevice(
                applicationContext, subAgents = subAgents, diagnostics = diagnosticRecorder::recordImportant)
        }
        val executor = com.battlesbudz.jarvis.v2.recipes.RecipeExecutor(
            device = device,
            approvals = recipeApprovalGate(),
            dedupe = recipeDedupeStore,
            evidenceSink = diagnosticRecorder::recordImportant,
            registry = com.battlesbudz.jarvis.v2.recipes.mergedRecipeRegistry(recipeImportStore.loadAll()),
            producerHandler = com.battlesbudz.jarvis.v2.capsule.StoreRecipeProducerHandler(capsuleProducers),
            conversationId = { conversationHistory.current.value.id },
            isLocked = { getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true },
            unlockSeam = com.battlesbudz.jarvis.v2.actions.UnlockController(
                store = com.battlesbudz.jarvis.v2.actions.AndroidUnlockCredentialStore.create(applicationContext),
                entry = com.battlesbudz.jarvis.v2.actions.AndroidPatternUnlockEntry(applicationContext),
                isLocked = { getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true },
                userActive = { com.battlesbudz.jarvis.v2.actions.ScreenControlService.sharedSession.userRecentlyActive() },
                audit = { diagnosticRecorder.recordImportant(it) },
            ),
            outwardPacer = com.battlesbudz.jarvis.v2.actions.OutwardPacer.shared,
            sandboxRunner = { command, timeout ->
                val result = sandboxToolRunner.runShellCommand(command, timeout)
                val receipt = com.battlesbudz.jarvis.v2.sandbox.SandboxRunReceipt.format(result)
                sandboxToolManager.store.recordAgentRun(
                    exitCode = result.exitCode, timedOut = result.timedOut, failed = !receipt.succeeded)
                com.battlesbudz.jarvis.v2.recipes.SandboxStepResult(
                    result.exitCode, result.output, result.timedOut, result.error)
            },
            deviceLocked = { applicationContext.getSystemService(android.app.KeyguardManager::class.java)?.isDeviceLocked == true })
        return try {
            kotlinx.coroutines.runBlocking { executor.run(recipeName, slots) }
        } finally {
            (device as? AutoCloseable)?.close()
        }
    }

    private fun recipeApprovalGate() =
        com.battlesbudz.jarvis.v2.recipes.RecipeApprovalGate { recipe, values ->
            val approvalStore = com.battlesbudz.jarvis.v2.actions.ActionApprovalStore(phoneActionStore)
            val conversationId = conversationHistory.current.value.id
            val shellCommand = values["shell_command"]
            val sandboxCommand = values["sandbox_command"]
            val action = if (sandboxCommand != null) com.battlesbudz.jarvis.v2.actions.ActionRequest(
                "sandbox_command", mapOf("command" to sandboxCommand,
                    "timeout_ms" to (values["sandbox_timeout_ms"] ?: "120000")))
            else if (shellCommand != null) {
                com.battlesbudz.jarvis.v2.actions.ActionRequest(
                    "shell_command",
                    mapOf(
                        "command" to shellCommand,
                        "timeout_ms" to values["shell_timeout_ms"].orEmpty(),
                        "irreversible_flags" to values["shell_irreversible_flags"].orEmpty()))
            } else com.battlesbudz.jarvis.v2.actions.ActionRequest(
                "send_message",
                mapOf(
                    "app" to values["surface"].orEmpty(),
                    "destination" to values["recipient"].orEmpty(),
                    "message" to values["text"].orEmpty()))
            val ledger = com.battlesbudz.jarvis.v2.actions.ToolTaskLedger(phoneActionStore)
            val attempt = ledger.createOperatedApproval(action, conversationId)
            try {
                val approval = approvalStore.request(
                    attempt.groupId ?: attempt.id, attempt.stepId, "native", action,
                    com.battlesbudz.jarvis.v2.actions.MobileToolCatalog.VERSION)
                phoneActionStore.updateJournal { journal ->
                    val waiting = attempt.copy(approvalId = approval.id, actionRevision = approval.revision)
                    journal.copy(
                        attempts = journal.attempts.map { if (it.id == attempt.id) waiting else it },
                        events = journal.events + com.battlesbudz.jarvis.v2.actions.ToolTaskEvent(
                            attempt.id, waiting.generation,
                            com.battlesbudz.jarvis.v2.actions.ToolTaskEventKind.APPROVAL_REQUESTED,
                            System.currentTimeMillis()))
                }
                approvalStore.presentQuestion(approval.id)
                phoneTaskCoordinator.refreshPhoneTasks()
                val notificationTitle: String
                val notificationBody: String
                if (sandboxCommand != null) {
                    notificationTitle = "Run in the sandbox"
                    notificationBody = sandboxCommand
                } else if (shellCommand != null) {
                    notificationTitle = "Shell command"
                    notificationBody = "$shellCommand\nTimeout: ${values["shell_timeout_ms"].orEmpty()} ms\n" +
                        "Irreversible effects: ${values["shell_irreversible_flags"].orEmpty()}"
                } else {
                    notificationTitle = "Send message"
                    notificationBody = "send to ${values["recipient"].orEmpty()}"
                }
                com.battlesbudz.jarvis.v2.display.OperatedApprovalNotifier.post(
                    applicationContext, notificationTitle, notificationBody)
                var approved = false
                var decided = false
                while (!decided) {
                    val decision = approvalStore.get(approval.id)
                    if (decision?.consumed == true) {
                        approved = decision.decision ==
                            com.battlesbudz.jarvis.v2.actions.ApprovalDecision.APPROVED
                        decided = true
                    } else {
                        kotlinx.coroutines.delay(150)
                    }
                }
                approved
            } catch (failure: Exception) {
                attempt.groupId?.let(ledger::cancelGroup)
                throw failure
            } finally {
                com.battlesbudz.jarvis.v2.display.OperatedApprovalNotifier.withdraw(applicationContext)
            }
        }

    /** run_once dedupe survives across recipe runs for the process lifetime. */
    private val recipeDedupeStore = com.battlesbudz.jarvis.v2.recipes.RecipeDedupeStore()
    private val recipeImportStore by lazy {
        com.battlesbudz.jarvis.v2.recipes.RecipeImportStore(applicationContext)
    }
    private val recipeScheduleStore by lazy {
        com.battlesbudz.jarvis.v2.recipes.RecipeScheduleStore(
            java.io.File(applicationContext.noBackupFilesDir, "recipe-schedules.json"))
    }

    internal fun scheduleRecipe(
        recipe: String, slots: Map<String, String>, surface: String,
        fireAtMs: Long, repeatDaily: Boolean,
    ): com.battlesbudz.jarvis.v2.recipes.RecipeSchedule {
        val schedule = com.battlesbudz.jarvis.v2.recipes.RecipeSchedule(
            id = "sched-${System.currentTimeMillis().toString(36)}-${(0..9999).random()}",
            recipe = recipe, slots = slots.toMap(), surface = surface, fireAtMs = fireAtMs,
            repeatDaily = repeatDaily, createdAtMs = System.currentTimeMillis())
        recipeScheduleStore.add(schedule)
        com.battlesbudz.jarvis.v2.recipes.RecipeScheduleAlarm.arm(applicationContext, schedule)
        diagnosticRecorder.recordImportant("Recipe schedule created id=${schedule.id} recipe=$recipe surface=$surface fire_at_ms=$fireAtMs repeat=${if (repeatDaily) "daily" else "once"}")
        return schedule
    }

    internal fun listRecipeSchedules() = recipeScheduleStore.list()

    internal fun cancelRecipeSchedule(id: String): Boolean {
        if (!recipeScheduleStore.remove(id)) return false
        com.battlesbudz.jarvis.v2.recipes.RecipeScheduleAlarm.cancel(applicationContext, id)
        diagnosticRecorder.recordImportant("Recipe schedule cancelled id=$id")
        return true
    }

    internal fun onRecipeScheduleAlarm(scheduleId: String, done: () -> Unit) {
        runtimeScope.launch {
            try {
                val claimed = recipeScheduleStore.claimDue(scheduleId, System.currentTimeMillis(), java.time.ZoneId.systemDefault())
                if (claimed == null) {
                    diagnosticRecorder.recordImportant("Recipe schedule ignored (not due or already claimed) id=$scheduleId")
                    rearmRecipeSchedules()
                } else {
                    diagnosticRecorder.recordImportant("Recipe schedule firing id=${claimed.id} recipe=${claimed.recipe}")
                    // This is the manual/door run path, so every per-run gate, including class C approval, still applies at fire time.
                    try {
                        val result = runRecipeBlocking(claimed.recipe, claimed.slots, claimed.surface)
                        diagnosticRecorder.recordImportant("Recipe schedule outcome id=${claimed.id} message=${result.outcome.message}")
                    } finally {
                        if (claimed.repeatDaily) rearmRecipeSchedules()
                    }
                }
            } catch (e: Exception) {
                diagnosticRecorder.recordImportant("Recipe schedule failure id=$scheduleId class=${e.javaClass.simpleName}")
            } finally { done() }
        }
    }

    internal fun rearmRecipeSchedules() {
        val now = System.currentTimeMillis()
        try {
            recipeScheduleStore.dropStaleMissed(now).forEach { dropped ->
                diagnosticRecorder.recordImportant("Recipe schedule missed by over 30 minutes while off; not run late id=${dropped.id} recipe=${dropped.recipe}")
            }
        } catch (e: Exception) {
            diagnosticRecorder.recordImportant("Recipe schedule re-arm failure class=${e.javaClass.simpleName}")
            return
        }
        val schedules = try { recipeScheduleStore.list() } catch (e: Exception) {
            diagnosticRecorder.recordImportant("Recipe schedule re-arm failure class=${e.javaClass.simpleName}")
            return
        }
        for (schedule in schedules) {
            try {
                var current = schedule
                if (current.repeatDaily && current.fireAtMs <= now) {
                    val next = current.copy(fireAtMs = com.battlesbudz.jarvis.v2.recipes.RecipeScheduleMath
                        .nextDailyFireMs(current.fireAtMs, now, java.time.ZoneId.systemDefault()))
                    recipeScheduleStore.remove(current.id)
                    recipeScheduleStore.add(next)
                    current = next
                }
                if (current.fireAtMs > now) {
                    com.battlesbudz.jarvis.v2.recipes.RecipeScheduleAlarm.arm(applicationContext, current)
                } else if (!current.repeatDaily) {
                    onRecipeScheduleAlarm(current.id) {}
                }
            } catch (e: Exception) {
                diagnosticRecorder.recordImportant("Recipe schedule re-arm failure id=${schedule.id} class=${e.javaClass.simpleName}")
            }
        }
    }

    // -- Local recipe door: Scout pushes named recipes, skipping Gemma ------
    private var recipeDoorServer: com.battlesbudz.jarvis.v2.recipes.RecipeDoorServer? = null

    internal fun refreshRecipeDoor() {
        val settings = com.battlesbudz.jarvis.v2.recipes.RecipeDoorSettings
        if (!settings.isEnabled(applicationContext)) {
            recipeDoorServer?.stop()
            recipeDoorServer = null
            return
        }
        if (recipeDoorServer?.isRunning == true) return
        val runner = object : com.battlesbudz.jarvis.v2.recipes.RecipeDoorRunner {
            override suspend fun run(
                recipe: String, slots: Map<String, String>, surface: String,
            ) = runRecipeBlocking(recipe, slots, surface)

            override fun listRecipes() =
                com.battlesbudz.jarvis.v2.recipes.mergedRecipeRegistry(recipeImportStore.loadAll())

            override suspend fun importRecipe(jsonText: String) = recipeImportStore.importRecipe(jsonText)

            override suspend fun browserRead(url: String) =
                com.battlesbudz.jarvis.v2.web.HiddenBrowser.read(applicationContext, url)
                    .let { com.battlesbudz.jarvis.v2.recipes.BrowserReadResult(
                        ok = it.ok, title = it.title, text = it.text,
                        finalUrl = it.finalUrl, host = it.host, error = it.error) }

            override fun scheduleRecipe(recipe: String, slots: Map<String, String>, surface: String,
                fireAtMs: Long, repeatDaily: Boolean) = this@JarvisRuntime.scheduleRecipe(
                recipe, slots, surface, fireAtMs, repeatDaily)
            override fun listRecipeSchedules() = this@JarvisRuntime.listRecipeSchedules()
            override fun cancelRecipeSchedule(id: String) = this@JarvisRuntime.cancelRecipeSchedule(id)

            override fun accessibilityConnected(): Boolean =
                io.droidmcp.accessibility.AccessibilityServiceHolder.isConnected()

            override fun accessibilityEnabled(): Boolean = recipeAccessibilityEnabled()
        }
        recipeDoorServer = com.battlesbudz.jarvis.v2.recipes.RecipeDoorServer(
            handler = com.battlesbudz.jarvis.v2.recipes.RecipeDoorHandler(
                token = settings.token(applicationContext),
                runner = runner,
                recoveryRootProvider = { com.battlesbudz.jarvis.v2.recipes.recoveryRoot(applicationContext) },
                diagnostics = diagnosticRecorder::recordImportant),
            diagnostics = diagnosticRecorder::recordImportant,
        ).also { it.start() }
    }

    private fun recipeAccessibilityEnabled(): Boolean {
        val enabledServices = android.provider.Settings.Secure.getString(
            applicationContext.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val packageName = applicationContext.packageName
        val fullClassName = "$packageName.recipes.RecipeAccessibilityService"
        return enabledServices.split(':').any { service ->
            val separator = service.indexOf('/')
            if (separator < 0) return@any false
            service.substring(0, separator).equals(packageName, ignoreCase = true) &&
                (service.substring(separator + 1).equals(fullClassName, ignoreCase = true) ||
                    service.substring(separator + 1).equals(
                        ".recipes.RecipeAccessibilityService", ignoreCase = true))
        }
    }

    // -- Sandbox Phase 2: the executor bridge behind run_in_sandbox --------
    // A dedicated manager/runner pair on the application context, the same
    // shape the settings section composes for its proof console; all state
    // is file-backed in the store, so instances agree on install state and
    // counters. The bridge blocks for the run's duration — the action
    // pipeline always invokes the executor off the main thread.
    private val sandboxToolManager by lazy {
        com.battlesbudz.jarvis.v2.sandbox.SandboxManager(applicationContext)
    }
    private val sandboxToolRunner by lazy {
        com.battlesbudz.jarvis.v2.sandbox.SandboxRunner(
            applicationContext,
            sandboxToolManager,
            phoneBridgeHandler = object : com.battlesbudz.jarvis.v2.sandbox.SandboxPhoneBridgeHandler {
                override fun listRecipes() =
                    com.battlesbudz.jarvis.v2.recipes.mergedRecipeRegistry(recipeImportStore.loadAll())

                override fun runRecipe(
                    name: String, slots: Map<String, String>, surface: String,
                ) = runRecipeBlocking(name, slots, surface)
            },
            diagnostics = diagnosticRecorder::recordImportant
        )
    }

    /**
     * Runs one Battles-approved sandbox command through the Phase 1 runner
     * (D4 limits, M-1..M-7 mitigations, settings-only networking) and
     * returns the shaped receipt. Never installs the sandbox: installation
     * stays a settings action, and the runner's own typed error says so.
     */
    internal fun runSandboxToolCommand(command: String):
        com.battlesbudz.jarvis.v2.actions.ExecutionResult {
        val result = sandboxToolRunner.runShellCommand(command)
        val receipt = com.battlesbudz.jarvis.v2.sandbox.SandboxRunReceipt.format(result)
        sandboxToolManager.store.recordAgentRun(
            exitCode = result.exitCode, timedOut = result.timedOut, failed = !receipt.succeeded)
        return com.battlesbudz.jarvis.v2.actions.ExecutionResult(receipt.succeeded, receipt.message)
    }
    // -- M2 reusable workflows / M3 ecosystem providers / reminders --------
    private val workflowCoordinator by lazy {
        WorkflowCoordinator(
            scope = runtimeScope,
            appContext = this,
            taskStore = phoneActionStore,
            isActivityVisible = { activityVisible },
            recordDiagnostic = diagnosticRecorder::recordImportant,
            reportError = { message -> mainHandler.post { phoneTaskCoordinator.reportError(message) }; Unit },
            // Workflow dispatch runs off Main. Snapshot its already-durable boundaries on
            // the existing presentation dispatcher; observation never resumes a task.
            onJournalChanged = { mainHandler.post { phoneTaskCoordinator.refreshPhoneTasks() }; Unit },
            browserRuntime = browserRuntime)
    }
    /** Settings projection: saved workflows plus connected tools. Chat stays the operating surface. */
    internal val workflowSettings get() = workflowCoordinator.workflowSettings
    internal fun refreshWorkflowSettings() = workflowCoordinator.refreshWorkflowSettings()
    /** Settings toggle: explicit enable/disable; disabling pauses affected unfinished work (D17). */
    internal fun setWorkflowEnabled(id: String, enabled: Boolean) =
        workflowCoordinator.setWorkflowEnabled(id, enabled)
    /**
     * Alarm fire: claim the occurrence atomically, then run it. Redeliveries
     * find it claimed and stop. Called by [com.battlesbudz.jarvis.v2.actions.WorkflowScheduleReceiver]
     * and the reminder coordinator; the signature is a compatibility boundary.
     */
    internal fun onWorkflowAlarm(occurrenceId: String, done: () -> Unit) {
        if (!durableTaskRecovery.runWhenReady { workflowCoordinator.onWorkflowAlarm(occurrenceId, done) }) {
            phoneTaskCoordinator.reportError("Saved tasks could not be recovered. Workflow actions remain paused; restart after the journal problem is resolved.")
            done()
        }
    }
    /** Evaluate past-due occurrences against current circumstances (D33, T14). */
    internal fun evaluateMissedWorkflowRuns() {
        durableTaskRecovery.runWhenReady { workflowCoordinator.evaluateMissedWorkflowRuns() }
    }
    /** Guided MCP setup from settings (D07). */
    internal fun connectMcpServer(name: String, url: String, token: String, done: (String) -> Unit) =
        workflowCoordinator.connectMcpServer(name, url, token, done)
    internal val providerRegistry get() = workflowCoordinator.providerRegistry
    internal val mcpRegistry get() = workflowCoordinator.mcpRegistry
    internal val appFunctionPlatformStatus get() = workflowCoordinator.appFunctionPlatformStatus
    // ReminderScheduling: the Android executor reaches the reminder
    // coordinator through the runtime as its context.
    override fun createReminder(message: String, atMs: Long): com.battlesbudz.jarvis.v2.actions.ExecutionResult =
        workflowCoordinator.createReminder(message, atMs)
    override fun describeSchedule(): com.battlesbudz.jarvis.v2.actions.ExecutionResult =
        workflowCoordinator.describeSchedule()
    internal lateinit var sessionPreferences: android.content.SharedPreferences
    internal lateinit var pipelineBenchmarkStore: com.battlesbudz.jarvis.v2.diagnostics.AndroidPipelineBenchmarkStore
    internal lateinit var diagnosticRecorder: com.battlesbudz.jarvis.v2.diagnostics.DiagnosticRecorder
    internal val conversationHistory = com.battlesbudz.jarvis.v2.chat.ConversationHistory(
        getSharedPreferences("conversations", MODE_PRIVATE))
    internal val chatBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal lateinit var voiceCallStore: com.battlesbudz.jarvis.v2.voice.VoiceCallStore
    internal lateinit var voiceSessionController: VoiceSessionController
    internal lateinit var ttsComparisonStore: com.battlesbudz.jarvis.v2.voice.TtsComparisonStore
    internal lateinit var ttsModels: com.battlesbudz.jarvis.v2.voice.TtsModelStore
    internal val voicePlayback get() = voiceCallState.playback
    internal lateinit var asrComparisonStore: com.battlesbudz.jarvis.v2.voice.AsrComparisonStore
    internal var activeVoiceCapture: AudioTurnCapture?
        get() = voiceCallState.capture
        set(value) { voiceCallState.capture = value }
    internal var voiceTurnJob: Job?
        get() = voiceCallState.turnJob
        set(value) { voiceCallState.turnJob = value }
    internal var audioRecoveryAttempts: Int
        get() = voiceCallState.audioRecoveryAttempts
        set(value) { voiceCallState.audioRecoveryAttempts = value }
    internal val returnToWakeCuePending get() = voiceCallState.returnToWakeCuePending
    internal var voiceSessionArmed: Boolean
        get() = voiceCallState.armed
        set(value) { voiceCallState.armed = value }
    @Volatile internal var sessionReport: (String) -> Unit = {}
    internal var activeVoiceOutput: PiperVoiceOutput?
        get() = voiceCallState.output
        set(value) { voiceCallState.output = value }

    init {
        privilegeSupervisor.start()
        // M4: the browser runtime gate opens exactly when the production
        // runtime path (decorator + session owner + approval UI) is installed
        // — this class installs all three below. The flip lives here, not in
        // the browserRuntime lazy: LiteRT schema generation via
        // MobileToolCatalog.all() may run before first browser use.
        com.battlesbudz.jarvis.v2.actions.MobileToolCatalog.BrowserRuntimeGate.wired = true
        // Harness policies are runtime scoped; provider reads remain lazy at each use.
        com.battlesbudz.jarvis.v2.voice.VoiceResponsePolicy.configProvider = { harnessStore.current() }
        com.battlesbudz.jarvis.v2.vision.VisionContextFormatter.configProvider = { harnessStore.current() }
        com.battlesbudz.jarvis.v2.actions.MobileToolCatalog.descriptionOverrides =
            { harnessStore.current().toolDescriptions }
        // The production AndroidMobileActionExecutor includes WebReadTools, so
        // the read-only web schemas can be advertised for this runtime.
        com.battlesbudz.jarvis.v2.actions.MobileToolCatalog.WebReadRuntimeGate.wired = true
        modelStore = ModelStore(applicationContext)
        // M6: automatic memory is always on; start the background evaluation loop.
        startAutoMemoryEvaluation()
        sessionPreferences = getSharedPreferences("chat_session", MODE_PRIVATE)
        nativeMemoryStateToken = sessionPreferences.getString("approved_memory_context_token", null)
        voiceCallStore = com.battlesbudz.jarvis.v2.voice.CoalescingVoiceCallStore(
            com.battlesbudz.jarvis.v2.chat.ConversationVoiceCallStore(
                SharedPreferencesVoiceCallStore(getSharedPreferences("voice_calls", MODE_PRIVATE)), conversationHistory),
            onFailure = { diagnosticRecorder.recordImportant("Voice checkpoint failed: ${it.javaClass.simpleName}") })
        voiceSessionController = VoiceSessionController(voiceCallStore)
        // Video capture is call-scoped and, since step 5, user-gated: a new
        // call segment always begins with video OFF (the toggle resets
        // here), and capture runs only while the call screen's video toggle
        // is on — the collector below starts and stops it for the current
        // call's identity. finishVoiceCall still ends the ended call's
        // capture, so a spoken farewell ends capture while wake listening
        // stays armed; only the owning call's identity can stop its capture.
        voiceSessionController.onCallBegan = { _ ->
            com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnabled.value = false
            com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnablePending = false
        }
        asrComparisonStore = com.battlesbudz.jarvis.v2.voice.AsrComparisonStore(getSharedPreferences("asr_comparison", MODE_PRIVATE))
        ttsComparisonStore = com.battlesbudz.jarvis.v2.voice.TtsComparisonStore(getSharedPreferences("tts_comparison", MODE_PRIVATE))
        ttsModels = com.battlesbudz.jarvis.v2.voice.TtsModelStore(applicationContext)
        val installedPackage = packageManager.getPackageInfo(packageName, 0)
        diagnosticRecorder = com.battlesbudz.jarvis.v2.diagnostics.DiagnosticRecorder(sessionPreferences,
            "${installedPackage.versionName} (${installedPackage.longVersionCode})")
        pipelineBenchmarkStore = com.battlesbudz.jarvis.v2.diagnostics.AndroidPipelineBenchmarkStore(applicationContext)
        diagnosticRecorder.restore()
        // Local recipe door (off unless Battles enabled it in settings).
        refreshRecipeDoor()
        com.battlesbudz.jarvis.v2.diagnostics.EngineBackendLog.bindAndRestore(sessionPreferences)
        diagnosticRecorder.recordPreviousProcessExit(applicationContext)
        // Every standard Copy Diagnostics export carries the memory-embeddings and
        // dream-journal lines, probed read-only from the live services at copy time
        // (both assembly sites build on the recorder snapshot, so both inherit them).
        diagnosticRecorder.liveSection = {
            listOf(
                com.battlesbudz.jarvis.v2.memory.AndroidMemoryEmbeddings.diagnosticsLine(applicationContext),
                com.battlesbudz.jarvis.v2.memory.AndroidMemoryDream.diagnosticsLine(applicationContext),
            ).joinToString("\n")
        }
        // Memory RAG Unit 2 projection syncs: background, coalesced, and idle-gated
        // by the same idleness rule the automatic-memory evaluator uses, so a sync
        // never competes with a conversation turn. Triggers: app start (below),
        // every approved-state change (the observer registered here, on the same
        // signal the delivery-fence observer below consumes), and immediately
        // after a Settings install. Failures surface only as the
        // diagnostics line's pending counts, never as fabricated vectors.
        com.battlesbudz.jarvis.v2.memory.AndroidMemoryEmbeddings.installSyncIdleProbe {
            !modelStore.isModelOperationActive() && ConversationWork.activeJobs.get() == 0
        }
        AndroidMemoryOs.get(applicationContext).addApprovedStateObserver {
            com.battlesbudz.jarvis.v2.memory.AndroidMemoryEmbeddings.requestSync(applicationContext)
        }
        com.battlesbudz.jarvis.v2.memory.AndroidMemoryEmbeddings.requestSync(applicationContext)
        frontDoorClassifier.warmUpAsync()
        // Construction is the publication barrier: no cold alarm sees this runtime until
        // both durable recovery passes finish, and neither pass starts new task work.
        if (durableTaskRecovery.recover(phoneTaskCoordinator::recoverAfterRestart, workflowCoordinator::recoverAfterRestart)) {
            phoneTaskCoordinator.resumePhoneTasksAfterUnlock()
        }
        // M3 ecosystem providers (D05/D07, T16/T17): seed the T08 scope
        // resolver before any provider grant is recorded, and probe the
        // AppFunctions platform once with ordinary app access.
        workflowCoordinator.seedProviderScopeResolver()
        workflowCoordinator.probeAppFunctionPlatform()
        shortTermContext.restoreSummary(sessionPreferences.getString(ConversationPolicy.SHORT_TERM_SUMMARY_KEY, null))
        AndroidMemoryOs.get(applicationContext).addApprovedStateObserver {
            // Fence output immediately, then durably publish the context boundary off the caller
            // thread. Advancing the epoch last prevents a fresh packet being paired with history
            // that still contains an erased/corrected fact.
            memoryCoordinator.beginMemoryBoundary()
            pipelineBenchmarkStore.clearHypotheses()
            memoryDeliveryFence.invalidate()
            voiceMemoryDelivery.revoke(runtimeScope)
            // Production mutation calls are already owned IO. If a future caller invokes the
            // observer on main, fail closed until this owned IO boundary is durable.
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                runtimeScope.launch(Dispatchers.IO) { memoryCoordinator.publishMemoryContextBoundary() }
            } else memoryCoordinator.publishMemoryContextBoundary()
        }
        acceptedActionCoordinator.observeTerminalReports()
        runtimeScope.launch {
            for (control in com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.controls) {
                if (!voiceSessionArmed) continue
                val ui = com.battlesbudz.jarvis.v2.voice.VoiceSessionUi
                if (control == com.battlesbudz.jarvis.v2.voice.VoiceControl.RESUME) ui.paused.value = false
                else {
                    if (control == com.battlesbudz.jarvis.v2.voice.VoiceControl.PAUSE) ui.paused.value = true
                    if (control == com.battlesbudz.jarvis.v2.voice.VoiceControl.PAUSE ||
                        control == com.battlesbudz.jarvis.v2.voice.VoiceControl.END_CONVERSATION) {
                        com.battlesbudz.jarvis.v2.voice.LiveCallAudioEvidence.finish()
                        runtimeScope.launch { callResources.closeMicrophone() }
                    }
                    activeVoiceOutput?.stopSpeaking()
                    val acceptedMode = acceptedVoiceActions.hasUnfinished() ||
                        (activeContinuousActionSession?.pendingReportCount() ?: 0) > 0
                    if (acceptedMode && control == com.battlesbudz.jarvis.v2.voice.VoiceControl.STOP_REPLY) {
                        activeContinuousActionSession?.interruptDelivery()
                        diagnosticRecorder.recordImportant("UI STOP_REPLY detached accepted delivery; ASR/action worker retained")
                    } else if (acceptedMode && control == com.battlesbudz.jarvis.v2.voice.VoiceControl.PAUSE) {
                        // The pump remains the call owner and waits for Resume; it must not
                        // reenter ordinary runVoiceTurn while its accepted batch is active.
                        diagnosticRecorder.recordImportant("UI PAUSE suspended accepted capture; worker/report obligations retained")
                    } else voiceTurnJob?.cancel(com.battlesbudz.jarvis.v2.voice.VoiceControlCancellation(control))
                }
            }
        }
        // Step 5: drive call video capture from the call screen's toggle.
        // The toggle is the only thing that starts capture now; flipping it
        // off stops the current call's capture (which also clears the
        // injected visual context, via the service's capture-ended path).
        // With no live call there is nothing to start or stop — and the
        // next call's onCallBegan resets the toggle to off regardless.
        runtimeScope.launch {
            com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnabled.collect { enabled ->
                val callId = voiceSessionController.currentCallId() ?: return@collect
                if (enabled) {
                    com.battlesbudz.jarvis.v2.voice.VideoCallService.startCaptureFromToggle(
                        this@JarvisRuntime, callId, voiceSessionController::currentCallId)
                } else {
                    com.battlesbudz.jarvis.v2.voice.VideoCallService.stopCapture(
                        this@JarvisRuntime, callId)
                }
            }
        }
    }
    @Volatile internal var activityVisible = false
    @Volatile internal var lastPhoneActionStatus: com.battlesbudz.jarvis.v2.actions.PhoneActionStatus? = null
    @Volatile private var transcriptListener: (String, String, Boolean) -> Unit = { _, _, _ -> }
    @Volatile private var finishedListener: (String) -> Unit = {}
    fun attachUi(report: (String) -> Unit, transcript: (String, String, Boolean) -> Unit, finished: (String) -> Unit) {
        sessionReport = report; transcriptListener = transcript; finishedListener = finished
    }
    fun detachUi() {
        sessionReport = {}; transcriptListener = { _, _, _ -> }; finishedListener = {}
    }
    fun arm() {
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.clearFailure(conversationHistory.current.value.id)
        audioRecoveryAttempts = 0
        returnToWakeCuePending.set(false)
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.paused.value = false
        voiceSessionArmed = true
        // The session now exists until a true stop: the End-call button gates
        // on this, not on the armed flag, which can drop during the
        // farewell -> "Waiting for Hey Jarvis" phase while the session lives.
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.sessionAlive.value = true
        startVoiceDiagnostics("Jarvis session — awaiting wake word")
    }
    /** Steers join a running conversation at its next model/action pass. */
    fun acceptCapsuleSteer(conversationId: String, runKey: String?, text: String): String? {
        if (text.isBlank()) return "Write a message first."
        if (chatBusy.value && activeChatThreadId == conversationId) {
            capsuleProducers.receiveSteer(conversationId, runKey, text)
            return null
        }
        return sendToConversation(conversationId, text, null)
    }

    /** Targeted sends append immediately and queue in FIFO order while the runtime is occupied. */
    fun sendToConversation(threadId: String, text: String, attachment: com.battlesbudz.jarvis.v2.chat.ChatAttachment? = null): String? {
        val target = conversationHistory.list().firstOrNull { it.id == threadId }
            ?: return "That conversation is no longer available."
        if (target.isPrivate) return "Private conversations can only receive messages while open."
        if (text.isBlank() && attachment == null) return "Write a message first."
        if (text.length > ConversationPolicy.MAX_USER_PROMPT_CHARS) return "That message is too long. Please send it in smaller parts."
        if (attachment != null && !com.battlesbudz.jarvis.v2.chat.AttachmentPolicy.accepts(modelStore.selectedModel(), attachment.kind))
            return "The selected download does not support this attachment. Choose a compatible model or remove it."
        if (!modelStore.isUsable() || !modelStore.smokeTestPassed()) return "Set up and test a model first."
        if (voiceSessionArmed) return "End Voice Call before sending to another conversation."
        val body = text.trim().ifBlank { if (attachment?.kind == com.battlesbudz.jarvis.v2.chat.AttachmentKind.AUDIO)
            "Respond to this voice message." else "Describe this image." }
        val messageId = conversationHistory.appendUserTo(threadId, body, attachment)
            ?: return "That conversation is no longer available."
        synchronized(chatTurnLock) {
            val item = QueuedChatTurn(threadId, body, attachment, messageId).also {
                conversationHistory.updateReply(threadId, it.replyId, "", false)
            }
            if (chatTurnBusyLocked()) { targetedTurns.append(item); scheduleTargetDrainIfNeeded() }
            else { activeChatThreadId = threadId; chatBusy.value = true; startTargetedTurn(item) }
        }
        return null
    }

    fun sendChat(text: String, attachment: com.battlesbudz.jarvis.v2.chat.ChatAttachment? = null): String? {
        if (text.isBlank() && attachment == null) return "Write a message first."
        if (attachment != null && !com.battlesbudz.jarvis.v2.chat.AttachmentPolicy.accepts(modelStore.selectedModel(), attachment.kind))
            return "The selected download does not support this attachment. Choose a compatible model or remove it."
        val userText = text.trim().ifBlank { if (attachment?.kind == com.battlesbudz.jarvis.v2.chat.AttachmentKind.AUDIO)
            "Respond to this voice message." else "Describe this image." }
        if (text.length > ConversationPolicy.MAX_USER_PROMPT_CHARS) return "That message is too long. Please send it in smaller parts."
        if (voiceSessionArmed) {
            if (attachment != null) return "Attachments are unavailable while a Voice Call is active."
            val callId = voiceSessionController.currentCallId() ?: return "Voice Call is waiting for its wake word; keep this draft until the call is listening."
            val queued = com.battlesbudz.jarvis.v2.voice.CallFinalInput(java.util.UUID.randomUUID().toString(), callId,
                conversationHistory.current.value.id, userText, System.currentTimeMillis())
            val priorityControl = com.battlesbudz.jarvis.v2.voice.VoiceActionControl.parse(userText, hasUnfinished = true) !=
                com.battlesbudz.jarvis.v2.voice.VoiceActionControl.None
            return when (callInputQueue.offer(queued, callId, priorityControl)) {
                com.battlesbudz.jarvis.v2.voice.CallInputAdmission.Queued -> { runVoiceTurn(); null }
                com.battlesbudz.jarvis.v2.voice.CallInputAdmission.Full -> "Voice Call input queue is full. Wait for the current turn."
                com.battlesbudz.jarvis.v2.voice.CallInputAdmission.Ended -> "Voice Call ended before that message was accepted."
            }
        }
        if (chatBusy.value || voiceTurnJob?.isCompleted == false ||
            conversationJob?.isCompleted == false || acceptedVoiceActions.hasUnfinished() ||
                ConversationWork.activeJobs.get() != 0 || modelStore.isModelOperationActive())
            return "Wait for the current response or voice session to finish."
        if (!modelStore.isUsable() || !modelStore.smokeTestPassed()) return "Set up and test a model first."
        val threadId = conversationHistory.current.value.id
        val history = conversationHistory.context(threadId)
        val replyId = java.util.UUID.randomUUID().toString()
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.beginLiveMetrics(
            com.battlesbudz.jarvis.v2.voice.LiveReplyMetrics(replyId, threadId))
        val userMessageId = conversationHistory.appendUser(userText, attachment)
        val capturedAtMs = System.currentTimeMillis()
        conversationHistory.updateReply(threadId, replyId, "", false)
        synchronized(chatTurnLock) { activeChatThreadId = threadId; chatBusy.value = true }
        runtimeScope.launch {
            val response = StringBuilder()
            try {
                withContext(Dispatchers.IO) {
                    captureFinalMemory(userMessageId, threadId, null,
                        if (attachment?.kind == com.battlesbudz.jarvis.v2.chat.AttachmentKind.AUDIO) ConversationMemorySource.VOICE else ConversationMemorySource.TEXT,
                        userText, capturedAtMs)
                }
                // Mode changes may leave a native voice session behind. App history is authoritative.
                shortTermContext.clear()
                resetNativeConversation()
                runConversationInternal(userText, history,
                    attachment?.takeIf { it.kind == com.battlesbudz.jarvis.v2.chat.AttachmentKind.IMAGE }?.let { android.net.Uri.parse(it.uri) },
                    replyIdentity = replyId, conversationIdentity = threadId,
                    audioUri = attachment?.takeIf { it.kind == com.battlesbudz.jarvis.v2.chat.AttachmentKind.AUDIO }?.let { android.net.Uri.parse(it.uri) },
                    onToken = { token -> synchronized(response) {
                        response.append(token)
                        conversationHistory.updateReply(threadId, replyId, response.toString(), false)
                    } },
                    onComplete = { answer ->
                        conversationHistory.updateReply(threadId, replyId, answer, true)
                    },
                    onActionResult = { name, message, succeeded ->
                        conversationHistory.recordReplyAction(threadId, replyId,
                            com.battlesbudz.jarvis.v2.chat.ActionReceipt(name, message, succeeded))
                    }, onLiveInference = { submittedAt, firstTokenAt, tokensPerSecond, durable ->
                        conversationHistory.updateReplyMetrics(threadId, replyId, durable = durable) { current ->
                            var updated = current
                            submittedAt?.let { updated = updated.submitted(it) }
                            firstTokenAt?.let { updated = updated.firstRawToken(it) }
                            if (tokensPerSecond != null && tokensPerSecond.isFinite())
                                updated = updated.copy(estimatedTokensPerSecond = tokensPerSecond)
                            updated
                        }
                        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.updateLiveMetrics(replyId, threadId) { metrics ->
                            var updated = metrics
                            submittedAt?.let { updated = updated.submitted(it) }
                            firstTokenAt?.let { updated = updated.firstText(it) }
                            if (tokensPerSecond != null && tokensPerSecond.isFinite()) updated = updated.copy(estimatedTokensPerSecond = tokensPerSecond)
                            updated
                        }
                    },
                    joinUserSteering = {
                        capsuleProducers.joinSteers(threadId, null).joinToString("\n") { it.text }.takeIf { it.isNotBlank() }
                    },
                    // Discarded-turn signal (M7): the turn persisted
                    // nothing, so close out its in-flight reply row
                    // instead of leaving a permanently incomplete entry.
                    onTurnDiscarded = {
                        capsuleProducers.cancelSteers(threadId)
                        conversationHistory.updateReply(threadId, replyId,
                            synchronized(response) { response.toString() }
                                .ifBlank { "The response was interrupted. Please try again." }, true)
                    })
                conversationJob?.join()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                capsuleProducers.cancelSteers(threadId)
                conversationHistory.updateReply(threadId, replyId,
                    response.toString().ifBlank { "The response was interrupted. Please try again." }, true)
                throw cancelled
            } catch (error: Exception) {
                conversationHistory.updateReply(threadId, replyId,
                    response.toString().ifBlank { "The response was interrupted. Please try again." }, false)
            } finally {
                // Completion is posted before this callback on the same main queue.
                mainHandler.post { synchronized(chatTurnLock) { enqueueLateSteers(threadId); finishChatTurnLocked() } }
            }
        }
        return null
    }

    private fun chatTurnBusyLocked() = chatBusy.value || voiceTurnJob?.isCompleted == false ||
        conversationJob?.isCompleted == false || acceptedVoiceActions.hasUnfinished() ||
        ConversationWork.activeJobs.get() != 0 || modelStore.isModelOperationActive()

    private fun startTargetedTurn(item: QueuedChatTurn) {
        val history = conversationHistory.contextBefore(item.threadId, item.userMessageId)
        val replyId = item.replyId
        val capturedAtMs = System.currentTimeMillis()
        runtimeScope.launch {
            val response = StringBuilder()
            try {
                withContext(Dispatchers.IO) {
                    captureFinalMemory(item.userMessageId, item.threadId, null,
                        if (item.attachment?.kind == com.battlesbudz.jarvis.v2.chat.AttachmentKind.AUDIO) ConversationMemorySource.VOICE else ConversationMemorySource.TEXT,
                        item.text, capturedAtMs)
                }
                shortTermContext.clear(); resetNativeConversation()
                val started = runConversationInternal(item.text, history,
                    item.attachment?.takeIf { it.kind == com.battlesbudz.jarvis.v2.chat.AttachmentKind.IMAGE }?.let { android.net.Uri.parse(it.uri) },
                    replyIdentity = replyId, conversationIdentity = item.threadId,
                    audioUri = item.attachment?.takeIf { it.kind == com.battlesbudz.jarvis.v2.chat.AttachmentKind.AUDIO }?.let { android.net.Uri.parse(it.uri) },
                    onToken = { token -> synchronized(response) { response.append(token); conversationHistory.updateReply(item.threadId, replyId, response.toString(), false) } },
                    onComplete = { answer -> conversationHistory.updateReply(item.threadId, replyId, answer, true) },
                    joinUserSteering = {
                        capsuleProducers.joinSteers(item.threadId, null).joinToString("\n") { it.text }
                            .takeIf { it.isNotBlank() }
                    },
                    onActionResult = { name, message, succeeded -> conversationHistory.recordReplyAction(item.threadId, replyId,
                        com.battlesbudz.jarvis.v2.chat.ActionReceipt(name, message, succeeded)) },
                    onTurnDiscarded = {
                        capsuleProducers.cancelSteers(item.threadId)
                        conversationHistory.updateReply(item.threadId, replyId,
                            synchronized(response) { response.toString() }.ifBlank { "The response was interrupted. Please try again." }, true)
                    })
                if (started == null) {
                    conversationHistory.updateReply(item.threadId, replyId,
                        "This queued message could not start because the model is busy. Please try again.", true)
                } else started.join()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                capsuleProducers.cancelSteers(item.threadId)
                conversationHistory.updateReply(item.threadId, replyId, "The response was interrupted. Please try again.", true)
                throw cancelled
            } catch (_: Exception) {
                conversationHistory.updateReply(item.threadId, replyId,
                    synchronized(response) { response.toString() }.ifBlank { "This queued message could not be answered. Please try again." }, true)
            } finally {
                mainHandler.post {
                    chatBusy.value = false
                    synchronized(chatTurnLock) {
                        enqueueLateSteers(item.threadId)
                        finishChatTurnLocked()
                    }
                }
            }
        }
    }

    private fun finishChatTurn() = synchronized(chatTurnLock) { finishChatTurnLocked() }
    private fun enqueueLateSteers(threadId: String) {
        val late = capsuleProducers.snapshot.value.steers.filter {
            it.conversationId == threadId && it.state == com.battlesbudz.jarvis.v2.capsule.SteerState.Received
        }.sortedBy { it.sequence }
        late.forEach { note ->
            capsuleProducers.markSteerNext(note.id)
            val id = conversationHistory.appendUserTo(threadId, note.text)
            if (id != null) {
                val item = QueuedChatTurn(threadId, note.text, null, id)
                conversationHistory.updateReply(threadId, item.replyId, "", false)
                targetedTurns.append(item)
            }
        }
    }
    private fun finishChatTurnLocked() {
        chatBusy.value = false
        if (targetedTurns.isEmpty()) { activeChatThreadId = null; return }
        val next = targetedTurns.takeNext() ?: run { activeChatThreadId = null; return }
        activeChatThreadId = next.threadId
        chatBusy.value = true
        startTargetedTurn(next)
    }
    private fun scheduleTargetDrainIfNeeded() {
        if (waitingForRuntimeIdle) return
        waitingForRuntimeIdle = true
        runtimeScope.launch {
            while (true) {
                kotlinx.coroutines.delay(200)
                synchronized(chatTurnLock) {
                    if (targetedTurns.isEmpty()) { waitingForRuntimeIdle = false; return@launch }
                    if (!chatTurnBusyLocked()) {
                        waitingForRuntimeIdle = false
                        val next = targetedTurns.takeNext() ?: return@synchronized
                        activeChatThreadId = next.threadId; chatBusy.value = true; startTargetedTurn(next)
                        return@launch
                    }
                }
            }
        }
    }

    /**
     * Start a private (incognito) conversation. Nothing from this thread is
     * persisted: no history file, no M6 capture, no memory writes. Approved
     * memories remain readable — only writes are blocked.
     */
    fun newPrivateConversation(): String? {
        if (chatBusy.value || voiceSessionArmed || voiceTurnJob?.isCompleted == false ||
            acceptedVoiceActions.hasUnfinished() || ConversationWork.activeJobs.get() != 0 || modelStore.isModelOperationActive())
            return "Finish the current response or voice session first."
        conversationHistory.newPrivateConversation()
        resetConversationContext()
        return null
    }

    fun selectConversation(id: String? = null): String? {
        if (chatBusy.value || voiceSessionArmed || voiceTurnJob?.isCompleted == false ||
            acceptedVoiceActions.hasUnfinished() || ConversationWork.activeJobs.get() != 0 || modelStore.isModelOperationActive())
            return "Finish the current response or voice session first."
        if (id == null) conversationHistory.newConversation() else conversationHistory.select(id)
        resetConversationContext()
        return null
    }

    private fun resetConversationContext() {
        shortTermContext.clear()
        turnOrchestrator.reset()
        nativeConversationHasContext = false
        sessionPreferences.edit().remove(ConversationPolicy.SHORT_TERM_SUMMARY_KEY).apply()
    }

    /**
     * Delete a conversation thread. Blocked while a turn is in flight so a
     * delete can never race an in-progress write. Returns an error message,
     * or null on success.
     */
    fun deleteConversation(id: String): String? {
        if (chatBusy.value || voiceSessionArmed || voiceTurnJob?.isCompleted == false ||
            acceptedVoiceActions.hasUnfinished() || ConversationWork.activeJobs.get() != 0 || modelStore.isModelOperationActive())
            return "Finish the current response or voice session first."
        return if (conversationHistory.deleteConversation(id)) null
        else "That conversation is already gone."
    }

    internal val pendantLink by lazy {
        com.battlesbudz.jarvis.v2.pendant.PendantLinkOwner(
            applicationContext, runtimeScope, diagnosticRecorder::recordImportant
        ) { action -> onPendantAction(action) }.also { owner ->
            com.battlesbudz.jarvis.v2.pendant.PendantRuntime.owner = owner
            runtimeScope.launch {
                var shown: String? = null
                phoneTasks.collect { journal ->
                    val waiting = journal?.attempts?.firstOrNull {
                        it.state == com.battlesbudz.jarvis.v2.actions.ToolTaskState.WAITING_APPROVAL
                    }
                    if (waiting == null) {
                        if (shown != null) owner.clearApproval()
                        shown = null
                    } else if (waiting.id != shown) {
                        shown = waiting.id
                        owner.showApproval(
                            waiting.id.hashCode() and 0xFFFF,
                            pendantApprovalPrompt(waiting.request),
                        )
                    }
                }
            }
        }
    }
    private val runtimeVoiceResources by lazy {
        RuntimeVoiceResources(applicationContext, runtimeScope,
            recordDiagnostic = diagnosticRecorder::recordImportant,
            onLevel = { com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.level.value = it })
    }
    private val callResources get() = runtimeVoiceResources.resources
    private val latestStatus get() = voiceCallState.latestStatus
    private val pendingVoiceCorrection get() = voiceCallState.pendingVoiceCorrection
    private val callInputQueue get() = voiceCallState.inputQueue
    private val pendingTypedHandoff get() = voiceCallState.pendingTypedHandoff
    private val resumeCommandCue get() = voiceCallState.resumeCommandCue
    internal fun freshMemoryTurnContext(query: String, maxChars: Int,
                                        maxEntryChars: Int = Int.MAX_VALUE): MemoryTurnContext? =
        memoryCoordinator.freshMemoryTurnContext(query, maxChars, maxEntryChars)
    internal fun adoptMemoryState(context: MemoryTurnContext): Boolean = memoryCoordinator.adoptMemoryState(context)
    internal fun isMemoryTurnCurrent(context: MemoryTurnContext): Boolean = memoryCoordinator.isMemoryTurnCurrent(context)
    internal fun consumeMemoryHistoryCutoff(): Boolean = memoryCoordinator.consumeMemoryHistoryCutoff()
    private fun captureFinalMemory(eventId: String, conversationId: String, callId: String?,
                                   source: ConversationMemorySource, text: String, capturedAtMs: Long): Boolean {
        // Private mode: memory reads stay on, but nothing is ever written.
        if (conversationHistory.isCurrentPrivate()) return false
        return memoryCoordinator.captureFinalMemory(eventId, conversationId, callId, source, text, capturedAtMs)
    }
    /**
     * Automatic-memory queueing for completed turns (the chat completion wrapper and
     * the voice stages share this one port). Private mode writes nothing, mirroring
     * [captureFinalMemory]'s early return. Fire-and-forget on IO: queueing a candidate
     * must never break or block the turn that produced it.
     */
    private fun captureAutoMemory(eventId: String, source: AutoMemorySource, text: String, capturedAtMs: Long) {
        if (conversationHistory.isCurrentPrivate()) return
        runtimeScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                AndroidMemoryOs.automaticMemory(this@JarvisRuntime).capture(
                    CandidateInput(eventId, source, text, capturedAtMs))
            } catch (_: Exception) {
                // Auto-memory must never break a turn.
            }
        }
    }
    internal fun takeMemoryCaptureReceipt(text: String): com.battlesbudz.jarvis.v2.memory.ConversationMemoryResult? =
        memoryCoordinator.takeMemoryCaptureReceipt(text)

    fun onMicrophoneInterruption(interrupted: Boolean, reason: String) {
        activeVoiceOutput?.setInterrupted(interrupted)
        if (interrupted) {
            activeVoiceCapture?.yieldMicrophone()
            runtimeScope.launch { callResources.closeMicrophone(com.battlesbudz.jarvis.v2.voice.MicrophoneBusyException()) }
        }
        if (interrupted) runtimeScope.launch(Dispatchers.IO) {
            runCatching { voiceSessionController.flushCheckpoint() }
                .onFailure { diagnosticRecorder.recordImportant("Voice checkpoint handoff flush failed: ${it.javaClass.simpleName}") }
        }
        diagnosticRecorder.recordImportant("Microphone ${if (interrupted) "suspended" else "available"}: call=${voiceSessionController.currentCallId()} phase=$latestStatus $reason")
        if (!voiceSessionArmed) return
        if (interrupted) {
            if (voiceSessionController.currentCallId() == null) returnToWakeCuePending.set(true)
            else resumeCommandCue.set(true)
            com.battlesbudz.jarvis.v2.voice.VoiceCallService.updateStatus("Paused — microphone held by ${com.battlesbudz.jarvis.v2.voice.MicrophoneHandoff.holderText()}; session retained.")
        } else if (!com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.paused.value) {
            com.battlesbudz.jarvis.v2.voice.VoiceCallService.updateStatus(latestStatus)
        }
    }
    /** Shared native state is read only under the existing exclusive conversation/model lease. */
    private val nativeSessionState = object : ConversationSessionState {
        override var engine: LiteRtLmEngine?
            get() = conversationEngine
            set(value) { conversationEngine = value }
        override var hasContext: Boolean
            get() = nativeConversationHasContext
            set(value) { nativeConversationHasContext = value }
        override var characters: Int
            get() = conversationCharacters
            set(value) { conversationCharacters = value }
    }
    internal val pipelineBenchmarks by lazy {
        PipelineBenchmarks(inputs = {
            val selected = modelStore.selectedModel()
            PipelineBenchmarkInput(selected, modelStore.fileFor(selected).length(), conversationHistory.current.value.id)
        }, store = pipelineBenchmarkStore, batteryPercent = {
            getSystemService(android.os.BatteryManager::class.java)
                .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        })
    }
    internal val replyCaptureBenchmark by lazy {
        ReplyCaptureBenchmark(applicationContext, pipelineBenchmarks, pipelineBenchmarkStore,
            currentCallId = { voiceSessionController.currentCallId() }, onFailure = diagnosticRecorder::recordImportant)
    }
    internal fun newPipelineBenchmark(turnId: String, channel: String,
        asr: com.battlesbudz.jarvis.v2.voice.AsrEngine? = null, tts: com.battlesbudz.jarvis.v2.voice.TtsEngine? = null) =
        pipelineBenchmarks.create(turnId, channel, asr, tts)
    internal fun finishPipelineResources(capture: PipelineBenchmarkCapture) = pipelineBenchmarks.finishResources(capture)

    private val conversationMemoryAccess: ConversationMemoryAccess by lazy {
        object : ConversationMemoryAccess {
            override val deliveryFence get() = memoryDeliveryFence
            override fun approvedSnapshot(query: String, maxChars: Int) = freshMemoryTurnContext(query, maxChars)
            override fun adopt(context: MemoryTurnContext) = adoptMemoryState(context)
            override fun clearNativeToken() { nativeMemoryStateToken = null }
            override fun isCurrent(context: MemoryTurnContext) = isMemoryTurnCurrent(context)
            override fun consumeHistoryCutoff() = consumeMemoryHistoryCutoff()
            override fun takeCaptureReceipt(prompt: String) = takeMemoryCaptureReceipt(prompt)
        }
    }
    private val conversationCoordinator by lazy {
        val diagnostics = ConversationDiagnostics(diagnosticRecorder::record, diagnosticRecorder::recordImportant,
            diagnosticRecorder::recordSummary, diagnosticRecorder::recordInferencePrompt)
        val models = ConversationModelSession(nativeSessionState, modelStore::selectedModel,
            modelStore::tryBeginModelOperation, modelStore::endModelOperation, modelStore::verifyIntegrity,
            { modelStore.fileFor(it).path }, modelStore.engineCacheRoot().path, shortTermContext,
            { sessionPreferences.edit().putString(ConversationPolicy.SHORT_TERM_SUMMARY_KEY, it).apply() })
        models.recordResetDiagnostic = diagnostics.summary
        val memory = conversationMemoryAccess
        val references = object : ConversationReferences {
            override suspend fun fetch(query: String) = referenceGrounding.fetchIfRequested(query)?.context
            override fun isInsufficientAnswer(answer: String) = referenceGrounding.isInsufficientAnswer(answer)
            override fun isPrivateLookupBlocked() = conversationHistory.isCurrentPrivate()
        }
        val history = { conversationHistory.contextAfterMemoryCutoff() }
        ConversationCoordinator(runtimeScope, { mainHandler.post(it) }, { conversationHistory.current.value.id }, models,
            ConversationRouting(history, turnOrchestrator, models, { lastPhoneActionStatus },
                { lastPhoneActionStatus = it }, diagnostics,
                frontDoor = { current, previous -> frontDoorClassifier.classify(current, previous) },
                operatedTask = { request, conversationId -> runOperatedTask(request, conversationId) },
                handOverBlockedAction = { step, conversationId ->
                    val policy = com.battlesbudz.jarvis.v2.actions.ActionControlPolicy
                    val reason = if (policy.actionClass(step.request) == com.battlesbudz.jarvis.v2.actions.ActionControlPolicy.ActionClass.PAYMENT)
                        com.battlesbudz.jarvis.v2.capsule.TakeoverReason.Payment
                    else com.battlesbudz.jarvis.v2.capsule.TakeoverReason.Password
                    capsuleProducers.parkTakeover(
                        runKey = "conversation:${conversationId}:${System.nanoTime()}", conversationId = conversationId,
                        reason = reason, message = policy.admissionBlockReason(step.request).orEmpty()) ==
                        com.battlesbudz.jarvis.v2.capsule.ProducerWaitOutcome.Resumed
                }),
            ConversationContextPreparation(history, memory, turnOrchestrator, models, references, diagnostics),
            ConversationGeneration(models, references, promptBuilder, { uri ->
                openConversationAttachment(
                    primary = { contentResolver.openInputStream(uri) },
                    fallback = { contentResolver.openAssetFileDescriptor(uri, "r")?.createInputStream() })
            }, diagnostics,
                appAssets = applicationContext.assets,
                visionServerConfig = { VisionServerSettings.snapshot(applicationContext) },
                replayCapture = { record -> replayTaskStore.record(record) },
                harnessVersion = { harnessStore.current().version },
                callVisualContext = { imageCapable ->
                    com.battlesbudz.jarvis.v2.voice.CallVisualContext.current(imageCapable = imageCapable)
                },
                // M1d: model-proposed screen mutations never auto-dispatch
                // (D23); M4: model-proposed browse_submit never auto-dispatches
                // (D11). Park them for the user's explicit approval.
                onNeedsApproval = { request ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        val conversationId = conversationHistory.current.value.id
                        when {
                            request.name == "browse_submit" -> parkBrowseSubmitForApproval(request, conversationId)
                            request.name == "run_in_sandbox" -> parkSandboxRunForApproval(request, conversationId)
                            else -> parkScreenTaskForApproval(request)
                        }
                    }
                }),
            ConversationRecovery({ reason -> models.resetForConfirmedHistory(reason) }, references,
                factualityVerifier, turnOrchestrator::automaticFallbackQuery, diagnostics),
            promptBuilder, { prompt, entries -> actionIntentRouter.classifyActionIntent(prompt, entries) != null },
            turnOrchestrator::recordResponse,
            createActions = { id, onResult -> ConversationActions(
                executor = { browserRuntime.decorate(AndroidMobileActionExecutor(this, canLaunchDirectly = { activityVisible },
                    onDiagnostic = diagnosticRecorder::recordImportant,
                    sandboxRun = ::runSandboxToolCommand, recipeRun = ::runRecipeToolCommand)) },
                admit = ::admitPhoneTask, execute = ::executePhoneAction, cancelUnfinished = ::cancelPhoneTask,
                conversationId = id, onActionResult = onResult) },
            createBenchmark = { id, channel -> pipelineBenchmarks.create(id, channel) },
            finishOwnedBenchmark = { capture, outcome, callId, failure ->
                pipelineBenchmarks.finishResources(capture)
                capture.finish(outcome, callId = callId, failureCode = failure)?.let { pipelineBenchmarkStore.append(it) }
            }, diagnostics = diagnostics,
            onTurnStarted = agentActivityMonitor::clearFailure, onTurnFailure = ::showAgentFailure,
            beginActivity = { id ->
                val lease = agentActivityMonitor.beginWork(id)
                object : com.battlesbudz.jarvis.v2.conversation.ConversationActivity {
                    override fun progress(publicBlurb: String, sequence: Long) = lease.progress(publicBlurb, sequence)
                    override fun close() = lease.close()
                }
            })
    }
    private val voiceTurns: VoiceTurnRunner by lazy {
        val call = VoiceCallAccess(voiceCallState, voiceSessionController, VoiceCallEvents(
            post = { mainHandler.post(it) }, report = { sessionReport(it) },
            serviceStatus = com.battlesbudz.jarvis.v2.voice.VoiceCallService::updateStatus,
            transcript = { role, text, complete ->
                if (role == "You") com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.liveTranscript.value = if (complete) "" else text
                pendantLink.onSpeech(role, text)
                transcriptListener(role, text, complete)
            }, finished = { finishedListener(it) }, startDiagnostics = ::startVoiceDiagnostics,
            endCall = { endVoiceCall() }, returnToWake = ::returnToWakeListening,
            stopService = ::stopVoiceService, restartTurn = ::runVoiceTurn))
        val conversation = VoiceConversationAccess(VoiceConversationDispatch(::startConversation),
            currentJob = { conversationJob }, resetConversation = { reason -> conversationCoordinator.resetForConfirmedHistory(reason) },
            previewNativeAudioPrompt = conversationCoordinator::previewNativeAudioPrompt)
        val memory = VoiceMemoryAccess(memoryDeliveryFence, voiceMemoryDelivery, ::captureAutoMemory, ::captureFinalMemory)
        val typedInputs = VoiceTypedInputOwnership(call)
        val createLease = { VoiceTurnModelLease(modelStore::tryBeginModelOperation, modelStore::endModelOperation) }
        VoiceTurnRunner(runtimeScope, call, acceptedActionCoordinator, turnOrchestrator,
            historyAfterCutoff = { conversationHistory.contextAfterMemoryCutoff() },
            selectRequest = { typed ->
                val inputMode = com.battlesbudz.jarvis.v2.voice.VoiceInputMode.selected(applicationContext)
                val captionEngine = com.battlesbudz.jarvis.v2.voice.VoiceInputMode.captionEngine(applicationContext)
                val direct = typed == null && inputMode == com.battlesbudz.jarvis.v2.voice.VoiceInputMode.GEMMA_AUDIO
                val recognizer = com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.usesRecognizer(
                    direct, captionEngine != null, false)
                val requestedAsr = if (direct) captionEngine ?: com.battlesbudz.jarvis.v2.voice.AsrEngine.WHISPER
                    else com.battlesbudz.jarvis.v2.voice.AsrEngine.selected(applicationContext)
                val language = com.battlesbudz.jarvis.v2.voice.VoiceLanguage.selected(applicationContext)
                val asr = com.battlesbudz.jarvis.v2.voice.AsrEngine.forLanguage(applicationContext, requestedAsr)
                VoiceTurnRequest(typed, direct, recognizer, asr, ttsComparisonStore.engineForLanguage(language),
                    java.util.UUID.randomUUID().toString())
            }, createObservation = { request ->
                VoiceTurnObservation(request, conversationHistory.current.value.id,
                    pipelineBenchmarkStore, pipelineBenchmarks, diagnosticRecorder, asrComparisonStore, ttsComparisonStore, voiceCallStore)
            }, createModelLease = createLease,
            typedStage = TypedVoiceInputStage(runtimeScope, call, conversation, conversationHistory, memory, createLease,
                modelStore::isModelOperationActive, diagnosticRecorder,
                responseLanguage = { if (com.battlesbudz.jarvis.v2.voice.VoiceLanguage.selected(applicationContext) ==
                    com.battlesbudz.jarvis.v2.voice.VoiceLanguage.FRENCH) "fr" else "en" }), typedInputs = typedInputs,
            preparation = VoiceTurnPreparation(applicationContext, call, nativeSessionState, conversation, modelStore,
                ttsModels, runtimeVoiceResources, conversationHistory,
                VoiceDialogueContext(shortTermContext, turnOrchestrator, sessionPreferences, diagnosticRecorder::recordImportant),
                promptBuilder, memory, diagnosticRecorder,
                earlyPrepFactory = { scope, admit, directAudio ->
                    com.battlesbudz.jarvis.v2.conversation.EarlyTurnPrepper(
                        scope, conversationMemoryAccess,
                        frontDoor = { current, previous -> frontDoorClassifier.classify(current, previous) },
                        contextLimit = { ConversationPrompt.contextLimit(modelStore.selectedModel().contextTokens, false) },
                        admit = admit,
                        log = diagnosticRecorder::recordSummary,
                        directAudio = directAudio
                    )
                })::prepare,
            recognition = VoiceTurnRecognition(call, conversation, runtimeVoiceResources, conversationHistory, memory,
                turnOrchestrator, diagnosticRecorder, asrComparisonStore),
            acceptedReplies = AcceptedVoiceFollowupStage(call, runtimeScope, acceptedActionCoordinator,
                replyCaptureBenchmark, pipelineBenchmarks, runtimeVoiceResources, conversationHistory, memory, turnOrchestrator, diagnosticRecorder,
                silentWork = silentWork, onSilentWorkExit = { silentWorkState.value = false }),
            ordinaryReplies = OrdinaryVoiceReplyStage(call, runtimeScope, conversation, replyCaptureBenchmark,
                runtimeVoiceResources, conversationHistory, memory, turnOrchestrator, diagnosticRecorder, asrComparisonStore),
            finalizer = VoiceTurnFinalizer(call, conversation, nativeSessionState, acceptedActionCoordinator,
                runtimeVoiceResources, memory, turnOrchestrator, typedInputs, diagnosticRecorder), diagnosticRecorder = diagnosticRecorder,
            currentConversationId = { conversationHistory.current.value.id },
            onTurnStarted = agentActivityMonitor::clearFailure,
            onTerminalFailure = ::showAgentFailure)
    }

    internal fun runConversationInternal(
        prompt: String,
        history: List<ChatEntry>,
        imageUri: Uri?,
        onToken: (String) -> Unit,
        onComplete: (String) -> Unit,
        incrementalVoice: com.battlesbudz.jarvis.v2.voice.IncrementalVoiceInput? = null,
        voiceAudio: ByteArray? = null,
        voiceAudioIsComplete: Boolean = true,
        /** Original audio is authoritative; caption text must never route tools or lookup. */
        directVoiceAudio: Boolean = false,
        replyIdentity: String? = null,
        conversationIdentity: String? = null,
        callIdentity: String? = null,
        onLatency: (com.battlesbudz.jarvis.v2.diagnostics.TurnLatency) -> Unit = {},
        onLiveInference: (submittedAtMs: Long?, firstTokenAtMs: Long?, estimatedTokensPerSecond: Double?, durable: Boolean) -> Unit = { _, _, _, _ -> },
        onActionResult: (String, String, Boolean) -> Unit = { _, _, _ -> },
        onPhonePlanFinished: (com.battlesbudz.jarvis.v2.actions.ActionTurnRunner.Outcome) -> Unit = {},
        audioUri: Uri? = null,
        /** A queue admission freezes authorization before it waits for native ownership. */
        frozenActionPlan: com.battlesbudz.jarvis.v2.actions.ActionTurnPlan.Ready? = null,
        /** Frozen final ASR still requires the same source-clause guard as attached voice input. */
        frozenVoiceFinal: Boolean = false,
        /** The call owner holds the one model lease and joins this invocation before restart. */
        callOwned: Boolean = false,
        /** Binds an ordinary answer's exact voice output to its mutation/expiry delivery ticket. */
        onMemoryBound: (com.battlesbudz.jarvis.v2.memory.MemoryDeliveryFence.Ticket, MemoryTurnContext) -> Unit = { _, _ -> },
        benchmarkCapture: com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkCapture? = null,
        /** Discarded-turn signal (M7): the turn ended with nothing persisted. */
        onTurnDiscarded: () -> Unit = {},
        joinUserSteering: () -> String? = { null }
    ): Job? {
        // M6: automatic memory capture, fire-and-forget.
        val autoMemoryOnComplete: (String) -> Unit = { answer ->
            try {
                onComplete(answer)
            } finally {
                val privateTurn = conversationIdentity?.let { id -> conversationHistory.list().firstOrNull { it.id == id }?.isPrivate } == true
                if (!privateTurn) {
                    val source = if (voiceAudio != null || incrementalVoice != null) AutoMemorySource.VOICE else AutoMemorySource.CHAT
                    val captureText = if (answer.isNotBlank()) "$prompt\n$answer" else prompt
                    captureAutoMemory("turn-${System.currentTimeMillis()}-${prompt.hashCode()}", source,
                        captureText, System.currentTimeMillis())
                }
            }
        }
        return startConversation(
            ConversationInvocation(prompt, history, imageUri, incrementalVoice, voiceAudio, voiceAudioIsComplete,
                directVoiceAudio, replyIdentity, conversationIdentity, callIdentity, audioUri,
                frozenActionPlan, frozenVoiceFinal, callOwned, benchmarkCapture,
                joinUserSteering = joinUserSteering),
            ConversationCallbacks(onToken, autoMemoryOnComplete, onLatency, onLiveInference, onActionResult, onPhonePlanFinished, onMemoryBound,
                onTurnDiscarded = onTurnDiscarded))
    }

    /**
     * M6: background automatic-memory evaluation. Runs on a 15-minute loop;
     * each pass only evaluates while Jarvis is idle (no model op, no active
     * work) and [AutomaticMemory.evaluatePending] stops the moment that
     * changes. The queue is file-backed, so a drain on startup picks up
     * anything queued before a process restart.
     */
    private fun startAutoMemoryEvaluation() {
        runtimeScope.launch {
            runAutoMemoryEvaluationPass()
            while (isActive) {
                kotlinx.coroutines.delay(15 * 60 * 1000L)
                runAutoMemoryEvaluationPass()
            }
        }
    }

    private fun runAutoMemoryEvaluationPass() {
        try {
            AndroidMemoryOs.automaticMemory(this).evaluatePending(
                HeuristicMemoryEvaluator(
                    harnessStore.current().memoryEval.saveRelevance,
                    harnessStore.current().memoryEval.saveConfidence),
                isIdle = { !modelStore.isModelOperationActive() && ConversationWork.activeJobs.get() == 0 },
                cancel = NoCancel,
            )
        } catch (_: Exception) {
            // Background memory work must never crash the runtime.
        }
    }

    private fun startConversation(input: ConversationInvocation, callbacks: ConversationCallbacks): Job? =
        conversationCoordinator.start(input, callbacks).also { if (it != null) conversationJob = it }

    fun runVoiceTurn(): Unit = voiceTurns.start()

    fun onServiceStopped() {
        endVoiceCall()
        val previousVoice = voiceTurnJob
        val previousConversation = conversationJob
        runtimeScope.launch {
            previousVoice?.join()
            previousConversation?.join()
            acceptedVoiceActions.awaitIdle()
            if (!voiceSessionArmed && ConversationWork.activeJobs.get() == 0 && modelStore.tryBeginModelOperation()) {
                try {
                    conversationEngine?.close()
                    conversationEngine = null
                    nativeConversationHasContext = false
                } finally { modelStore.endModelOperation() }
            }
        }
    }
    fun endVoiceCall(report: (String) -> Unit = sessionReport) {
        finishVoiceCall(stopSession = true, report = report)
    }

    /** A final farewell ends this call segment; the user-armed wake session stays alive. */
    internal fun returnToWakeListening(expectedCallId: String) {
        if (!voiceSessionArmed || voiceSessionController.currentCallId() != expectedCallId) return
        finishVoiceCall(stopSession = false, report = sessionReport)
    }

    private fun finishVoiceCall(stopSession: Boolean, report: (String) -> Unit) {
        // A failure-path disarm must still close a lingering call record; return only when there is genuinely nothing to end.
        if (!voiceSessionArmed && voiceTurnJob?.isActive != true &&
            voiceSessionController.currentCallId() == null) return
        // Ending a call must also release an armed microphone turn. Otherwise
        // the capture coroutine can survive the UI transition and the next
        // Voice Call cannot acquire the microphone.
        diagnosticRecorder.recordImportant(if (stopSession) "Session stop requested by UI or foreground service."
            else "Voice call ended by farewell; wake session retained. Rearm follows turn cleanup.")
        returnToWakeCuePending.set(!stopSession)
        resumeCommandCue.set(false)
        val endedCallId = voiceSessionController.currentCallId()
        // Typed-turn/farewell paths can bypass the voice-turn finalizer. Revoke
        // only this exact ended call, without waiting for the shadow native worker.
        runtimeVoiceResources.smartTurn.closeCall(endedCallId)
        // The ended call's video capture stops here — capture never survives
        // into passive wake listening. Only the ended call's identity can
        // stop its capture: a stale farewell for an older call is a no-op
        // against a newer call's capture (see CallVisionController). The
        // farewell ends capture outside the video service's command path, so
        // route the new state into its notification update path — otherwise
        // the notification keeps reading "Video on" after the controller is
        // IDLE.
        // Step 5: the ended call's video toggle resets with its capture —
        // the next call segment starts with video off, and the toggle
        // collector stops this call's capture alongside the farewell path.
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnabled.value = false
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnablePending = false
        endedCallId?.let { callId ->
            runCatching {
                com.battlesbudz.jarvis.v2.voice.VideoCallService
                    .refreshVideoStatusAfterFarewell(callId)
            }
        }
        // Close the shared queue gate before inspecting deferred handoffs. A promotion either
        // completed its transfer before this drain, or sees End and cannot create a new handoff.
        callInputQueue.end(endedCallId ?: "").forEach { input ->
            diagnosticRecorder.recordImportant("Typed Voice Call input not processed because call ended: event=${input.id}")
            runCatching { voiceSessionController.recordTerminalInputForCall(input.callId, input.id,
                "Cancelled before processing typed message: ${input.text}") }
        }
        pendingVoiceCorrection.getAndSet(null)?.let { deferred ->
            runCatching { voiceSessionController.appendTranscript("Jarvis", "Cancelled before processing voice follow-up: ${deferred.transcript}") }
        }
        activeContinuousActionSession?.cancelDeferredConversation()?.let { deferred ->
            if (deferred.origin == com.battlesbudz.jarvis.v2.voice.TranscriptOrigin.TYPED) {
                endedCallId?.let { callId -> runCatching { voiceSessionController.recordTerminalInputForCall(callId, deferred.utteranceId,
                    "Cancelled before processing typed message: ${deferred.text}") } }
            } else runCatching { voiceSessionController.appendTranscript("Jarvis", "Cancelled before processing voice follow-up: ${deferred.text}") }
        }
        pendingTypedHandoff.getAndSet(null)?.takeIf { it.callId == endedCallId }?.let { input ->
            runCatching { voiceSessionController.recordTerminalInputForCall(input.callId, input.id,
                "Cancelled before processing typed message: ${input.text}") }
        }
        if (stopSession) {
            voiceSessionArmed = false
            // True session end: the End-call button's sessionAlive gate drops here.
            com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.sessionAlive.value = false
        }
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.paused.value = false
        com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.liveTranscript.value = ""
        val status = if (stopSession) "Jarvis session stopped — microphone off."
            else "Returning to Hey Jarvis — finishing call audio…"
        com.battlesbudz.jarvis.v2.voice.VoiceCallService.updateStatus(status)
        if (stopSession) {
            stopVoiceService()
            runtimeScope.launch { callResources.closeMicrophone() }
        }
        activeVoiceOutput?.stopSpeaking()
        activeContinuousActionSession?.detach()
        activeContinuousActionSession = null // Detached call reports remain durable; never block a new call.
        // A spoken farewell returns through its stage and the exact turn finalizer. Keeping
        // that job alive lets its completion callback rearm after all audio borrowers join.
        if (stopSession) voiceTurnJob?.cancel()
        // End Call detaches microphone/TTS immediately but does not retract a bounded accepted
        // task. Its saved-ID callbacks continue to checkpoint evidence for this original call.
        if (stopSession && !acceptedVoiceActions.hasUnfinished()) conversationJob?.cancel()
        if (stopSession) activeVoiceCapture = null
        runCatching {
            if (voiceSessionController.currentCallId() != null) {
                voiceSessionController.end()
            }
        }.onFailure { report("Voice Call could not be saved: ${it.message ?: "unknown error"}") }
            .onSuccess { report(status) }
    }

    private fun pendantApprovalPrompt(request: com.battlesbudz.jarvis.v2.actions.ActionRequest): String {
        if (request.name == "send_message") {
            val recipient = request.arguments["destination"].orEmpty().ifBlank { "a contact" }
            val preview = request.arguments["message"].orEmpty()
            return if (preview.isBlank()) "Send this message?\n$recipient" else "Send this message?\n$recipient\n$preview"
        }
        return request.description()
    }

    private fun onPendantAction(action: com.battlesbudz.faraday.pendant.gesture.PendantAction) {
        when (action) {
            com.battlesbudz.faraday.pendant.gesture.PendantAction.WAKE,
            com.battlesbudz.faraday.pendant.gesture.PendantAction.ANSWER,
            -> if (!voiceSessionArmed) arm()
            com.battlesbudz.faraday.pendant.gesture.PendantAction.SILENCE,
            com.battlesbudz.faraday.pendant.gesture.PendantAction.DISMISS,
            -> activeVoiceOutput?.stopSpeaking()
            com.battlesbudz.faraday.pendant.gesture.PendantAction.APPROVE,
            com.battlesbudz.faraday.pendant.gesture.PendantAction.DECLINE,
            -> {
                val waiting = phoneTasks.value?.attempts?.firstOrNull {
                    it.state == com.battlesbudz.jarvis.v2.actions.ToolTaskState.WAITING_APPROVAL
                } ?: return
                phoneTaskAction(
                    waiting.id, waiting.generation,
                    if (action == com.battlesbudz.faraday.pendant.gesture.PendantAction.APPROVE) "approve" else "deny",
                )
                pendantLink.clearApproval()
            }
            else -> diagnosticRecorder.record("Pendant action $action")
        }
    }

    internal fun startVoiceDiagnostics(label: String) {
        if (label.startsWith("Voice Call ")) com.battlesbudz.jarvis.v2.voice.LiveCallAudioEvidence.begin(label)
        com.battlesbudz.jarvis.v2.voice.MicrophoneHandoff.clearDiagnostics()
        asrComparisonStore.clearDiagnostics()
        ttsComparisonStore.clearDiagnostics()
        diagnosticRecorder.startSession(label, voiceSessionController.currentConversationId())
    }

    private fun stopVoiceService() {
        com.battlesbudz.jarvis.v2.voice.LiveCallAudioEvidence.finish()
        stopService(android.content.Intent(this, com.battlesbudz.jarvis.v2.voice.VoiceCallService::class.java))
    }

    /** Reset the native conversation without tearing down the initialized Engine. */
    internal suspend fun resetNativeConversation() {
        conversationCoordinator.resetForConfirmedHistory("runtime_voice_reset")
        nativeConversationHasContext = false
        conversationCharacters = 0
    }

    companion object {
        @Volatile private var instance: JarvisRuntime? = null
        fun get(context: android.content.Context): JarvisRuntime = instance ?: synchronized(this) {
            instance ?: JarvisRuntime(context.applicationContext).also { instance = it }
        }

        /**
         * The live runtime without creating one: null until the app has
         * built it. Background owners (the memory dream) read shared
         * state through this so a scheduled pass never spins up the
         * whole runtime just to learn that no engine is resident.
         */
        fun peekInstance(): JarvisRuntime? = instance

        init {
            // The dream pass reaches the shared engine slot only through
            // this narrow bridge (composition owns runtime access).
            EngineSlot.access = RuntimeEngineSlotAccess
        }
    }
}

/**
 * The dream pass's bridge to this runtime's engine slot; see [EngineSlot].
 * Reads resolve the live instance without creating one; only an actual
 * judge load builds the runtime, because the loaded engine has to live
 * in its slot.
 */
private object RuntimeEngineSlotAccess : EngineSlot.Access {
    override fun engineLoaded(): Boolean =
        JarvisRuntime.peekInstance()?.conversationEngine != null

    override fun sessionActive(): Boolean {
        val runtime = JarvisRuntime.peekInstance() ?: return false
        return runtime.voiceSessionArmed || runtime.voiceSessionController.currentCallId() != null
    }

    override suspend fun loadJudgeEngine(
        app: android.content.Context,
        spec: LocalModelSpec,
        store: ModelStore,
    ): LocalModelEngine {
        val runtime = JarvisRuntime.get(app)
        check(runtime.conversationEngine == null) { "dream_engine_slot_occupied" }
        val engine = LiteRtLmEngineFactory.createInitialized(
            modelId = spec.id,
            modelPath = store.fileFor(spec).path,
            cacheDir = store.engineCacheRoot().path,
            useGpu = spec.recommendedGpu,
            tools = emptyList(),
            visionEnabled = false,
            audioEnabled = false,
        )
        runtime.conversationEngine = engine
        runtime.nativeConversationHasContext = false
        runtime.conversationCharacters = 0
        return engine
    }

    override suspend fun unloadJudgeEngine() {
        val runtime = JarvisRuntime.peekInstance() ?: return
        val engine = runtime.conversationEngine ?: return
        // Clear the slot before closing, so nothing can pick up an
        // engine that is already on its way down.
        runtime.conversationEngine = null
        runtime.nativeConversationHasContext = false
        runtime.conversationCharacters = 0
        runCatching { engine.close() }
    }
}
