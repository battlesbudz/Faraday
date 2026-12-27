package com.battlesbudz.jarvis.v2.sandbox

import com.battlesbudz.jarvis.v2.recipes.Recipe
import com.battlesbudz.jarvis.v2.recipes.RecipeClass
import com.battlesbudz.jarvis.v2.recipes.RecipeIdempotency
import com.battlesbudz.jarvis.v2.recipes.RecipeInput
import com.battlesbudz.jarvis.v2.recipes.RecipeInputType
import com.battlesbudz.jarvis.v2.recipes.RecipeOnFailure
import com.battlesbudz.jarvis.v2.recipes.RecipeOutcome
import com.battlesbudz.jarvis.v2.recipes.RecipeRunResult
import com.battlesbudz.jarvis.v2.recipes.RecipeStatus
import com.battlesbudz.jarvis.v2.recipes.RecipeRegistry
import com.battlesbudz.jarvis.v2.recipes.mergedRecipeRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxPhoneBridgeTest {
    private fun recipe(
        name: String,
        status: RecipeStatus = RecipeStatus.PROVEN,
        inputs: List<RecipeInput> = listOf(RecipeInput("text", RecipeInputType.STRING, false)),
    ) = Recipe(
        name = name, version = 1, title = name, recipeClass = RecipeClass.A, status = status,
        idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
        approvalRequired = false, approvalPerAction = false, inputs = inputs,
        steps = emptyList(), verify = emptyList()
    )

    private class FakeHandler(val recipes: List<Recipe>) : SandboxPhoneBridgeHandler {
        var calls = 0
        var slots: Map<String, String> = emptyMap()
        var surface: String? = null
        var failWith: Throwable? = null
        override fun listRecipes() = recipes
        override fun runRecipe(name: String, slots: Map<String, String>, surface: String): RecipeRunResult {
            failWith?.let { throw it }
            calls++
            this.slots = slots
            this.surface = surface
            return RecipeRunResult(RecipeOutcome.Verified("message done"), listOf("evidence one"))
        }
    }

    @Test fun recipeDispatchSupportsBothSurfacesAndReportsHandlerExceptionsHonestly() {
        val handler = FakeHandler(listOf(recipe("ping")))
        val audit = mutableListOf<String>()
        val (root, session) = start(handler) { audit += it }
        try {
            val req = File(root, ".faraday-bridge").walkTopDown().first { it.isDirectory && it.name == "requests" }
            assertTrue(request(session, req, "21-1", "verb=recipe\nrecipe=ping\nsurface=main\n").readText().startsWith("status=ok"))
            assertEquals("main", handler.surface)
            assertTrue(request(session, req, "21-2", "verb=recipe\nrecipe=ping\nsurface=operated\n").readText().startsWith("status=ok"))
            assertEquals("operated", handler.surface)
            handler.failWith = IllegalStateException("specific handler failure")
            val publicError = request(session, req, "21-3", "verb=recipe\nrecipe=ping\nsurface=main\n").readText()
            assertTrue(publicError.contains("Recipe request failed"))
            assertFalse(publicError.contains("IllegalStateException"))
            assertTrue(audit.any { it.contains("type=java.lang.IllegalStateException") && it.contains("specific handler failure") })
            assertTrue(audit.any { it.contains("app_frames=") })
        } finally { session.stop() }
    }

    private fun request(session: SandboxPhoneBridgeSession, dir: File, id: String, body: String): File {
        val file = File(dir, "$id.req")
        file.writeText(body)
        session.serveOne(file)
        return File(File(dir.parentFile, "responses"), "$id.res")
    }

    private fun start(handler: FakeHandler, diagnostics: (String) -> Unit = {}): Pair<File, SandboxPhoneBridgeSession> {
        val root = Files.createTempDirectory("phone-bridge").toFile()
        val session = SandboxPhoneBridgeSession.start(root, handler, diagnostics)!!
        return root to session
    }

    @Test fun listIsSortedAndHidesBrokenRecipes() {
        val (root, session) = start(FakeHandler(listOf(recipe("zeta"), recipe("broken", RecipeStatus.BROKEN), recipe("alpha"))))
        try {
            val dir = File(root, ".faraday-bridge").walkTopDown().first { it.isDirectory && it.name == "requests" }
            val response = request(session, dir, "1-1", "verb=list\n")
            assertEquals("status=ok\nalpha class=A\nzeta class=A", response.readText())
        } finally { session.stop() }
    }

    @Test fun bundledRegistryBacksBridgeListAndLookupWithNoImports() {
        val handler = FakeHandler(mergedRecipeRegistry(emptyList()))
        val (root, session) = start(handler)
        try {
            val dir = File(root, ".faraday-bridge").walkTopDown().first { it.isDirectory && it.name == "requests" }
            val list = request(session, dir, "1-9", "verb=list\n").readText()
            assertTrue(list.contains("ping class=A"))
            assertTrue(list.contains("operated-calculator class=B"))
            val recipe = request(session, dir, "1-10", "verb=recipe\nrecipe=ping\nsurface=main\n").readText()
            assertTrue(recipe.startsWith("status=ok"))
            assertNotNull(RecipeRegistry.find("ping"))
        } finally { session.stop() }
    }

    @Test fun recipePreservesEqualsAndReturnsMessageAndEvidence() {
        val handler = FakeHandler(listOf(recipe("alpha")))
        val audit = mutableListOf<String>()
        val (root, session) = start(handler) { audit += it }
        try {
            val req = File(root, ".faraday-bridge").walkTopDown().first { it.isDirectory && it.name == "requests" }
            val response = request(session, req, "2-2", "verb=recipe\nrecipe=alpha\nsurface=main\nslot.text=a=b\n")
            assertEquals("status=ok\nmessage done\nevidence one", response.readText())
            assertEquals(1, handler.calls)
            assertEquals("a=b", handler.slots["text"])
            assertTrue(audit.single().contains("slot_keys=text"))
            assertFalse(audit.single().contains("a=b"))
            assertFalse(File(req, "2-2.req").exists())
            assertTrue(File(req.parentFile, "responses/2-2.res").exists())
            assertFalse(File(req.parentFile, "responses/2-2.tmp").exists())
        } finally { session.stop() }
    }

    @Test fun malformedAndInvalidRequestsFailBeforeRunning() {
        val recipes = listOf(
            recipe("alpha"),
            recipe("broken", RecipeStatus.BROKEN),
            recipe("required", inputs = listOf(RecipeInput("needed", RecipeInputType.STRING, true)))
        )
        val handler = FakeHandler(recipes)
        val (root, session) = start(handler)
        try {
            val req = File(root, ".faraday-bridge").walkTopDown().first { it.isDirectory && it.name == "requests" }
            val bad = listOf(
                "verb=recipe\nrecipe=missing\n",
                "verb=recipe\nrecipe=broken\n",
                "verb=wat\n",
                "verb=recipe\nrecipe=alpha\nsurface=cloud\n",
                "verb=recipe\nrecipe=alpha\n" + (1..17).joinToString("") { "slot.k$it=v\n" },
                "verb=recipe\nrecipe=alpha\nslot.text=" + "x".repeat(2001) + "\n",
                "verb=recipe\nrecipe=alpha\nslot.text=a\u0001b\n",
                "verb=recipe\nrecipe=alpha\nslot.text-without-equals\n",
                "verb=recipe\nrecipe=required\n"
            )
            bad.forEachIndexed { index, body ->
                val response = request(session, req, "3-${index + 1}", body)
                assertTrue(response.readText().startsWith("status=error\n"))
            }
            assertEquals(0, handler.calls)
        } finally { session.stop() }
    }

    @Test fun requestLimitIsEight() {
        val handler = FakeHandler(listOf(recipe("alpha")))
        val (root, session) = start(handler)
        try {
            val req = File(root, ".faraday-bridge").walkTopDown().first { it.isDirectory && it.name == "requests" }
            repeat(9) { index -> request(session, req, "4-${index + 1}", "verb=recipe\nrecipe=alpha\n") }
            assertEquals(8, handler.calls)
            val last = File(File(req.parentFile, "responses"), "4-9.res")
            assertTrue(last.readText().startsWith("status=error\nbridge request limit"))
            assertEquals(8, session.servedCount)
        } finally { session.stop() }
    }

    @Test fun secondStartIsDeniedAndStopRemovesBridgeFiles() {
        val root = Files.createTempDirectory("phone-bridge-lock").toFile()
        val handler = FakeHandler(emptyList())
        val first = SandboxPhoneBridgeSession.start(root, handler)!!
        val bridge = File(root, ".faraday-bridge")
        val runDir = bridge.listFiles()!!.first { it.name.startsWith("run-") }
        val helper = File(bridge, "bin/faraday-phone")
        assertNull(SandboxPhoneBridgeSession.start(root, handler))
        val helperText = helper.readText()
        assertTrue(helperText.contains("/workspace/.faraday-bridge/${runDir.name}"))
        assertFalse(helperText.contains("\$guestRun"))
        assertTrue(helperText.contains("faraday-phone list"))
        assertFalse(helperText.contains("Bearer"))
        assertFalse(helperText.contains("token"))
        assertFalse(helperText.contains("18771"))
        assertFalse(helperText.contains("http"))
        first.stop()
        first.stop()
        assertFalse(runDir.exists())
        assertFalse(helper.exists())
        assertFalse(File(bridge, "active.lock").exists())
        val again = SandboxPhoneBridgeSession.start(root, handler)
        assertNotNull(again)
        again!!.stop()
    }
}
