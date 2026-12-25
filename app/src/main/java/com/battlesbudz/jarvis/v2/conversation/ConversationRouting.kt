package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.BuildConfig
import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.actions.ActionControlPolicy
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.actions.ActionTurnRunner
import com.battlesbudz.jarvis.v2.actions.OperatedTaskFormation
import com.battlesbudz.jarvis.v2.actions.OperatedTaskOutcome
import com.battlesbudz.jarvis.v2.actions.OperatedTaskRequest
import com.battlesbudz.jarvis.v2.actions.PhoneActionStatus
import com.battlesbudz.jarvis.v2.actions.PhoneActionStatusReply
import com.battlesbudz.jarvis.v2.ai.TurnKind
import com.battlesbudz.jarvis.v2.ai.TurnOrchestrator
import com.battlesbudz.jarvis.v2.ai.TurnPlan
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome
import com.battlesbudz.jarvis.v2.voice.FinalVoiceToolGuard
import com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy
import com.battlesbudz.jarvis.v2.voice.IncrementalVoiceInput

/** Resolved user text drives routing; the generation prompt stays independently supplied. */
internal data class ConversationTurnRequest(
    val prompt: String,
    val asrTranscript: String?,
    val history: List<ChatEntry>,
    val conversationId: String,
    val imageAttached: Boolean,
    val audioAttached: Boolean,
    val voiceAttached: Boolean,
    val directVoiceAudio: Boolean,
    val incrementalVoice: IncrementalVoiceInput?,
    val frozenActionPlan: ActionTurnPlan.Ready?,
    val frozenVoiceFinal: Boolean,
    val earlyPrep: EarlyTurnPrepResult? = null,
    val recognizedText: String? = null,
    val speakerActionEligible: Boolean = true,
    /** Full transcript of a just-dropped near-miss turn in this call, if any. */
    val recentTurnText: String? = null
)

internal data class RoutedConversation(
    val history: List<ChatEntry>,
    val plan: TurnPlan,
    val actionPlan: ActionTurnPlan,
    val textInput: IncrementalVoiceInput?,
    val frontDoor: FrontDoorVerdict? = null
)

/**
 * Closest pure seam for the front-door-to-operated junction. An explicit
 * multi-step app-search grammar ("open YouTube and search for lofi beats")
 * is deterministic directed speech: it dispatches to the operated loop
 * even when the single-action planner formed an open_app step, rejected
 * the search clause, or the classifier wavered. Message sends keep the
 * stricter NotAction + ACT gate they shipped with.
 */
internal fun operatedTaskCandidate(actionPlan: ActionTurnPlan, verdict: FrontDoorVerdict?, text: String): OperatedTaskRequest? {
    val formed = OperatedTaskFormation.form(text) ?: return null
    return when (formed.kind) {
        OperatedTaskRequest.Kind.APP_SEARCH -> formed
        OperatedTaskRequest.Kind.SEND_MESSAGE ->
            if (actionPlan is ActionTurnPlan.NotAction && verdict?.actIntended == true) formed else null
    }
}

/** True when [current] is a fragment/repeat of the retained [recent] turn. */
internal fun isFragmentOfRecent(current: String, recent: String?): Boolean {
    val recentWords = recent?.lowercase()?.split(Regex("[^a-z0-9]+"))?.filter { it.isNotBlank() } ?: return false
    val currentWords = current.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
    if (currentWords.isEmpty() || currentWords.size > 4 || recentWords.size <= currentWords.size) return false
    return recentWords.take(currentWords.size) == currentWords ||
        currentWords.all { it in recentWords }
}

/** Same production junction, exposed as a narrow suspend seam for deterministic routing tests. */
internal suspend fun startOperatedTaskIfEligible(
    actionPlan: ActionTurnPlan,
    verdict: FrontDoorVerdict?,
    text: String,
    conversationId: String,
    starter: suspend (OperatedTaskRequest, String) -> OperatedTaskOutcome?,
    speakerActionEligible: Boolean = true,
    onBlocked: () -> Unit = {},
): Pair<OperatedTaskRequest, OperatedTaskOutcome?>? {
    val task = operatedTaskCandidate(actionPlan, verdict, text) ?: return null
    if (!speakerActionEligible) { onBlocked(); return null }
    return task to starter(task, conversationId)
}

