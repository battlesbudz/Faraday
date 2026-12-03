package com.battlesbudz.jarvis.v2.verification

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.battlesbudz.jarvis.v2.actions.*
import com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder
import com.battlesbudz.jarvis.v2.chat.ShortTermConversationContext
import com.battlesbudz.jarvis.v2.memory.*
import com.battlesbudz.jarvis.v2.voice.*
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseJourneyTaskLogicTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()



    private class FakeScreenBridge(
        var observation: ScreenObservation? = null,
        var available: Boolean = true
    ) : ScreenBridge {
        val tapped = mutableListOf<ScreenNode>()
        val scrolled = mutableListOf<Pair<ScreenNode, ScreenScrollDirection>>()
        val typed = mutableListOf<Pair<ScreenNode, String>>()
        var overlayShown = false

        override fun isAvailable(): Boolean = available
        override fun observe(): ScreenObservation? = observation
        override fun currentWindowIdentity(): String? = observation?.windowIdentity
        override fun currentContentFingerprint(): String? =
            observation?.let { contentFingerprintOf(it.nodes) }
        override fun tap(node: ScreenNode): Boolean {
            tapped += node
            return true
        }
        override fun scroll(node: ScreenNode, direction: ScreenScrollDirection): Boolean {
            scrolled += node to direction
            return true
        }
        override fun type(node: ScreenNode, text: String): Boolean {
            typed += node to text
            return true
        }
        override fun showStopOverlay(taskLabel: String): Boolean {
            overlayShown = true
            return true
        }
        override fun hideStopOverlay() {
            overlayShown = false
        }
    }

    private fun screenFixtureNodes() = listOf(
        ScreenNode("n0", "Search", "button", "10,20-100,80", clickable = true,
            viewId = "com.example.app:id/search", windowIdentity = "com.example.app#1"),
        ScreenNode("n1", "Name", "field", "10,100-400,160", editable = true,
            viewId = "com.example.app:id/name", windowIdentity = "com.example.app#1"),
        ScreenNode("n2", "Results", "list", "0,200-1080,1800", scrollable = true,
            viewId = "com.example.app:id/results", windowIdentity = "com.example.app#1")
    )

    @Test fun test19_retryLiteralUnknownAppStopsWithoutBattery() {
        val plan = com.battlesbudz.jarvis.v2.ai.TurnOrchestrator(com.battlesbudz.jarvis.v2.ai.ReferenceGroundingClient())
            .plan("I said, can you open up the fistbook and tell me what my battery percentage is?")
        assertEquals(com.battlesbudz.jarvis.v2.ai.TurnKind.NORMAL_CHAT, plan.kind)
        assertNull(plan.lookupQuery)
        val ready = plan.actionPlan as ActionTurnPlan.Ready
        assertEquals("fistbook", ready.steps.first().request.arguments["app"])
        var calls = 0
        val substituted = ActionTurnRunner(MobileActionExecutor { calls++; ExecutionResult(true, "bad") }).run(ready, listOf(listOf(
            com.battlesbudz.jarvis.v2.ai.ToolCall("open_app", "{\"app\":\"Facebook\"}"))))
        assertFalse(substituted.completed); assertEquals(0, calls)
        var androidAttempts = 0
        val real = AndroidMobileActionExecutor(context)
        val outcome = ActionTurnRunner(MobileActionExecutor { action -> androidAttempts++; real.execute(action) }).run(ready, listOf(listOf(
            com.battlesbudz.jarvis.v2.ai.ToolCall("open_app", "{\"app\":\"fistbook\"}"),
            com.battlesbudz.jarvis.v2.ai.ToolCall("read_battery", "{}"))))
        assertFalse(outcome.completed); assertEquals(1, androidAttempts); assertEquals(1, outcome.receipts.size)
        assertFalse(outcome.receipts.single().result.succeeded)
        assertEquals("open_app", outcome.receipts.single().request.name)
    }

    @Test fun test28_voiceNavigationRetainsCallIdUntilExplicitEnd() {
        val preferences = context.getSharedPreferences("voice-navigation-contract", android.content.Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val controller = VoiceSessionController(SharedPreferencesVoiceCallStore(preferences))
        val call = controller.beginCall()
        // ConversationScreen dispatches these same transitions to its end-call callback.
        VoiceNavigationPolicy.dispatch(VoiceNavigationPolicy.Transition.SHOW_CHAT) { controller.end() }
        assertEquals(call.id, controller.currentCallId())
        VoiceNavigationPolicy.dispatch(VoiceNavigationPolicy.Transition.SHOW_VOICE) { controller.end() }
        assertEquals(call.id, controller.currentCallId())
        VoiceNavigationPolicy.dispatch(VoiceNavigationPolicy.Transition.EXPLICIT_END) { controller.end() }
        assertNull(controller.currentCallId())
    }


    @Test fun test51_mediaTextRequestParsesAndDispatches() {
        // Regression for the Fold 6 report (2026-10-04): text "pause music" must
        // become a Ready media_control plan and dispatch through the real
        // executor. A NotAction plan would fall through to chat and let the
        // model hallucinate success, which is the bug being fixed.
        val plan = ActionTurnPlan.parse("pause music")
        assertTrue("text 'pause music' must parse as an action plan, was $plan",
            plan is ActionTurnPlan.Ready)
        val request = (plan as ActionTurnPlan.Ready).steps.single().request
        assertEquals("media_control", request.name)
        assertEquals("pause", request.arguments["action"])
        val pipeline = MobileActionPipeline(executor = AndroidMobileActionExecutor(context))
        val result = pipeline.execute(request)
        assertTrue("parsed media_control must dispatch: ${result.message}", result.succeeded)
        assertTrue("receipt must describe the dispatch honestly, not claim a playback change",
            result.message.contains("active media session"))
    }

    @Test fun test56_screenTapNeedsVerifiedTarget() {
        val bridge = FakeScreenBridge(observation = ScreenObservation("com.example.app", screenFixtureNodes(), windowIdentity = "com.example.app#1"))
        val session = ScreenControlSession()
        val pipeline = MobileActionPipeline(
            executor = AndroidMobileActionExecutor(context, screenBridge = bridge, screenSession = session)
        )
        // Mutations need an admitted session grant; without it nothing dispatches.
        val denied = pipeline.execute(ActionRequest("screen_tap", mapOf("target" to "n0", "token" to "abcdef1234567890")))
        assertFalse("unadmitted tap must not dispatch: ${denied.message}", denied.succeeded)
        assertTrue(denied.message.contains("approval"))
        assertTrue(bridge.tapped.isEmpty())

        assertEquals(AdmitResult.Admitted, session.admit("test-41", userApproved = true))
        val observed = pipeline.execute(ActionRequest("screen_observe"))
        assertTrue("observe must succeed: ${observed.message}", observed.succeeded)
        val token = session.currentToken!!
        assertTrue(observed.message.contains("observation token: $token"))

        // A well-formed but stale token never dispatches.
        val stale = pipeline.execute(ActionRequest("screen_tap", mapOf("target" to "n0", "token" to "0000000000000000")))
        assertFalse("stale token must not dispatch: ${stale.message}", stale.succeeded)
        assertTrue(stale.message.contains("stale"))
        assertTrue(bridge.tapped.isEmpty())

        // Fresh token plus verified target dispatches with an honest receipt.
        val tapped = pipeline.execute(ActionRequest("screen_tap", mapOf("target" to "n0", "token" to token)))
        assertTrue("verified tap must dispatch: ${tapped.message}", tapped.succeeded)
        assertEquals(listOf("n0"), bridge.tapped.map { it.id })

        // Wrong-kind target is rejected without dispatch.
        val wrongKind = pipeline.execute(
            ActionRequest("screen_type", mapOf("target" to "n0", "text" to "hi", "token" to token))
        )
        assertFalse("non-editable type target must not dispatch", wrongKind.succeeded)
        assertTrue(bridge.typed.isEmpty())

        // Release ends the grant; the overlay hides with it.
        assertTrue(bridge.showStopOverlay("test-41"))
        session.release()
        bridge.hideStopOverlay()
        assertFalse(session.isAdmitted)
        assertFalse(bridge.overlayShown)
    }

    @Test fun test57_touchPauseAndIdleResumeReobserves() {
        var now = 10_000L
        val bridge = FakeScreenBridge(observation = ScreenObservation("com.example.app", screenFixtureNodes(), windowIdentity = "com.example.app#1"))
        val session = ScreenControlSession(clock = { now }, touchIdleMs = 3_000L)
        val pipeline = MobileActionPipeline(
            executor = AndroidMobileActionExecutor(context, screenBridge = bridge, screenSession = session)
        )
        session.admit("test-42", userApproved = true)
        assertTrue(pipeline.execute(ActionRequest("screen_observe")).succeeded)
        val token = session.currentToken!!

        // Manual touch pauses dispatch.
        session.noteTouchStart()
        val paused = pipeline.execute(ActionRequest("screen_tap", mapOf("target" to "n0", "token" to token)))
        assertFalse("tap during manual touch must pause: ${paused.message}", paused.succeeded)
        assertTrue(paused.message.contains("touching the screen"))
        assertTrue(bridge.tapped.isEmpty())

        // After the touch-idle interval the executor re-observes the changed
        // screen without a countdown; the pre-touch token is stale by design.
        session.noteTouchEnd()
        now += 3_000L
        bridge.observation = ScreenObservation(
            "com.example.other",
            listOf(ScreenNode("n0", "Other", "button", "0,0-50,50", clickable = true,
                viewId = "com.example.other:id/other", windowIdentity = "com.example.other#1")),
            windowIdentity = "com.example.other#1"
        )
        val resumed = pipeline.execute(ActionRequest("screen_tap", mapOf("target" to "n0", "token" to token)))
        assertFalse("pre-touch token must be stale after resume: ${resumed.message}", resumed.succeeded)
        assertTrue(resumed.message.contains("stale"))
        assertTrue(bridge.tapped.isEmpty())

        // The resume re-observed: a fresh observation token dispatches.
        val token2 = session.currentToken!!
        assertNotEquals(token, token2)
        val retried = pipeline.execute(ActionRequest("screen_tap", mapOf("target" to "n0", "token" to token2)))
        assertTrue("fresh token must dispatch after resume: ${retried.message}", retried.succeeded)
        assertEquals(listOf("n0"), bridge.tapped.map { it.id })
    }

    @Test fun test60_conflictingScreenTaskQueuesBehindTheLease() {
        // T02: a follow-up screen task approved while another group holds the
        // lease is denied a second grant and stays waiting for its turn; it is
        // never rejected and never steals the lease.
        val session = ScreenControlSession()
        val bridge = FakeScreenBridge(observation = ScreenObservation("com.example.app", screenFixtureNodes(), windowIdentity = "com.example.app#1"))
        val token = session.recordObservation(checkNotNull(bridge.observation))
        val ledger = ToolTaskLedger()
        val admission = ScreenApprovalAdmission(session)
        fun parkTap(): Triple<ToolTaskGroup, ToolTaskAttempt, ActionApprovalRequest> {
            val group = ledger.admit(listOf(ActionRequest("screen_tap", mapOf("target" to "n0", "token" to token))), "thread-1")
            val attempt = checkNotNull(ledger.get(group.attemptIds.single()))
            val pending = ledger.requestApproval(attempt.id, attempt.generation, "native", MobileToolCatalog.VERSION)
            return Triple(group, pending.task, pending.approval)
        }
        val (groupA, _, approvalA) = parkTap()
        val taskA = checkNotNull(ledger.get(groupA.attemptIds.single()))
        assertEquals(AdmitResult.Admitted, admission.admitForApproval(taskA, approvalA))
        val (groupB, _, approvalB) = parkTap()
        val taskB = checkNotNull(ledger.get(groupB.attemptIds.single()))
        val denied = admission.admitForApproval(taskB, approvalB)
        assertTrue("second grant must be denied while the lease is held, was: $denied", denied is AdmitResult.Denied)
        assertEquals("lease must stay with the first group", groupA.id, session.holderGroupId)
        assertEquals("denied task stays waiting for its turn", ToolTaskState.WAITING_APPROVAL, ledger.get(taskB.id)?.state)
        assertFalse("denied approval stays unconsumed",
            checkNotNull(ledger.journal().approvals.find { it.id == approvalB.id }).consumed)
        // The first group finishes: the lease releases and the queued task can
        // take its turn.
        assertTrue(session.releaseIf(groupA.id))
        assertEquals(AdmitResult.Admitted, admission.admitForApproval(taskB, approvalB))
        assertEquals(groupB.id, session.holderGroupId)
        // Independent (non-screen) work is never blocked by the lease.
        val scheduler = TaskScheduler()
        assertEquals(ScheduleDecision.RunNow, scheduler.schedule(
            scheduler.resourceFor(ActionRequest("read_battery")), listOf(TaskResource(TaskResourceKind.SCREEN_LEASE))))
    }

    @Test fun test63_sourceAccessDenialBlocksDispatchAcrossAdapters() {
        // T08: first-source access is remembered per family; a denial or
        // revocation blocks dispatch on every adapter with a truthful
        // receipt, and a new tool can never broaden an existing grant's
        // scope. The approval claim path is blocked too.
        val dispatched = AtomicInteger(0)
        val executor = MobileActionExecutor { dispatched.incrementAndGet(); ExecutionResult(true, "ok") }
        val ledger = ToolTaskLedger()
        val access = ToolSourceAccess(ledger)
        val pipeline = JournaledActionPipeline(ledger, executor,
            sourceAccess = access,
            capabilityProbe = ToolCapabilityProbe { null },
            lockGate = DeviceLockGate(isLocked = { false }))
        // First grant: read_battery succeeds and its family access is remembered.
        assertTrue(pipeline.execute(ActionRequest("read_battery")).succeeded)
        val record = ledger.journal().sourceAccess.single { it.family == "phone" }
        assertEquals(SourceAccessState.GRANTED, record.state)
        assertEquals(ToolSourcePolicy.familyScopes("phone"), record.scopes)
        // Revocation blocks the direct path with an honest receipt.
        assertTrue(access.revoke("phone"))
        val denied = pipeline.execute(ActionRequest("set_volume", mapOf("level" to "25")))
        assertFalse(denied.succeeded)
        assertEquals(ExecutionResult.Outcome.DENIED_PERMISSION, denied.outcome)
        // Revocation blocks the approval claim path too: no dispatch.
        val group = ledger.admit(listOf(ActionRequest("read_battery")), "thread-49")
        val attempt = checkNotNull(ledger.get(group.attemptIds.single()))
        val pending = ledger.requestApproval(attempt.id, attempt.generation, "native", MobileToolCatalog.VERSION)
        assertNull("revoked family must not claim",
            ledger.claim(pending.task.id, pending.task.generation, approval = pending.approval))
        assertEquals("exactly one real dispatch happened", 1, dispatched.get())
        // A new tool can never broaden an existing grant's scope: a record
        // claiming another family's scopes does not admit.
        val tamperedStore = InMemoryToolTaskStore()
        tamperedStore.updateJournal { j -> j.copy(sourceAccess = listOf(
            ToolSourceAccessRecord("web", setOf("screen.control"), SourceAccessState.GRANTED, 0))) }
        val tamperedDenial = ToolSourceAccess(ToolTaskLedger(tamperedStore))
            .denial(ActionRequest("open_website", mapOf("url" to "https://example.com")))
        assertNotNull("out-of-family scope must not admit", tamperedDenial)
        assertEquals(ExecutionResult.Outcome.DENIED_PERMISSION, tamperedDenial!!.outcome)
    }

    @Test fun test66_crashBeforeAndAfterDispatchReconcilesWithoutRepeat() {
        // T10: crash before dispatch and crash after dispatch both recover to
        // an unknown outcome; stale callbacks are rejected and the unknown
        // mutation is never blindly repeated.
        val file = File(context.cacheDir, "release-m1e-crash.json").apply { delete() }
        try {
            val dispatched = AtomicInteger(0)
            val executor = MobileActionExecutor {
                dispatched.incrementAndGet()
                ExecutionResult(true, "Battery 80%")
            }
            // Crash before dispatch: claimed RUNNING, then "process death".
            var ledger = ToolTaskLedger(FileToolTaskStore(file))
            val before = ledger.admit(listOf(ActionRequest("read_battery")), "thread-52")
            val beforeAttempt = checkNotNull(ledger.get(before.attemptIds.single()))
            val claimedBefore = checkNotNull(ledger.claim(beforeAttempt.id, beforeAttempt.generation))
            ledger = ToolTaskLedger(FileToolTaskStore(file))
            val recoveredBefore = ledger.recoverAfterRestart().single { it.id == claimedBefore.id }
            assertEquals(ToolTaskState.UNKNOWN_OUTCOME, recoveredBefore.state)
            assertNull("stale pre-crash callback must be rejected",
                ledger.finish(claimedBefore, ExecutionResult(true, "late")))
            assertEquals(ToolTaskState.UNKNOWN_OUTCOME, ledger.get(claimedBefore.id)?.state)
            assertTrue(ledger.reconcileUnknown(recoveredBefore.id, recoveredBefore.generation))
            // Crash after dispatch: the real effect happened once, then
            // "death" before the receipt saved.
            val after = ledger.admit(listOf(ActionRequest("read_battery")), "thread-52")
            val afterAttempt = checkNotNull(ledger.get(after.attemptIds.single()))
            val claimedAfter = checkNotNull(ledger.claim(afterAttempt.id, afterAttempt.generation))
            val afterAction = (MobileActionValidator().validate(claimedAfter.request) as ActionValidation.Valid).action
            executor.execute(afterAction)
            assertEquals(1, dispatched.get())
            ledger = ToolTaskLedger(FileToolTaskStore(file))
            val recoveredAfter = ledger.recoverAfterRestart().single { it.id == claimedAfter.id }
            assertEquals(ToolTaskState.UNKNOWN_OUTCOME, recoveredAfter.state)
            assertTrue(ledger.reconcileUnknown(recoveredAfter.id, recoveredAfter.generation))
            // Neither unknown mutation is ever repeated.
            val pipeline = JournaledActionPipeline(ledger, executor)
            for (id in listOf(claimedBefore.id, claimedAfter.id)) {
                val retry = pipeline.executeAttempt(checkNotNull(ledger.get(id)))
                assertFalse("reconciled attempt must not redispatch", retry.succeeded)
            }
            assertEquals("the effect happened exactly once", 1, dispatched.get())
        } finally { file.delete() }
    }

    @Test fun test67_routineGrantReuseMatchesLimitsAndDisablePausesAffectedTasks() {
        // T11: a saved workflow's routine steps run under a reusable routine
        // grant whose exact limits must match; an approval wait blocks only
        // its dependents; disabling the routine pauses affected work while
        // unrelated tasks are untouched.
        val dispatched = AtomicInteger(0)
        val executor = MobileActionExecutor { dispatched.incrementAndGet(); ExecutionResult(true, "ok") }
        val store = InMemoryToolTaskStore()
        val tasks = ToolTaskLedger(store)
        val workflows = WorkflowLedger(store)
        val battery = ActionRequest("read_battery")
        val volume20 = ActionRequest("set_volume", mapOf("level" to "20"))
        val definition = WorkflowDefinition(UUID.randomUUID().toString(), "Evening check", "test",
            listOf(WorkflowStep.Tool(UUID.randomUUID().toString(), battery),
                WorkflowStep.Tool(UUID.randomUUID().toString(), volume20)),
            listOf(WorkflowTrigger.Manual), WorkflowOrigin.CONVERSATION, createdAtMs = 0, updatedAtMs = 0)
        val saved = workflows.saveDraft(definition)
        workflows.enable(saved.id)
        // Production-shaped dispatch: reuse the exact-limits grant, admit
        // under ROUTINE authority, claim and dispatch through the pipeline —
        // one step at a time, so a failure stops later steps.
        fun dispatchStep(request: ActionRequest): ExecutionResult {
            val grant = workflows.reusableGrant(saved.id, listOf(request))
                ?: workflows.createGrant(saved.id, listOf(request))
            val group = tasks.admit(listOf(request), "workflow:occ-53",
                authority = ToolAuthority.ROUTINE, grantId = grant.id)
            val attempt = checkNotNull(tasks.get(group.attemptIds.single()))
            return JournaledActionPipeline(tasks, executor).executeAttempt(attempt)
        }
        val occurrence = checkNotNull(workflows.scheduleOccurrence(saved.id, 0,
            System.currentTimeMillis() - 1, System.currentTimeMillis() - 1, "t53-1"))
        val claimedOccurrence = checkNotNull(workflows.claimDueOccurrence(occurrence.id))
        val outcome = WorkflowEngine().run(checkNotNull(workflows.definitionFor(claimedOccurrence)),
            dispatch = ::dispatchStep)
        assertTrue("routine occurrence completes under its grant", outcome is WorkflowRunOutcome.Completed)
        assertEquals(2, dispatched.get())
        // Each routine step ran under its own exact-limits grant (one grant
        // per resolved request, so placeholder-resolved dispatches still
        // match exactly). Those grants are reusable for identical limits —
        // but never for changed limits, and a new tool can never broaden one.
        val batteryGrant = checkNotNull(workflows.reusableGrant(saved.id, listOf(battery)))
        val volumeGrant = checkNotNull(workflows.reusableGrant(saved.id, listOf(volume20)))
        assertNotNull(volumeGrant)
        assertNull("changed limits must not reuse the grant",
            workflows.reusableGrant(saved.id, listOf(battery, ActionRequest("set_volume", mapOf("level" to "30")))))
        // A second occurrence reuses the identical-limits grants; no new
        // grants are minted for the same limits.
        val grantsBefore = store.readJournal().grants.size
        val occurrenceB = checkNotNull(workflows.scheduleOccurrence(saved.id, 0,
            System.currentTimeMillis() - 1, System.currentTimeMillis() - 1, "t53-1b"))
        val claimedB = checkNotNull(workflows.claimDueOccurrence(occurrenceB.id))
        val outcomeB = WorkflowEngine().run(checkNotNull(workflows.definitionFor(claimedB)),
            dispatch = ::dispatchStep)
        assertTrue("second occurrence completes", outcomeB is WorkflowRunOutcome.Completed)
        assertEquals("identical limits reuse the existing grants",
            grantsBefore, store.readJournal().grants.size)
        try {
            tasks.admit(listOf(battery, ActionRequest("set_volume", mapOf("level" to "30"))),
                "workflow:occ-x", authority = ToolAuthority.ROUTINE, grantId = batteryGrant.id)
            fail("admit must reject requests outside the grant's exact limits")
        } catch (_: IllegalArgumentException) { }
        // Approval waits block dependents only.
        val waiting = tasks.admit(listOf(battery, volume20), "chat-t53")
        val first = checkNotNull(tasks.get(waiting.attemptIds[0]))
        tasks.requestApproval(first.id, first.generation, "native", MobileToolCatalog.VERSION)
        val second = checkNotNull(tasks.get(waiting.attemptIds[1]))
        assertNull("dependent step cannot claim while its approval waits", tasks.claim(second.id, second.generation))
        val independent = tasks.admit(listOf(battery), "chat-t53-free")
        val freeAttempt = checkNotNull(tasks.get(independent.attemptIds.single()))
        assertNotNull("independent work is unaffected", tasks.claim(freeAttempt.id, freeAttempt.generation))
        // Disable pauses the routine's unfinished work, not the unrelated wait.
        val occurrence2 = checkNotNull(workflows.scheduleOccurrence(saved.id, 0,
            System.currentTimeMillis() + 600_000, System.currentTimeMillis() + 600_000, "t53-2"))
        val disabled = workflows.disable(saved.id)
        assertTrue(occurrence2.id in disabled.pausedOccurrenceIds)
        assertEquals(WorkflowOccurrenceState.CANCELLED, workflows.occurrence(occurrence2.id)!!.state)
        assertEquals("unrelated approval wait untouched",
            ToolTaskState.WAITING_APPROVAL, tasks.get(first.id)!!.state)
    }

    @Test fun test68_workflowDraftNeedsEnablementAndRevisionKeepsRunningVersion() {
        // T12: a conversation-created workflow shows its plain-language
        // summary and cannot run until explicitly enabled; revising the
        // definition never mutates an already-running occurrence's version.
        val store = InMemoryToolTaskStore()
        val workflows = WorkflowLedger(store)
        val v1 = WorkflowDefinition(UUID.randomUUID().toString(), "Morning briefing", "test",
            listOf(WorkflowStep.Tool(UUID.randomUUID().toString(), ActionRequest("read_battery"))),
            listOf(WorkflowTrigger.Daily(7, 0)), WorkflowOrigin.CONVERSATION, createdAtMs = 0, updatedAtMs = 0)
        val draft = workflows.saveDraft(v1)
        val preview = workflows.preview(draft.id)
        assertTrue(preview.contains("Morning briefing"))
        assertTrue("preview names the step", preview.contains("battery"))
        assertTrue("preview names the trigger", preview.contains("07:00"))
        assertTrue("preview states the draft needs enabling", preview.contains("draft"))
        assertNull("disabled drafts schedule nothing",
            workflows.scheduleOccurrence(draft.id, 0, System.currentTimeMillis() + 60_000,
                System.currentTimeMillis() + 60_000, "t54-1"))
        // Capture path: a completed task becomes a disabled draft too.
        val tasks = ToolTaskLedger(store)
        val group = tasks.admit(listOf(ActionRequest("read_battery")), "chat-t54")
        val attempt = checkNotNull(tasks.get(group.attemptIds.single()))
        tasks.finish(checkNotNull(tasks.claim(attempt.id, attempt.generation)),
            ExecutionResult(true, "Battery is at 80 percent."))
        val captured = checkNotNull(workflows.captureFromTask(group.id, "Battery check"))
        assertFalse("captured drafts start disabled", captured.enabled)
        assertEquals(WorkflowOrigin.CAPTURED, captured.origin)
        // Enable, start an occurrence, then revise: the running one keeps v1.
        workflows.enable(draft.id)
        val occurrence = checkNotNull(workflows.scheduleOccurrence(draft.id, 0,
            System.currentTimeMillis() - 1, System.currentTimeMillis() - 1, "t54-2"))
        val running = checkNotNull(workflows.claimDueOccurrence(occurrence.id))
        val revised = workflows.revise(draft.id, v1.copy(name = "Morning briefing v2", steps = listOf(
            WorkflowStep.Tool(UUID.randomUUID().toString(), ActionRequest("read_battery")),
            WorkflowStep.Tool(UUID.randomUUID().toString(), ActionRequest("set_volume", mapOf("level" to "20"))))))
        assertEquals(2, revised.version)
        assertEquals("running occurrence keeps its pinned version",
            1, checkNotNull(workflows.definitionFor(running)).version)
        assertEquals(2, checkNotNull(workflows.current(draft.id)).version)
        assertTrue(workflows.preview(draft.id).contains("Morning briefing v2"))
    }

    @Test fun test70_missedRunEvaluationAndBoundedEffort() {
        // T14: a missed run is evaluated against current circumstances —
        // run if relevant, report if not, ask if uncertain — with decision
        // receipts; bounded effort asks the user instead of repeating
        // completed work.
        val store = InMemoryToolTaskStore()
        val workflows = WorkflowLedger(store)
        val at = System.currentTimeMillis()
        val definition = WorkflowDefinition(UUID.randomUUID().toString(), "Missed routine", "test",
            listOf(WorkflowStep.Tool(UUID.randomUUID().toString(), ActionRequest("read_battery"))),
            listOf(WorkflowTrigger.Reminder(at - 5 * 60_000)),
            WorkflowOrigin.CONVERSATION, createdAtMs = 0, updatedAtMs = 0)
        val saved = workflows.saveDraft(definition)
        workflows.enable(saved.id)
        // enable() skips the past reminder; schedule it explicitly for evaluation.
        val missed = checkNotNull(workflows.scheduleOccurrence(saved.id, 0,
            at - 5 * 60_000, at - 5 * 60_000, "t56-1"))
        val relevant = WorkflowScheduling.evaluateMissedRun(missed, checkNotNull(workflows.current(saved.id)),
            WorkflowScheduling.MissedRunCircumstances(true, true, 5 * 60_000))
        assertTrue("fresh and active: relevant", relevant is MissedRunDecision.Relevant)
        val uncertain = WorkflowScheduling.evaluateMissedRun(missed, checkNotNull(workflows.current(saved.id)),
            WorkflowScheduling.MissedRunCircumstances(true, false, 2 * 3_600_000))
        assertTrue("stale and nobody around: ask", uncertain is MissedRunDecision.Uncertain)
        assertTrue(workflows.recordMissedEvaluation(missed.id,
            MissedRunDecision.Irrelevant("the moment has passed")))
        assertEquals(WorkflowOccurrenceState.MISSED, workflows.occurrence(missed.id)!!.state)
        assertTrue("decision receipts are kept",
            workflows.receiptsFor(saved.id).any { it.kind == WorkflowReceiptKind.MISSED_IRRELEVANT })
        // A stale duplicate slot coalesces to the latest — no catch-up storm.
        val old1 = checkNotNull(workflows.scheduleOccurrence(saved.id, 0,
            at - 90 * 60_000, at - 90 * 60_000, "t56-old1"))
        val old2 = checkNotNull(workflows.scheduleOccurrence(saved.id, 0,
            at - 60 * 60_000, at - 60 * 60_000, "t56-old2"))
        val (keep, skipped) = WorkflowScheduling.coalesceMissed(
            store.readJournal().occurrences.filter { it.state == WorkflowOccurrenceState.SCHEDULED })
        assertTrue(old2.id in keep.map { it.id })
        assertTrue(old1.id in skipped.map { it.id })
        // Bounded effort: the adaptive step exhausts its budget and asks the
        // user; completed steps are never re-run for the question.
        val dispatched = AtomicInteger(0)
        val adaptive = WorkflowDefinition(UUID.randomUUID().toString(), "Try quiet", "test", listOf(
            WorkflowStep.Tool(UUID.randomUUID().toString(), ActionRequest("read_battery")),
            WorkflowStep.Adaptive(UUID.randomUUID().toString(), "lower the volume",
                listOf(ActionRequest("set_volume", mapOf("level" to "10"))),
                EffortBudget(3, 60_000, 2))),
            listOf(WorkflowTrigger.Manual), WorkflowOrigin.CONVERSATION, createdAtMs = 0, updatedAtMs = 0)
        val outcome = WorkflowEngine().run(adaptive, dispatch = { request ->
            dispatched.incrementAndGet()
            if (request.name == "read_battery") ExecutionResult.battery(42)
            else ExecutionResult(false, "denied")
        })
        assertTrue("budget exhaustion asks the user", outcome is WorkflowRunOutcome.NeedsUser)
        val asked = outcome as WorkflowRunOutcome.NeedsUser
        assertTrue(asked.question.contains("lower the volume"))
        assertEquals("one battery read plus three bounded attempts", 4, dispatched.get())
        assertEquals("only the completed battery read is recorded", 1, asked.completedStepIds.size)
    }


}
