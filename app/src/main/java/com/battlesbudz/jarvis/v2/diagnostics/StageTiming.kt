package com.battlesbudz.jarvis.v2.diagnostics

/** Sparse, single-clock stage edges for a recipe or first-playback turn. */
class StageTiming(private val clock: () -> Long, private val clockLabel: String) {
    enum class Stage(val wire: String) {
        SPEECH_ENDED("speech_ended"), INTENT_COMPLETE("intent_complete"), RECIPE_CHOSEN("recipe_chosen"),
        APPROVAL_SHOWN("approval_shown"), APPROVAL_ANSWERED("approval_answered"), ACTION_DISPATCHED("action_dispatched"),
        APP_RESPONDED("app_responded"), DONE_VERIFIED("done_verified"), SPEECH_STARTED("speech_started")
    }
    private val marks = linkedMapOf<Stage, Long>()
    fun mark(stage: Stage) = markAt(stage, clock())
    fun markAt(stage: Stage, atMs: Long) { if (stage !in marks) marks[stage] = atMs }
    fun at(stage: Stage): Long? = marks[stage]
    fun duration(from: Stage, to: Stage): Long? = marks[from]?.let { a -> marks[to]?.let { b -> b - a } }
    fun approvalWaitMs(): Long? = duration(Stage.APPROVAL_SHOWN, Stage.APPROVAL_ANSWERED)
    fun executionMs(): Long? {
        if (Stage.APPROVAL_SHOWN in marks && Stage.APPROVAL_ANSWERED !in marks) return null
        return duration(Stage.RECIPE_CHOSEN, Stage.DONE_VERIFIED)?.let { total -> approvalWaitMs()?.let { total - it } ?: total }
    }
    fun feltWaitMs(): Long? = Stage.entries.mapNotNull(marks::get).takeIf { it.isNotEmpty() }?.let { it.last() - it.first() }
    fun breakdown(): List<Pair<String, Long>> {
        val present = Stage.entries.mapNotNull { stage -> marks[stage]?.let { stage to it } }
        return present.zipWithNext().map { (a, b) -> "${a.first.wire}_to_${b.first.wire}_ms" to (b.second - a.second) }
    }
    fun render(): String = buildString {
        append("stage_timing clock=").append(clockLabel)
        Stage.entries.forEach { stage -> append(' ').append(stage.wire).append('=').append(marks[stage]?.toString() ?: "absent") }
        append(" approval_wait_ms=").append(approvalWaitMs()?.toString() ?: "absent")
        append(" execution_ms=").append(executionMs()?.toString() ?: "absent")
        append(" felt_wait_ms=").append(feltWaitMs()?.toString() ?: "absent")
        breakdown().forEach { (name, duration) -> append(' ').append(name).append('=').append(duration) }
    }
}
