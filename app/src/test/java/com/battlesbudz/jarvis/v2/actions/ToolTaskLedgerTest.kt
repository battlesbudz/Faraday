package com.battlesbudz.jarvis.v2.actions

import org.junit.Assert.*
import org.junit.Test

class ToolTaskLedgerTest {
    @Test fun staleGenerationCannotPublishCompletion() {
        var now = 1L
        val ledger = ToolTaskLedger { now++ }
        val task = ledger.create(ActionRequest("read_battery"))
        val running = checkNotNull(ledger.transition(task.id, task.generation, ToolTaskState.RUNNING))
        assertNull(ledger.transition(task.id, task.generation, ToolTaskState.SUCCEEDED, "stale"))
        assertEquals(ToolTaskState.RUNNING, ledger.get(task.id)?.state)
        assertNotNull(ledger.transition(task.id, running.generation, ToolTaskState.SUCCEEDED, "85%"))
    }

    @Test fun terminalAttemptCannotReplay() {
        val ledger = ToolTaskLedger()
        val task = ledger.create(ActionRequest("read_battery"))
        val done = checkNotNull(ledger.transition(task.id, 0, ToolTaskState.SUCCEEDED, "done"))
        assertNull(ledger.transition(task.id, done.generation, ToolTaskState.RUNNING))
    }

    @Test fun unknownCompletionFinishIsJournaledAsUnknownOutcome() {
        // A no-exception launch submission without foreground evidence must
        // remain submitted/unverified in the journal: UNKNOWN_OUTCOME, never
        // SUCCEEDED.
        val ledger = ToolTaskLedger()
        val task = ledger.create(ActionRequest("open_app", mapOf("app" to "Settings")))
        val running = checkNotNull(ledger.transition(task.id, task.generation, ToolTaskState.RUNNING))
        val receipt = verifiedLaunchReceipt(
            "Settings", BackgroundLaunchRoute.DIRECT,
            platformError = null, foregroundObserved = false
        )
        val finished = checkNotNull(ledger.finish(running, receipt))
        assertEquals(ToolTaskState.UNKNOWN_OUTCOME, finished.state)
        assertEquals(ExecutionResult.Outcome.UNKNOWN_COMPLETION, finished.resultOutcome)
        assertTrue(
            "the journal must keep the honest receipt: ${finished.result}",
            finished.result!!.contains("could not be confirmed")
        )
        assertEquals(ToolTaskState.UNKNOWN_OUTCOME, ledger.get(task.id)?.state)
    }

    @Test fun operatedApprovalAcceptsExactShellShapeAndKeepsSendMessagePath() {
        val ledger = ToolTaskLedger()
        val command = "id; printf 'faraday-shell-ok\\n'"
        val shell = ActionRequest("shell_command", mapOf(
            "command" to command, "timeout_ms" to "5000", "irreversible_flags" to "none"))
        val attempt = ledger.createOperatedApproval(shell, "conversation-1")
        assertEquals(ToolTaskState.WAITING_APPROVAL, attempt.state)
        assertEquals(shell, attempt.request)
        val group = ledger.journal().groups.single()
        assertEquals("shell_command", group.summary)

        listOf(
            ActionRequest("shell_command", mapOf("command" to command, "timeout_ms" to "5000")),
            ActionRequest("shell_command", mapOf("command" to " ", "timeout_ms" to "5000", "irreversible_flags" to "none")),
            ActionRequest("shell_command", mapOf("command" to command, "timeout_ms" to "5000", "irreversible_flags" to "none", "extra" to "x")),
        ).forEach { invalid ->
            try {
                ledger.createOperatedApproval(invalid, "conversation-1")
                fail("invalid shell approval was admitted")
            } catch (_: IllegalArgumentException) { }
        }

        val send = ActionRequest("send_message", mapOf(
            "app" to "com.whatsapp", "destination" to "contact", "message" to "hello"))
        assertEquals("send_message", ledger.createOperatedApproval(send, "conversation-1").request.name)
    }

    @Test fun operatedApprovalAcceptsExactSandboxCommandShapeAndKeepsSendShape() {
        val ledger = ToolTaskLedger()
        val sandbox = ledger.createOperatedApproval(
            ActionRequest("sandbox_command", mapOf("command" to "printf hello", "timeout_ms" to "5000")), "conversation")
        assertEquals(ToolAuthority.EXACT_APPROVAL, sandbox.authority)
        assertEquals(sandbox.groupId, ledger.journal().groups.single().id)
        for (args in listOf(
            mapOf("command" to "x", "timeout_ms" to "5000", "extra" to "y"),
            mapOf("command" to " ", "timeout_ms" to "5000"),
            mapOf("command" to "x".repeat(8001), "timeout_ms" to "5000"),
            mapOf("command" to "x", "timeout_ms" to "999"),
        )) assertTrue(runCatching {
            ledger.createOperatedApproval(ActionRequest("sandbox_command", args), "conversation")
        }.isFailure)
        val send = ledger.createOperatedApproval(
            ActionRequest("send_message", mapOf("app" to "com.example.chat", "destination" to "Sam", "message" to "hello")), "conversation")
        assertEquals(ToolAuthority.EXACT_APPROVAL, send.authority)
        assertEquals(send.groupId, ledger.journal().groups.last().id)
    }
}
