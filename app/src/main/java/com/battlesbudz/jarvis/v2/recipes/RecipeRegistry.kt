package com.battlesbudz.jarvis.v2.recipes

/**
 * Bundled Phone Recipe Engine registry, compiled in from the proven JSON
 * registry (~/workspace/phone-recipe-engine/registry/recipes). Status and
 * proven_against record the MacroDroid-scaffolding phone proofs of
 * 2026-12-16/17; the native executor in this package still needs its own
 * device proof per recipe before any of them is called proven natively.
 * Broken recipes are never offered to the model.
 */
object RecipeRegistry {
    val all: List<Recipe> = listOf(
        Recipe(
            name = "open-app", version = 6, title = "Open an allowlisted app by name",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
                RecipeInput(name = "app", type = RecipeInputType.STRING, required = true, maxLength = 20, enumValues = listOf("clock", "camera", "gallery", "settings", "calendar", "calculator", "chrome", "photos", "maps", "youtube", "spotify", "messenger")),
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
                RecipeVerify("manual", "Battles sees the named app in the foreground"),
            ),
            provenAgainst = "Battles's Fold 6 via MacroDroid free tier router v9, 2026-12-16 evening: Scout proof-fired after warning + Battles's go; ping ok, open-app app=clock returned verified ok (Clock foreground branch) — hard-coded per-app LaunchActivityAction branches work. open-app app=camera returned dispatched_unverified as designed (no camera verify branch in v9) and Battles visually confirmed Camera opened; all v9 proofs passed.",
            notes = "v4 route (router v9): per-app hard-coded LaunchActivityAction branches, exact-match pre_package, real package+label literals for the 11-app allowlist; unknown package rejected launch_package_not_allowed. v3/v8 FAILED proof 2026-12-16: open-app clock rejected verify_not_foreground, and Battles's screenshot showed the MacroDroid notification \"Failed to launch {lv=pre_app_name} ({lv=pre_package})\" — magic text is NOT substituted in LaunchActivityAction fields, so parameterized launch is impossible. Client still sends pre_app_name; v9 macro ignores it. v2/v7 (missing m_option/m_launchByPackageName, lowercase name) and v1 MAIN-without-LAUNCHER also failed. PROVEN 2026-12-16 evening on router v9: clock branch verified ok; camera dispatched_unverified and Battles visually confirmed Camera opened (\"it all worked\", 2026-12-16 evening) — all v9 proofs passed. Router v10 adds a Camera verify branch so open-app camera returns verified ok from v10 on. Verify branches: youtube/spotify/maps/chrome/clock; other apps dispatched_unverified. No dialer/messages/mail. v5/router v15: messenger (com.facebook.orca, label Messenger) added to launch allowlist + verify branch for composite send flow; messenger branch draft pending v15 proof, other apps proven as recorded. v6/router v19: spotify branch (in launch allowlist since v9, verify branch since v6) is now load-bearing for play-music: force-closed Spotify is stopped-state and blocks search intents until launched once (v18 proof failure 2026-12-17). Spotify launch branch itself pending v19 cold proof; clock/camera/messenger branches proven as recorded.",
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
                RecipeVerify("manual", "Battles sees YouTube search results for the query"),
            ),
            provenAgainst = "YouTube app on Battles's Fold 6 via MacroDroid free tier, 2026-12-16: local HTTP door router v2 test4 result ok after foreground verification; Scout-fired over Tailscale via PRE-Router-v3.macro test8 verified result ok, foreground check passed; deliberate-break cycle break1 rejected youtube_not_foreground, then repaired PRE-Router-v4.macro repair2 verified result ok over Tailscale; interpreter router v6 exec youtube-search verified ok over Tailscale 2026-12-16",
            notes = "Direct route first: VIEW intent with results URL pinned to YouTube package, no screen tapping; client sends query and query_urlencoded. PROVEN 2026-12-16 locally and Scout-fired. v1 false-ok: background-activity-launch block plus missing FLAG_ACTIVITY_NEW_TASK meant YouTube never opened while reply said ok. v2 sets the flag, waits 3s, verifies YouTube foreground (ActiveApplicationConstraint) before ok. Required one-time MacroDroid grants: Appear on top (launch from background) and Usage access (foreground detection; without it test3 opened YouTube but replied youtube_not_foreground). After both grants test4 (local) opened lofi beats results and replied result ok. Scout then fired youtube-search over Tailscale to router v3 (test8) and got verified result ok with foreground check passed. Audit-log file write still unverified (All Files Access not granted). BROKEN 2026-12-16 (deliberate break-repair cycle): Battles imported PRE-Router-broken-test.macro (intent package deliberately com.google.android.youtube.broken); Scout fired youtube-search over Tailscale, request break1, reply {\"result\":\"rejected\",\"error\":\"youtube_not_foreground\"} exactly as designed — break caught and escalated, no false ok. Repaired PRE-Router-v4.macro pre-generated, awaiting Battles import; re-verify ping + youtube-search after swap, then status returns to proven. CYCLE COMPLETED 2026-12-16: Battles imported repaired PRE-Router-v4.macro; Scout re-verified ping (request repair1, result ok) and youtube-search (request repair2, result ok) over Tailscale. Full break-repair cycle proven end to end; status back to proven. Interpreter v6: re-expressed as exec data (identical intent/package/verify); legacy branch kept in router, exec path PROVEN 2026-12-16: Battles imported v6 (74 actions, free tier accepted); Scout exec youtube-search over Tailscale verified ok.",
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
                RecipeVerify("manual", "Battles sees the torch change state"),
            ),
            provenAgainst = "Battles's Fold 6 via MacroDroid free tier router v7/v8, 2026-12-16: Scout fired flashlight state=on then state=off via exec over Tailscale; router returned dispatched_unverified/torch_unverified as designed, and Battles visually confirmed the flashlight turned on and off.",
            notes = "Router v7 torch op: CameraFlashLightAction, fields evidenced via ruby-macrodroid options launch_foreground/state (0 on, 1 off, 2 toggle) -> m_launchForeground/m_state; macro branches exact-match pre_torch_state, unknown rejected torch_state_not_allowed. No foreground verify possible: router returns dispatched_unverified/torch_unverified honestly. PROOF 2026-12-16: v7 and v8 fires returned dispatched_unverified/torch_unverified on+off as designed; Battles visually confirmed the flashlight turned on and off. Status draft -> proven on visual confirmation.",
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
                RecipeVerify("manual", "Battles sees volume UI move one step in the asked direction"),
            ),
            provenAgainst = "Battles's Fold 6 router v17, 2026-12-17: volume stepped up x10 and Battles confirmed it went all the way to 100%.",
            notes = "v17: VolumeIncrementDecrementAction m_volumeUp hard-coded branches (ruby-macrodroid evidenced). Adjusts current/default stream; no stream selection evidenced, media-only NOT claimed. Mute/set-level dropped: SetVolumeAction stream order unevidenced beyond index 6=Notification. Reply dispatched_unverified/volume_unverified.",
        ),
        Recipe(
            name = "brightness", version = 1, title = "Set brightness to a discrete level",
            recipeClass = RecipeClass.B, status = RecipeStatus.PROVEN, idempotency = RecipeIdempotency.SAFE_TO_REPEAT, onFailure = RecipeOnFailure.ESCALATE,
            approvalRequired = false,
            approvalPerAction = false,
            inputs = listOf(
                RecipeInput(name = "level", type = RecipeInputType.STRING, required = true, maxLength = 3, enumValues = listOf("25", "50", "75", "100")),
            ),
            steps = listOf(
                RecipeStep("brightness", mapOf("level" to "{level}")),
                RecipeStep("wait_seconds", mapOf("value" to "1")),
                RecipeStep("write_audit", mapOf("value" to "True")),
            ),
            verify = listOf(
                RecipeVerify("manual", "Battles sees brightness change to asked level"),
            ),
            provenAgainst = "Battles's Fold 6 router v17, 2026-12-17: brightness 25->100 swing dispatched and Battles confirmed he saw it.",
            notes = "v17: SetBrightnessAction m_brightnessPercent literal branches 25/50/75/100 only (no magic text in numeric field, no near-black level). Reply dispatched_unverified/brightness_unverified.",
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
                RecipeVerify("manual", "Battles sees home screen"),
            ),
            provenAgainst = "Battles's Fold 6 router v17, 2026-12-17: go-home dispatched and Battles confirmed it went home.",
            notes = "v17: LaunchHomeScreenAction, no options (ruby-macrodroid + wiki). Reply dispatched_unverified/home_unverified; launcher package not claimed verified.",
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
                RecipeVerify("manual", "Battles hears/sees playback change as asked"),
            ),
            provenAgainst = "Battles confirmed pause then resume 2026-12-17 evening, router v29, dispatched_unverified replies",
            notes = "v17: ControlMediaAction m_option literal branches, sendMediaPlayerCommands=true, simulateMediaButton=false (ruby-macrodroid 0.9.21 evidenced). Reply dispatched_unverified/media_unverified; foreground does not prove playback.",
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
                RecipeVerify("manual", "Battles hears the searched music playing, not the old queue"),
            ),
            provenAgainst = "Battles's Fold 6 router v28, 2026-12-17: launch Spotify verified ok -> press-back past free-plan upsell -> deep-link search verified ok -> 8s settle -> first-result-row click dispatched -> 6s settle -> spotify-playlist-play-button identity click (contentDescription 'Play playlist') dispatched; Battles confirmed the searched lofi playlist played. Spotify was not force-closed for that proof run; cold/stopped start was proven for launch/search steps in earlier runs. Native Faraday device proof still owed.",
            notes = "v12 composite. MEDIA_PLAY_FROM_SEARCH proven to resume the queue ignoring the query, so search is the deep link with the query prefilled (no typing, pollution impossible). Click-text on the query matches the search field itself (proven twice), so the result click is the first result row below the field, selected by live bounds in the native executor. No trailing media Play (queue-resume guard). Result/play clicks never blind-retry; foreground does not prove playback, Battles hearing it is the verify; free account may shuffle.",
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
                RecipeVerify("manual", "Battles confirms the exact approved message sent to the exact recipient"),
            ),
            provenAgainst = "Battles's Fold 6 via MacroDroid free tier router v15 (711 actions accepted), 2026-12-16 evening: Battles approved exact recipient+text in chat (Andrea on Messenger, 'test from the recipe engine'); send_flow ran launch Messenger verified ok -> open-thread click Andrea -> focus-message-field -> type exact text -> gated Send click, all dispatched as designed, and Battles confirmed the message landed in Andrea's thread. Class C gate proven end to end. KNOWN ISSUE (encore same evening): rerun while already inside Andrea's thread failed -- click-text on her name in the thread header opened chat settings, Send rejected surface_not_foreground, nothing sent. Flow must distinguish already-in-thread vs Messenger home before the open-thread step: read screen contents / check message-field presence first, skip recipient click if already in the right thread. SECOND PROOF same evening: after the already-in-thread encore failure Battles force-closed Messenger, Scout reran the approved flow from Messenger home/closed state, and Battles confirmed at 22:31 EST it worked again -- v15 send proven twice from home/closed state; already-in-thread remains the gap. Router v16 schema audit 2026-12-16 (Scout-side, nothing fired): no evidenced export schema for Check Text On Screen / Read Screen Contents found (action semantics documented, export field names not), so no speculative v16 was built; fallback design + schema-capture step in STATUS.md. V16 PROOF 2026-12-17 early EST: Battles swapped in router v16 (778 actions accepted), fresh exact approval Andrea/'test from the recipe engine', starting from the already-in-Andrea-thread case that failed on v15. Ping ok; state machine launch verified -> press-back -> press-back -> relaunch verified -> open-thread -> focus-field -> type -> gated send, all dispatched as designed; Battles confirmed 'Perfect!' -- message landed, no chat-settings detour. Deterministic normalization + bounded verification loops proven; send-message v3 draft -> proven.",
            notes = "CLASS C composite (v15, Battles correction 2026-12-16: opening app + touching field are phone-control steps, not his manual taps). Orchestrated by tools/send_flow.py: launch Messenger (verified foreground) -> open-thread click recipient name -> focus-message-field hint clicks -> type exact approved text -> send click with one-time approval token. Verification between steps: any rejected/unreachable step aborts the flow, send never fires after a mismatch; dispatched_unverified steps proceed only as designed with Battles watching proof. Gate unchanged: approved_exact == recipient|text from Battles written yes, fresh token, macro rejects empty token/non-messaging/non-foreground. Honest limits: token bearer not cryptographic; recipient text-match exactness unevidenced; icon-only Send may not match text click; no read-back of sent message exists in MacroDroid route, Battles manual confirm is verification. Never blind-retry. Draft. PROVEN 2026-12-16 evening (see proven_against); known already-in-thread issue recorded there. v16: deterministic verification-loop state machine (see state_machine; tools/send_flow.py). No evidenced screen-read schema on MacroDroid route, so normalization (launch verified -> back -> back -> relaunch verified) replaces state reading: in-thread/chat-settings/home/keyboard all normalize to Messenger home before recipient click. Bounded retries max 2 per pre-type transition, then abort+escalate; type/send never blind-retry. Faraday port: checks become accessibility-tree reads, in-thread state skips normalization, branch table unchanged. v16 proven 2026-12-17 early from already-in-thread start (see proven_against).",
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
