package com.battlesbudz.jarvis.v2.recipes

import com.battlesbudz.jarvis.v2.ai.ToolCall
import org.json.JSONObject

/** Deterministic adapter from a small, explicit task grammar to bundled recipes. */
object KnownTaskRecipeRouter {
    data class Pick(val recipe: String, val slots: Map<String, String>, val sourceClause: String)
    private val allowedRecipes = setOf("open-app", "youtube-search", "flashlight", "volume-step", "brightness", "go-home", "media-control", "play-music")

    fun route(text: String): Pick? {
        val source = text.trim()
        if (source.isEmpty() || source.any { it in "\"'“”‘’" } ||
            Regex("\\b(don't|do not|never|should i|could i|would it|what if)\\b", RegexOption.IGNORE_CASE).containsMatchIn(source) ||
            source.endsWith("?") || source.contains("hypothetically", true)) return null
        val t = source.replace(Regex("[.!]+$"), "").trim()
        fun pick(recipe: String, slots: Map<String, String>) = validated(recipe, slots, source)
        Regex("^(?:open|launch|start)\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("open-app", mapOf("app" to it.groupValues[1].trim()))
        }
        Regex("^(?:ouvre|ouvrir|lance|lancer|démarre|démarrer)\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("open-app", mapOf("app" to it.groupValues[1].trim()))
        }
        Regex("^(?:search|find|look up)\\s+(.+?)\\s+(?:on|in)\\s+youtube$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("youtube-search", mapOf("query" to it.groupValues[1].trim()))
        }
        Regex("^(?:open youtube and search|search youtube for)\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("youtube-search", mapOf("query" to it.groupValues[1].trim()))
        }
        Regex("^(?:open youtube and play|play)\\s+(.+?)\\s+(?:on|in)\\s+youtube$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("youtube-search", mapOf("query" to it.groupValues[1].trim()))
        }
        Regex("^(?:cherche|recherche|trouve)\\s+(.+?)\\s+sur youtube$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("youtube-search", mapOf("query" to it.groupValues[1].trim()))
        }
        Regex("^(?:joue|lance)\\s+(.+?)\\s+sur spotify$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("play-music", mapOf("query" to it.groupValues[1].trim()))
        }
        Regex("^play\\s+(.+?)\\s+(?:on|in)\\s+spotify$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("play-music", mapOf("query" to it.groupValues[1].trim()))
        }
        Regex("^(?:(?:turn|switch)\\s+)?(?:(on|off|toggle)\\s+)?(?:the\\s+)?(?:flashlight|torch)(?:\\s+(on|off|toggle))?$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            val state = (it.groupValues[1].ifBlank { it.groupValues[2] }).lowercase()
            if (state.isNotBlank()) return pick("flashlight", mapOf("state" to state))
        }
        Regex("^volume\\s+(up|down)(?:\\s+one step)?$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("volume-step", mapOf("direction" to it.groupValues[1].lowercase()))
        }
        Regex("^(?:augmente|monte)\\s+(?:le\\s+)?volume(?:\\s+d'un cran)?$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("volume-step", mapOf("direction" to "up"))
        }
        Regex("^(?:baisse|diminue)\\s+(?:le\\s+)?volume(?:\\s+d'un cran)?$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("volume-step", mapOf("direction" to "down"))
        }
        Regex("^(?:set )?brightness(?: to)?\\s+(\\d{1,3})%?$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            val level = it.groupValues[1].toIntOrNull() ?: return null
            if (level !in 0..100) return null
            return pick("brightness", mapOf("level" to level.toString()))
        }
        Regex("^(?:règle|regle|mets|met)\\s+(?:la\\s+)?luminosité\\s+(?:à|a)\\s+(\\d{1,3})%?$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            val level = it.groupValues[1].toIntOrNull() ?: return null
            if (level !in 0..100) return null
            return pick("brightness", mapOf("level" to level.toString()))
        }
        Regex("^(?:allume|active)\\s+(?:la\\s+)?(?:lampe torche|flashlight)$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("flashlight", mapOf("state" to "on"))
        }
        Regex("^(?:éteins|eteins|désactive|desactive)\\s+(?:la\\s+)?(?:lampe torche|flashlight)$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            return pick("flashlight", mapOf("state" to "off"))
        }
        if (Regex("^(?:go )?home$", RegexOption.IGNORE_CASE).matches(t)) return pick("go-home", emptyMap())
        if (Regex("^(?:accueil|rentre à l'accueil|rentre a l'accueil|écran d'accueil|ecran d'accueil)$", RegexOption.IGNORE_CASE).matches(t))
            return pick("go-home", emptyMap())
        Regex("^(pause|resume|next|previous)(?: music| media)?$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            val command = when (it.groupValues[1].lowercase()) {
                "pause" -> "Pause"; "resume" -> "Play"; "next" -> "Next"; else -> "Previous"
            }
            return pick("media-control", mapOf("command" to command))
        }
        Regex("^(pause|reprends|suivant|précédent|precedent)(?: la musique| la lecture)?$", RegexOption.IGNORE_CASE).matchEntire(t)?.let {
            val command = when (it.groupValues[1].lowercase()) {
                "pause" -> "Pause"; "reprends" -> "Play"; "suivant" -> "Next"; else -> "Previous"
            }
            return pick("media-control", mapOf("command" to command))
        }
        return null
    }

    fun fromToolCall(name: String, arguments: Map<String, String>): Pick? {
        return when (name) {
            "open_app" -> arguments["app"]?.let { validated("open-app", mapOf("app" to it), "open_app") }
            "run_recipe" -> {
                val recipe = arguments["recipe"] ?: return null
                val rawSlots = arguments["slots-json"] ?: arguments["slots"] ?: return null
                val slots = runCatching { JSONObject(rawSlots) }.getOrNull() ?: return null
                val map = linkedMapOf<String, String>()
                val keys = slots.keys()
                while (keys.hasNext()) { val key = keys.next(); if (slots.opt(key) !is String) return null; map[key] = slots.getString(key) }
                validated(recipe, map, "run_recipe")
            }
            else -> null
        }
    }

    private fun validated(recipeName: String, slots: Map<String, String>, source: String): Pick? {
        val recipe = RecipeRegistry.find(recipeName) ?: return null
        if (recipe.source != "bundled" || recipe.name !in allowedRecipes) return null
        if (RecipeInputs.validate(recipe, slots) !is RecipeInputValidation.Valid) return null
        return Pick(recipeName, slots.toMap(), source)
    }
}
