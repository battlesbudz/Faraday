package com.battlesbudz.jarvis.v2.verification

import android.content.Context
import android.media.AudioManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.battlesbudz.jarvis.v2.actions.*
import com.battlesbudz.jarvis.v2.ui.InlineApprovalCards
import com.battlesbudz.jarvis.v2.ui.PhoneTaskPanel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class ReleaseJourneyApprovalUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun tag(value: String) = compose.onNodeWithTag(value, useUnmergedTree = true)
    private fun text(value: String) = compose.onNodeWithText(value, useUnmergedTree = true)

    @Test fun test42_inlineApprovalShowsExactChoiceAndPanelReconcilesWithoutRetry() {
        context.getSystemService(AudioManager::class.java) // Robolectric audio-manager shadow used by the production task panel.
        val file = File(context.cacheDir, "release-task-panel.json").apply { delete() }
        val ledger = ToolTaskLedger(FileToolTaskStore(file)); val approvals = ActionApprovalStore(FileToolTaskStore(file)); val gate = ActionDispatchGate(approvals, ledger)
        val group = ledger.admit(listOf(ActionRequest("set_volume", mapOf("level" to "25"))), "panel-thread", ToolAuthority.EXACT_APPROVAL)
        val pending = gate.prepare(checkNotNull(ledger.get(group.attemptIds.single())))
        val unknown = ledger.create(ActionRequest("read_battery"), ToolTaskState.RUNNING); val legacy = ledger.create(ActionRequest("read_battery"))
        ledger.recoverAfterRestart(); val journal = MutableStateFlow<ToolTaskJournal?>(ledger.journal()); var effects = 0
        val decide: (String, Long, String) -> Unit = { id, generation, command ->
            val a = ledger.get(id)?.takeIf { it.generation == generation }
            if (a != null) {
                when (command) {
                    "approve" -> JournaledActionPipeline(ledger, executor = MobileActionExecutor { effects++; ExecutionResult(true, "25%") }).executeAttempt(a, a.approvalId?.let { approvals.get(it) })
                    "deny" -> a.approvalId?.let { approvals.deny(it) }
                    "checked" -> ledger.reconcileUnknown(id, generation)
                    "cancel" -> ledger.cancelLegacyAttempt(id, generation)
                }
                journal.value = ledger.journal()
            }
        }
        try {
            compose.setContent { MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { val snapshot by journal.collectAsState(); Column { InlineApprovalCards(snapshot, "panel-thread", decide); PhoneTaskPanel(snapshot, "panel-thread", null, decide) } } } }
            text("Set media volume to 25%").assertExists(); assertEquals(0, effects)
            tag("task_approve_${pending.task.id}").performClick()
            assertEquals(1, effects); assertEquals(ToolTaskState.SUCCEEDED, ledger.get(pending.task.id)?.state)
            tag("phone_tasks_open").performClick(); compose.waitForIdle()
            tag("task_checked_${unknown.id}").performClick(); assertTrue(checkNotNull(ToolTaskLedger(FileToolTaskStore(file)).get(unknown.id)).reconciled)
            assertEquals(1, effects)
            tag("task_cancel_${legacy.id}").performClick(); assertEquals(ToolTaskState.CANCELLED, ToolTaskLedger(FileToolTaskStore(file)).get(legacy.id)?.state)
            val declined = ledger.admit(listOf(ActionRequest("read_battery")), "panel-thread", ToolAuthority.EXACT_APPROVAL)
            val choice = gate.prepare(checkNotNull(ledger.get(declined.attemptIds.single()))); journal.value = ledger.journal()
            text("Done").performClick(); tag("task_deny_${choice.task.id}").performClick()
            assertEquals(ToolTaskState.CANCELLED, ToolTaskLedger(FileToolTaskStore(file)).get(choice.task.id)?.state); assertEquals(1, effects)
        } finally { file.delete() }
    }

    private class FakeScreenBridge(var observation: ScreenObservation? = null, var available: Boolean = true) : ScreenBridge {
        val tapped = mutableListOf<ScreenNode>(); var overlayShown = false
        override fun isAvailable() = available
        override fun observe() = observation
        override fun currentWindowIdentity() = observation?.windowIdentity
        override fun currentContentFingerprint() = observation?.let { contentFingerprintOf(it.nodes) }
        override fun tap(node: ScreenNode): Boolean { tapped += node; return true }
        override fun scroll(node: ScreenNode, direction: ScreenScrollDirection) = true
        override fun type(node: ScreenNode, text: String) = true
        override fun showStopOverlay(taskLabel: String): Boolean { overlayShown = true; return true }
        override fun hideStopOverlay() { overlayShown = false }
    }
    private fun screenFixtureNodes() = listOf(
        ScreenNode("n0", "Search", "button", "10,20-100,80", clickable = true, viewId = "com.example.app:id/search", windowIdentity = "com.example.app#1"),
        ScreenNode("n1", "Name", "field", "10,100-400,160", editable = true, viewId = "com.example.app:id/name", windowIdentity = "com.example.app#1"),
        ScreenNode("n2", "Results", "list", "0,200-1080,1800", scrollable = true, viewId = "com.example.app:id/results", windowIdentity = "com.example.app#1")
    )

    @Test fun test59_inlineApprovalAdmitsScreenSessionAndDispatchesExactly() {
        val file = File(context.cacheDir, "release-m1d-approval.json").apply { delete() }
        val ledger = ToolTaskLedger(FileToolTaskStore(file)); val approvals = ActionApprovalStore(FileToolTaskStore(file)); val session = ScreenControlSession()
        val bridge = FakeScreenBridge(ScreenObservation("com.example.app", screenFixtureNodes(), windowIdentity = "com.example.app#1"))
        val token = session.recordObservation(checkNotNull(bridge.observation)); val executor = AndroidMobileActionExecutor(context, screenBridge = bridge, screenSession = session)
        val admission = ScreenApprovalAdmission(session)
        fun tapRequest(target: String) = ActionRequest("screen_tap", mapOf("target" to target, "token" to token))
        val group = ledger.admit(listOf(tapRequest("n0")), "panel-thread")
        val attempt = checkNotNull(ledger.get(group.attemptIds.single())); val pending = ledger.requestApproval(attempt.id, attempt.generation, "native", MobileToolCatalog.VERSION)
        val changedOnce = checkNotNull(ledger.revise(pending.task.id, pending.task.generation, tapRequest("n1")))
        assertTrue("changed target must invalidate the prior approval", admission.admitForApproval(checkNotNull(ledger.get(changedOnce.id)), pending.approval) is AdmitResult.Denied)
        val changedBack = checkNotNull(ledger.revise(changedOnce.id, changedOnce.generation, tapRequest("n0")))
        val fresh = ledger.requestApproval(changedBack.id, changedBack.generation, "native", MobileToolCatalog.VERSION)
        val journal = MutableStateFlow<ToolTaskJournal?>(ledger.journal()); val completed = CountDownLatch(1)
        val decide: (String, Long, String) -> Unit = { id, generation, command ->
            val a = ledger.get(id)?.takeIf { it.generation == generation }
            if (a != null && command == "approve") {
                val approval = a.approvalId?.let { approvals.get(it) }
                if (approval != null) { admission.admitForApproval(a, approval); JournaledActionPipeline(ledger, executor).executeAttempt(a, approval); if (session.holderGroupId == a.groupId) bridge.showStopOverlay("test-45") }
            }
            journal.value = ledger.journal(); completed.countDown()
        }
        try {
            compose.setContent { MaterialTheme { Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) { val snapshot by journal.collectAsState(); InlineApprovalCards(snapshot, "panel-thread", decide) } } }
            tag("task_approve_${fresh.task.id}").performClick()
            assertTrue("Inline approval callback must complete within the UI deadline", completed.await(10, TimeUnit.SECONDS))
            compose.runOnIdle {
                assertEquals("approved tap must dispatch exactly once", listOf("n0"), bridge.tapped.map { it.id })
                assertEquals("session grant must belong to the approved group", group.id, session.holderGroupId)
                assertEquals(ToolTaskState.SUCCEEDED, ledger.get(fresh.task.id)?.state)
                assertTrue("approval must be consumed", checkNotNull(approvals.get(fresh.approval.id)).consumed)
                assertTrue("Stop overlay shows while the admitted group holds the lease", bridge.overlayShown)
                assertTrue(session.releaseIf(group.id)); bridge.hideStopOverlay(); assertFalse(session.isAdmitted); assertFalse(bridge.overlayShown)
            }
        } finally { file.delete() }
    }
}
