// Adapted from Mika CapsuleCardModel (Wang Zan, Apache-2.0); Faraday card and input types differ.
package com.battlesbudz.jarvis.v2.capsule

/** Adapted from Mika capsule (Wang Zan, Apache-2.0); Android card rendering is left to slice 2. */
enum class CapsuleCardKind { Task, Chat, Kept, Idle }
enum class CapsuleContentKind { Working, Takeover, Confirm, Question, Held, Result, Kept, Idle }
enum class CapsuleInputKind { Steer, Answer, Continue, Start }
enum class CapsuleDoubleTapAction { SendScreen, Expand }

object CapsuleTargetSelection {
    fun doubleTap(kind: CapsuleKind?): CapsuleDoubleTapAction = if (kind in setOf(
        CapsuleKind.HandedOver, CapsuleKind.NeedTakeover, CapsuleKind.NeedConfirm, CapsuleKind.KeptPage)) CapsuleDoubleTapAction.Expand
    else CapsuleDoubleTapAction.SendScreen
}

data class CapsuleCard(
    val kind: CapsuleCardKind,
    val content: CapsuleContentKind,
    val run: CardRun? = null,
    val conversationId: String? = run?.run?.conversationId,
    val input: CapsuleInputKind? = null,
    val stopKey: String? = null,
    val steps: List<String> = emptyList(),
    val title: String = "",
    val body: String = "",
    val options: List<String> = emptyList(),
    val queueAhead: Int = 0,
    val queueBehind: Int = 0,
    val resumable: Boolean = false,
    val kept: KeptPage? = null,
) {
    /** Stop is offered only when this card represents a live stoppable run. */
    val showStop: Boolean get() = stopKey != null
}

object CapsuleCards {
    const val MAX_STEPS = 50

    fun of(
        runs: List<CardRun>, followConversationId: String? = null,
        idle: CapsuleIdleTarget? = null, kept: KeptPage? = null,
    ): CapsuleCard? {
        val follow = followConversationId?.let { id -> runs.filter { it.run.conversationId == id } }
        val picked = follow?.firstOrNull { it.kind.active } ?: follow?.firstOrNull() ?: runs.firstOrNull()
        val idleWinsOverOldResult = idle?.current == true && picked != null && picked.kind in RESULT_KINDS &&
            picked.run.conversationId != idle.conversationId
        if (idleWinsOverOldResult) return idle?.let(::idleCard)
        if (picked != null) return fromRun(picked)
        if (kept != null) return CapsuleCard(CapsuleCardKind.Kept, CapsuleContentKind.Kept,
            conversationId = kept.conversationId, title = kept.title.ifBlank { CapsuleCopy.KEPT },
            body = listOf(kept.host, kept.goal).filter(String::isNotBlank).joinToString(" · "), kept = kept)
        if (idle != null) return idleCard(idle)
        return null
    }

    fun fromRun(cardRun: CardRun): CapsuleCard {
        val run = cardRun.run
        val content = when (cardRun.kind) {
            CapsuleKind.HandedOver, CapsuleKind.NeedTakeover -> CapsuleContentKind.Takeover
            CapsuleKind.NeedConfirm -> CapsuleContentKind.Confirm
            CapsuleKind.NeedAnswer -> CapsuleContentKind.Question
            CapsuleKind.NeedStep, CapsuleKind.Held -> CapsuleContentKind.Held
            CapsuleKind.Running -> CapsuleContentKind.Working
            else -> CapsuleContentKind.Result
        }
        val input = when (content) {
            CapsuleContentKind.Working, CapsuleContentKind.Held -> CapsuleInputKind.Steer
            CapsuleContentKind.Question -> CapsuleInputKind.Answer
            CapsuleContentKind.Result -> CapsuleInputKind.Continue
            else -> null
        }
        val stop = when (content) {
            CapsuleContentKind.Working, CapsuleContentKind.Question, CapsuleContentKind.Held -> run.key
            else -> null
        }
        return CapsuleCard(if (run.onScreen && cardRun.kind.active) CapsuleCardKind.Task else CapsuleCardKind.Chat,
            content, cardRun, run.conversationId, input, stop, run.steps.takeLast(MAX_STEPS),
            if (content == CapsuleContentKind.Confirm) run.confirmationTitle else run.goal,
            body = when (content) {
                CapsuleContentKind.Takeover -> run.message
                CapsuleContentKind.Confirm -> run.confirmationBody
                CapsuleContentKind.Question -> run.prompt
                CapsuleContentKind.Held -> run.held.why
                else -> run.result
            },
            options = if (content == CapsuleContentKind.Question) run.options else emptyList(),
            queueAhead = cardRun.ahead, queueBehind = cardRun.behind,
            resumable = content == CapsuleContentKind.Held && run.held.resumable)
    }

    private fun idleCard(idle: CapsuleIdleTarget) = CapsuleCard(CapsuleCardKind.Idle, CapsuleContentKind.Idle,
        conversationId = idle.conversationId, input = CapsuleInputKind.Start, title = idle.title)

    private val RESULT_KINDS = setOf(CapsuleKind.Done, CapsuleKind.Failed, CapsuleKind.Cancelled)
}

