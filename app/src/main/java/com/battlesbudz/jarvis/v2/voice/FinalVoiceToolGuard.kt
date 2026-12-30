package com.battlesbudz.jarvis.v2.voice

import com.battlesbudz.jarvis.v2.recipes.KnownTaskRecipeRouter
import org.json.JSONObject

/** Checks final dictated arguments, in addition to the existing action-intent and native validators. */
object FinalVoiceToolGuard {
    sealed interface Decision {
        data class Allowed(val dropPackageArgument: Boolean = false) : Decision
        data class Rejected(val basis: String) : Decision
    }

    fun allows(transcript: String, name: String, arguments: Map<String, String>): Boolean =
        evaluate(transcript, name, arguments) == Decision.Allowed(dropPackageArgument = false)

    fun evaluate(transcript: String, name: String, arguments: Map<String, String>): Decision {
        val text = transcript.lowercase().replace('’', '\'')
        if (VoiceStopRequest.matches(transcript)) return Decision.Rejected("the spoken request cancelled or negated the action")
        if (Regex("\\b(?:never mind|nevermind|cancel|do not|don't|dont|stop listening)\\b").containsMatchIn(text)) {
            return Decision.Rejected("the spoken request cancelled or negated the action")
        }
        return when (name) {
            "set_volume" -> {
                val finalNumber = SpokenVolumeLevel.fromTranscript(text)
                if (finalNumber != null && finalNumber == arguments["level"]?.toIntOrNull()) allow()
                else reject("the spoken volume does not match the call")
            }
            "open_app" -> evaluateOpenApp(text, arguments)
            "read_battery" -> allow()
            "show_schedule" -> allow()
            // Only the empty-command intent marker (Sandbox Phase 2:
            // ConversationRouting arms the model-proposal channel for an
            // explicit sandbox request) may pass. A plan step carrying a
            // real command never passes this guard: a command dispatches
            // only after Battles's exact approval of its text in the
            // phone tasks panel, never from a plan.
            "run_in_sandbox" -> if (arguments["command"].isNullOrEmpty()) allow()
                else reject("the sandbox call did not contain the empty intent marker")
            "post_notification" -> {
                // Notifications are voice-triggerable: re-parse the final
                // spoken clause deterministically and require the spoken
                // content to match the planned arguments, mirroring the
                // create_reminder discipline above.
                val spec = com.battlesbudz.jarvis.v2.actions.ActionRequestText.notificationRequest(text)
                if (spec != null && spec.first.equals(arguments["title"], ignoreCase = true) &&
                    spec.second.equals(arguments["text"], ignoreCase = true)) allow()
                else reject("the notification content does not match the spoken request")
            }
            "media_control" -> {
                // Media verbs are voice-triggerable; re-parse the final spoken
                // clause deterministically and require the spoken verb to match
                // the planned argument, mirroring the set_volume final-number
                // discipline. Without this branch every voice media request was
                // rejected before dispatch ("Failed; unattempted: media_control").
                val verb = arguments["action"]?.trim().orEmpty()
                if (com.battlesbudz.jarvis.v2.actions.MediaControlAction.fromVerb(verb) != null &&
                    com.battlesbudz.jarvis.v2.actions.ActionRequestText.mediaAction(text) == verb) allow()
                else reject("the media action does not match the spoken request")
            }
            "run_recipe" -> {
                val recipe = arguments["recipe"]
                val rawSlots = arguments["slots"]
                val slots = rawSlots?.let { runCatching { JSONObject(it) }.getOrNull() }
                val slotMap = if (slots == null) null else {
                    val parsed = linkedMapOf<String, String>()
                    val keys = slots.keys()
                    var valid = true
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = slots.opt(key)
                        if (value !is String) valid = false else parsed[key] = value
                    }
                    parsed.takeIf { valid }
                }
                val pick = KnownTaskRecipeRouter.route(transcript)
                if (recipe == "send-message") reject("message recipes require their existing exact approval")
                else if (pick != null && recipe == pick.recipe && slotMap == pick.slots && arguments.keys == setOf("recipe", "slots")) allow()
                else reject("the recipe details do not match the spoken request")
            }
            "create_reminder" -> {
                // Reminders are voice-triggerable per D32 (triggers by
                // voice/text) and need no separate confirmation (not a D11
                // category). The guard re-parses the final spoken clause
                // deterministically and requires the spoken message and time
                // to match the planned arguments, mirroring the set_volume
                // final-number discipline.
                val spec = com.battlesbudz.jarvis.v2.actions.ActionRequestText.reminderRequest(text, System.currentTimeMillis())
                val atMs = arguments["at_ms"]?.toLongOrNull()
                if (spec != null && atMs != null && spec.message.equals(arguments["message"], ignoreCase = true) &&
                    kotlin.math.abs(spec.atMs - atMs) <= 60_000) allow()
                else reject("the reminder details do not match the spoken request")
            }
            else -> reject("the tool is not admitted by the spoken request policy")
        }
    }

    private fun evaluateOpenApp(text: String, arguments: Map<String, String>): Decision {
        val packageName = arguments["package"].orEmpty().lowercase()
        val target = arguments["app"].orEmpty().lowercase().trim()
        val correction = Regex("\\b(?:actually|instead|make that|no)\\b").findAll(text).lastOrNull()
        val correctionOffset = correction?.takeIf { text.substring(it.range.last + 1).isNotBlank() }?.range?.last?.plus(1) ?: 0
        val verbOffset = Regex("\\b(?:open|launch|start|ouvre|ouvrir|lance|lancer|démarre|démarrer)\\b").findAll(text)
            .lastOrNull()?.range?.last?.plus(1) ?: 0
        val relevant = text.substring(maxOf(correctionOffset, verbOffset))
        val targetMatches = if (target.isBlank()) false else
            Regex("(?<![a-z0-9])" + target.filterNot { it.isWhitespace() }.map { Regex.escape(it.toString()) }.joinToString("\\s*") + "(?![a-z0-9])")
                .containsMatchIn(relevant)

        if (target.isBlank()) {
            if (packageName.isNotBlank() && text.contains(packageName)) return allow()
            return reject("the call named no app to open")
        }
        if (packageName.isNotBlank() && !text.contains(packageName)) {
            if (targetMatches) return Decision.Allowed(dropPackageArgument = true)
            return reject("the call named a package that was not in the spoken request")
        }
        if (!targetMatches) return reject("the app named in the call, '${arguments["app"].orEmpty()}', does not appear in the spoken request")
        return allow()
    }

    private fun allow() = Decision.Allowed()
    private fun reject(basis: String) = Decision.Rejected(basis)
}
