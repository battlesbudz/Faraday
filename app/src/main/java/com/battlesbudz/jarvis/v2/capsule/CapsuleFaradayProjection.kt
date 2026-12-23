// Adapted from Mika's capsule run projection (Wang Zan, Apache-2.0).
// The journal, operated-run, and agent-activity mappings are Faraday-specific changes.
package com.battlesbudz.jarvis.v2.capsule

import com.battlesbudz.jarvis.v2.actions.TaskProgressProjector
import com.battlesbudz.jarvis.v2.actions.TaskProjectionState
import com.battlesbudz.jarvis.v2.actions.ToolTaskJournal
import com.battlesbudz.jarvis.v2.actions.ToolTaskState
import com.battlesbudz.jarvis.v2.actions.describeForOverlay

/** Faraday-side adapter: journal and process state become the pure capsule run model. */
object CapsuleFaradayProjection {
    /** Only the first waiting takeover may be handed to the user. */
    fun canTakeOver(wait: TakeoverWait, snapshot: CapsuleProducerSnapshot): Boolean =
        wait.stage == TakeoverStage.Waiting && snapshot.takeoverSpot(wait.id)?.first == 0

    fun operated(state: com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State, conversationId: String): CapsuleRun =
        CapsuleRun(
            key = "operated:${state.startedAtMs}", conversationId = conversationId,
            status = when { state.handedOver -> CapsuleRunStatus.WaitingTakeover; state.paused || state.stopRequested -> CapsuleRunStatus.Held; else -> CapsuleRunStatus.Running },
            stage = if (state.handedOver) TakeoverStage.HandedOver else TakeoverStage.None,
            goal = state.recipeName, message = state.appLabel,
            held = CapsuleHeldReason("On hold in ${state.appLabel}", resumable = true),
            narration = if (state.handedOver) "You’re in control of ${state.appLabel}" else if (state.paused) "On hold in ${state.appLabel}" else "Working in ${state.appLabel}",
            onScreen = true, exchange = state, startedAtMs = state.startedAtMs,
        )

    fun withProducers(base: List<CapsuleRun>, snapshot: CapsuleProducerSnapshot): List<CapsuleRun> {
        val producerKeys = snapshot.takeovers.map { it.runKey to it.conversationId } + snapshot.questions.map { it.runKey to it.conversationId }
        val producerConversations = producerKeys.map { it.second }.toSet()
        val retained = base.filterNot { run ->
            producerKeys.any { (key, conversation) -> run.key == key && run.conversationId == conversation } ||
                (run.key == "chat-busy" && run.conversationId in producerConversations)
        }
        val takeoverRuns = snapshot.takeovers.mapIndexed { index, wait ->
            val details = listOfNotNull(wait.item, wait.amount, wait.address).filter(String::isNotBlank)
            val message = (listOf(wait.message) + details).filter(String::isNotBlank).joinToString("\n")
            CapsuleRun(
            key = wait.runKey, conversationId = wait.conversationId, status = CapsuleRunStatus.WaitingTakeover,
            stage = wait.stage, goal = wait.message, message = message, reason = wait.reason.name.lowercase(),
            queueAhead = index, queueBehind = snapshot.takeovers.size - index - 1, startedAtMs = wait.createdAtMs,
            takeoverPayload = wait,
        ) }
        val questionRuns = snapshot.questions.map { wait -> CapsuleRun(
            key = wait.runKey, conversationId = wait.conversationId, status = CapsuleRunStatus.WaitingInput,
            goal = wait.prompt, message = wait.prompt, prompt = wait.prompt, options = wait.options,
            startedAtMs = wait.createdAtMs, takeoverPayload = wait,
        ) }
        return retained + takeoverRuns + questionRuns
    }
    fun project(journal: ToolTaskJournal?, now: Long): List<CapsuleRun> {
        if (journal == null) return emptyList()
        val result = mutableListOf<CapsuleRun>()
        val groups = journal.groups.associateBy { it.id }
        journal.groups.forEach { group ->
            val attempts = group.attemptIds.mapNotNull { id -> journal.attempts.firstOrNull { it.id == id } }
            if (attempts.isEmpty()) return@forEach
            val projection = TaskProgressProjector().project(journal, group.id) ?: return@forEach
            val status = when (projection.state) {
                TaskProjectionState.WAITING_APPROVAL -> CapsuleRunStatus.WaitingConfirmation
                TaskProjectionState.WAITING_INPUT -> CapsuleRunStatus.WaitingInput
                TaskProjectionState.PAUSED -> CapsuleRunStatus.Held
                TaskProjectionState.WORKING -> CapsuleRunStatus.Running
                TaskProjectionState.FINISHED -> CapsuleRunStatus.Succeeded
                TaskProjectionState.FAILED -> CapsuleRunStatus.Failed
                TaskProjectionState.CANCELLED -> CapsuleRunStatus.Cancelled
            }
            val approval = attempts.firstOrNull { it.state == ToolTaskState.WAITING_APPROVAL }
                ?.let { attempt -> journal.approvals.firstOrNull { it.id == attempt.approvalId && !it.consumed } }
            val label = group.summary.ifBlank { "Task" }
            val current = attempts.lastOrNull { it.state !in TERMINAL }
            result += CapsuleRun(
                key = group.id,
                conversationId = group.conversationId,
                status = status,
                goal = label,
                message = label,
                reason = label,
                confirmationTitle = approval?.action?.describeForOverlay() ?: label,
                confirmationBody = approval?.action?.describeForOverlay().orEmpty(),
                held = CapsuleHeldReason("On hold", resumable = false),
                step = attempts.count { it.state.isCapsuleTerminal() } + 1,
                narration = projection.statusLine,
                result = projection.statusLine,
                steps = projection.stepReceipts,
                startedAtMs = group.createdAtMs,
                exchange = group,
                approvalPayload = approval,
            )
        }
        // WAITING_RESOURCE is still work in Faraday and must not disappear from the capsule.
        journal.attempts.filter { it.groupId == null && it.state !in TERMINAL }.forEach { attempt ->
            result += CapsuleRun(attempt.id, "", CapsuleRunStatus.Running, goal = attempt.request.name,
                narration = attempt.result.orEmpty(), steps = listOfNotNull(attempt.result), exchange = attempt)
        }
        return result.sortedBy { run -> groups[run.key]?.createdAtMs ?: now }
    }

    fun routeInput(kind: CapsuleInputKind, busy: Boolean, targetIsCurrent: Boolean): InputDecision = when {
        kind == CapsuleInputKind.Steer && busy -> InputDecision.Steer
        !targetIsCurrent -> InputDecision.SendTargeted
        kind == CapsuleInputKind.Steer -> InputDecision.SendCurrent
        busy -> InputDecision.SendTargeted
        else -> InputDecision.SendCurrent
    }

    sealed interface InputDecision {
        data object SendCurrent : InputDecision
        data object SendTargeted : InputDecision
        data object Steer : InputDecision
        data object SelectThenSend : InputDecision
        data class Busy(val message: String) : InputDecision
        data class Error(val message: String) : InputDecision
    }

    private val TERMINAL = setOf(ToolTaskState.SUCCEEDED, ToolTaskState.FAILED, ToolTaskState.CANCELLED,
        ToolTaskState.UNKNOWN_OUTCOME)
    private fun ToolTaskState.isCapsuleTerminal() = this in TERMINAL
}
