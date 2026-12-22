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
        kind == CapsuleInputKind.Steer -> InputDecision.Busy("This task is still running. You can continue the conversation when it finishes.")
        !targetIsCurrent && busy -> InputDecision.Error("This conversation is not open while another response is running.")
        !targetIsCurrent -> InputDecision.Error("Open this conversation in Faraday before sending a message.")
        busy -> InputDecision.Busy("Wait for the current response to finish before sending another message.")
        else -> InputDecision.SendCurrent
    }

    sealed interface InputDecision {
        data object SendCurrent : InputDecision
        data class Busy(val message: String) : InputDecision
        data class Error(val message: String) : InputDecision
    }

    private val TERMINAL = setOf(ToolTaskState.SUCCEEDED, ToolTaskState.FAILED, ToolTaskState.CANCELLED,
        ToolTaskState.UNKNOWN_OUTCOME)
    private fun ToolTaskState.isCapsuleTerminal() = this in TERMINAL
}
