package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class RecipeDoorTest {
    private class FakeRunner : RecipeDoorRunner {
        var lastRecipe: String? = null
        var lastSlots: Map<String, String> = emptyMap()
        var lastSurface: String? = null
        var importedText: String? = null
        var lastScheduled: RecipeSchedule? = null
        private val schedules = mutableListOf<RecipeSchedule>()
        override suspend fun run(
            recipe: String, slots: Map<String, String>, surface: String,
        ): RecipeRunResult {
            lastRecipe = recipe; lastSlots = slots; lastSurface = surface
            return RecipeRunResult(
                RecipeOutcome.Verified("done"), listOf("run name=$recipe"))
        }
        override fun accessibilityConnected(): Boolean = true
        override suspend fun importRecipe(jsonText: String): RecipeImportResult { importedText=jsonText; return RecipeImportResult("imported-demo", 2) }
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
}
