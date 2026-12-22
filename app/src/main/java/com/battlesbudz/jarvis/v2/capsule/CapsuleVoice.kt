package com.battlesbudz.jarvis.v2.capsule

/** Adapted from Mika CapsuleVoice routing helpers (Wang Zan, Apache-2.0); no microphone/UI wiring. */
enum class CapsuleVoiceDrop { Send, Edit, Cancel }
enum class CapsuleVoiceOutcome { Submit, OpenDraft, Discard, NoMatch, OpenFaraday, Error }
data class CapsuleVoiceRoute(val outcome: CapsuleVoiceOutcome, val input: CapsuleInputKind? = null, val note: String? = null,
    val noteDurationMs: Long = 0L, val openCard: Boolean = false)
object CapsuleVoice {
    const val HOLD_TO_START_MS = 400L
    const val MIN_HOLD_MS = 500L
    const val MAX_HOLD_MS = 60_000L
    const val TARGET_SLOP_DP = 14
    fun drop(x: Float, y: Float, cancel: CapsuleRect, edit: CapsuleRect, slop: Float = TARGET_SLOP_DP.toFloat()): CapsuleVoiceDrop = when {
        cancel.expanded(slop).contains(x, y) -> CapsuleVoiceDrop.Cancel
        edit.expanded(slop).contains(x, y) -> CapsuleVoiceDrop.Edit
        else -> CapsuleVoiceDrop.Send
    }
    fun route(drop: CapsuleVoiceDrop, input: CapsuleInputKind?, transcript: String?, problem: VoiceProblem? = null): CapsuleVoiceRoute {
        if (drop == CapsuleVoiceDrop.Cancel) return CapsuleVoiceRoute(CapsuleVoiceOutcome.Discard)
        if (problem != null) return when (problem) {
            VoiceProblem.NoMatch -> CapsuleVoiceRoute(CapsuleVoiceOutcome.NoMatch, note = "Couldn’t hear that", noteDurationMs = 2_000)
            VoiceProblem.NoPermission, VoiceProblem.Unavailable -> CapsuleVoiceRoute(CapsuleVoiceOutcome.OpenFaraday,
                note = "Voice input unavailable", noteDurationMs = 3_500)
            VoiceProblem.Other -> CapsuleVoiceRoute(CapsuleVoiceOutcome.Error, note = "Voice input failed", noteDurationMs = 3_500)
        }
        val text = transcript?.trim().orEmpty()
        if (text.isEmpty()) return CapsuleVoiceRoute(CapsuleVoiceOutcome.NoMatch, note = "Couldn’t hear that", noteDurationMs = 2_000)
        if (drop == CapsuleVoiceDrop.Edit || input == null) return CapsuleVoiceRoute(CapsuleVoiceOutcome.OpenDraft, input, openCard = true)
        return CapsuleVoiceRoute(CapsuleVoiceOutcome.Submit, input, sent(text), SENT_NOTE_MS)
    }
    fun title(input: CapsuleInputKind?, goalOrTitle: String = ""): String = when (input) {
        CapsuleInputKind.Steer -> "Guide ${goalOrTitle.trim()}"
        CapsuleInputKind.Answer -> "Answer Faraday"
        CapsuleInputKind.Continue, CapsuleInputKind.Start -> if (goalOrTitle.isBlank()) "Continue with Faraday" else "Continue ${goalOrTitle.trim()}"
        null -> "Listening"
    }
    fun sent(text: String): String {
        val clean = text.trim().replace(Regex("\\s+"), " ")
        return "Sent: " + if (clean.length > SENT_CHARS) clean.take(SENT_CHARS) + "…" else clean
    }
    const val SENT_CHARS = 12
    const val SENT_NOTE_MS = 1_500L

    fun shouldStart(pressedMs: Long) = pressedMs >= HOLD_TO_START_MS
    fun shouldFinish(pressedMs: Long) = pressedMs >= MIN_HOLD_MS
    fun clampDuration(pressedMs: Long) = pressedMs.coerceIn(MIN_HOLD_MS, MAX_HOLD_MS)
}
data class CapsuleRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun expanded(amount: Float) = CapsuleRect(left - amount, top - amount, right + amount, bottom + amount)
    fun contains(x: Float, y: Float) = right > left && bottom > top && x >= left && x <= right && y >= top && y <= bottom
}
enum class VoiceProblem { NoMatch, NoPermission, Unavailable, Other }
