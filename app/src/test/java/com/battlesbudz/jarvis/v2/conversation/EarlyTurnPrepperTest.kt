package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.memory.ConversationMemoryResult
import com.battlesbudz.jarvis.v2.memory.MemoryDeliveryFence
import com.battlesbudz.jarvis.v2.memory.MemoryTurnContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class EarlyTurnPrepperTest {
    private class Memory(var fail: Boolean = false) : ConversationMemoryAccess {
        override val deliveryFence = MemoryDeliveryFence()
        var calls = 0
        override fun approvedSnapshot(query: String, maxChars: Int): MemoryTurnContext? {
            calls++
            if (fail) error("storage unavailable")
            return MemoryTurnContext("approved", "token", query, null, 1,
                hasApprovedMemories = true, currentEpoch = { 1 })
        }
        override fun adopt(context: MemoryTurnContext) = false
        override fun clearNativeToken() = Unit
        override fun isCurrent(context: MemoryTurnContext) = context.isCurrent()
        override fun consumeHistoryCutoff() = false
        override fun takeCaptureReceipt(prompt: String): ConversationMemoryResult? = null
    }

    private fun verdict() = FrontDoorVerdict(
        FrontDoorDecision("CHAT", 0.1, 0.1, 0.8, false, false, true, false, false), false, "test")

    private suspend fun awaitResult(prepper: EarlyTurnPrepper): EarlyTurnPrepResult {
        var result: EarlyTurnPrepResult? = null
        withTimeout(2_000) {
            while (result == null) {
                result = prepper.resultIfReady()
                if (result == null) delay(1)
            }
        }
        return requireNotNull(result)
    }

    @Test fun submitRunsMemoryAndClassifierAndPublishesCompletedResult() = runBlocking {
        val memory = Memory()
        val frontDoorStarted = CompletableDeferred<Unit>()
        val prepper = EarlyTurnPrepper(this, memory, { _, _ -> frontDoorStarted.complete(Unit); verdict() },
            { 2_000 }, { true }, {})
        prepper.submit("what is the weather", "earlier")
        val result = awaitResult(prepper)
        frontDoorStarted.await()
        assertEquals("what is the weather", result.partialText)
        assertEquals("what is the weather", result.memoryContext?.query)
        assertNotNull(result.frontDoor)
        assertEquals(1, memory.calls)
    }

    @Test fun ignoresShortAndDeniedSubmissions() = runBlocking {
        val memory = Memory()
        val prepper = EarlyTurnPrepper(this, memory, { _, _ -> verdict() }, { 2_000 }, { false }, {})
        prepper.submit("one two", null)
        prepper.submit("one two three", null)
        delay(10)
        assertNull(prepper.resultIfReady())
        assertEquals(0, memory.calls)
    }

    @Test fun memoryFailureProducesNullContextWithoutFailingTurn() = runBlocking {
        val memory = Memory(fail = true)
        val prepper = EarlyTurnPrepper(this, memory, { _, _ -> verdict() }, { 2_000 }, { true }, {})
        prepper.submit("what is the weather", null)
        val result = awaitResult(prepper)
        assertNull(result.memoryContext)
        assertNotNull(result.frontDoor)
    }

    @Test fun newerSubmissionSupersedesUnfinishedOlderWork() = runBlocking {
        val oldStarted = CompletableDeferred<Unit>()
        val memory = Memory()
        val prepper = EarlyTurnPrepper(this, memory, { text, _ ->
            if (text.startsWith("first")) {
                oldStarted.complete(Unit)
                CompletableDeferred<FrontDoorVerdict?>().await()
            } else verdict()
        }, { 2_000 }, { true }, {})
        prepper.submit("first partial phrase", null)
        oldStarted.await()
        prepper.submit("second partial phrase", null)
        assertEquals("second partial phrase", awaitResult(prepper).partialText)
    }
}
