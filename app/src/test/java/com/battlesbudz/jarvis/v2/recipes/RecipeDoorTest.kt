package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import java.io.File
import java.util.Base64
import org.junit.Test

class RecipeDoorTest {
    private val exactSetAlarmV3 = """{"app":"com.sec.android.app.clockpackage","approval":{"per_action":false,"required":false},"class":"B","exec":{"extra1_name":"android.intent.extra.alarm.HOUR","extra1_value":"{hour}","extra2_name":"android.intent.extra.alarm.MINUTES","extra2_value":"{minute}","intent_action":"android.intent.action.SET_ALARM","intent_data":"","message":"{label}","op":"intent","package":"com.sec.android.app.clockpackage","verify_package":"com.sec.android.app.clockpackage"},"idempotency":"safe_to_repeat","inputs":{"hour":{"max":23,"min":0,"required":true,"type":"integer"},"label":{"default":"","max_length":60,"required":false,"type":"string"},"minute":{"max":59,"min":0,"required":true,"type":"integer"}},"name":"set-alarm","notes":"Sets an alarm in Clock. Check the app to confirm it was saved.","on_failure":"escalate","status":"draft","steps":[{"set_alarm":"{hour}:{minute}"},{"wait_seconds":3},{"write_audit":true}],"title":"Set an alarm in the Clock app","verify":[{"foreground_package":"com.sec.android.app.clockpackage"},{"manual":"Check that the alarm appears in Clock"}],"version":3}"""
    private class FakeRunner : RecipeDoorRunner {
        var lastRecipe: String? = null
        var lastSlots: Map<String, String> = emptyMap()
        var lastSurface: String? = null
        var importedText: String? = null
        var browserResult = BrowserReadResult(ok = true, title = "Example", text = "Page text",
            finalUrl = "https://example.com/final", host = "virtual_display")
        var runFailure: Throwable? = null
        var importFailure: Throwable? = null
        var lastScheduled: RecipeSchedule? = null
        private val schedules = mutableListOf<RecipeSchedule>()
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
        override fun scheduleRecipe(recipe: String, slots: Map<String, String>, surface: String,
            fireAtMs: Long, repeatDaily: Boolean): RecipeSchedule {
            lastScheduled = RecipeSchedule("sched-test", recipe, slots, surface, fireAtMs, repeatDaily, 1L)
            schedules.add(lastScheduled!!)
            return lastScheduled!!
        }
        override fun listRecipeSchedules(): List<RecipeSchedule> = schedules.toList()
        override fun cancelRecipeSchedule(id: String): Boolean {
            val before = schedules.size
            schedules.removeAll { it.id == id }
            return schedules.size != before
        }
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
        assertEquals(11, names.length())
        assertTrue((0 until names.length()).map { names.getJSONObject(it).getString("name") }
            .contains("ping"))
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
            .getString("provider").contains("Screen taps"))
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
        assertEquals(500, reply.status)
        assertEquals("rejected", JSONObject(reply.json).getString("result"))
        assertEquals(200, crashingHandler.handle("GET", "/health", auth, "").status)
    }

    @Test fun unexpectedRunnerFailuresReturnRejectedAndHealthSurvives() = runBlocking {
        for (failure in listOf(RuntimeException("private detail"), AssertionError("private detail"))) {
            val runner = FakeRunner().apply { runFailure = failure }
            val h = handler(runner)
            val rejected = h.handle("POST", "/recipe", auth, """{"recipe":"flashlight","slots":{}}""")
            assertEquals(500, rejected.status)
            assertEquals("rejected", JSONObject(rejected.json).getString("result"))
            assertEquals(200, h.handle("GET", "/health", auth, "").status)
        }
        for (failure in listOf(RuntimeException("private detail"), AssertionError("private detail"))) {
            val runner = FakeRunner().apply { importFailure = failure }
            val h = handler(runner)
            val rejected = h.handle("POST", "/recipes/import", auth, """{"recipe":{}}""")
            assertEquals(500, rejected.status)
            assertEquals(200, h.handle("GET", "/health", auth, "").status)
        }
    }

    @Test fun throwingDiagnosticsCannotEscapeDoorFailureHandling() = runBlocking {
        val runner = FakeRunner().apply { importFailure = AssertionError("private detail") }
        val h = RecipeDoorHandler("secret-token", runner, diagnostics = { throw AssertionError("logger failed") })
        val rejected = h.handle("POST", "/recipes/import", auth, "{}")
        assertEquals(500, rejected.status)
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

    @Test fun scheduleInSecondsPassesExactRecipeRequest() = runBlocking {
        val runner = FakeRunner()
        val reply = handler(runner).handle("POST", "/recipes/schedule", auth,
            """{"recipe":"flashlight","slots":{"state":"on"},"surface":"operated","in_seconds":60,"repeat":"daily"}""")
        assertEquals(200, reply.status)
        val json = JSONObject(reply.json)
        assertEquals("scheduled", json.getString("result"))
        assertEquals("sched-test", json.getString("id"))
        assertEquals("daily", json.getString("repeat"))
        assertEquals("flashlight", runner.lastScheduled?.recipe)
        assertEquals(mapOf("state" to "on"), runner.lastScheduled?.slots)
        assertEquals("operated", runner.lastScheduled?.surface)
        assertTrue(runner.lastScheduled!!.fireAtMs > System.currentTimeMillis())
        assertTrue(runner.lastScheduled!!.repeatDaily)
    }

    @Test fun invalidScheduleRecipeAndPastTimeAreRejected() = runBlocking {
        val runner = FakeRunner()
        val unknown = handler(runner).handle("POST", "/recipes/schedule", auth,
            """{"recipe":"unknown","fire_at_ms":${System.currentTimeMillis() + 60_000}}""")
        assertEquals(400, unknown.status)
        val past = handler(runner).handle("POST", "/recipes/schedule", auth,
            """{"recipe":"flashlight","slots":{"state":"on"},"fire_at_ms":1}""")
        assertEquals(400, past.status)
        assertTrue(runner.listRecipeSchedules().isEmpty())
        assertEquals(null, runner.lastScheduled)
    }

    @Test fun schedulesListAndCancelRoundTrip() = runBlocking {
        val runner = FakeRunner()
        handler(runner).handle("POST", "/recipes/schedule", auth,
            """{"recipe":"flashlight","slots":{"state":"off"},"in_seconds":60}""")
        val listed = handler(runner).handle("GET", "/recipes/schedules", auth, "")
        val item = JSONObject(listed.json).getJSONArray("schedules").getJSONObject(0)
        assertEquals("sched-test", item.getString("id"))
        assertEquals("flashlight", item.getString("recipe"))
        val cancelled = handler(runner).handle("POST", "/recipes/schedule/cancel", auth,
            """{"id":"sched-test"}""")
        assertEquals(200, cancelled.status)
        assertEquals("cancelled", JSONObject(cancelled.json).getString("result"))
        assertTrue(runner.listRecipeSchedules().isEmpty())
    }

    @Test fun cancellingUnknownScheduleReturns404() = runBlocking {
        val reply = handler(FakeRunner()).handle("POST", "/recipes/schedule/cancel", auth,
            """{"id":"missing"}""")
        assertEquals(404, reply.status)
        assertFalse(JSONObject(reply.json).getString("result") == "cancelled")
    }

    @Test fun recoveryLatestIsTokenGuardedAndReturnsNewestMetadata() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("recovery-door-").toFile()
        try {
            File(root, "burst-100").apply { mkdirs(); File(this, "metadata.json").writeText("{\"epoch_ms\":100}") }
            File(root, "burst-200").apply { mkdirs(); File(this, "metadata.json").writeText("{\"epoch_ms\":200}") }
            val lines = mutableListOf<String>()
            val door = RecipeDoorHandler("secret-token", FakeRunner(), { lines += it }) { root }
            assertEquals(401, door.handle("GET", "/recovery/latest", emptyMap(), "").status)
            val reply = door.handle("GET", "/recovery/latest", auth, "")
            assertEquals(200, reply.status)
            assertEquals(200L, JSONObject(reply.json).getLong("epoch_ms"))
            assertEquals(
                listOf(
                    "Recipe door rejected reason=unauthorized path=/recovery/latest",
                    "Recovery door latest served",
                ),
                lines,
            )
        } finally { root.deleteRecursively() }
    }

    @Test fun recoveryPhotoValidatesNameAndReturnsBase64WithoutDiagnosticsContent() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("recovery-door-").toFile()
        try {
            val burst = File(root, "burst-300").apply { mkdirs() }
            val bytes = byteArrayOf(1, 2, 3, 4)
            File(burst, "burst-300-1.jpg").writeBytes(bytes)
            val lines = mutableListOf<String>()
            val door = RecipeDoorHandler("secret-token", FakeRunner(), { lines += it }) { root }
            assertEquals(400, door.handle("GET", "/recovery/photo/../secret", auth, "").status)
            val reply = door.handle("GET", "/recovery/photo/burst-300-1.jpg", auth, "")
            assertEquals(200, reply.status)
            val json = JSONObject(reply.json)
            assertEquals("burst-300-1.jpg", json.getString("name"))
            assertTrue(Base64.getDecoder().decode(json.getString("base64")).contentEquals(bytes))
            assertEquals(listOf("Recovery door photo served name=burst-300-1.jpg"), lines)
            assertFalse(lines.any { it.contains(json.getString("base64")) })
        } finally { root.deleteRecursively() }
    }

    @Test fun recoveryPhotoMissingAndOversizeResponses() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("recovery-door-").toFile()
        try {
            val burst = File(root, "burst-400").apply { mkdirs() }
            val door = RecipeDoorHandler("secret-token", FakeRunner()) { root }
            assertEquals(404, door.handle("GET", "/recovery/photo/burst-400-1.jpg", auth, "").status)
            File(burst, "burst-400-1.jpg").writeBytes(ByteArray(8 * 1024 * 1024 + 1))
            assertEquals(413, door.handle("GET", "/recovery/photo/burst-400-1.jpg", auth, "").status)
            assertEquals(404, door.handle("GET", "/recovery/latest", auth, "").status)
        } finally { root.deleteRecursively() }
    }

    @Test fun importRunnerThrowableBecomesInternalErrorReply() = runBlocking {
        val runner = object : RecipeDoorRunner {
            override suspend fun run(recipe: String, slots: Map<String, String>, surface: String): RecipeRunResult =
                error("not used")
            override fun accessibilityConnected() = true
            override suspend fun importRecipe(jsonText: String): RecipeImportResult =
                throw LinkageError("simulated import failure")
        }
        val diagnostics = mutableListOf<String>()
        val reply = RecipeDoorHandler("secret-token", runner, diagnostics::add).handle(
            "POST", "/recipes/import", auth, """{"name":"import-test"}""")
        assertEquals(500, reply.status)
        assertEquals("rejected", JSONObject(reply.json).getString("result"))
        assertEquals("internal_error", JSONObject(reply.json).getString("error"))
        assertTrue(diagnostics.single().contains("LinkageError"))
    }

    @Test fun runThrowableReturnsUsefulRedactedDiagnosticAndNonblankReply() = runBlocking {
        val runner = FakeRunner().apply {
            runFailure = IllegalStateException("helper failed token=door-secret")
        }
        val diagnostics = mutableListOf<String>()
        val reply = RecipeDoorHandler("secret-token", runner, diagnostics::add).handle(
            "POST", "/recipe", auth,
            """{"recipe":"flashlight","slots":{"state":"on"}}""")
        assertEquals(500, reply.status)
        assertTrue(reply.json.isNotBlank())
        assertEquals("internal_error", JSONObject(reply.json).getString("error"))
        val diagnostic = diagnostics.last()
        assertTrue(diagnostic.contains("IllegalStateException"))
        assertTrue(diagnostic.contains("helper failed"))
        assertTrue(diagnostic.contains("app_frames="))
        assertFalse(diagnostic.contains("door-secret"))
        assertTrue(diagnostic.contains("redacted", ignoreCase = true))
    }
}
