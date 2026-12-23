// Faraday producer state and suspension primitives. Mika-derived queue behavior is Apache-2.0;
// state ownership, cancellation outcomes, and generation checks are Faraday changes.
package com.battlesbudz.jarvis.v2.capsule

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class TakeoverReason { Payment, Password, Physical, Decision, Login, Captcha }
enum class ProducerWaitOutcome { Resumed, Cancelled }
data class TakeoverWait(
    val id: String, val runKey: String, val conversationId: String, val reason: TakeoverReason,
    val message: String, val item: String? = null, val amount: String? = null, val address: String? = null,
    val stage: TakeoverStage = TakeoverStage.Waiting, val createdAtMs: Long,
    val waitKey: Long,
)
data class QuestionWait(
    val id: String, val runKey: String, val conversationId: String, val prompt: String,
    val options: List<String>, val createdAtMs: Long,
)
enum class SteerState { Received, Joined, Next, Cancelled }
/** Small JVM-testable FIFO used by runtime targeted turns and late steer follow-ups. */
class ConversationTurnQueue<T> {
    private val entries = ArrayDeque<T>()
    @Synchronized fun append(value: T) { entries.addLast(value) }
    @Synchronized fun takeNext(): T? = entries.removeFirstOrNull()
    @Synchronized fun isEmpty(): Boolean = entries.isEmpty()
    @Synchronized fun size(): Int = entries.size
}
data class SteerNote(val id: String, val conversationId: String, val runKey: String?, val text: String,
                    val state: SteerState, val createdAtMs: Long, val sequence: Long)
enum class KeptPageClose { Expired, User, Replaced, Crashed, AppExit, Memory }
data class KeptPageRecord(
    val id: String, val conversationId: String, val runKey: String?, val goal: String,
    val host: String, val url: String, val title: String, val keptAtMs: Long,
    val closesAtMs: Long, val lastPreview: Any? = null,
)
data class KeptPageState(val page: KeptPageRecord, val remainingMs: Long)
data class CapsuleProducerSnapshot(val takeovers: List<TakeoverWait> = emptyList(), val questions: List<QuestionWait> = emptyList(),
                                  val steers: List<SteerNote> = emptyList(), val keptPage: KeptPageRecord? = null) {
    fun takeoverSpot(id: String): Pair<Int, Int>? = takeovers.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { it to (takeovers.size - it - 1) }
}

