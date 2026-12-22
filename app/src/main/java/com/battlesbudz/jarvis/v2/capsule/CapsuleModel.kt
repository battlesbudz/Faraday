package com.battlesbudz.jarvis.v2.capsule

/** Adapted from Mika capsule (Wang Zan, Apache-2.0); Android resources replaced with CapsuleCopy. */
sealed interface CapsuleView {
    data object Hidden : CapsuleView
    data class Shown(val kind: CapsuleKind, val text: String, val detail: String? = null,
        val count: Int = 0, val needCount: Int = 0, val runKey: String? = null,
        val conversationId: String? = null, val pill: Boolean = false, val widthEpoch: Int = 0) : CapsuleView
}

data class CardRun(val run: CapsuleRun, val kind: CapsuleKind, val line: String,
    val startedAt: Long? = null, val ahead: Int = 0, val behind: Int = 0)

class CapsuleModel {
    private data class Mark(val key: String, val status: CapsuleRunStatus, val stage: TakeoverStage)
    private data class Ended(val run: CapsuleRun, val at: Long)
    private val firstSeen = hashMapOf<String, Long>()
    private val ended = linkedMapOf<String, Ended>()
    private val dropped = hashSetOf<String>()
    private val takeoverSince = linkedMapOf<String, Long>()
    private val seen = hashSetOf<Mark>()
    private var frozenSince: Long? = null
    private var lastRuns = emptyList<CapsuleRun>()
    private var identity: Triple<CapsuleKind, String?, Boolean>? = null
    private var shownText: String? = null
    private var shownAt = 0L
    private var epoch = 0
    var nextChangeAt: Long? = null
        private set

    fun update(inputs: CapsuleInputs, now: Long): CapsuleView {
        nextChangeAt = null
        lastRuns = inputs.runs
        val keys = inputs.runs.map { it.key }.toSet()
        inputs.runs.forEach { firstSeen.putIfAbsent(it.key, now) }
        if (inputs.cardOpen && frozenSince == null) frozenSince = now
        else if (!inputs.cardOpen) frozenSince?.let { since ->
            ended.replaceAll { _, value -> value.copy(at = value.at + now - since) }
            frozenSince = null
        }
        dropped.retainAll(keys)
        inputs.runs.filter { it.status in END_STATES && it.key !in dropped }
            .forEach { ended.putIfAbsent(it.key, Ended(it, frozenSince ?: now)) }
        if (frozenSince == null) drop(ended.filterValues { now - it.at >= LINGER_MS }.keys)
        firstSeen.keys.retainAll(keys + ended.keys)
        val waiting = inputs.runs.filter { it.status == CapsuleRunStatus.WaitingTakeover && it.stage != TakeoverStage.None }
        takeoverSince.keys.retainAll(waiting.map { it.key }.toSet())
        waiting.forEach { takeoverSince.putIfAbsent(it.key, now) }
        val marks = inputs.runs.filter { describe(it).kind.needsYou }.map { it.mark() }.toSet() + ended.values.map { it.run.mark() }
        seen.retainAll(marks)
        if (inputs.cardOpen) seen += marks
        if (inputs.mode == CapsuleMode.Off || !inputs.serviceAvailable || inputs.faradayInForeground || !inputs.screenInteractive) {
            identity = null; shownText = null
            return CapsuleView.Hidden
        }
        val candidate = activeView(inputs.runs) ?: endedView(now) ?: inputs.kept?.let {
            CapsuleView.Shown(CapsuleKind.KeptPage, CapsuleCopy.KEPT, conversationId = it.conversationId, pill = true)
        } ?: if (inputs.mode == CapsuleMode.Always) CapsuleView.Shown(CapsuleKind.Idle, "") else null
        return candidate?.let { throttle(it, now) } ?: run { identity = null; shownText = null; CapsuleView.Hidden }
    }

    fun forget(conversationId: String) = drop(ended.filterValues { it.run.conversationId == conversationId }.keys)
    fun cardRuns(): List<CardRun> = lastRuns.filter { it.status !in END_STATES && it.status != CapsuleRunStatus.Idle }
        .map { it to describe(it) }.sortedWith(order()).map { (run, line) ->
            val (ahead, behind) = spot(run) ?: (0 to 0)
            CardRun(run, line.kind, line.text,
                firstSeen[run.key].takeIf { line.kind == CapsuleKind.Running || line.kind == CapsuleKind.Held }, ahead, behind)
        } + ended.values.sortedByDescending { it.at }.map { e -> CardRun(e.run, endedKind(e.run.status), endedText(e.run.status)) }

    fun cardRunOf(run: CapsuleRun): CardRun {
        if (run.status in END_STATES) return CardRun(run, endedKind(run.status), endedText(run.status))
        val line = describe(run)
        return CardRun(run, line.kind, line.text, startedAt = run.startedAtMs,
            ahead = run.queueAhead.coerceAtLeast(0), behind = run.queueBehind)
    }

