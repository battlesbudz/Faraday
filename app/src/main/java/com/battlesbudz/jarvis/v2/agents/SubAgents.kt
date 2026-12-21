package com.battlesbudz.jarvis.v2.agents

import kotlinx.coroutines.CancellationException

enum class IntentVerdict { CHAT, READ, ACT, UNCLEAR }
data class IntentGateResult(val verdict: IntentVerdict, val mayUseTools: Boolean, val reason: String)
object IntentGate {
    fun decide(label: String?, toolsOffered: Boolean, actIntended: Boolean): IntentGateResult {
        if (actIntended || (label?.trim()?.equals("ACT", true) == true && toolsOffered))
            return IntentGateResult(IntentVerdict.ACT, true, "The turn intends action.")
        return when (label?.trim()?.uppercase()) {
            "ACT" -> IntentGateResult(IntentVerdict.UNCLEAR, false, "Action was classified but no tools were offered.")
            "READ" -> IntentGateResult(IntentVerdict.READ, false, "The turn is for reading.")
            "CHAT" -> IntentGateResult(IntentVerdict.CHAT, false, "The turn is chat.")
            else -> IntentGateResult(IntentVerdict.UNCLEAR, false, "The intent is unclear.")
        }
    }
}

class ProgressiveDisclosure(catalog: Map<String, List<String>>, initiallyExpanded: Set<String> = emptySet()) {
    private val groups = LinkedHashMap<String, List<String>>().apply { catalog.forEach { (n, t) -> put(n, t.toList()) } }
    private val expanded = linkedSetOf<String>().apply { addAll(initiallyExpanded.filter { it in groups }) }
    private val allTools = groups.values.flatten().distinct()
    @Synchronized fun expandedGroups(): Set<String> = expanded.toSet()
    @Synchronized fun collapsedGroups(): Set<String> = groups.keys.filterNot { it in expanded }.toCollection(linkedSetOf())
    @Synchronized fun isExpanded(group: String): Boolean = group in expanded
    @Synchronized fun expand(group: String): List<String> {
        if (group !in groups || group in expanded) return emptyList()
        val before = visibleSet()
        expanded.add(group)
        val members = groups.getValue(group).toSet()
        return allTools.filter { it in members && it !in before }
    }
    @Synchronized fun visibleTools(): List<String> = allTools.filter { tool ->
        groups.any { (group, tools) -> group in expanded && tool in tools }
    }
    private fun visibleSet(): Set<String> = groups.entries.asSequence().filter { it.key in expanded }.flatMap { it.value.asSequence() }.toSet()
}

data class UsageMeter(val startedAtMs: Long? = null, val firstFeedbackAtMs: Long? = null, val finishedAtMs: Long? = null,
    val roundTrips: Int = 0, val toolCalls: Int = 0, val inputTokens: Long = 0, val outputTokens: Long = 0) {
    fun wallMs(nowMs: Long): Long {
        val start = startedAtMs ?: return 0
        return ((finishedAtMs ?: nowMs) - start).coerceAtLeast(0)
    }
    fun timeToFirstFeedbackMs(): Long? {
        val start = startedAtMs ?: return null
        return firstFeedbackAtMs?.let { (it - start).coerceAtLeast(0) }
    }
    fun summary(nowMs: Long): String {
        val first = timeToFirstFeedbackMs()?.let { "first feedback " + seconds(it) } ?: "first feedback —"
        return "wall " + seconds(wallMs(nowMs)) + ", round trips $roundTrips, tool calls $toolCalls, tokens in $inputTokens out $outputTokens, $first"
    }
    private fun seconds(ms: Long) = String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
}

enum class SubAgentState { QUEUED, RUNNING, WAITING, SUCCEEDED, FAILED, CANCELLED }
fun SubAgentState.isTerminal() = this == SubAgentState.SUCCEEDED || this == SubAgentState.FAILED || this == SubAgentState.CANCELLED
data class SpawnRequest(val parentId: String? = null, val title: String, val task: String, val toolGroups: Set<String> = emptySet(),
    val maxToolCalls: Int = 20, val maxWallMs: Long = 10 * 60_000L)
