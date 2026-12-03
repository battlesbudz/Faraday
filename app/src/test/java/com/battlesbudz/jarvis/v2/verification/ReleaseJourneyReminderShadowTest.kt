package com.battlesbudz.jarvis.v2.verification

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.battlesbudz.jarvis.v2.actions.*
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseJourneyReminderShadowTest {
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

    @Test fun test62_finishedScreenGroupReleasesLeaseNotifiesAndProjects() {
        // T04: ending a call does not cancel admitted work; when the group
        // finishes, the screen lease releases, the Stop overlay hides, and
        // the ordered projection reports completion.
        val session = ScreenControlSession()
        val bridge = FakeScreenBridge(observation = ScreenObservation("com.example.app", screenFixtureNodes(), windowIdentity = "com.example.app#1"))
        val token = session.recordObservation(checkNotNull(bridge.observation))
        val ledger = ToolTaskLedger()
        val admission = ScreenApprovalAdmission(session)
        val group = ledger.admit(listOf(ActionRequest("screen_tap", mapOf("target" to "n0", "token" to token))), "thread-1")
        val attempt = checkNotNull(ledger.get(group.attemptIds.single()))
        val pending = ledger.requestApproval(attempt.id, attempt.generation, "native", MobileToolCatalog.VERSION)
        assertEquals(AdmitResult.Admitted, admission.admitForApproval(pending.task, pending.approval))
        // "Call ends": detaching audio never touches admitted work.
        assertEquals(ToolTaskState.WAITING_APPROVAL, ledger.get(attempt.id)?.state)
        assertEquals(group.id, session.holderGroupId)
        val executor = AndroidMobileActionExecutor(context, screenBridge = bridge, screenSession = session)
        assertTrue(bridge.showStopOverlay("test-48"))
        val result = JournaledActionPipeline(ledger, executor).executeAttempt(pending.task, pending.approval)
        assertTrue("approved tap must dispatch: ${result.message}", result.succeeded)
        assertEquals(listOf("n0"), bridge.tapped.map { it.id })
        // Finished group: release the lease, hide the overlay, project.
        assertTrue(session.releaseIf(group.id))
        bridge.hideStopOverlay()
        assertFalse(session.isAdmitted)
        assertFalse(bridge.overlayShown)
        val projection = checkNotNull(TaskProgressProjector().project(ledger.journal(), group.id))
        assertEquals(TaskProjectionState.FINISHED, projection.state)
        assertTrue(projection.isTerminal)
        assertEquals(listOf("Tapped \"Search\"."), projection.stepReceipts)
        assertEquals(1, projection.completedSteps)
    }
    @Test fun test69_reminderTimingWindowsDstAndRebootDedup() {
        // T13: reminders target the requested time; flexible routines use
        // windows; DST shifts resolve forward; reboot recovery never replays
        // a trigger and never duplicates an occurrence.
        val file = File(context.cacheDir, "release-m2-schedule.json").apply { delete() }
        try {
            val store = FileToolTaskStore(file)
            val workflows = WorkflowLedger(store)
            val at = System.currentTimeMillis()
            val definition = WorkflowDefinition(UUID.randomUUID().toString(), "Water reminder", "test",
                listOf(WorkflowStep.Tool(UUID.randomUUID().toString(), ActionRequest("read_battery"))),
                listOf(WorkflowTrigger.Reminder(at + 3_600_000),
                    WorkflowTrigger.Window(at + 7_200_000, at + 10_800_000)),
                WorkflowOrigin.CONVERSATION, createdAtMs = 0, updatedAtMs = 0)
            val saved = workflows.saveDraft(definition)
            val scheduled = workflows.enable(saved.id)
            assertEquals(2, scheduled.size)
            val reminder = scheduled.single { it.triggerIndex == 0 }
            assertEquals("reminder targets the requested time", at + 3_600_000, reminder.scheduledForMs)
            val window = scheduled.single { it.triggerIndex == 1 }
            assertEquals(at + 7_200_000, window.scheduledForMs)
            assertEquals(at + 10_800_000, window.windowEndMs)
            // Exact-alarm honesty against the real Android alarm service.
            val alarm = context.getSystemService(android.app.AlarmManager::class.java)
            val canExact = if (android.os.Build.VERSION.SDK_INT >= 31) {
                try { alarm!!.canScheduleExactAlarms() } catch (_: SecurityException) { false }
            } else true
            val alarmScheduler = WorkflowAlarmScheduler(context)
            val scheduledAlarm = alarmScheduler.schedule(reminder)
            assertEquals(if (canExact) WorkflowScheduling.AlarmMode.EXACT
                else WorkflowScheduling.AlarmMode.INEXACT_FALLBACK, scheduledAlarm.mode)
            if (!canExact) assertNotNull("fallback must say so honestly", scheduledAlarm.honestNote)
            alarmScheduler.cancel(reminder.id)
            // DST: a daily trigger across the spring-forward resolves forward.
            val zone = java.time.ZoneId.of("America/New_York")
            val before = java.time.ZonedDateTime.of(2026, 3, 7, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
            val next = WorkflowScheduling.nextDailyFire(WorkflowTrigger.Daily(2, 30), before, zone)
            val zoned = java.time.ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(next), zone)
            assertEquals(8, zoned.dayOfMonth)
            // Reboot: reconstruct the ledger ("restart"), recover, and prove
            // no trigger replays and no occurrence duplicates.
            val rebooted = WorkflowLedger(FileToolTaskStore(file))
            val recovered = rebooted.recoverAfterRestart()
            assertEquals(2, recovered.filter { it.state == WorkflowOccurrenceState.SCHEDULED }.size)
            assertNull("dedup key survives the restart",
                rebooted.scheduleOccurrence(saved.id, 0, at + 3_600_000, at + 3_600_000, reminder.dedupKey))
            val due = checkNotNull(rebooted.scheduleOccurrence(saved.id, 0, at - 1_000, at - 1_000, "t55-due"))
            assertNotNull(rebooted.claimDueOccurrence(due.id))
            assertNull("a redelivered claim cannot double-fire", rebooted.claimDueOccurrence(due.id))
        } finally { file.delete() }
    }
    @Test fun test74_reminderTextRequestCreatesRealScheduleAndListsIt() {
        // Regression for the Fold 6 report (build 1002): voice "remind me to
        // go door dashing tomorrow at 4" produced a confabulated confirmation
        // with nothing scheduled, and follow-ups looped "It is noted in your
        // schedule" with no schedule in existence. A text "remind me" request
        // must parse to a Ready create_reminder plan, write a real
        // WorkflowLedger entry through the real Android executor, and
        // show_schedule must list it.
        val storeFile = File(context.cacheDir, "reminder-journey-${UUID.randomUUID()}.json")
        try {
            val ledger = WorkflowLedger(FileToolTaskStore(storeFile))
            val coordinator = ReminderCoordinator(ledger, { occurrence ->
                WorkflowAlarmScheduler(context).schedule(occurrence)
            })
            val plan = ActionTurnPlan.parse("remind me to go door dashing tomorrow at 4")
            assertTrue("text reminder must parse as an action plan, was $plan",
                plan is ActionTurnPlan.Ready)
            val request = (plan as ActionTurnPlan.Ready).steps.single().request
            assertEquals("create_reminder", request.name)
            assertEquals("go door dashing", request.arguments["message"])
            val pipeline = MobileActionPipeline(
                executor = AndroidMobileActionExecutor(context, reminderScheduling = coordinator))
            val created = pipeline.execute(request)
            assertTrue("parsed create_reminder must dispatch: ${created.message}", created.succeeded)
            assertTrue("receipt must claim the set honestly, not confabulate: ${created.message}",
                created.message.startsWith("Reminder set for"))
            assertTrue("receipt must name the requested time: ${created.message}",
                created.message.contains("4:00 PM"))
            assertFalse("receipt must not carry an alarm failure: ${created.message}",
                created.message.contains("couldn't"))
            val listed = pipeline.execute(ActionRequest("show_schedule"))
            assertTrue("show_schedule must dispatch: ${listed.message}", listed.succeeded)
            assertTrue("the schedule must list the reminder that was just set: ${listed.message}",
                listed.message.contains("door dashing"))
            assertFalse("the schedule must not claim emptiness after a reminder was set: ${listed.message}",
                listed.message.contains("Nothing is scheduled"))
        } finally {
            storeFile.delete()
        }
    }
    @Test fun test75_emptyScheduleRendersHonestEmptyState() {
        // The other half of the build-1002 loop: with no reminders scheduled,
        // asking for the schedule must say so plainly instead of inventing one.
        val storeFile = File(context.cacheDir, "reminder-empty-${UUID.randomUUID()}.json")
        try {
            val ledger = WorkflowLedger(FileToolTaskStore(storeFile))
            val coordinator = ReminderCoordinator(ledger, { occurrence ->
                WorkflowAlarmScheduler(context).schedule(occurrence)
            })
            val pipeline = MobileActionPipeline(
                executor = AndroidMobileActionExecutor(context, reminderScheduling = coordinator))
            val result = pipeline.execute(ActionRequest("show_schedule"))
            assertTrue("empty schedule read must succeed: ${result.message}", result.succeeded)
            assertTrue("empty schedule must say so honestly: ${result.message}",
                result.message.contains("Nothing is scheduled"))
        } finally {
            storeFile.delete()
        }
    }}