    private data class Line(val kind: CapsuleKind, val text: String)
    private fun describe(r: CapsuleRun): Line = when (r.status) {
        CapsuleRunStatus.WaitingTakeover -> when (r.stage) {
            TakeoverStage.HandedOver -> Line(CapsuleKind.HandedOver, CapsuleCopy.HANDED_OVER)
            TakeoverStage.Waiting -> Line(CapsuleKind.NeedTakeover, CapsuleCopy.needs(r.message.oneLine().ifBlank { CapsuleCopy.HANDLE_IT }))
            TakeoverStage.None -> Line(CapsuleKind.Running, CapsuleCopy.CONTINUING)
        }
        CapsuleRunStatus.WaitingConfirmation -> Line(CapsuleKind.NeedConfirm, CapsuleCopy.needsOk(r.confirmationTitle))
        CapsuleRunStatus.WaitingInput -> Line(CapsuleKind.NeedAnswer, CapsuleCopy.asks(r.prompt.oneLine()))
        CapsuleRunStatus.Held -> if (r.held.needsYou) Line(CapsuleKind.NeedStep, CapsuleCopy.needs(r.held.why.oneLine().ifBlank { CapsuleCopy.HANDLE_IT })) else Line(CapsuleKind.Held, CapsuleCopy.hold(r.held.why.oneLine()))
        CapsuleRunStatus.Running -> Line(CapsuleKind.Running, r.narration.oneLine().ifBlank { if (r.step <= 0) CapsuleCopy.PREPARING else CapsuleCopy.THINKING })
        else -> Line(CapsuleKind.Running, CapsuleCopy.THINKING)
    }
    private fun activeView(runs: List<CapsuleRun>): CapsuleView.Shown? {
        val active = runs.filter { it.status !in END_STATES && it.status != CapsuleRunStatus.Idle }
        if (active.isEmpty()) return null
        val described = active.map { it to describe(it) }
        val (top, line) = described.minWith(order())
        val count = active.size
        val needs = described.count { it.second.kind.needsYou }
        val pos = spot(top)
        val text = when {
            line.kind == CapsuleKind.HandedOver -> line.text
            count >= 2 && needs > 0 -> CapsuleCopy.needsCount(needs, count)
            count >= 2 -> CapsuleCopy.count(line.text, count)
            else -> line.text
        }
        val detail = if (line.kind == CapsuleKind.HandedOver) pos?.second?.takeIf { it > 0 }?.let(CapsuleCopy::behind) ?: "Tap to continue" else null
        val pill = line.kind.needsYou && described.any { (r, d) -> d.kind.needsYou && r.mark() !in seen }
        return CapsuleView.Shown(line.kind, text, detail, count, needs, top.key, top.conversationId, pill)
    }
    private fun endedView(now: Long): CapsuleView.Shown? {
        val last = ended.values.maxByOrNull { it.at } ?: return null
        val age = (frozenSince ?: now) - last.at
        val pill = age < PILL_MS && last.run.mark() !in seen
        if (frozenSince == null) later(last.at + if (pill) PILL_MS else LINGER_MS)
        return CapsuleView.Shown(endedKind(last.run.status), endedText(last.run.status), runKey = last.run.key,
            conversationId = last.run.conversationId, pill = pill)
    }
    private fun order() = compareBy<Pair<CapsuleRun, Line>>({ it.second.kind.ordinal }, { spot(it.first)?.first ?: Int.MAX_VALUE }, { firstSeen[it.first.key] ?: 0L })
    private fun spot(r: CapsuleRun): Pair<Int, Int>? {
        if (r.queueAhead >= 0) return r.queueAhead to r.queueBehind
        val index = takeoverSince.keys.indexOf(r.key)
        return if (index < 0) null else index to takeoverSince.size - 1 - index
    }
    private fun CapsuleRun.mark() = Mark(key, status, stage)
    private fun drop(keys: Set<String>) { ended.keys.removeAll(keys); dropped += keys }
    private fun throttle(v: CapsuleView.Shown, now: Long): CapsuleView.Shown {
        val id = Triple(v.kind, v.runKey, v.pill)
        if (id != identity) { identity = id; shownText = v.text; shownAt = now; epoch++; return v.copy(widthEpoch = epoch) }
        if (v.text != shownText) if (now - shownAt >= MIN_SENTENCE_MS) { shownText = v.text; shownAt = now } else later(shownAt + MIN_SENTENCE_MS)
        return v.copy(text = shownText ?: v.text, widthEpoch = epoch)
    }
    private fun later(at: Long) { nextChangeAt = nextChangeAt?.coerceAtMost(at) ?: at }
    private fun String.oneLine() = trim().replace(Regex("\\s+"), " ")
    companion object {
        const val MIN_SENTENCE_MS = 1_500L
        const val PILL_MS = 4_000L
        const val LINGER_MS = 10_000L
        private val END_STATES = setOf(CapsuleRunStatus.Succeeded, CapsuleRunStatus.Failed, CapsuleRunStatus.Cancelled)
        private fun endedKind(s: CapsuleRunStatus) = when (s) { CapsuleRunStatus.Succeeded -> CapsuleKind.Done; CapsuleRunStatus.Failed -> CapsuleKind.Failed; else -> CapsuleKind.Cancelled }
        private fun endedText(s: CapsuleRunStatus) = when (s) { CapsuleRunStatus.Succeeded -> CapsuleCopy.DONE; CapsuleRunStatus.Failed -> CapsuleCopy.FAILED; else -> CapsuleCopy.STOPPED }
    }
}

/** Adapted from Mika capsule fade policy (Wang Zan, Apache-2.0). */
class CapsuleFade(private val idleMs: Long = 3_000L) {
    private var touchedAt = 0L
    fun touch(now: Long) { touchedAt = now }
    fun alpha(now: Long, view: CapsuleView.Shown, cardOpen: Boolean): Float =
        if (view.pill || view.needCount > 0 || view.kind == CapsuleKind.HandedOver || cardOpen || now - touchedAt < idleMs) 1f else 0.4f
}
