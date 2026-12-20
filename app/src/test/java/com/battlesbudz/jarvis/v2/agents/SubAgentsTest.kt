package com.battlesbudz.jarvis.v2.agents

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class SubAgentsTest {
    private class Fixture(private val cap: Int = 4, private val depth: Int = 2) {
        var time = 100L
        private var next = 0
        val events = mutableListOf<String>()
        val registry = SubAgentRegistry(now = { time }, newId = { "id-${++next}" }, maxActive = cap,
            maxDepth = depth, onEvent = { events += it })
        val act = IntentGateResult(IntentVerdict.ACT, true, "The turn intends action.")
        fun spawn(parent: String? = null, title: String = "title", task: String = "task", calls: Int = 20, wall: Long = 60000): SubAgent {
            return (registry.spawn(SpawnRequest(parent, title, task, maxToolCalls = calls, maxWallMs = wall), act) as SpawnOutcome.Started).agent
        }
    }

    @Test fun intentGateFullMatrix() {
        fun decide(label: String?, offered: Boolean = false, intended: Boolean = false) = IntentGate.decide(label, offered, intended)
        assertEquals(IntentVerdict.ACT, decide("CHAT", intended = true).verdict)
        assertTrue(decide("ACT", offered = true).mayUseTools)
        assertEquals(IntentVerdict.UNCLEAR, decide("ACT").verdict)
        assertEquals(IntentVerdict.READ, decide("READ").verdict)
        assertEquals(IntentVerdict.CHAT, decide("CHAT").verdict)
        assertEquals(IntentVerdict.UNCLEAR, decide(null).verdict)
        assertFalse(decide("  mystery ").mayUseTools)
        assertEquals(IntentVerdict.ACT, decide(" aCt ", offered = true).verdict)
    }

    @Test fun disclosureExpandsInCatalogOrderAndKeepsFirstDuplicate() {
        val d = ProgressiveDisclosure(linkedMapOf("a" to listOf("one", "shared"), "b" to listOf("two", "shared"), "c" to listOf("three")),
            initiallyExpanded = setOf("missing"))
        assertTrue(d.visibleTools().isEmpty())
        assertEquals(setOf("a", "b", "c"), d.collapsedGroups())
        assertFalse(d.isExpanded("missing"))
        assertEquals(listOf("shared", "two"), d.expand("b"))
        assertEquals(listOf("shared", "two"), d.visibleTools())
        assertEquals(listOf("one"), d.expand("a"))
        assertEquals(listOf("one", "shared", "two"), d.visibleTools())
        assertEquals(emptyList<String>(), d.expand("a"))
        assertEquals(emptyList<String>(), d.expand("missing"))
        assertEquals(listOf("three"), d.expand("c"))
        assertEquals(listOf("one", "shared", "two", "three"), d.visibleTools())
    }

    @Test fun spawnRefusalsBudgetsParentsDepthAndActiveCap() {
        val f = Fixture(cap = 4)
        val deny = IntentGateResult(IntentVerdict.CHAT, false, "chat")
        assertTrue(f.registry.spawn(SpawnRequest(title = "x", task = "x"), deny) is SpawnOutcome.Refused)
        for (req in listOf(SpawnRequest(title = " ", task = "x"), SpawnRequest(title = "x", task = " "),
            SpawnRequest(title = "x".repeat(121), task = "x"), SpawnRequest(title = "x", task = "x", maxToolCalls = 0),
            SpawnRequest(title = "x", task = "x".repeat(4001)), SpawnRequest(title = "x", task = "x", maxToolCalls = 101),
            SpawnRequest(title = "x", task = "x", maxWallMs = 999), SpawnRequest(title = "x", task = "x", maxWallMs = 1_800_001))) {
            assertTrue(f.registry.spawn(req, f.act) is SpawnOutcome.Refused)
        }
        assertTrue(f.registry.spawn(SpawnRequest(parentId = "missing", title = "x", task = "x"), f.act) is SpawnOutcome.Refused)
        val root = f.spawn()
        val child = f.spawn(root.id)
        val grandchild = f.spawn(child.id)
        assertTrue(f.registry.spawn(SpawnRequest(parentId = grandchild.id, title = "great-grandchild", task = "x"), f.act) is SpawnOutcome.Refused)
        val capFixture = Fixture(cap = 2)
        val capRoot = capFixture.spawn()
        capFixture.spawn()
        assertTrue(capFixture.registry.spawn(SpawnRequest(title = "full", task = "x"), capFixture.act) is SpawnOutcome.Refused)
        assertTrue(capFixture.registry.finish(capRoot.id, "done"))
        assertTrue(capFixture.registry.spawn(SpawnRequest(title = "freed", task = "x"), capFixture.act) is SpawnOutcome.Started)
        assertTrue(f.registry.finish(root.id, "done"))
        assertTrue(f.registry.spawn(SpawnRequest(parentId = root.id, title = "terminal parent", task = "x"), f.act) is SpawnOutcome.Refused)
    }

    @Test fun lifecycleAndUsageMeter() {
        val f = Fixture()
        val a = f.spawn()
        assertEquals(0L, f.registry.snapshot(a.id)!!.usage.wallMs(500))
        assertFalse(f.registry.start("nope"))
        assertTrue(f.registry.start(a.id))
        assertFalse(f.registry.start(a.id))
        assertEquals(400L, f.registry.snapshot(a.id)!!.usage.wallMs(500))
        f.time = 150
        assertTrue(f.registry.recordFirstFeedback(a.id))
        assertFalse(f.registry.recordFirstFeedback(a.id))
        assertTrue(f.registry.recordRoundTrip(a.id, 20, 8))
        assertTrue(f.registry.recordRoundTrip(a.id, -2, 5))
        val before = f.registry.snapshot(a.id)!!.usage
        assertEquals(2, before.roundTrips)
        assertEquals(20L, before.inputTokens)
        assertEquals(13L, before.outputTokens)
        assertEquals(50L, before.timeToFirstFeedbackMs())
        assertTrue(before.summary(170).contains("round trips 2, tool calls 0, tokens in 20 out 13"))
        f.time = 200
        assertTrue(f.registry.finish(a.id, "r".repeat(2100)))
        val done = f.registry.snapshot(a.id)!!
        assertEquals(100L, done.usage.wallMs(900))
        assertEquals(2000, done.resultSummary!!.length)
        assertFalse(f.registry.start(a.id)); assertFalse(f.registry.finish(a.id, "again"))
        assertFalse(f.registry.fail(a.id, "again")); assertFalse(f.registry.cancel(a.id))
        val failed = f.spawn()
        assertTrue(f.registry.fail(failed.id, "e".repeat(600)))
        assertEquals(500, f.registry.snapshot(failed.id)!!.failureReason!!.length)
        assertFalse(f.registry.fail(failed.id, "again"))
    }

    @Test fun toolAndTimeBudgetsFailClosed() {
        val f = Fixture()
        val a = f.spawn(calls = 1)
        assertTrue(f.registry.recordToolCall(a.id) is ToolCallOutcome.Refused)
        assertEquals(SubAgentState.QUEUED, f.registry.snapshot(a.id)!!.state)
        assertTrue(f.registry.start(a.id))
        assertEquals(ToolCallOutcome.Allowed, f.registry.recordToolCall(a.id))
        assertTrue(f.registry.recordToolCall(a.id) is ToolCallOutcome.Refused)
        assertTrue(f.registry.snapshot(a.id)!!.failureReason!!.contains("tool-call", ignoreCase = true))
        val b = f.spawn(wall = 1000)
        assertTrue(f.registry.start(b.id)); f.time += 1001
        assertFalse(f.registry.recordRoundTrip(b.id))
        assertTrue(f.registry.snapshot(b.id)!!.failureReason!!.contains("Time budget"))
        val c = f.spawn(wall = 1000)
        assertTrue(f.registry.start(c.id)); f.time += 1001
        assertTrue(f.registry.recordToolCall(c.id) is ToolCallOutcome.Refused)
        assertEquals(SubAgentState.FAILED, f.registry.snapshot(c.id)!!.state)
    }

    @Test fun interjectionsQueueEditWithdrawAndDrain() {
        val f = Fixture()
        val a = f.spawn()
        val one = (f.registry.interject(a.id, "one") as InterjectionOutcome.Queued).interjection
        val two = (f.registry.interject(a.id, "two") as InterjectionOutcome.Queued).interjection
        assertTrue(f.registry.editInterjection(a.id, one.id, "edited"))
        assertTrue(f.registry.withdrawInterjection(a.id, two.id))
        assertEquals(listOf("edited"), f.registry.drainInterjections(a.id))
        assertTrue(f.registry.drainInterjections(a.id).isEmpty())
        assertFalse(f.registry.editInterjection(a.id, one.id, "late"))
        assertFalse(f.registry.withdrawInterjection(a.id, one.id))
        assertTrue(f.registry.interject(a.id, "").let { it is InterjectionOutcome.Refused })
        assertTrue(f.registry.interject(a.id, "x".repeat(2001)) is InterjectionOutcome.Refused)
        repeat(20) { assertTrue(f.registry.interject(a.id, "q$it") is InterjectionOutcome.Queued) }
        assertTrue(f.registry.interject(a.id, "overflow") is InterjectionOutcome.Refused)
        f.registry.finish(a.id, "done")
        assertTrue(f.registry.interject(a.id, "late") is InterjectionOutcome.Refused)
    }

    @Test fun cancellationCascadesOnlyToNonterminalDescendants() {
        val f = Fixture(cap = 8)
        val root = f.spawn()
        val child = f.spawn(root.id)
        val grandchild = f.spawn(child.id)
        val terminal = f.spawn(root.id)
        val other = f.spawn()
        f.registry.finish(terminal.id, "done")
        assertTrue(f.registry.cancel(root.id))
        assertEquals(SubAgentState.CANCELLED, f.registry.snapshot(root.id)!!.state)
        assertEquals(SubAgentState.CANCELLED, f.registry.snapshot(child.id)!!.state)
        assertEquals(SubAgentState.CANCELLED, f.registry.snapshot(grandchild.id)!!.state)
        assertEquals(SubAgentState.SUCCEEDED, f.registry.snapshot(terminal.id)!!.state)
        assertEquals(SubAgentState.QUEUED, f.registry.snapshot(other.id)!!.state)
        assertFalse(f.registry.cancel(root.id))
    }

    @Test fun runWithSuccessExceptionAndTerminalWins() = runBlocking {
        val f = Fixture()
        val a = f.spawn()
        val result = f.registry.runWith(a.id, SubAgentRunner { _, controls ->
            assertTrue(f.registry.interject(a.id, "mid-run") is InterjectionOutcome.Queued)
            assertEquals(listOf("mid-run"), controls.drainInterjections())
            assertEquals(ToolCallOutcome.Allowed, controls.recordToolCall())
            controls.recordFirstFeedback()
            controls.recordRoundTrip(4, 9)
            "result"
        })!!
        assertEquals(SubAgentState.SUCCEEDED, result.state)
        assertEquals("result", result.resultSummary)
        assertEquals(1, result.usage.toolCalls)
        assertEquals(1, result.usage.roundTrips)

        val failure = f.spawn()
        val failed = f.registry.runWith(failure.id, SubAgentRunner { _, _ -> error("boom") })!!
        assertEquals(SubAgentState.FAILED, failed.state)
        assertTrue(failed.failureReason!!.contains("IllegalStateException: boom"))

        val budget = f.spawn(calls = 1)
        val budgetResult = f.registry.runWith(budget.id, SubAgentRunner { _, controls ->
            controls.recordToolCall(); controls.recordToolCall(); "ignored"
        })!!
        assertEquals(SubAgentState.FAILED, budgetResult.state)
        assertNull(budgetResult.resultSummary)

        val cancelled = f.spawn()
        val cancelledResult = f.registry.runWith(cancelled.id, SubAgentRunner { agent, _ ->
            f.registry.cancel(agent.id)
            "ignored"
        })!!
        assertEquals(SubAgentState.CANCELLED, cancelledResult.state)
        val interrupted = f.spawn()
        try {
            f.registry.runWith(interrupted.id, SubAgentRunner { _, _ -> throw CancellationException("stop") })
            fail("CancellationException must be rethrown")
        } catch (_: CancellationException) {
            assertEquals(SubAgentState.CANCELLED, f.registry.snapshot(interrupted.id)!!.state)
        }
        assertNull(f.registry.runWith("missing", SubAgentRunner { _, _ -> fail("must not run"); "" }))
        val queued = f.spawn()
        assertTrue(f.registry.start(queued.id))
        assertEquals(SubAgentState.RUNNING, f.registry.runWith(queued.id, SubAgentRunner { _, _ -> fail("must not run"); "" })!!.state)
    }

    @Test fun eventsExcludeTaskInterjectionAndResultText() {
        val f = Fixture()
        val secret = "distinctive-secret-9f21"
        val a = f.spawn(task = secret)
        f.registry.start(a.id)
        f.registry.interject(a.id, secret)
        f.registry.finish(a.id, secret)
        assertTrue(f.events.isNotEmpty())
        assertTrue(f.events.none { secret in it })
    }
}
