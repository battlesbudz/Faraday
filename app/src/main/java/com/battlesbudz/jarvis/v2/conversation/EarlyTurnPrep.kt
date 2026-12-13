package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.memory.MemoryTurnContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

internal data class EarlyTurnPrepResult(
    val partialText: String,
    val memoryContext: MemoryTurnContext?,
    val frontDoor: FrontDoorVerdict?,
    val retrievalMs: Long,
    val classifierMs: Long,
    val finishedAtNs: Long
)

/** Best-effort, read-only work on provisional captions. */
internal class EarlyTurnPrepper(
    private val scope: CoroutineScope,
    private val memory: ConversationMemoryAccess,
    private val frontDoor: suspend (String, String?) -> FrontDoorVerdict?,
    private val contextLimit: () -> Int,
    private val admit: () -> Boolean,
    private val log: (String) -> Unit,
    private val directAudio: Boolean = false
) {
    @Volatile private var latest: EarlyTurnPrepResult? = null
    private var latestJob: Job? = null
    private var latestResultJob: Job? = null
    private var lastSubmitted: String? = null

    @Synchronized
    fun submit(partial: String, previousUser: String?) {
        if (partial.trim().split(Regex("\\s+")).size < 3 || partial == lastSubmitted) return
        lastSubmitted = partial
        val allowed = try {
            admit()
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            log("early_prep admission failed: ${error.message ?: error.javaClass.simpleName}")
            false
        }
        if (!allowed) {
            log("early_prep skipped: admission denied")
            return
        }
        latestJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val thisJob = coroutineContext[Job]
            try {
                val result = coroutineScope {
                    val retrieval = async {
                        val started = System.nanoTime()
                        val context = try {
                            // Direct-audio turns consume this snapshot under the voice
                            // packet caps, so fetch it capped exactly as the final path does.
                            if (directAudio) memory.approvedSnapshotCapped(partial,
                                (contextLimit() / 5).coerceIn(240, ConversationContextPreparation.VOICE_MEMORY_BUDGET_MAX_CHARS),
                                ConversationContextPreparation.VOICE_MEMORY_ENTRY_MAX_CHARS)
                            else memory.approvedSnapshot(partial, (contextLimit() / 5).coerceIn(240, 1_200))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            log("early_prep memory failed: ${error.message ?: error.javaClass.simpleName}")
                            null
                        }
                        context to ((System.nanoTime() - started) / 1_000_000)
                    }
                    val classification = async {
                        val started = System.nanoTime()
                        val verdict = try {
                            frontDoor(partial, previousUser)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            log("early_prep classifier failed: ${error.message ?: error.javaClass.simpleName}")
                            null
                        }
                        verdict to ((System.nanoTime() - started) / 1_000_000)
                    }
                    val (context, retrievalMs) = retrieval.await()
                    val (verdict, classifierMs) = classification.await()
                    EarlyTurnPrepResult(partial, context, verdict, retrievalMs, classifierMs, System.nanoTime())
                }
                synchronized(this@EarlyTurnPrepper) {
                    if (latestJob === thisJob) {
                        latest = result
                        latestResultJob = thisJob
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                log("early_prep failed: ${error.message ?: error.javaClass.simpleName}")
            }
        }
        latestJob = job
        job.start()
    }

    @Synchronized
    fun resultIfReady(): EarlyTurnPrepResult? =
        latest?.takeIf { latestJob?.isCompleted == true && latestResultJob === latestJob }
}
