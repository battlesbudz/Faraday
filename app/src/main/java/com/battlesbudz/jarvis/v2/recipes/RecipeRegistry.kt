package com.battlesbudz.jarvis.v2.recipes

/** Bundled phone recipes and their user-facing descriptions. */
object RecipeRegistry {
    val all: List<Recipe> = listOf(
        Recipe(
            name = "open-app", version = 6, title = "Open an app by friendly name or package",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
                RecipeInput(name = "app", type = RecipeInputType.STRING, required = true, maxLength = 255),
            ),
            derivedInputs = listOf(
                RecipeDerivedInput("label", "app", "app_label"),
                RecipeDerivedInput("package", "app", "app_package"),
            ),
            steps = listOf(
                RecipeStep("launch_app", mapOf("value" to "{app}")),
                RecipeStep("wait_seconds", mapOf("value" to "3")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("manual", "Check that the app is open"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Opens an app by its name or package. Some apps may open without foreground verification.",
        ),
        Recipe(
            name = "youtube-search", version = 2, title = "Open YouTube search results for a query",
            recipeClass = RecipeClass.A, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            app = "com.google.android.youtube",
            inputs = listOf(
                RecipeInput(name = "query", type = RecipeInputType.STRING, required = true, maxLength = 100),
            ),
            derivedInputs = listOf(
                RecipeDerivedInput("query_urlencoded", "query", "url_encode"),
            ),
            steps = listOf(
                RecipeStep("intent_view", mapOf("package" to "com.google.android.youtube", "uri" to "https://www.youtube.com/results?search_query={query_urlencoded}")),
                RecipeStep("wait_seconds", mapOf("value" to "3")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("foreground_package", "com.google.android.youtube"),
                RecipeVerify("manual", "Check that YouTube shows results for your search"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Opens YouTube search results for your query. The app may not confirm that results loaded.",
        ),
        Recipe(
            name = "flashlight", version = 2, title = "Turn the torch on, off, or toggle it",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
                RecipeInput(name = "state", type = RecipeInputType.STRING, required = false, maxLength = 6, enumValues = listOf("on", "off", "toggle"), default = "toggle"),
            ),
            steps = listOf(
                RecipeStep("torch", mapOf("value" to "{state}")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("manual", "Check that the torch changed state"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Turns the torch on, off, or toggles it. The result may need to be checked on screen.",
        ),
        Recipe(
            name = "volume-step", version = 1, title = "Volume up or down one step",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
                RecipeInput(name = "direction", type = RecipeInputType.STRING, required = true, maxLength = 5, enumValues = listOf("up", "down")),
            ),
            steps = listOf(
                RecipeStep("volume_step", mapOf("direction" to "{direction}")),
                RecipeStep("wait_seconds", mapOf("value" to "1")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("manual", "Check that the volume changed one step"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Changes the current volume by one step. The volume stream may vary by device.",
        ),
        Recipe(
            name = "brightness", version = 1, title = "Set brightness percentage",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
                RecipeInput(name = "level", type = RecipeInputType.STRING, required = true, maxLength = 32),
            ),
            steps = listOf(
                RecipeStep("brightness", mapOf("level" to "{level}")),
                RecipeStep("wait_seconds", mapOf("value" to "1")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("manual", "Check that brightness changed to the requested level"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Sets screen brightness to an integer percentage from 0 through 100.",
        ),
        Recipe(
            name = "go-home", version = 1, title = "Go to home screen",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
            ),
            steps = listOf(
                RecipeStep("go_home", mapOf("value" to "True")),
                RecipeStep("wait_seconds", mapOf("value" to "1")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("manual", "Check that the home screen is open"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Returns to the home screen. The launcher may vary by device.",
        ),
        Recipe(
            name = "media-control", version = 1, title = "Media play/pause/next/previous",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
                RecipeInput(name = "command", type = RecipeInputType.STRING, required = true, maxLength = 10, enumValues = listOf("Play", "Pause", "Play/Pause", "Next", "Previous", "Stop")),
            ),
            steps = listOf(
                RecipeStep("media_control", mapOf("command" to "{command}")),
                RecipeStep("wait_seconds", mapOf("value" to "1")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("manual", "Check that playback changed as requested"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Sends a media playback command. The active media app determines the result.",
        ),
        Recipe(
            name = "play-music", version = 12, title = "Play matching music on Spotify (deep-link search, choose result, play)",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
                RecipeInput(name = "query", type = RecipeInputType.STRING, required = true, maxLength = 100),
            ),
            derivedInputs = listOf(
                RecipeDerivedInput(name = "query_urlencoded", from = "query", transform = "url_encode"),
            ),
            steps = listOf(
                RecipeStep("launch_app", mapOf("value" to "spotify")),
                RecipeStep("wait_seconds", mapOf("value" to "5")),
                RecipeStep("press_back", mapOf("surface" to "com.spotify.music")),
                RecipeStep("intent_view", mapOf("package" to "com.spotify.music", "uri" to "https://open.spotify.com/search/{query_urlencoded}")),
                RecipeStep("wait_seconds", mapOf("value" to "8")),
                RecipeStep("ui_click", mapOf("surface" to "com.spotify.music", "target" to "spotify-first-result-row")),
                RecipeStep("wait_seconds", mapOf("value" to "6")),
                RecipeStep("ui_click", mapOf("surface" to "com.spotify.music", "target" to "spotify-playlist-play-button")),
                RecipeStep("wait_seconds", mapOf("value" to "2")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("foreground_package", "com.spotify.music"),
                RecipeVerify("manual", "Check that the matching music is playing"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Searches Spotify and selects a matching result. Playback may vary with your account and the selected result.",
            stateMachine = RecipeStateMachine(
                states = listOf("unknown", "spotify-launched", "back-normalized", "search-results", "result-clicked", "playing-unverified"),
                initial = "unknown",
                transitions = listOf(
                    RecipeStateMachine.Transition("unknown", "launch verified foreground, clears stopped state", "open-app", "spotify-launched"),
                    RecipeStateMachine.Transition("spotify-launched", "back dispatched or surface_not_foreground (already exited)", "press-back", "back-normalized"),
                    RecipeStateMachine.Transition("back-normalized", "deep-link search verified Spotify foreground, query prefilled, results readable", "spotify-search-link", "search-results"),
                    RecipeStateMachine.Transition("search-results", "first-result-row click dispatched exactly once, never blind-retry", "click-result", "result-clicked"),
                    RecipeStateMachine.Transition("result-clicked", "Play playlist identity click dispatched exactly once, never blind-retry; no trailing media Play", "click-play", "playing-unverified"),
                ),
                maxRetriesPerTransition = 2, onUnknown = "abort_escalate",
            ),
        ),
        Recipe(
            name = "send-message", version = 3, title = "Send a message end-to-end (class C, exact approval)",
            recipeClass = RecipeClass.C, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.RUN_ONCE, onFailure = RecipeOnFailure.ASK_BATTLES,
            approvalRequired = true,
            approvalPerAction = true,
            inputs = listOf(
                RecipeInput(name = "dedupe_key", type = RecipeInputType.STRING, required = true, maxLength = 64),
                RecipeInput(name = "recipient", type = RecipeInputType.STRING, required = true, maxLength = 100),
                RecipeInput(name = "surface", type = RecipeInputType.STRING, required = true, maxLength = 60, enumValues = listOf("com.whatsapp", "com.facebook.orca", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.samsung.android.messaging", "com.google.android.apps.messaging")),
                RecipeInput(name = "text", type = RecipeInputType.STRING, required = true, maxLength = 500),
            ),
            steps = listOf(
                RecipeStep("launch_app", mapOf("value" to "messenger")),
                RecipeStep("open_thread", mapOf("recipient" to "{recipient}", "surface" to "{surface}")),
                RecipeStep("focus_field", mapOf("surface" to "{surface}")),
                RecipeStep("type_text", mapOf("surface" to "{surface}", "text" to "{text}")),
                RecipeStep("send_message", mapOf("recipient" to "{recipient}", "surface" to "{surface}")),
                RecipeStep("wait_seconds", mapOf("value" to "1")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("manual", "Check that the approved message reached the intended recipient"),
            ),
            provenAgainst = "This recipe describes its supported action and verification limits in the notes below.",
            notes = "Sends the exact approved text to the selected recipient after approval. Check the conversation to confirm delivery.",
            stateMachine = RecipeStateMachine(
                states = listOf("unknown", "messenger-home", "in-thread", "chat-settings", "field-focused", "typed", "sent-unverified"),
                initial = "unknown",
                transitions = listOf(
                    RecipeStateMachine.Transition("unknown", "launch verified foreground", "launch", "unknown"),
                    RecipeStateMachine.Transition("unknown", "press-back dispatched or surface_not_foreground (already exited), bounded x2", "press-back", "unknown"),
                    RecipeStateMachine.Transition("unknown", "relaunch verified foreground = normalized home", "launch", "messenger-home"),
                    RecipeStateMachine.Transition("messenger-home", "recipient click dispatched", "open-thread", "in-thread"),
                    RecipeStateMachine.Transition("in-thread", "field hint click dispatched", "focus-field", "field-focused"),
                    RecipeStateMachine.Transition("field-focused", "paste dispatched", "type", "typed"),
                    RecipeStateMachine.Transition("typed", "approval token + surface foreground", "send", "sent-unverified"),
                ),
                maxRetriesPerTransition = 2, onUnknown = "abort_escalate",
            ),
        ),
    )

    /** Recipes the model may pick: everything except broken. */
    val offered: List<Recipe> get() = all.filter { it.status != RecipeStatus.BROKEN }

    fun find(name: String): Recipe? = all.firstOrNull { it.name == name }

    init {
        // Fail closed at class load: a bundled recipe that breaks the
        // registry contract must never reach the executor.
        all.forEach { recipe ->
            val errors = RecipeValidator.validate(recipe)
            require(errors.isEmpty()) { "Bundled recipe ${recipe.name} is invalid: $errors" }
        }
    }
}
