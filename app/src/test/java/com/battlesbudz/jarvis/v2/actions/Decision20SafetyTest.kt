package com.battlesbudz.jarvis.v2.actions

import com.battlesbudz.jarvis.v2.recipes.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Decision20SafetyTest {
    @Test fun scrubPatternsAndPreservesOrdinaryText() {
        val r = SecretRedactor::scrub
        listOf("password=hunter2", "token:abc123", "api_key=xyz", "{\"password\":\"hunter2\"}", "Bearer abc.def", "https://user:pass@example.com", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signature12345", "sk-1234567890abcdef", "ghp_123456789012345678901234567890", "4111 1111 1111 1111", "4111-1111-1111-1111").forEach {
            assertTrue("expected scrub for $it", r(it).contains(SecretRedactor.MARKER))
        }
        listOf("tokens=1234", "code=0", "2026-12-20 10:11:12", "com.example.app", "https://example.com/path", "token count is 5", "exit code 1", "abc1234").forEach { assertEquals(it, r(it)) }
        val secret = "unlock-sequence-92841"
        SecretRedactor.registerSecret(secret)
        assertEquals("x=${SecretRedactor.MARKER}", r("x=$secret"))
        SecretRedactor.unregisterSecret(secret)
        assertEquals("x=$secret", r("x=$secret"))
        SecretRedactor.registerSecret("123")
        assertEquals("123", r("123"))
        SecretRedactor.unregisterSecret("123")
    }

    @Test fun scrubMasksAuthorizationSchemeCredentialsBeforeAssignmentValues() {
        listOf("Authorization: Bearer action-secret", "Authorization: Basic dXNlcjpwYXNz")
            .forEach { input ->
                val scrubbed = SecretRedactor.scrub(input)
                assertTrue(scrubbed.contains(SecretRedactor.MARKER))
                assertFalse(scrubbed.contains("action-secret"))
                assertFalse(scrubbed.contains("dXNlcjpwYXNz"))
            }
        val url = SecretRedactor.scrub("https://alice:password123@example.com/path")
        assertTrue(url.contains(SecretRedactor.MARKER))
        assertFalse(url.contains("password123"))
    }

    @Test fun credentialBoundaryRedactsNamedAndPatternSecrets() {
        val request = ActionRequest("example", mapOf("password" to "clear", "note" to "token=hidden", "plain" to "hello"))
        val safe = CredentialBoundary.redactForJournal(request, setOf("password"))
        assertEquals(SecretRedactor.MARKER, safe.arguments["password"])
        assertEquals("token=${SecretRedactor.MARKER}", safe.arguments["note"])
        assertEquals("hello", safe.arguments["plain"])
    }

    @Test fun lockedGateAllowsOnlyNonOutwardStepsAndRechecksSeam() = runBlocking {
        assertNull(LockScreenWriteGate({ false }).refusalFor("test", listOf("send_message")))
        val refusal = "Your phone is locked, so I won't send/post/change anything until it's unlocked. Nothing ran."
        val gate = LockScreenWriteGate({ true })
        listOf("send_message", "share_text", "type_text").forEach { assertEquals(refusal, gate.refusalFor("test", listOf(it))) }
        listOf("probe_state", "toast", "open_url").forEach { assertNull(gate.refusalFor("test", listOf(it))) }
        var locked = true
        val unlocks = LockScreenWriteGate({ locked }, UnlockExceptionSeam { locked = false; true })
        assertNull(unlocks.refusalFor("test", listOf("share_text")))
        assertEquals(refusal, LockScreenWriteGate({ true }, UnlockExceptionSeam { true }).refusalFor("test", listOf("send_message")))
    }

    @Test fun detectsIrreversibleClickTargetsOnly() {
        assertNotNull(IrreversibleActionDetector.irreversibleReason("send_message", emptyMap()))
        listOf("Delete account", "Pay now", "Place order").forEach { assertNotNull(IrreversibleActionDetector.irreversibleReason("click_text", mapOf("text" to it))) }
        listOf("Dismiss", "Cancel", "Save", "Search").forEach { assertNull(IrreversibleActionDetector.irreversibleReason("click_text", mapOf("text" to it))) }
        listOf("compose_email", "dial", "calendar_event", "share_text").forEach { assertNull(IrreversibleActionDetector.irreversibleReason(it, mapOf("text" to "Delete"))) }
        assertNull(IrreversibleActionDetector.irreversibleReason("node_action", mapOf("action" to "scroll_forward", "text" to "Delete")))
    }

    @Test fun outwardPacerDoesNotExtendRefusedWait() {
        var now = 1_000L
        val pacer = OutwardPacer(10_000) { now }
        assertEquals(0L, pacer.tryClaim())
        now += 2_000
        assertEquals(8_000L, pacer.tryClaim())
        now += 7_999
        assertEquals(1L, pacer.tryClaim())
        now += 1
        assertEquals(0L, pacer.tryClaim())
    }

    @Test fun executorGatesWritesDetectsRiskAndScrubsEvidence() = runBlocking {
        val lockedDevice = FakeDevice()
        val lockedShare = makeRecipe("locked-share", listOf(RecipeStep("share_text", mapOf("package" to "com.example.app", "text" to "hello"))))
        val shareResult = executor(lockedDevice, lockedShare, locked = true).run(lockedShare.name, emptyMap())
        assertTrue(shareResult.outcome is RecipeOutcome.Blocked)
        assertEquals(0, lockedDevice.intents)

        val toast = makeRecipe("safe-toast", listOf(RecipeStep("toast", mapOf("text" to "hello"))))
        assertFalse(executor(FakeDevice(), toast, locked = true).run(toast.name, emptyMap()).outcome is RecipeOutcome.Blocked)

        val delete = makeRecipe("delete-button", listOf(RecipeStep("click_text", mapOf("text" to "Delete"))))
        val clickDevice = FakeDevice()
        assertTrue(executor(clickDevice, delete).run(delete.name, emptyMap()).outcome is RecipeOutcome.Blocked)
        assertEquals(0, clickDevice.taps)

        val audit = makeRecipe("audit-check", listOf(RecipeStep("write_audit", mapOf("value" to "password=hunter2secret"))))
        val sink = mutableListOf<String>()
        val result = RecipeExecutor(FakeDevice(), registry = listOf(audit), evidenceSink = { sink.add(it) }, sleeper = {}).run(audit.name, emptyMap())
        val all = (result.evidence + sink).joinToString("\n")
        assertTrue(all.contains(SecretRedactor.MARKER))
        assertFalse(all.contains("hunter2secret"))
    }

    private fun executor(device: FakeDevice, recipe: Recipe, locked: Boolean = false) =
        RecipeExecutor(device, registry = listOf(recipe), isLocked = { locked }, sleeper = {})

    private fun makeRecipe(name: String, steps: List<RecipeStep>) = Recipe(
        name = name, version = 1, title = name, recipeClass = RecipeClass.B,
        status = RecipeStatus.values().first { it.name != "BROKEN" },
        idempotency = RecipeIdempotency.values().first(), onFailure = RecipeOnFailure.values().first(),
        approvalRequired = false, approvalPerAction = false, inputs = emptyList(), derivedInputs = emptyList(),
        steps = steps, verify = listOf(RecipeVerify("manual", "done")), source = "imported")

    private class FakeDevice : RecipeDevice {
        var intents = 0
        var taps = 0
        override suspend fun launch(packageName: String) = true
        override suspend fun observe() = RecipeObservation("com.example.app", emptyList(), "fp")
        override suspend fun tapText(text: String): Boolean { taps++; return true }
        override suspend fun tapEditor(hintContains: String?) = true
        override suspend fun tapSend() = true
        override suspend fun type(text: String) = true
        override suspend fun key(key: RecipeKey) = true
        override suspend fun intentView(packageName: String, uri: String) = true
        override fun torchState(): Boolean? = false
        override fun torch(state: String) = TorchResult(true, state == "on")
        override fun volumeLevel(): Int? = 5
        override fun volumeMax(): Int? = 10
        override fun volumeStep(direction: String) = true
        override fun setBrightness(levelPercent: Int) = BrightnessResult(true, levelPercent, true)
        override fun media(command: String) = true
        override fun goHome() = true
        override fun mainForegroundPackage(): String? = "com.example.app"
        override fun launcherPackage(): String? = "com.example.app"
        override suspend fun sendIntent(action: String, data: String?, packageName: String?, extras: Map<String, String>, flags: Int): Boolean { intents++; return true }
    }
}
