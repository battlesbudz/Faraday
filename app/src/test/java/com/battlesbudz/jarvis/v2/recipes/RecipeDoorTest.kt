package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeDoorTest {
    private val exactSetAlarmV3 = """{"app":"com.sec.android.app.clockpackage","approval":{"per_action":false,"required":false},"class":"B","exec":{"extra1_name":"android.intent.extra.alarm.HOUR","extra1_value":"{hour}","extra2_name":"android.intent.extra.alarm.MINUTES","extra2_value":"{minute}","intent_action":"android.intent.action.SET_ALARM","intent_data":"","message":"{label}","op":"intent","package":"com.sec.android.app.clockpackage","verify_package":"com.sec.android.app.clockpackage"},"idempotency":"safe_to_repeat","inputs":{"hour":{"max":23,"min":0,"required":true,"type":"integer"},"label":{"default":"","max_length":60,"required":false,"type":"string"},"minute":{"max":59,"min":0,"required":true,"type":"integer"}},"name":"set-alarm","notes":"Router v7 typed-extra branch: HOUR/MINUTES int extras (EXTRA_TYPE_INT=3), SKIP_UI boolean false, MESSAGE string. Android AlarmClock docs: HOUR Integer 0-23, MINUTES 0-59, requires SET_ALARM permission held by MacroDroid - unverified until proof. Clock foreground verify in v7; foreground does not prove alarm saved, manual confirm decides proven. Draft pending proof. v7 proof 2026-12-16: verified ok (Clock foreground, 07:00). Draft until Battles confirms alarm saved.","on_failure":"escalate","status":"draft","steps":[{"set_alarm":"{hour}:{minute}"},{"wait_seconds":3},{"write_audit":true}],"title":"Set an alarm in the Clock app","verify":[{"foreground_package":"com.sec.android.app.clockpackage"},{"manual":"Battles sees the alarm set in Clock"}],"version":3}"""
    private class FakeRunner : RecipeDoorRunner {
        var lastRecipe: String? = null
        var lastSlots: Map<String, String> = emptyMap()
        var lastSurface: String? = null
        var importedText: String? = null
        var browserResult = BrowserReadResult(ok = true, title = "Example", text = "Page text",
            finalUrl = "https://example.com/final", host = "virtual_display")
        var runFailure: Throwable? = null
        var importFailure: Throwable? = null
        override suspend fun run(
            recipe: String, slots: Map<String, String>, surface: String,
        ): RecipeRunResult {
            runFailure?.let { throw it }
            lastRecipe = recipe; lastSlots = slots; lastSurface = surface
            return RecipeRunResult(
                RecipeOutcome.Verified("done"), listOf("run name=$recipe"))
        }
        override fun accessibilityConnected(): Boolean = true
        override suspend fun importRecipe(jsonText: String): RecipeImportResult { importFailure?.let { throw it }; importedText=jsonText; return RecipeImportResult("imported-demo", 2) }
        override suspend fun browserRead(url: String): BrowserReadResult = browserResult
    }

    private fun handler(runner: RecipeDoorRunner) = RecipeDoorHandler("secret-token", runner)
    private val auth = mapOf("authorization" to "Bearer secret-token")

    private class BlockingRunner : RecipeDoorRunner {
        val entered = CompletableDeferred<Unit>()
        override suspend fun run(recipe: String, slots: Map<String, String>, surface: String): RecipeRunResult {
            entered.complete(Unit)
            awaitCancellation()
        }
        override fun accessibilityConnected() = true
    }

    private val flashlightRequest = """{"recipe":"flashlight","slots":{"state":"on"}}"""

    @Test fun cancelWithNoRecipeReturnsFalseAndZero() = runBlocking {
        val reply = handler(FakeRunner()).handle("POST", "/recipe/cancel", auth, "")
        val json = JSONObject(reply.json)
        assertEquals(200, reply.status)
        assertEquals("ok", json.getString("result"))
        assertEquals(false, json.getBoolean("cancelled_running"))
        assertEquals(0, json.getInt("cleared_queued"))
    }

    @Test fun cancelStopsRunningAndClearsQueuedRecipeRequests() = runBlocking {
        val runner = BlockingRunner()
        val h = handler(runner)
        val running = async { h.handle("POST", "/recipe", auth, flashlightRequest) }
        runner.entered.await()
        val queued = async { h.handle("POST", "/recipe", auth, flashlightRequest) }
        yield()
        val cancelled = JSONObject(h.handle("POST", "/recipe/cancel", auth, "").json)
        assertEquals(true, cancelled.getBoolean("cancelled_running"))
        assertEquals(1, cancelled.getInt("cleared_queued"))
        assertEquals("cancelled", JSONObject(queued.await().json).getString("result"))
        assertEquals("cancelled", JSONObject(running.await().json).getString("result"))
    }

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

    @Test fun exactSetAlarmRecipesImportAndLeaveDoorHealthy() = runBlocking {
        val canonicalV4 = exactSetAlarmV3
            .replace("\"version\":3", "\"version\":4")
            .replace("\"set_alarm\":\"{hour}:{minute}\"", "\"set_alarm\":{\"time\":\"{hour}:{minute}\",\"label\":\"{label}\"}")
        val runner = object : RecipeDoorRunner {
            override suspend fun run(recipe: String, slots: Map<String, String>, surface: String) =
                RecipeRunResult(RecipeOutcome.Verified("done"), emptyList())
            override fun accessibilityConnected() = true
            override suspend fun importRecipe(jsonText: String): RecipeImportResult =
                when (val result = RecipeImport.validate(jsonText)) {
                    is RecipeImport.Validation.Accepted -> RecipeImportResult(result.recipe.name, result.recipe.version)
                    is RecipeImport.Validation.Rejected -> RecipeImportResult(errors = result.errors)
                }
        }
        val h = RecipeDoorHandler("secret-token", runner)
        for ((json, version) in listOf(exactSetAlarmV3 to 3, canonicalV4 to 4)) {
            val reply = h.handle("POST", "/recipes/import", auth, json)
            assertEquals(200, reply.status)
            assertEquals("imported", JSONObject(reply.json).getString("result"))
            assertEquals("set-alarm", JSONObject(reply.json).getString("name"))
            assertEquals(version, JSONObject(reply.json).getInt("version"))
            assertEquals(200, h.handle("GET", "/health", auth, "").status)
        }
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

    @Test fun browserReadMalformedUrlAndRunnerCrashAreRejected() = runBlocking {
        val h = handler(FakeRunner())
        assertEquals(400, h.handle("POST", "/browser/read", auth, """{"url":[]}""").status)
        val crashingRunner = object : RecipeDoorRunner {
            override suspend fun run(recipe: String, slots: Map<String, String>, surface: String) =
                RecipeRunResult(RecipeOutcome.Verified("done"), emptyList())
            override fun accessibilityConnected() = true
            override suspend fun browserRead(url: String): BrowserReadResult = throw AssertionError("private detail")
        }
        val crashingHandler = RecipeDoorHandler("secret-token", crashingRunner)
        val reply = crashingHandler.handle("POST", "/browser/read", auth, """{"url":"https://example.com"}""")
        assertEquals(400, reply.status)
        assertEquals("rejected", JSONObject(reply.json).getString("result"))
        assertEquals(200, crashingHandler.handle("GET", "/health", auth, "").status)
    }

    @Test fun unexpectedRunnerFailuresReturnRejectedAndHealthSurvives() = runBlocking {
        for (failure in listOf(RuntimeException("private detail"), AssertionError("private detail"))) {
            val runner = FakeRunner().apply { runFailure = failure }
            val h = handler(runner)
            val rejected = h.handle("POST", "/recipe", auth, """{"recipe":"flashlight","slots":{}}""")
            assertEquals(400, rejected.status)
            assertEquals("rejected", JSONObject(rejected.json).getString("result"))
            assertEquals(200, h.handle("GET", "/health", auth, "").status)
        }
        for (failure in listOf(RuntimeException("private detail"), AssertionError("private detail"))) {
            val runner = FakeRunner().apply { importFailure = failure }
            val h = handler(runner)
            val rejected = h.handle("POST", "/recipes/import", auth, """{"recipe":{}}""")
            assertEquals(400, rejected.status)
            assertEquals(200, h.handle("GET", "/health", auth, "").status)
        }
    }

    @Test fun throwingDiagnosticsCannotEscapeDoorFailureHandling() = runBlocking {
        val runner = FakeRunner().apply { importFailure = AssertionError("private detail") }
        val h = RecipeDoorHandler("secret-token", runner, diagnostics = { throw AssertionError("logger failed") })
        val rejected = h.handle("POST", "/recipes/import", auth, "{}")
        assertEquals(400, rejected.status)
        assertEquals("rejected", JSONObject(rejected.json).getString("result"))
        assertEquals(200, h.handle("GET", "/health", auth, "").status)
    }

    @Test fun malformedRequestShapesAreRejectedBeforeRunner() = runBlocking {
        val runner = FakeRunner()
        val h = handler(runner)
        val bodies = listOf("not json", "[]", """{"recipe":{}}""", """{"recipe":"flashlight","slots":[]}""",
            """{"recipe":"flashlight","slots":{"state":{}}}""", """{"recipe":"flashlight","slots":{"state":[]}}""",
            """{"recipe":"flashlight","slots":{"state":null}}""", """{"recipe":"flashlight","surface":1}""")
        for (body in bodies) assertEquals(400, h.handle("POST", "/recipe", auth, body).status)
        for (body in listOf("""{"recipe":"wrong"}""", """{"recipe":[]}"""))
            assertEquals(400, h.handle("POST", "/recipes/import", auth, body).status)
        assertEquals(null, runner.lastRecipe)
        assertEquals(null, runner.importedText)
    }
}
