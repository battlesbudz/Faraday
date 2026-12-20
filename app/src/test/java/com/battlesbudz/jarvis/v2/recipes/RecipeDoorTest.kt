package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import java.io.File
import java.util.Base64
import org.junit.Test

class RecipeDoorTest {
    private class FakeRunner : RecipeDoorRunner {
        var lastRecipe: String? = null
        var lastSlots: Map<String, String> = emptyMap()
        var lastSurface: String? = null
        var importedText: String? = null
        override suspend fun run(
            recipe: String, slots: Map<String, String>, surface: String,
        ): RecipeRunResult {
            lastRecipe = recipe; lastSlots = slots; lastSurface = surface
            return RecipeRunResult(
                RecipeOutcome.Verified("done"), listOf("run name=$recipe"))
        }
        override fun accessibilityConnected(): Boolean = true
        override suspend fun importRecipe(jsonText: String): RecipeImportResult { importedText=jsonText; return RecipeImportResult("imported-demo", 2) }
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
}