data class Interjection(val id: String, val agentId: String, val text: String, val createdAtMs: Long,
    val delivered: Boolean = false, val withdrawn: Boolean = false)
data class SubAgent(val id: String, val parentId: String?, val depth: Int, val title: String, val task: String,
    val toolGroups: Set<String>, val maxToolCalls: Int, val maxWallMs: Long, val state: SubAgentState,
    val createdAtMs: Long, val usage: UsageMeter, val resultSummary: String? = null,
    val failureReason: String? = null, val interjections: List<Interjection> = emptyList())
sealed interface SpawnOutcome {
    data class Started(val agent: SubAgent) : SpawnOutcome
    data class Refused(val reason: String) : SpawnOutcome
}
sealed interface ToolCallOutcome {
    data object Allowed : ToolCallOutcome
    data class Refused(val reason: String) : ToolCallOutcome
}
sealed interface InterjectionOutcome {
    data class Queued(val interjection: Interjection) : InterjectionOutcome
    data class Refused(val reason: String) : InterjectionOutcome
}

class SubAgentControls internal constructor(private val registry: SubAgentRegistry, private val agentId: String) {
    fun drainInterjections(): List<String> = registry.drainInterjections(agentId)
    fun recordToolCall(): ToolCallOutcome = registry.recordToolCall(agentId)
    fun recordRoundTrip(inputTokens: Long = 0, outputTokens: Long = 0): Boolean =
        registry.recordRoundTrip(agentId, inputTokens, outputTokens)
    fun recordFirstFeedback(): Boolean = registry.recordFirstFeedback(agentId)
    fun isCancelled(): Boolean = registry.snapshot(agentId)?.state == SubAgentState.CANCELLED
}
fun interface SubAgentRunner { suspend fun run(agent: SubAgent, controls: SubAgentControls): String }

