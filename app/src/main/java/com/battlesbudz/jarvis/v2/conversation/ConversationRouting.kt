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
    val comparisonActive: Boolean,
    val incrementalVoice: IncrementalVoiceInput?,
    val frozenActionPlan: ActionTurnPlan.Ready?,
    val frozenVoiceFinal: Boolean,
    val recognizedText: String?,
    val speakerActionEligible: Boolean = true
)

internal data class RoutedConversation(
    val history: List<ChatEntry>,
    val plan: TurnPlan,
    val actionPlan: ActionTurnPlan,
    val textInput: IncrementalVoiceInput?,
    val frontDoor: FrontDoorVerdict? = null
)

/** Closest pure seam for the front-door-to-operated junction. */
internal fun operatedTaskCandidate(actionPlan: ActionTurnPlan, verdict: FrontDoorVerdict?, text: String): OperatedTaskRequest? =
    if (actionPlan is ActionTurnPlan.NotAction && verdict?.actIntended == true)
        OperatedTaskFormation.form(text) else null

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

/** Authoritative literal-action routing before approved memory, reference lookup or inference. */
internal class ConversationRouting(
    private val historyAfterCutoff: () -> List<ChatEntry>,
    private val turnOrchestrator: TurnOrchestrator,
    private val modelSession: ConversationModelSession,
    private val readPhoneStatus: () -> PhoneActionStatus?,
    private val savePhoneStatus: (PhoneActionStatus) -> Unit,
    private val diagnostics: ConversationDiagnostics,
    private val frontDoor: suspend (current: String, previousUser: String?) -> FrontDoorVerdict? = { _, _ -> null },
    private val operatedTask: suspend (OperatedTaskRequest, conversationId: String) -> OperatedTaskOutcome? = { _, _ -> null }
) {
    /** Null means this stage already published a terminal shortcut/rejection. */
    suspend fun route(request: ConversationTurnRequest, reply: ConversationReply,
                      phoneActions: ConversationActions,
                      onPhonePlanFinished: (ActionTurnRunner.Outcome) -> Unit): RoutedConversation? {
        val prompt = request.prompt
        val planningText = if (request.directVoiceAudio) request.recognizedText.orEmpty() else prompt
        val history = request.history
        val benchmark = reply.benchmark
        val postFinish = reply::postFinish
        // All routing, recall, and summaries must observe the persistent post-memory
        // boundary. Visible transcript stays intact; only prompt context is filtered.
        val safeHistory = historyAfterCutoff()
        val turnPlan = if (request.comparisonActive || request.imageAttached || request.audioAttached) TurnPlan(TurnKind.NORMAL_CHAT)
            else turnOrchestrator.plan(planningText, safeHistory.map { it.role to it.text })
        // Parse the completed request before any direct shortcut, lookup, or model side effect.
        val requestedActionPlan = request.frozenActionPlan ?: turnPlan.actionPlan
        diagnostics.record("Action route plan=${requestedActionPlan.javaClass.simpleName} " +
            "steps=${(requestedActionPlan as? ActionTurnPlan.Ready)?.steps?.map { it.request.name } ?: emptyList<String>()} " +
            "lookup=${turnPlan.lookupQuery != null} " +
            "build=${BuildConfig.VERSION_CODE} user=${planningText.take(1000)} " +
            "condition=${(requestedActionPlan as? ActionTurnPlan.Ready)?.batteryCondition} " +
            "reason=${(requestedActionPlan as? ActionTurnPlan.Rejected)?.reason}")
        if (requestedActionPlan is ActionTurnPlan.Rejected) {
            reply.outcome = PipelineBenchmarkOutcome.REJECTED
            reply.failure = "action_plan_rejected"
            request.incrementalVoice?.close()
            modelSession.reset()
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
            reply.outcome = PipelineBenchmarkOutcome.REJECTED
            reply.failure = "action_policy_rejected"
            request.incrementalVoice?.close()
            modelSession.reset()
            postFinish(ActionControlPolicy.admissionBlockReason(policyBlockedStep.request).orEmpty())
            return null
        }
        if (request.frozenVoiceFinal && guardedFrozenVoicePlan != null &&
            !guardedFrozenVoicePlan.steps.all { step ->
                FinalVoiceToolGuard.allows(
                    step.sourceClause, step.request.name, step.request.arguments)
            }) {
            reply.outcome = PipelineBenchmarkOutcome.REJECTED
            reply.failure = "final_voice_guard_rejected"
            request.incrementalVoice?.close()
            modelSession.reset()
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
            if ((request.voiceAttached || request.frozenVoiceFinal) && !plan.steps.all { step ->
                    FinalVoiceToolGuard.allows(
                        step.sourceClause, step.request.name, step.request.arguments)
                }) {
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
            diagnostics.important("Action turn\nbuild=${BuildConfig.VERSION_CODE} user=${planningText.take(1000)}\n" +
                "steps=${plan.steps.map { it.request }} condition=${plan.batteryCondition} matched=${outcome.conditionMatched}\n" +
                "conditionResult=${outcome.conditionResult?.message}\n" +
                "receipts=${outcome.receipts.map { it.request to (it.result.outcome to it.result.message) }}\n" +
                "completed=${outcome.completed} result=${outcome.message}")
            turnOrchestrator.recordResponse(planningText, outcome.message, turnPlan)
            postFinish(outcome.message)
            return null
        }
        val phoneStatusReply = if (!request.imageAttached && !request.audioAttached && !request.comparisonActive)
            PhoneActionStatusReply.resolve(planningText, request.conversationId,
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
        // When the request dictates the command literally, ActionTurnRunner
        // substitutes the user's verbatim span for the model's recomposition
        // before parking (ActionRequestText.sandboxLiteralCommand).
        val actionPlan = if (requestedActionPlan is ActionTurnPlan.NotAction &&
            !request.comparisonActive &&
            !request.imageAttached && !request.audioAttached &&
            com.battlesbudz.jarvis.v2.actions.ActionRequestText.sandboxRunRequest(planningText)) {
            diagnostics.record("Sandbox tool channel armed by explicit sandbox request: " +
                "the model may propose run_in_sandbox; proposals park for exact approval.")
            com.battlesbudz.jarvis.v2.actions.ActionRequestText.sandboxLiteralCommand(planningText)
                ?.let { literal ->
                    diagnostics.record("Sandbox dictated command extracted verbatim: " +
                        "the parked proposal will carry exactly: $literal")
                }
            ActionTurnPlan.Ready(listOf(ActionTurnPlan.Step(
                com.battlesbudz.jarvis.v2.actions.ActionRequest(
                    "run_in_sandbox", mapOf("command" to "")), planningText)))
        } else requestedActionPlan
        val classifierText = if (request.directVoiceAudio) {
            request.asrTranscript?.takeIf { it.isNotBlank() }
        } else request.prompt
        // Direct-audio classification always uses final ASR, even when the
        // restored shared router has already formed a deterministic plan.
        // Keep the classifier's verdict object intact for generation; it is
        // an offer/veto signal, not a replacement for the routed plan.
        val frontDoorVerdict = if ((request.directVoiceAudio || actionPlan is ActionTurnPlan.NotAction) &&
            classifierText != null && !request.comparisonActive &&
            !request.imageAttached && !request.audioAttached) {
            val previousUser = safeHistory.lastOrNull { it.role == "You" }?.text
            frontDoor(classifierText, previousUser)?.also { verdict ->
                diagnostics.summary(String.format(java.util.Locale.US,
                    "Front door verdict label=%s toolsOffered=%s actIntended=%s discussion=%s source=%s pAct=%.2f pRead=%.2f pChat=%.2f",
                    verdict.label, verdict.toolsOffered, verdict.actIntended, verdict.discussionConfident,
                    verdict.source, verdict.pAct, verdict.pRead, verdict.pChat))
            }
        } else null
        // A direct-audio verdict is only an offer for the authoritative
        // generation pass. It does not start a durable operated task here.
        val operatedStart = if (!request.directVoiceAudio) {
            startOperatedTaskIfEligible(actionPlan, frontDoorVerdict, planningText,
                request.conversationId, operatedTask, request.speakerActionEligible) {
                diagnostics.record("speaker_gate operated_blocked")
            }
        } else null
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
}
