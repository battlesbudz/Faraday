package com.battlesbudz.jarvis.v2.voice

import com.battlesbudz.jarvis.v2.recipes.KnownTaskRecipeRouter
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FinalVoiceToolGuardRecipeTest {
    @Test fun directAudioAllowlistAcceptsOnlyTheExistingFlashlightRecipeShape() {
        assertTrue(com.battlesbudz.jarvis.v2.voice.AudioToolGuard.allows(
            com.battlesbudz.jarvis.v2.actions.ActionRequest("run_recipe", mapOf(
                "recipe" to "flashlight", "slots" to "{\"state\":\"on\"}"))))
        assertFalse(com.battlesbudz.jarvis.v2.voice.AudioToolGuard.allows(
            com.battlesbudz.jarvis.v2.actions.ActionRequest("run_recipe", mapOf(
                "recipe" to "send-message", "slots" to "{}"))))
        assertFalse(com.battlesbudz.jarvis.v2.voice.AudioToolGuard.allows(
            com.battlesbudz.jarvis.v2.actions.ActionRequest("run_recipe", mapOf(
                "recipe" to "flashlight", "slots" to "{\"state\":\"on\",\"extra\":\"x\"}"))))
    }

    @Test fun allowsOnlyExactRoutedRecipeAndSlots() {
        val pick = KnownTaskRecipeRouter.route("search cats on YouTube")!!
        val args = mapOf("recipe" to pick.recipe, "slots" to JSONObject(pick.slots).toString())
        assertEquals(FinalVoiceToolGuard.Decision.Allowed(),
            FinalVoiceToolGuard.evaluate("search cats on YouTube", "run_recipe", args))
    }

    @Test fun rejectsMismatchedSlotsSendMessageAndUnroutedTranscript() {
        assertTrue(FinalVoiceToolGuard.evaluate("search cats on YouTube", "run_recipe",
            mapOf("recipe" to "youtube-search", "slots" to "{\"query\":\"dogs\"}")) is FinalVoiceToolGuard.Decision.Rejected)
        assertTrue(FinalVoiceToolGuard.evaluate("send a message to Alex", "run_recipe",
            mapOf("recipe" to "send-message", "slots" to "{}")) is FinalVoiceToolGuard.Decision.Rejected)
        assertTrue(FinalVoiceToolGuard.evaluate("do something", "run_recipe",
            mapOf("recipe" to "youtube-search", "slots" to "{\"query\":\"cats\"}")) is FinalVoiceToolGuard.Decision.Rejected)
    }

    @Test fun frenchCommandsUseTheSameRecipeAndApprovalValidationPath() {
        val examples = listOf(
            "ouvre YouTube" to mapOf("recipe" to "open-app", "slots" to "{\"app\":\"YouTube\"}"),
            "cherche chats sur YouTube" to mapOf("recipe" to "youtube-search", "slots" to "{\"query\":\"chats\"}"),
            "allume la lampe torche" to mapOf("recipe" to "flashlight", "slots" to "{\"state\":\"on\"}"),
            "baisse le volume" to mapOf("recipe" to "volume-step", "slots" to "{\"direction\":\"down\"}")
        )
        for ((transcript, args) in examples) {
            assertNotNull(transcript, KnownTaskRecipeRouter.route(transcript))
            assertEquals(transcript, FinalVoiceToolGuard.Decision.Allowed(),
                FinalVoiceToolGuard.evaluate(transcript, "run_recipe", args))
        }
        assertTrue(FinalVoiceToolGuard.evaluate("envoie un message à Léa", "run_recipe",
            mapOf("recipe" to "send-message", "slots" to "{}")) is FinalVoiceToolGuard.Decision.Rejected)
    }
}
