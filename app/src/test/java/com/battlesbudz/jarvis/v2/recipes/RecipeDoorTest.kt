package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeDoorTest {
    private class FakeRunner : RecipeDoorRunner {
        var lastRecipe: String? = null
        var lastSlots: Map<String, String> = emptyMap()
        var lastSurface: String? = null
        var importedText: String? = null
        var browserResult = BrowserReadResult(ok = true, title = "Example", text = "Page text",
            finalUrl = "https://example.com/final", host = "virtual_display")
        override suspend fun run(
            recipe: String, slots: Map<String, String>, surface: String,
        ): RecipeRunResult {
            lastRecipe = recipe; lastSlots = slots; lastSurface = surface
            return RecipeRunResult(
                RecipeOutcome.Verified("done"), listOf("run name=$recipe"))
        }
        override fun accessibilityConnected(): Boolean = true
        override suspend fun importRecipe(jsonText: String): RecipeImportResult { importedText=jsonText; return RecipeImportResult("imported-demo", 2) }
        override suspend fun browserRead(url: String): BrowserReadResult = browserResult
    }

    private fun handler(runner: FakeRunner) = RecipeDoorHandler("secret-token", runner)
    private val auth = mapOf("authorization" to "Bearer secret-token")

    @Test fun unauthorizedIsRejectedAndNothingRuns() = runBlocking {
        val runner = FakeRunner()
        val reply = handler(runner).handle(
            "POST", "/recipe", emptyMap(),
            """{"recipe":"flashlight","slots":{"state":"on"}}""")
        assertEquals(401, reply.status)
        assertEquals(null, runner.lastRecipe)
    }

    @Test fun namedRecipeRunsWithTypedSlotsAndVerifiedJson() = runBlocking {
        val runner = FakeRunner()
        val reply = handler(runner).handle(
            "POST", "/recipe", auth,
            """{"recipe":"flashlight","slots":{"state":"on"},"request_id":"test1"}""")
        assertEquals(200, reply.status)
        val json = JSONObject(reply.json)
        assertEquals("verified", json.getString("result"))
        assertEquals("flashlight", json.getString("recipe"))
        assertEquals("test1", json.getString("request_id"))
        assertEquals("main", json.getString("surface"))
        assertEquals("flashlight", runner.lastRecipe)
        assertEquals(mapOf("state" to "on"), runner.lastSlots)
        assertEquals("main", runner.lastSurface)
    }

    @Test fun unknownRecipeAndBadSlotsRejectedBeforeRunning() = runBlocking {
        val runner = FakeRunner()
        val unknown = handler(runner).handle(
            "POST", "/recipe", auth, """{"recipe":"shell","slots":{}}""")
        assertEquals(400, unknown.status)
        assertEquals("rejected", JSONObject(unknown.json).getString("result"))
        val badSlot = handler(runner).handle(
            "POST", "/recipe", auth,
            """{"recipe":"open-app","slots":{"app":"dialer"}}""")
        assertEquals(400, badSlot.status)
        val badSurface = handler(runner).handle(
            "POST", "/recipe", auth,
            """{"recipe":"ping","slots":{},"surface":"cloud"}""")
        assertEquals(400, badSurface.status)
        assertEquals(null, runner.lastRecipe)
    }

    @Test fun healthAndRecipesListOfferedOnly() = runBlocking {
        val runner = FakeRunner()
        val health = handler(runner).handle("GET", "/health", auth, "")
        assertEquals(200, health.status)
        assertTrue(JSONObject(health.json).getBoolean("accessibility_connected"))
        assertTrue(JSONObject(health.json).getBoolean("accessibility_enabled"))
        val recipes = handler(runner).handle("GET", "/recipes", auth, "")
        val names = JSONObject(recipes.json).getJSONArray("recipes")
        assertEquals(9, names.length())
        val send = (0 until names.length()).map { names.getJSONObject(it) }
            .first { it.getString("name") == "send-message" }
        assertEquals("C", send.getString("class"))
        assertEquals("bundled", send.getString("source"))
        assertTrue(send.has("version"))
    }

    @Test fun verbCatalogEndpointsUseProgressiveDisclosure() = runBlocking {
        val door = handler(FakeRunner())
        val summaryReply = door.handle("GET", "/verbs", auth, "")
        assertEquals(200, summaryReply.status)
        val summary = JSONObject(summaryReply.json)
        assertEquals(72, summary.getInt("total"))
        assertEquals(8, summary.getJSONArray("categories").length())

        val webReply = door.handle("GET", "/verbs/web", auth, "")
        assertEquals(200, webReply.status)
        assertEquals("Navigate", JSONObject(webReply.json).getJSONArray("verbs")
            .getJSONObject(0).getString("name"))
        assertEquals(404, door.handle("GET", "/verbs/nope", auth, "").status)

        val tapReply = door.handle("GET", "/verbs/verb/Tap", auth, "")
        assertEquals(200, tapReply.status)
        assertTrue(JSONObject(tapReply.json).getJSONObject("verb")
            .getString("provider").contains("ui_click"))
        assertEquals(404, door.handle("GET", "/verbs/verb/Nope", auth, "").status)
        assertEquals(401, door.handle("GET", "/verbs", emptyMap(), "").status)
    }

    @Test fun importEndpointAcceptsRecipeObject() = runBlocking {
        val reply = handler(FakeRunner()).handle("POST", "/recipes/import", auth,
            """{"recipe":{"name":"ignored by fake"}}""")
        assertEquals(200, reply.status)
        assertEquals("imported", JSONObject(reply.json).getString("result"))
        assertEquals("imported-demo", JSONObject(reply.json).getString("name"))
    }

    @Test fun importEndpointPassesRawMacroBodyVerbatim() = runBlocking {
        val runner=FakeRunner();val raw="""{"macro":{"m_name":"PRE Router","m_description":"router v28","localVariables":[],"m_triggerList":[],"m_actionList":[{"m_classType":"SetVariableAction"}]}}"""
        val reply=handler(runner).handle("POST","/recipes/import",auth,raw)
        assertEquals(200,reply.status);assertEquals(raw,runner.importedText)
    }

    @Test fun browserReadReturnsPageData() = runBlocking {
        val reply = handler(FakeRunner()).handle("POST", "/browser/read", auth,
            """{"url":"https://example.com/"}""")
        assertEquals(200, reply.status)
        val json = JSONObject(reply.json)
        assertEquals("ok", json.getString("result"))
        assertEquals("Example", json.getString("title"))
        assertEquals("Page text", json.getString("text"))
        assertEquals("https://example.com/final", json.getString("final_url"))
        assertEquals("virtual_display", json.getString("host"))
    }

    @Test fun browserReadReturnsRunnerError() = runBlocking {
        val runner = FakeRunner().apply { browserResult = BrowserReadResult(ok = false, error = "page failed") }
        val reply = handler(runner).handle("POST", "/browser/read", auth,
            """{"url":"https://example.com/"}""")
        assertEquals(200, reply.status)
        val json = JSONObject(reply.json)
        assertEquals("error", json.getString("result"))
        assertEquals("page failed", json.getString("error"))
    }

    @Test fun browserReadRequiresUrl() = runBlocking {
        val reply = handler(FakeRunner()).handle("POST", "/browser/read", auth, "{}")
        assertEquals(400, reply.status)
        assertEquals("rejected", JSONObject(reply.json).getString("result"))
    }

    @Test fun browserReadRequiresAuthorization() = runBlocking {
        val reply = handler(FakeRunner()).handle("POST", "/browser/read", emptyMap(),
            """{"url":"https://example.com/"}""")
        assertEquals(401, reply.status)
    }
}
