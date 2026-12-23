package com.battlesbudz.jarvis.v2.capsule

/** Adapted from Mika capsule (Wang Zan, Apache-2.0); domain types reshaped for Faraday. */
enum class CapsuleMode { Off, DuringTasks, Always;
    companion object {
        val DEFAULT = Always
        fun parse(value: String?): CapsuleMode = entries.firstOrNull { it.name == value } ?: DEFAULT
    }
}

enum class TakeoverStage { None, Waiting, HandedOver }
enum class CapsuleKind {
    HandedOver, NeedTakeover, NeedConfirm, NeedAnswer, NeedStep, Held, Running,
    Done, Failed, Cancelled, KeptPage, Idle;
    val needsYou get() = this in setOf(NeedTakeover, NeedConfirm, NeedAnswer, NeedStep)
    val active get() = this !in setOf(Done, Failed, Cancelled, KeptPage, Idle)
}

enum class CapsuleRunStatus { Running, WaitingTakeover, WaitingConfirmation, WaitingInput, Held, Succeeded, Failed, Cancelled, Idle }
data class CapsuleHeldReason(val why: String, val needsYou: Boolean = false, val resumable: Boolean = false)
data class CapsuleRun(
    val key: String, val conversationId: String, val status: CapsuleRunStatus,
    val stage: TakeoverStage = TakeoverStage.None, val goal: String = "", val message: String = "",
    val reason: String = "", val prompt: String = "", val options: List<String> = emptyList(),
    val confirmationTitle: String = "Confirm this action", val confirmationBody: String = "",
    val held: CapsuleHeldReason = CapsuleHeldReason(""), val queueAhead: Int = -1, val queueBehind: Int = 0,
    val onScreen: Boolean = false, val step: Int = 1, val narration: String = "", val result: String = "",
    val steps: List<String> = emptyList(),
    val startedAtMs: Long? = null,
    /** Opaque references let slice 2 carry Faraday exchange, journal and approval data without coupling this package. */
    val exchange: Any? = null, val takeoverPayload: Any? = null, val approvalPayload: Any? = null,
)
data class KeptPage(
    val conversationId: String, val payload: Any? = null, val id: String = "",
    val runKey: String? = null, val goal: String = "", val host: String = "",
    val url: String = "", val title: String = "", val keptAtMs: Long = 0,
    val closesAtMs: Long = 0, val remainingMs: Long = (closesAtMs - keptAtMs).coerceAtLeast(0),
)
data class CapsuleInputs(
    val runs: List<CapsuleRun>, val mode: CapsuleMode = CapsuleMode.DEFAULT,
    val faradayInForeground: Boolean = false, val screenInteractive: Boolean = true,
    val serviceAvailable: Boolean = true, val cardOpen: Boolean = false, val kept: KeptPage? = null,
)

/** Adapted from Mika capsule (Wang Zan, Apache-2.0); English general-public copy for Faraday. */
object CapsuleCopy {
    const val BRAND = "Faraday"
    const val HANDED_OVER = "You’re in control"
    const val CONTINUING = "Continuing"
    const val THINKING = "Thinking"
    const val PREPARING = "Getting ready"
    const val KEPT = "Page running in background"
    const val DONE = "Done · tap to view"
    const val FAILED = "Didn’t finish · tap to view"
    const val STOPPED = "Stopped"
    const val HANDLE_IT = "handle this"
    const val HELD = "On hold"
    const val RUNNING = "Working"
    const val QUEUED_AHEAD = "Waiting for another task first"
    const val START = "Message Faraday"
    const val CONTINUE = "Continue this conversation"
    const val STEER = "Guide the task"
    const val ANSWER = "Your answer"
    fun needs(reason: String) = "Needs you: $reason"
    fun asks(prompt: String) = "Faraday asks: $prompt"
    fun needsOk(action: String) = "Needs approval: $action"
    fun hold(why: String) = if (why.isBlank()) HELD else "On hold: $why"
    fun count(line: String, count: Int) = "$line · $count tasks"
    fun needsCount(needs: Int, count: Int) = "$needs need you · $count tasks"
    fun behind(count: Int) = "$count waiting behind"
}