class SubAgentRegistry(private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
    private val maxActive: Int = 4, private val maxDepth: Int = 2, private val onEvent: (String) -> Unit = {}) {
    private val lock = Any()
    private val agents = linkedMapOf<String, SubAgent>()

    fun spawn(request: SpawnRequest, intent: IntentGateResult): SpawnOutcome = synchronized(lock) {
        val refusal = when {
            !intent.mayUseTools -> "The intent gate did not allow tools."
            request.title.isBlank() || request.title.length > 120 -> "Title must be 1 to 120 characters."
            request.task.isBlank() || request.task.length > 4000 -> "Task must be 1 to 4000 characters."
            request.maxToolCalls !in 1..100 -> "Tool-call budget must be 1 to 100."
            request.maxWallMs !in 1_000L..1_800_000L -> "Time budget must be 1000 to 1800000 ms."
            request.parentId != null && agents[request.parentId] == null -> "Parent agent does not exist."
            request.parentId != null && agents[request.parentId]?.state?.isTerminal() == true -> "Parent agent is terminal."
            request.parentId != null && agents.getValue(request.parentId).depth + 1 > maxDepth -> "Maximum sub-agent depth exceeded."
            agents.values.count { !it.state.isTerminal() } >= maxActive -> "Active sub-agent limit reached."
            else -> null
        }
        if (refusal != null) return@synchronized SpawnOutcome.Refused(refusal)
        val parent = request.parentId?.let(agents::get)
        val id = newId()
        val agent = SubAgent(id, request.parentId, (parent?.depth ?: -1) + 1, request.title, request.task,
            request.toolGroups.toSet(), request.maxToolCalls, request.maxWallMs, SubAgentState.QUEUED, now(), UsageMeter())
        agents[id] = agent
        onEvent("sub-agent $id queued depth=" + agent.depth + " parent=" + (agent.parentId ?: "none"))
        SpawnOutcome.Started(copyAgent(agent))
    }

    fun snapshot(id: String): SubAgent? = synchronized(lock) { agents[id]?.let(::copyAgent) }
    fun list(parentId: String? = null): List<SubAgent> = synchronized(lock) {
        agents.values.filter { parentId == null || it.parentId == parentId }.map(::copyAgent)
    }
    fun activeCount(): Int = synchronized(lock) { agents.values.count { !it.state.isTerminal() } }
    fun start(id: String): Boolean = synchronized(lock) {
        val a = agents[id] ?: return@synchronized false
        if (a.state != SubAgentState.QUEUED) return@synchronized false
        agents[id] = a.copy(state = SubAgentState.RUNNING, usage = a.usage.copy(startedAtMs = now()))
        onEvent("sub-agent $id running")
        true
    }
    fun recordFirstFeedback(id: String): Boolean = synchronized(lock) {
        val a = agents[id] ?: return@synchronized false
        if (a.state.isTerminal() || a.usage.startedAtMs == null || a.usage.firstFeedbackAtMs != null) return@synchronized false
        agents[id] = a.copy(usage = a.usage.copy(firstFeedbackAtMs = now()))
        true
    }
    fun recordRoundTrip(id: String, inputTokens: Long = 0, outputTokens: Long = 0): Boolean = synchronized(lock) {
        val a = agents[id] ?: return@synchronized false
        if (a.state != SubAgentState.RUNNING) return@synchronized false
        if (timeExceeded(a)) { failForBudget(a, false); return@synchronized false }
        agents[id] = a.copy(usage = a.usage.copy(roundTrips = a.usage.roundTrips + 1,
            inputTokens = a.usage.inputTokens + inputTokens.coerceAtLeast(0), outputTokens = a.usage.outputTokens + outputTokens.coerceAtLeast(0)))
        true
    }
    fun recordToolCall(id: String): ToolCallOutcome = synchronized(lock) {
        val a = agents[id] ?: return@synchronized ToolCallOutcome.Refused("Unknown agent.")
        if (a.state != SubAgentState.RUNNING) return@synchronized ToolCallOutcome.Refused("Agent is not running.")
        if (timeExceeded(a)) { failForBudget(a, false); return@synchronized ToolCallOutcome.Refused("Time budget exceeded.") }
        if (a.usage.toolCalls + 1 > a.maxToolCalls) {
            failForBudget(a, true)
            return@synchronized ToolCallOutcome.Refused("Tool-call budget exceeded.")
        }
        agents[id] = a.copy(usage = a.usage.copy(toolCalls = a.usage.toolCalls + 1))
        ToolCallOutcome.Allowed
    }
    fun finish(id: String, resultSummary: String): Boolean = synchronized(lock) {
        val a = agents[id] ?: return@synchronized false
        if (a.state.isTerminal()) return@synchronized false
        val done = a.copy(state = SubAgentState.SUCCEEDED, usage = a.usage.copy(finishedAtMs = now()), resultSummary = resultSummary.take(2000))
        agents[id] = done
        onEvent("sub-agent $id succeeded " + usageCounts(done.usage))
        true
    }
    fun fail(id: String, reason: String): Boolean = synchronized(lock) {
        val a = agents[id] ?: return@synchronized false
        if (a.state.isTerminal()) return@synchronized false
        failInternal(a, reason)
        true
    }
    fun cancel(id: String): Boolean = synchronized(lock) {
        val a = agents[id] ?: return@synchronized false
        if (a.state.isTerminal()) return@synchronized false
        agents.values.filter { it.id == id || isDescendant(it, id) }.filterNot { it.state.isTerminal() }.forEach { child ->
            val current = agents.getValue(child.id)
            agents[child.id] = current.copy(state = SubAgentState.CANCELLED, usage = current.usage.copy(finishedAtMs = now()))
            onEvent("sub-agent " + child.id + " cancelled")
        }
        true
    }
    fun interject(id: String, text: String): InterjectionOutcome = synchronized(lock) {
        val a = agents[id] ?: return@synchronized InterjectionOutcome.Refused("Unknown agent.")
        if (a.state.isTerminal()) return@synchronized InterjectionOutcome.Refused("Agent is terminal.")
        if (text.isBlank() || text.length > 2000) return@synchronized InterjectionOutcome.Refused("Interjection must be 1 to 2000 characters.")
        if (a.interjections.count { !it.delivered && !it.withdrawn } >= 20) return@synchronized InterjectionOutcome.Refused("Interjection queue is full.")
        val item = Interjection(newId(), id, text, now())
        agents[id] = a.copy(interjections = a.interjections + item)
        onEvent("sub-agent $id interjection queued count=" + (a.interjections.size + 1))
        InterjectionOutcome.Queued(item.copy())
    }
    fun editInterjection(id: String, interjectionId: String, newText: String): Boolean = synchronized(lock) {
        val a = agents[id] ?: return@synchronized false
        if (a.state.isTerminal() || newText.isBlank() || newText.length > 2000) return@synchronized false
        val ix = a.interjections.indexOfFirst { it.id == interjectionId && !it.delivered && !it.withdrawn }
        if (ix < 0) return@synchronized false
        agents[id] = a.copy(interjections = a.interjections.toMutableList().also { it[ix] = it[ix].copy(text = newText) })
        true
    }
    fun withdrawInterjection(id: String, interjectionId: String): Boolean = synchronized(lock) {
        val a = agents[id] ?: return@synchronized false
        if (a.state.isTerminal()) return@synchronized false
        val ix = a.interjections.indexOfFirst { it.id == interjectionId && !it.delivered && !it.withdrawn }
        if (ix < 0) return@synchronized false
        agents[id] = a.copy(interjections = a.interjections.toMutableList().also { it[ix] = it[ix].copy(withdrawn = true) })
        true
    }
    fun drainInterjections(id: String): List<String> = synchronized(lock) {
        val a = agents[id] ?: return@synchronized emptyList()
        val pending = a.interjections.filter { !it.delivered && !it.withdrawn }
        if (pending.isNotEmpty()) {
            val ids = pending.map { it.id }.toSet()
            agents[id] = a.copy(interjections = a.interjections.map { if (it.id in ids) it.copy(delivered = true) else it })
            onEvent("sub-agent $id interjections drained count=" + pending.size)
        }
        pending.map { it.text }
    }
    suspend fun runWith(id: String, runner: SubAgentRunner): SubAgent? {
        val before = snapshot(id) ?: return null
        if (before.state != SubAgentState.QUEUED || !start(id)) return snapshot(id)
        try {
            val result = runner.run(snapshot(id) ?: return null, SubAgentControls(this, id))
            synchronized(lock) { val a = agents[id]; if (a != null && !a.state.isTerminal()) finish(id, result) }
        } catch (e: Throwable) {
            if (e is CancellationException) { cancel(id); throw e }
            synchronized(lock) { val a = agents[id]; if (a != null && !a.state.isTerminal()) fail(id, e.javaClass.simpleName + ": " + (e.message ?: "").take(500)) }
        }
        return snapshot(id)
    }
    private fun timeExceeded(a: SubAgent): Boolean = a.usage.startedAtMs != null && now() - a.usage.startedAtMs > a.maxWallMs
    private fun failForBudget(a: SubAgent, tool: Boolean) = failInternal(a,
        if (tool) "Tool-call budget exceeded (${a.maxToolCalls})." else "Time budget exceeded (${a.maxWallMs} ms).")
    private fun failInternal(a: SubAgent, reason: String) {
        val done = a.copy(state = SubAgentState.FAILED, usage = a.usage.copy(finishedAtMs = now()), failureReason = reason.take(500))
        agents[a.id] = done
        onEvent("sub-agent " + a.id + " failed " + usageCounts(done.usage))
    }
    private fun usageCounts(u: UsageMeter) = "roundTrips=" + u.roundTrips + " toolCalls=" + u.toolCalls +
        " inputTokens=" + u.inputTokens + " outputTokens=" + u.outputTokens
    private fun isDescendant(candidate: SubAgent, ancestorId: String): Boolean {
        var parent = candidate.parentId
        while (parent != null) { if (parent == ancestorId) return true; parent = agents[parent]?.parentId }
        return false
    }
    private fun copyAgent(a: SubAgent) = a.copy(toolGroups = a.toolGroups.toSet(), interjections = a.interjections.map { it.copy() })
}
