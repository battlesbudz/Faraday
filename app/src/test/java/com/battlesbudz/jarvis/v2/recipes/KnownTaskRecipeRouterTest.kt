package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.*
import org.junit.Test

class KnownTaskRecipeRouterTest {
    @Test fun routesExplicitKnownTasksToValidatedRecipeSlots() {
        fun check(text: String, recipe: String, key: String? = null, value: String? = null) {
            val pick = KnownTaskRecipeRouter.route(text)
            assertNotNull(text, pick); assertEquals(recipe, pick!!.recipe)
            if (key != null) assertEquals(value, pick.slots[key])
        }
        check("open YouTube", "open-app", "app", "YouTube")
        check("search lo-fi beats on YouTube", "youtube-search", "query", "lo-fi beats")
        check("play lo-fi beats on Spotify", "play-music", "query", "lo-fi beats")
        check("turn flashlight on", "flashlight", "state", "on")
        check("Turn on the flashlight", "flashlight", "state", "on")
        check("turn off the torch", "flashlight", "state", "off")
        check("volume down one step", "volume-step", "direction", "down")
        check("brightness 45", "brightness", "level", "45")
        check("go home", "go-home")
        check("next music", "media-control", "command", "Next")
        check("resume media", "media-control", "command", "Play")
    }

    @Test fun rejectsAmbiguousUnsafeAndInvalidTasks() {
        listOf("play lo-fi beats", "don't open YouTube", "should I open YouTube?", "maybe open YouTube",
            "open \"YouTube\"", "do something useful", "brightness 101", "search ${"x".repeat(101)} on YouTube",
            "send a message to Sam", "Should I turn on the flashlight?", "don't turn on the flashlight",
            "the sign says ‘turn on the flashlight’").forEach { assertNull(it, KnownTaskRecipeRouter.route(it)) }
    }

    @Test fun mapsOnlyKnownModelCallsAndValidRecipeSlots() {
        val open = KnownTaskRecipeRouter.fromToolCall("open_app", mapOf("app" to "YouTube"))
        assertEquals("open-app", open?.recipe)
        assertNull(KnownTaskRecipeRouter.fromToolCall("open_app", mapOf("app" to "x".repeat(256))))
        assertNull(KnownTaskRecipeRouter.fromToolCall("send_message", mapOf("recipient" to "Sam")))
        assertNull(KnownTaskRecipeRouter.fromToolCall("run_recipe", mapOf("recipe" to "youtube-search", "slots-json" to "{\"query\":\"${"q".repeat(101)}\"}")))
        val valid = KnownTaskRecipeRouter.fromToolCall("run_recipe", mapOf("recipe" to "youtube-search", "slots-json" to "{\"query\":\"lofi\"}"))
        assertEquals("youtube-search", valid?.recipe)
        assertEquals("lofi", valid?.slots?.get("query"))
        assertNull(KnownTaskRecipeRouter.fromToolCall("run_recipe", mapOf("recipe" to "send-message", "slots-json" to "{}")))
        assertNull(KnownTaskRecipeRouter.fromToolCall("unknown", emptyMap()))
    }
}