/** One process-local owner for capsule waits. Only public prompt/message fields are retained. */
class CapsuleProducers(
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    private val lock = Any()
    private val _snapshot = MutableStateFlow(CapsuleProducerSnapshot())
    val snapshot: StateFlow<CapsuleProducerSnapshot> = _snapshot.asStateFlow()
    private val takeoverWaiters = mutableMapOf<String, CompletableDeferred<ProducerWaitOutcome>>()
    private val questionWaiters = mutableMapOf<String, CompletableDeferred<String?>>()
    private var generation = 0L
    private var steerSequence = 0L
    private var kept: KeptPageRecord? = null

    /** Explicit browser keep call. The caller closes its previous browser page on replacement. */
    fun keepPage(conversationId: String, runKey: String?, goal: String, host: String, url: String,
                 title: String, preview: Any? = null, closePage: (KeptPageClose) -> Unit = {}): KeptPageRecord = synchronized(lock) {
        kept?.let { closePage(KeptPageClose.Replaced) }
        val now = clock()
        KeptPageRecord(idFactory(), conversationId, runKey, goal, host, url, title, now,
            now + KEEP_OPEN_MS, preview).also { kept = it; publish(keptPage = it) }
    }

    /** Refresh/access performs lazy expiry; callers should close the associated browser session. */
    fun keptPage(closePage: (KeptPageClose) -> Unit = {}): KeptPageState? = synchronized(lock) {
        val page = kept ?: return@synchronized null
        val remaining = page.closesAtMs - clock()
        if (remaining <= 0) {
            kept = null; publish(keptPage = null); closePage(KeptPageClose.Expired); null
        } else KeptPageState(page, remaining)
    }

    fun closeKept(reason: KeptPageClose = KeptPageClose.User, closePage: (KeptPageClose) -> Unit = {}): Boolean = synchronized(lock) {
        if (kept == null) return@synchronized false
        kept = null; publish(keptPage = null); closePage(reason); true
    }

    /** Replace the process-local preview without publishing image bytes anywhere else. */
    fun updateKeptPreview(preview: Any?): Boolean = synchronized(lock) {
        val current = kept ?: return@synchronized false
        current.copy(lastPreview = preview).also { kept = it; publish(keptPage = it) }
        true
    }

    suspend fun parkTakeover(runKey: String, conversationId: String, reason: TakeoverReason, message: String,
                             item: String? = null, amount: String? = null, address: String? = null): ProducerWaitOutcome {
        val wait = synchronized(lock) {
            TakeoverWait(idFactory(), runKey, conversationId, reason, message, item, amount, address,
                createdAtMs = clock(), waitKey = ++generation).also { value ->
                takeoverWaiters[value.id] = CompletableDeferred()
                publish(takeovers = _snapshot.value.takeovers + value)
            }
        }
        val deferred = synchronized(lock) { takeoverWaiters.getValue(wait.id) }
        return try { deferred.await() } finally { synchronized(lock) { takeoverWaiters.remove(wait.id); publish(takeovers = _snapshot.value.takeovers.filterNot { it.id == wait.id }) } }
    }

    suspend fun parkQuestion(runKey: String, conversationId: String, prompt: String, options: List<String> = emptyList()): String? {
        val wait = synchronized(lock) {
            QuestionWait(idFactory(), runKey, conversationId, prompt, options.distinct(), clock()).also { value ->
                questionWaiters[value.id] = CompletableDeferred()
                publish(questions = _snapshot.value.questions + value)
            }
        }
        val deferred = synchronized(lock) { questionWaiters.getValue(wait.id) }
        return try { deferred.await() } finally { synchronized(lock) { questionWaiters.remove(wait.id); publish(questions = _snapshot.value.questions.filterNot { it.id == wait.id }) } }
    }

    /** FIFO by receipt sequence within a conversation; callers consume only at turn safe points. */
    fun receiveSteer(conversationId: String, runKey: String?, text: String): SteerNote? = synchronized(lock) {
        if (text.isBlank()) return@synchronized null
        val note = SteerNote(idFactory(), conversationId, runKey, text.trim(), SteerState.Received, clock(), ++steerSequence)
        publish(steers = _snapshot.value.steers + note)
        note
    }
    fun joinSteers(conversationId: String, runKey: String?): List<SteerNote> = synchronized(lock) {
        val ready = _snapshot.value.steers.filter { it.conversationId == conversationId && it.state == SteerState.Received &&
            (runKey == null || it.runKey == null || it.runKey == runKey) }.sortedBy { it.sequence }
        if (ready.isNotEmpty()) {
            val ids = ready.mapTo(hashSetOf()) { it.id }
            publish(steers = _snapshot.value.steers.map { if (it.id in ids) it.copy(state = SteerState.Joined) else it })
        }
        ready.map { it.copy(state = SteerState.Joined) }
    }
    fun markSteerNext(id: String): Boolean = updateSteer(id, SteerState.Next)
    fun cancelSteers(conversationId: String, runKey: String? = null): Int = synchronized(lock) {
        val matching = _snapshot.value.steers.filter { it.conversationId == conversationId && it.state in setOf(SteerState.Received, SteerState.Next) &&
            (runKey == null || it.runKey == runKey) }
        if (matching.isNotEmpty()) {
            val ids = matching.mapTo(hashSetOf()) { it.id }
            publish(steers = _snapshot.value.steers.map { if (it.id in ids) it.copy(state = SteerState.Cancelled) else it })
        }
        matching.size
    }
    private fun updateSteer(id: String, state: SteerState): Boolean = synchronized(lock) {
        val note = _snapshot.value.steers.firstOrNull { it.id == id } ?: return@synchronized false
        if (note.state != SteerState.Received) return@synchronized false
        publish(steers = _snapshot.value.steers.map { if (it.id == id) it.copy(state = state) else it }); true
    }

    fun takeOver(id: String, waitKey: Long): Boolean = synchronized(lock) {
        val current = _snapshot.value.takeovers
        val front = current.firstOrNull() ?: return@synchronized false
        if (front.id != id || front.waitKey != waitKey || front.stage != TakeoverStage.Waiting) return@synchronized false
        publish(takeovers = current.map { if (it.id == id) it.copy(stage = TakeoverStage.HandedOver) else it }); true
    }
    fun handBack(id: String): Boolean = synchronized(lock) {
        val wait = _snapshot.value.takeovers.firstOrNull { it.id == id } ?: return@synchronized false
        if (wait.stage != TakeoverStage.HandedOver) return@synchronized false
        takeoverWaiters[id]?.complete(ProducerWaitOutcome.Resumed) ?: return@synchronized false
        true
    }
    fun cancelTakeover(id: String): Boolean = synchronized(lock) {
        val exists = _snapshot.value.takeovers.any { it.id == id }
        if (exists) takeoverWaiters[id]?.complete(ProducerWaitOutcome.Cancelled)
        exists
    }
    fun answer(id: String, text: String): Boolean = synchronized(lock) {
        val wait = _snapshot.value.questions.firstOrNull { it.id == id } ?: return@synchronized false
        val answer = text.trim()
        if (answer.isEmpty()) return@synchronized false
        questionWaiters[id]?.complete(text) ?: return@synchronized false
        true
    }
    fun cancelQuestion(id: String): Boolean = synchronized(lock) {
        val exists = _snapshot.value.questions.any { it.id == id }
        if (exists) questionWaiters[id]?.complete(null)
        exists
    }
    fun handBackRun(runKey: String): Boolean = snapshot.value.takeovers.firstOrNull { it.runKey == runKey && it.stage == TakeoverStage.HandedOver }?.let { handBack(it.id) } ?: false
    fun handBackFront(): Boolean = snapshot.value.takeovers.firstOrNull { it.stage == TakeoverStage.HandedOver }?.let { handBack(it.id) } ?: false
    fun cancelRun(runKey: String): Boolean {
        val before = snapshot.value
        val takeover = before.takeovers.firstOrNull { it.runKey == runKey }
        val question = before.questions.firstOrNull { it.runKey == runKey }
        val cancelledSteers = before.steers.any { it.runKey == runKey && it.state in setOf(SteerState.Received, SteerState.Next) }
        before.steers.firstOrNull { it.runKey == runKey }?.conversationId?.let { cancelSteers(it, runKey) }
        val cancelled = when {
            takeover != null -> cancelTakeover(takeover.id)
            question != null -> cancelQuestion(question.id)
            else -> false
        }
        return cancelled || cancelledSteers
    }
    private fun publish(takeovers: List<TakeoverWait> = _snapshot.value.takeovers,
                        questions: List<QuestionWait> = _snapshot.value.questions,
                        steers: List<SteerNote> = _snapshot.value.steers,
                        keptPage: KeptPageRecord? = kept) {
        _snapshot.value = CapsuleProducerSnapshot(takeovers.sortedBy { it.createdAtMs }, questions.sortedBy { it.createdAtMs }, steers.sortedBy { it.sequence }, keptPage)
    }

    companion object { const val KEEP_OPEN_MS = 2 * 60 * 60 * 1000L }
}

/** Optional recipe-facing seam keeps old executor callers terminal and deterministic. */
interface RecipeProducerHandler {
    suspend fun ask(runKey: String, conversationId: String, prompt: String, options: List<String>): String?
    suspend fun handOver(runKey: String, conversationId: String, reason: TakeoverReason, message: String): ProducerWaitOutcome
}

class StoreRecipeProducerHandler(private val store: CapsuleProducers) : RecipeProducerHandler {
    override suspend fun ask(runKey: String, conversationId: String, prompt: String, options: List<String>) =
        store.parkQuestion(runKey, conversationId, prompt, options)
    override suspend fun handOver(runKey: String, conversationId: String, reason: TakeoverReason, message: String) =
        store.parkTakeover(runKey, conversationId, reason, message)
}
