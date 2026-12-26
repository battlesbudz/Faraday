package com.battlesbudz.jarvis.v2.actions

import com.battlesbudz.jarvis.v2.recipes.KnownTaskRecipeRouter
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ActionTurnPlanRecipeTest {
    @Test fun parseRoutesExplicitRecipeTasksWithExactSlots() {
        val cases = listOf(
            Triple("search lo-fi beats on YouTube", "youtube-search", mapOf("query" to "lo-fi beats")),
            Triple("play lo-fi beats on Spotify", "play-music", mapOf("query" to "lo-fi beats")),
            Triple("turn flashlight on", "flashlight", mapOf("state" to "on")),
            Triple("Turn on the flashlight", "flashlight", mapOf("state" to "on")),
            Triple("brightness 45", "brightness", mapOf("level" to "45")),
            Triple("volume down one step", "volume-step", mapOf("direction" to "down")),
            Triple("go home", "go-home", emptyMap())
        )
        cases.forEach { (text, recipe, slots) ->
            val plan = ActionTurnPlan.parse(text) as ActionTurnPlan.Ready
            assertEquals(1, plan.steps.size)
            assertEquals("run_recipe", plan.steps.single().request.name)
            assertEquals(recipe, plan.steps.single().request.arguments["recipe"])
            assertEquals(slots, JSONObject(plan.steps.single().request.arguments.getValue("slots")).toStringMap())
        }
    }

    @Test fun establishedOpenAppPlanIsNotReplacedByRecipe() {
        val plan = ActionTurnPlan.parse("open YouTube") as ActionTurnPlan.Ready
        assertEquals("open_app", plan.steps.single().request.name)
        assertEquals("YouTube", plan.steps.single().request.arguments["app"])
    }

    @Test fun ambiguousBarePlayAndNegationDoNotCreateRecipeSteps() {
        assertEquals(ActionTurnPlan.NotAction, ActionTurnPlan.parse("play lo-fi beats"))
        assertEquals(ActionTurnPlan.NotAction, ActionTurnPlan.parse("don't play lo-fi beats on Spotify"))
    }

    @Test fun recipeStepOnlyRoutesWholeSingleTask() {
        val text = "search cats on YouTube and turn flashlight on"
        assertNull(KnownTaskRecipeRouter.route(text))
        val plan = ActionTurnPlan.parse(text)
        assertFalse((plan as? ActionTurnPlan.Ready)?.steps?.any { it.request.name == "run_recipe" } == true)
    }

    @Test fun sameRequiresExactRecipeAndSlotsRegardlessOfJsonKeyOrder() {
        val runner = ActionTurnRunner(com.battlesbudz.jarvis.v2.actions.MobileActionExecutor { error("not dispatched") })
        fun request(recipe: String, slots: String) = ActionRequest("run_recipe", mapOf("recipe" to recipe, "slots" to slots))
        assertTrue(runner.same(request("youtube-search", "{\"query\":\"cats\"}"),
            request("youtube-search", "{\"query\":\"cats\"}")))
        assertFalse(runner.same(request("youtube-search", "{\"query\":\"cats\"}"),
            request("play-music", "{\"query\":\"cats\"}")))
        assertFalse(runner.same(request("youtube-search", "{\"query\":\"cats\"}"),
            request("youtube-search", "{\"query\":\"dogs\"}")))
        assertTrue(runner.same(request("example", "{\"a\":\"1\",\"b\":\"2\"}"),
            request("example", "{\"b\":\"2\",\"a\":\"1\"}")))
        assertFalse(runner.same(request("example", "not-json"), request("example", "not-json")))
    }

    private fun JSONObject.toStringMap(): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val keys = keys()
        while (keys.hasNext()) { val key = keys.next(); result[key] = getString(key) }
        return result
    }
}
