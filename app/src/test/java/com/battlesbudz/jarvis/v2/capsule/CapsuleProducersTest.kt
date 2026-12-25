package com.battlesbudz.jarvis.v2.capsule

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CapsuleProducersTest {
    @Test fun keptPreviewUpdatesProcessLocalKeptState() {
        val store = CapsuleProducers(clock = { 10L }, idFactory = { "kept" })
        val page = store.keepPage("thread", null, "open example", "example.com", "https://example.com", "Example")
        assertNull(page.lastPreview)
        val bitmap = Any()
        assertTrue(store.updateKeptPreview(bitmap))
        assertSame(bitmap, store.keptPage()!!.page.lastPreview)
        store.closeKept()
        assertFalse(store.updateKeptPreview(Any()))
    }
    @Test fun explicitKeepHasSourceAndTwoHourTtlReplacesAndExpires() {
        var now = 1_000L
        val store = CapsuleProducers(clock = { now }, idFactory = { "page-$now" })
        val closes = mutableListOf<KeptPageClose>()
        val first = store.keepPage("conversation-a", "run-a", "Find a train", "rail.example", "https://rail.example/times", "Times") { closes += it }
        store.keepPage("conversation-b", "run-b", "Find a hotel", "stay.example", "https://stay.example", "Stay") { closes += it }
        assertEquals("conversation-a", first.conversationId)
        assertEquals(2 * 60 * 60 * 1000L, first.closesAtMs - first.keptAtMs)
        assertEquals(KeptPageClose.Replaced, closes.single())
        now += 60_000
        assertEquals(119L, store.keptPage()?.remainingMs?.div(60_000))
        now = first.closesAtMs + 1
        assertNull(store.keptPage { closes += it })
        assertEquals(KeptPageClose.Expired, closes.last())
        assertNull(store.snapshot.value.keptPage)
    }

    @Test fun currentPageIsNotKeptUntilExplicitKeepAndUserCloseClears() {
        val store = CapsuleProducers(clock = { 50L }, idFactory = { "kept" })
        assertNull(store.snapshot.value.keptPage)
        store.keepPage("source", null, "Read this", "example.org", "https://example.org", "Example")
        var reason: KeptPageClose? = null
        assertTrue(store.closeKept { reason = it })
        assertEquals(KeptPageClose.User, reason)
        assertNull(store.snapshot.value.keptPage)
    }

    @Test fun takeoverQueueIsOrderedFrontOnlyAndRejectsStaleKeys() = runBlocking {
        var now = 1L
        val store = CapsuleProducers(clock = { now++ }, idFactory = { "wait-${now}" })
        val first = async { store.parkTakeover("r1", "c", TakeoverReason.Payment, "Payment needs you") }
        val second = async { store.parkTakeover("r2", "c", TakeoverReason.Physical, "Please check") }
        while (store.snapshot.value.takeovers.size != 2) delay(1)
        val waits = store.snapshot.value.takeovers
        assertEquals("r1", waits[0].runKey)
        assertEquals(Pair(0, 1), store.snapshot.value.takeoverSpot(waits[0].id))
        assertEquals(Pair(1, 0), store.snapshot.value.takeoverSpot(waits[1].id))
        assertFalse(store.takeOver(waits[1].id, waits[1].waitKey))
        assertFalse(store.takeOver(waits[0].id, waits[0].waitKey + 1))
        assertFalse(store.handBack(waits[0].id))
        assertTrue(store.takeOver(waits[0].id, waits[0].waitKey))
        assertFalse(store.takeOver(waits[0].id, waits[0].waitKey))
        assertTrue(store.handBack(waits[0].id))
        assertEquals(ProducerWaitOutcome.Resumed, first.await())
        assertTrue(store.cancelTakeover(waits[1].id))
        assertEquals(ProducerWaitOutcome.Cancelled, second.await())
    }

    @Test fun questionAllowsExactOptionAndFreeTextAndCancelWakesWaiter() = runBlocking {
        val store = CapsuleProducers()
        val question = async { store.parkQuestion("r", "c", "Choose", listOf("Yes", "No")) }
        while (store.snapshot.value.questions.isEmpty()) delay(1)
        val id = store.snapshot.value.questions.single().id
        assertTrue(store.answer(id, "Yes"))
        assertEquals("Yes", question.await())
        val free = async { store.parkQuestion("r2", "c", "Explain", listOf("Yes")) }
        while (store.snapshot.value.questions.isEmpty()) delay(1)
        assertTrue(store.answer(store.snapshot.value.questions.single().id, "Because it helps"))
        assertEquals("Because it helps", free.await())
        val cancelled = async { store.parkQuestion("r3", "c", "Continue?") }
        while (store.snapshot.value.questions.isEmpty()) delay(1)
        assertTrue(store.cancelQuestion(store.snapshot.value.questions.single().id))
        assertNull(cancelled.await())
    }

    @Test fun cancellationRemovesParkedWait() = runBlocking {
        val store = CapsuleProducers()
        val waiting = async { store.parkTakeover("r", "c", TakeoverReason.Password, "Password step") }
        while (store.snapshot.value.takeovers.isEmpty()) delay(1)
        waiting.cancelAndJoin()
        assertTrue(store.snapshot.value.takeovers.isEmpty())
    }
    @Test fun steerMailboxJoinsFifoAndCancelsPendingNotes() {
        val store = CapsuleProducers(clock = { 10L }, idFactory = { "s${System.nanoTime()}" })
        val first = checkNotNull(store.receiveSteer("c", "run", "first"))
        val second = checkNotNull(store.receiveSteer("c", "run", "second"))
        assertEquals(listOf(first.id, second.id), store.joinSteers("c", "run").map { it.id })
        assertTrue(store.snapshot.value.steers.all { it.state == SteerState.Joined })
        val pending = checkNotNull(store.receiveSteer("c", "run", "later"))
        assertEquals(1, store.cancelSteers("c", "run"))
        assertEquals(SteerState.Cancelled, store.snapshot.value.steers.first { it.id == pending.id }.state)
        assertFalse(store.cancelRun("run")) // The only pending note was already cancelled above.
        assertEquals(SteerState.Cancelled, store.snapshot.value.steers.first { it.id == pending.id }.state)
    }

    @Test fun steerForIdleConversationCanBeClassifiedAsNext() {
        val store = CapsuleProducers(idFactory = { java.util.UUID.randomUUID().toString() })
        val note = checkNotNull(store.receiveSteer("c", null, "follow up"))
        assertTrue(store.markSteerNext(note.id))
        assertEquals(SteerState.Next, store.snapshot.value.steers.single().state)
    }

    @Test fun targetedTurnQueueDrainsInFifoOrderAndAcceptsWhileOccupied() {
        val queue = ConversationTurnQueue<String>()
        queue.append("first"); queue.append("second"); queue.append("third")
        assertEquals(3, queue.size()) // each accepted item is retained before any drain
        assertEquals(listOf("first", "second", "third"), listOf(queue.takeNext(), queue.takeNext(), queue.takeNext()))
        assertNull(queue.takeNext())
    }

    @Test fun safePointJoinsReceivedSteersAndLeavesLateSteerForNextTurn() {
        val store = CapsuleProducers(idFactory = { java.util.UUID.randomUUID().toString() })
        val first = checkNotNull(store.receiveSteer("c", "card-run", "use the named folder"))
        assertEquals("use the named folder", store.joinSteers("c", null).single().text)
        assertEquals(SteerState.Joined, store.snapshot.value.steers.first { it.id == first.id }.state)
        val late = checkNotNull(store.receiveSteer("c", null, "also summarize the result"))
        assertTrue(store.markSteerNext(late.id))
        assertEquals(SteerState.Next, store.snapshot.value.steers.first { it.id == late.id }.state)
    }
}