/** Keeps absent recognition distinct from a present decode with no words. */
internal suspend fun directAudioCaptionVerdict(asrTranscript: String?,
    classify: suspend (String) -> FrontDoorVerdict?): FrontDoorVerdict? {
    val text = asrTranscript?.takeIf { com.battlesbudz.jarvis.v2.voice.VoiceTranscriptResolver.hasTranscript(it) }
    if (text != null) return classify(text)
    if (asrTranscript == null) return null
    return FrontDoorVerdict(FrontDoorDecision("nonverbal_caption", 0.0, 0.0, 0.0,
        toolsOffered = false, actIntended = false, discussionConfident = false,
        vetoConfident = false, windowUpgraded = false), cold = false, source = "caption_gate")
}

internal fun directAudioAllowsTools(frontDoor: FrontDoorVerdict?): Boolean =
    frontDoor == null || frontDoor.toolsOffered && !frontDoor.cold
/** Authoritative literal-action routing before approved memory, reference lookup or inference. */
internal class ConversationRouting(
    private val historyAfterCutoff: () -> List<ChatEntry>,
    private val turnOrchestrator: TurnOrchestrator,
    private val modelSession: ConversationModelSession,
    private val readPhoneStatus: () -> PhoneActionStatus?,
    private val savePhoneStatus: (PhoneActionStatus) -> Unit,
    private val diagnostics: ConversationDiagnostics,
    private val frontDoor: suspend (current: String, previousUser: String?) -> FrontDoorVerdict? = { _, _ -> null },
    private val operatedTask: suspend (OperatedTaskRequest, conversationId: String) -> OperatedTaskOutcome? = { _, _ -> null },
    private val handOverBlockedAction: suspend (ActionTurnPlan.Step, String) -> Boolean = { _, _ -> false },
) {
    /** Null means this stage already published a terminal shortcut/rejection. */
    suspend fun route(request: ConversationTurnRequest, reply: ConversationReply,
                      phoneActions: ConversationActions,
                      onPhonePlanFinished: (ActionTurnRunner.Outcome) -> Unit): RoutedConversation? {
        val prompt = request.prompt
        val planningText = if (request.directVoiceAudio)
            (request.recognizedText ?: request.asrTranscript).orEmpty() else prompt
        val recordPrompt = if (request.directVoiceAudio) "[Audio-only request]" else prompt
        val history = request.history
        val benchmark = reply.benchmark
        val postFinish = reply::postFinish
        // Shared rejection tail: mark the benchmark, close any incremental
        // voice input, and reset the model session before publishing.
        // Suspend: close() and modelSession.reset() are suspend functions,
        // and route() itself is suspend — the local fun must be too.
        suspend fun rejectPlan(failure: String) {
            reply.outcome = PipelineBenchmarkOutcome.REJECTED
            reply.failure = failure
            request.incrementalVoice?.close()
            modelSession.reset()
        }
        // All routing, recall, and summaries must observe the persistent post-memory
        // boundary. Visible transcript stays intact; only prompt context is filtered.
        var safeHistory = historyAfterCutoff().filterNot {
            request.directVoiceAudio && GemmaAudioInputPolicy.isPendingTranscript(it.role, it.text)
        }
        val turnPlan = if (request.imageAttached || request.audioAttached)
            TurnPlan(TurnKind.NORMAL_CHAT)
            else turnOrchestrator.plan(planningText, safeHistory.map { it.role to it.text })
        // Parse the completed request before any direct shortcut, lookup, or model side effect.
        val requestedActionPlan = request.frozenActionPlan ?: turnPlan.actionPlan
        diagnostics.record("Action route plan=${requestedActionPlan.javaClass.simpleName} " +
            "steps=${(requestedActionPlan as? ActionTurnPlan.Ready)?.steps?.map { it.request.name } ?: emptyList<String>()} " +
            "lookup=${turnPlan.lookupQuery != null} " +
            "build=${BuildConfig.VERSION_CODE} userText=${recordPrompt.take(1000)} " +
            "condition=${(requestedActionPlan as? ActionTurnPlan.Ready)?.batteryCondition} " +
            "reason=${(requestedActionPlan as? ActionTurnPlan.Rejected)?.reason}")
        // Multi-step operated tasks dispatch before the single-action
        // planner can reject the second clause ("search for ...") and
        // before generation can reduce the request to one open_app call.
        // Direct-audio voice turns are included: the ASR transcript (or a
        // retained just-dropped full command that this turn repeats as a
        // fragment, e.g. Whisper returning only "Open") is the routing
        // text, while Gemma's audio hearing is no longer the only witness.
        val operatedText = when {
            OperatedTaskFormation.form(planningText) != null -> planningText
            isFragmentOfRecent(planningText, request.recentTurnText) -> request.recentTurnText.orEmpty()
            else -> planningText
        }
        val earlyOperated = if (request.imageAttached || request.audioAttached) null
            else operatedTaskCandidate(requestedActionPlan, null, operatedText)
                ?.takeIf { it.kind == OperatedTaskRequest.Kind.APP_SEARCH }
        if (earlyOperated != null) {
            if (!request.speakerActionEligible) {
                diagnostics.record("speaker_gate operated_blocked kind=${earlyOperated.kind} app=${earlyOperated.appName}")
                rejectPlan("speaker_action_blocked")
                postFinish("I heard you, but I could not verify your voice well enough to run phone actions in this call, so I did not open ${earlyOperated.appName}. Please say it again.")
                return null
            }
            val outcome = operatedTask(earlyOperated, request.conversationId)
            if (outcome != null) {
                if (outcome !is OperatedTaskOutcome.Completed) {
                    reply.outcome = PipelineBenchmarkOutcome.ERROR
                    reply.failure = "operated_task_${outcome.javaClass.simpleName.lowercase()}"
                }
                request.incrementalVoice?.close()
                modelSession.reset()
                savePhoneStatus(PhoneActionStatus(request.conversationId, operatedText, outcome.message))
                turnOrchestrator.recordResponse(operatedText, outcome.message, turnPlan)
                diagnostics.important("Operated route kind=${earlyOperated.kind} app=${earlyOperated.appName} query=${earlyOperated.query} " +
                    "outcome=${outcome.javaClass.simpleName} message=${outcome.message}")
                postFinish(outcome.message)
                return null
            }
            diagnostics.record("Operated route kind=${earlyOperated.kind} app=${earlyOperated.appName} outcome=not_wired fallthrough=generation")
        }
        if (requestedActionPlan is ActionTurnPlan.Rejected) {
            rejectPlan("action_plan_rejected")
            val rejection = requestedActionPlan.reason
            turnOrchestrator.recordResponse(planningText, rejection, turnPlan)
            postFinish(rejection)
            return null
        }
        val guardedFrozenVoicePlan = requestedActionPlan as? ActionTurnPlan.Ready
        val policyBlockedStep = guardedFrozenVoicePlan?.steps?.firstOrNull {
            ActionControlPolicy.admissionBlockReason(it.request) != null
        }
        if (policyBlockedStep != null) {
            rejectPlan("action_policy_rejected")
            val message = ActionControlPolicy.admissionBlockReason(policyBlockedStep.request).orEmpty()
            val resumed = handOverBlockedAction(policyBlockedStep, request.conversationId)
            postFinish(if (resumed) "You handled that step. I did not enter payment or password details, and the blocked action was not run. Tell me what you’d like to do next."
                else message)
            return null
        }
        if (request.frozenVoiceFinal && guardedFrozenVoicePlan != null &&
            !stepsAllowed(guardedFrozenVoicePlan)) {
            rejectPlan("final_voice_guard_rejected")
            val rejection = "I couldn't verify that final spoken phone request. Please say it again."
            diagnostics.important("Voice action rejected: final source-clause guard failed")
            postFinish(rejection)
            return null
        }
        var preparedTextInput = request.incrementalVoice?.takeIf { !request.imageAttached && requestedActionPlan !is ActionTurnPlan.Ready }
        if (preparedTextInput == null) request.incrementalVoice?.close()
        // The whole literal request is validated before any effect. Text and final voice
        // use the same native path, including models which do not emit function calls.
        if (guardedFrozenVoicePlan != null && !request.directVoiceAudio) {
            val plan = guardedFrozenVoicePlan
            if ((request.voiceAttached || request.frozenVoiceFinal) && !stepsAllowed(plan)) {
                postFinish("I couldn't verify that final spoken phone request. Please say it again.")
                return null
            }
            modelSession.reset()
            val outcome = phoneActions.runValidated(plan, benchmark)
            if (!outcome.completed) {
                reply.outcome = PipelineBenchmarkOutcome.ERROR
                reply.failure = "tool_execution_incomplete"
            }
            savePhoneStatus(PhoneActionStatus(
                request.conversationId, planningText, outcome.message))
            onPhonePlanFinished(outcome)
            diagnostics.important("Action turn\nbuild=${BuildConfig.VERSION_CODE} userText=${recordPrompt.take(1000)}\n" +
                "steps=${plan.steps.map { it.request }} condition=${plan.batteryCondition} matched=${outcome.conditionMatched}\n" +
                "conditionResult=${outcome.conditionResult?.message}\n" +
                "receipts=${outcome.receipts.map { it.request to (it.result.outcome to it.result.message) }}\n" +
                "completed=${outcome.completed} result=${outcome.message}")
            turnOrchestrator.recordResponse(planningText, outcome.message, turnPlan)
            postFinish(outcome.message)
            return null
        }
        val phoneStatusReply = if (!request.directVoiceAudio && !request.imageAttached && !request.audioAttached)
            PhoneActionStatusReply.resolve(prompt, request.conversationId,
                history.map { it.role to it.text }, readPhoneStatus()) else null
        if (phoneStatusReply != null) {
            request.incrementalVoice?.close()
            modelSession.reset()
            diagnostics.important("Phone status follow-up: source=executor_receipt modelInvoked=false")
            postFinish(phoneStatusReply)
            return null
        }
        if (!modelSession.verifyIntegrity()) {
            request.incrementalVoice?.close()
            modelSession.close()
            error("The selected model file changed or failed integrity verification. Re-import it.")
        }
        // Sandbox Phase 2: an explicit sandbox request with no deterministic
        // plan arms the model-proposal channel. The plan carries a single
        // intent-marker step (run_in_sandbox with an empty command) whose
        // only jobs are to enable tools for this turn and to name the turn
        // an action turn. The marker can never dispatch: it is not
        // routine-eligible, ActionTurnRunner.same() never matches it, and
        // FinalVoiceToolGuard admits only the empty-command form. Gemma's
        // actual run_in_sandbox calls validate as proposals and park for
        // Battles's exact approval of the command text; the result of this
        // turn is the parked receipt, exactly like a proposed screen tap.
        // When the request dictates a literal command, routing retains the
        // user's verbatim span so generation can skip inference and park it
        // directly through the same approval path.
        val actionPlan = if (requestedActionPlan is ActionTurnPlan.NotAction &&
            !request.directVoiceAudio &&
            !request.imageAttached && !request.audioAttached &&
            com.battlesbudz.jarvis.v2.actions.ActionRequestText.sandboxRunRequest(planningText)) {
            val literalCommand = com.battlesbudz.jarvis.v2.actions.ActionRequestText.sandboxLiteralCommand(planningText)
            diagnostics.record("Sandbox tool channel armed by explicit sandbox request: " +
                if (literalCommand != null) "literal command parks for exact approval without model inference."
                else "a model-composed proposal parks for exact approval.")
            literalCommand
                ?.let { literal ->
                    diagnostics.record("Sandbox dictated command extracted verbatim: " +
                        "parked command chars=${literal.length}")
                }
            ActionTurnPlan.Ready(listOf(ActionTurnPlan.Step(
                com.battlesbudz.jarvis.v2.actions.ActionRequest(
                    "run_in_sandbox", mapOf("command" to "")), planningText)))
        } else requestedActionPlan
        // Keep a present-but-empty ASR result distinct from absent ASR. The
        // caption gate turns empty/non-word machine output into a no-tools
        // verdict before it can reach the classifier.
        val classifierText = if (request.directVoiceAudio) request.asrTranscript else request.prompt
        val frontDoorVerdict = if ((request.directVoiceAudio || actionPlan is ActionTurnPlan.NotAction) &&
            classifierText != null &&
            !request.imageAttached && !request.audioAttached) {
            val previousUser = safeHistory.lastOrNull { it.role == "You" }?.text
            val earlyPrep = request.earlyPrep
            val earlyMatches = earlyPrep != null && classifierText != null &&
                EarlyPrepMatch.matches(earlyPrep.partialText, classifierText)
            if (earlyPrep != null) {
                when {
                    earlyMatches && earlyPrep.frontDoor != null -> diagnostics.summary(
                        "early_prep frontdoor=used partialChars=${earlyPrep.partialText.length} savedClassifierMs=${earlyPrep.classifierMs}")
                    earlyMatches -> diagnostics.summary("early_prep frontdoor=discarded reason=no_verdict")
                    else -> diagnostics.summary("early_prep frontdoor=discarded reason=diverged")
                }
            }
            val verdict = if (earlyMatches && earlyPrep?.frontDoor != null) earlyPrep.frontDoor
                else if (request.directVoiceAudio) directAudioCaptionVerdict(request.asrTranscript) { text ->
                    frontDoor(text, previousUser)
                } else frontDoor(requireNotNull(classifierText), previousUser)
            verdict?.also { value ->
                val effectiveToolsOffered = if (request.directVoiceAudio)
                    directAudioAllowsTools(value) else value.toolsOffered
                diagnostics.summary(String.format(java.util.Locale.US,
                    "Front door verdict label=%s toolsOffered=%s actIntended=%s discussion=%s source=%s pAct=%.2f pRead=%.2f pChat=%.2f",
                    value.label, effectiveToolsOffered, value.actIntended, value.discussionConfident,
                    value.source, value.pAct, value.pRead, value.pChat))
                if (value.source == "caption_gate") diagnostics.summary(
                    "Front door verdict label=nonverbal_caption toolsOffered=false source=caption_gate")
            }
        } else null
        if (!request.speakerActionEligible && frontDoorVerdict?.actIntended == true) {
            diagnostics.record("speaker_gate action_refused actIntended=true")
            rejectPlan("speaker_action_blocked")
            postFinish("I heard you, but I could not verify your voice well enough to run phone actions in this call, so I did not do that. Please say it again.")
            return null
        }
        // Operated tasks start here for text and direct-audio voice alike;
        // excluding direct audio is what kept voice app-control from ever
        // engaging the operated loop on build 2328.
        val operatedStart = if (earlyOperated != null) null else startOperatedTaskIfEligible(actionPlan, frontDoorVerdict, operatedText,
            request.conversationId, operatedTask, request.speakerActionEligible) {
            diagnostics.record("speaker_gate operated_blocked")
        }
        if (operatedStart != null) {
            val (task, outcome) = operatedStart
            if (outcome != null) {
                if (outcome !is OperatedTaskOutcome.Completed) {
                    reply.outcome = PipelineBenchmarkOutcome.ERROR
                    reply.failure = "operated_task_${outcome.javaClass.simpleName.lowercase()}"
                }
                request.incrementalVoice?.close()
                modelSession.reset()
                savePhoneStatus(PhoneActionStatus(request.conversationId, planningText, outcome.message))
                turnOrchestrator.recordResponse(planningText, outcome.message, turnPlan)
                diagnostics.important("Operated route kind=${task.kind} app=${task.appName} recipient=${task.recipient} " +
                    "outcome=${outcome.javaClass.simpleName} message=${outcome.message}")
                postFinish(outcome.message)
                return null
            }
        }
        return RoutedConversation(safeHistory, turnPlan, actionPlan, preparedTextInput, frontDoorVerdict)
    }

    /** Every step of a final spoken plan must pass the source-clause guard. */
    private fun stepsAllowed(plan: ActionTurnPlan.Ready): Boolean =
        plan.steps.all { FinalVoiceToolGuard.allows(it.sourceClause, it.request.name, it.request.arguments) }
}
