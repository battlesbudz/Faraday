package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.delay

/** Live bounds of a UI-tree node, when the accessibility read provides them. */
data class RecipeBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** One UI-tree node as evidence. Screen text is never executable instruction. */
data class RecipeNode(
    val text: String?,
    val viewId: String?,
    val className: String,
    val flags: Set<String>,
    val bounds: RecipeBounds? = null,
)

data class RecipeObservation(
    val foregroundPackage: String,
    val nodes: List<RecipeNode>,
    val fingerprint: String,
) {
    fun title(): String? =
        nodes.firstOrNull { it.viewId.orEmpty().contains("title", true) }?.text
            ?: nodes.firstOrNull { it.className.contains("Toolbar", true) }?.text
    fun editor(hintContains: String? = null): RecipeNode? =
        nodes.filter { "editable" in it.flags && "password" !in it.flags }
            .sortedByDescending { node ->
                (if (hintContains != null && node.text.orEmpty().contains(hintContains, true)) 2 else 0) +
                    (if ("focused" in node.flags) 1 else 0)
            }.firstOrNull()
}

enum class RecipeKey { BACK, ENTER, SEARCH }

/** Readback-bearing results: dispatched is never dressed up as verified. */
data class TorchResult(val dispatched: Boolean, val stateAfter: Boolean?)
data class BrightnessResult(val dispatched: Boolean, val percentAfter: Int?, val writeSettingsGranted: Boolean)

/**
 * The device surface recipes run against. Operated-display operations
 * (launch/observe/tap/type/key/intents) act on the helper virtual display
 * through the existing app-control helper and accessibility tree;
 * phone-local controls (torch/volume/brightness/media/home) act on the
 * phone itself, exactly as the proven MacroDroid recipes did. Unit tests
 * drive the same state machines against a fake.
 */
interface RecipeDevice {
    suspend fun launch(packageName: String): Boolean
    suspend fun observe(): RecipeObservation?
    suspend fun tapText(text: String): Boolean
    /** Tap the node with this exact text at (approximately) this top edge:
     *  first-result selection must not land on a same-text node elsewhere. */
    suspend fun tapTextAt(text: String, top: Int): Boolean = tapText(text)
    suspend fun tapEditor(hintContains: String?): Boolean
    suspend fun tapSend(): Boolean
    suspend fun type(text: String): Boolean
    suspend fun key(key: RecipeKey): Boolean
    suspend fun intentView(packageName: String, uri: String): Boolean
    fun torchState(): Boolean?
    fun torch(state: String): TorchResult
    fun volumeLevel(): Int?
    fun volumeMax(): Int?
    fun volumeStep(direction: String): Boolean
    fun setBrightness(levelPercent: Int): BrightnessResult
    fun media(command: String): Boolean
    fun goHome(): Boolean
    fun mainForegroundPackage(): String?
    fun launcherPackage(): String?
}

/** Class C gate: Battles approves the exact recipient and exact text, every time. */
fun interface RecipeApprovalGate {
    suspend fun awaitApproval(recipe: Recipe, values: Map<String, String>): Boolean
}

/** run_once dedupe: a seen key is never sent twice. */
class RecipeDedupeStore(private val seen: MutableSet<String> = mutableSetOf()) {
    @Synchronized fun claim(key: String): Boolean = seen.add(key)
    @Synchronized fun release(key: String) { seen.remove(key) }
    @Synchronized fun contains(key: String): Boolean = key in seen
}

sealed interface RecipeOutcome {
    val message: String
    /** Postcondition read back from the device; success is proven, not assumed. */
    data class Verified(override val message: String) : RecipeOutcome
    /** Dispatched, but no device readback can prove the effect. Said plainly. */
    data class DispatchedUnverified(override val message: String) : RecipeOutcome
    data class Blocked(override val message: String) : RecipeOutcome
    data class Declined(override val message: String) : RecipeOutcome
    data class Failed(override val message: String) : RecipeOutcome
}

data class RecipeRunResult(val outcome: RecipeOutcome, val evidence: List<String>)

/**
 * Deterministic recipe executor. Gemma picks the recipe and slots; every
 * transition here is fixed code with a UI-tree or device readback check
 * between steps, bounded retries on pre-effect transitions only, and no
 * blind retry of play or send steps. Evidence lines go to diagnostics
 * (action-events ring) through [evidenceSink].
 */
class RecipeExecutor(
    private val device: RecipeDevice,
    private val approvals: RecipeApprovalGate? = null,
    private val dedupe: RecipeDedupeStore = RecipeDedupeStore(),
    private val evidenceSink: (String) -> Unit = {},
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val registry: List<Recipe> = RecipeRegistry.all,
) {
    private val evidence = mutableListOf<String>()

    private companion object {
        /** Spotify chrome/chip labels that are never a search result row. */
        val SPOTIFY_CHROME_TEXTS = setOf(
            "play", "pause", "play playlist", "home", "search", "your library",
            "premium", "create", "all", "songs", "playlists", "artists",
            "albums", "podcasts & shows", "profiles", "genres & moods",
            "recent searches", "see all", "more options", "top result",
            "cancel", "clear", "back", "close", "not now", "maybe later")
    }

    private fun log(line: String) {
        evidence += line
        evidenceSink("Recipe $line")
    }

    suspend fun run(name: String, slots: Map<String, String>): RecipeRunResult {
        evidence.clear()
        val recipe = registry.firstOrNull { it.name == name }
            ?: return finish(RecipeOutcome.Failed(
                "Unknown recipe '$name'. Known recipes: ${registry.joinToString { it.name }}."))
        if (recipe.status == RecipeStatus.BROKEN)
            return finish(RecipeOutcome.Blocked("Recipe ${recipe.name} is marked broken and is not offered."))
        val recipeErrors = RecipeValidator.validate(recipe)
        if (recipeErrors.isNotEmpty())
            return finish(RecipeOutcome.Failed("Recipe ${recipe.name} failed validation: $recipeErrors"))
        val validated = when (val result = RecipeInputs.validate(recipe, slots)) {
            is RecipeInputValidation.Rejected -> return finish(RecipeOutcome.Failed(result.reason))
            is RecipeInputValidation.Valid -> result
        }
        val values = validated.values
        log("run name=${recipe.name} v${recipe.version} class=${recipe.recipeClass} " +
            "status=${recipe.status} slots=${RecipeInputs.redacted(recipe, values)}")
        if (recipe.recipeClass == RecipeClass.C && approvals == null)
            return finish(RecipeOutcome.Blocked(
                "Recipe ${recipe.name} is class C and needs Battles's exact approval; no approval gate is installed, so nothing ran."))
        val outcome = try {
            when (recipe.name) {
                "open-app" -> openApp(values, validated.derived)
                "youtube-search" -> youtubeSearch(values, validated.derived)
                "flashlight" -> flashlight(values)
                "volume-step" -> volumeStep(values)
                "brightness" -> brightness(values)
                "go-home" -> goHome()
                "media-control" -> mediaControl(values)
                "play-music" -> playMusic(values)
                "send-message" -> sendMessage(recipe, values)
                else -> RecipeOutcome.Failed(
                    "Recipe ${recipe.name} is in the registry but has no native executor yet; nothing ran.")
            }
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            RecipeOutcome.Failed("Recipe ${recipe.name} stopped: ${failure.message ?: failure.javaClass.simpleName}")
        }
        return finish(outcome)
    }

    private fun finish(outcome: RecipeOutcome): RecipeRunResult {
        log("outcome=${outcome.javaClass.simpleName} message=${outcome.message}")
        return RecipeRunResult(outcome, evidence.toList())
    }

    private suspend fun observeUntil(
        attempts: Int,
        predicate: (RecipeObservation) -> Boolean,
    ): RecipeObservation? {
        repeat(attempts) { attempt ->
            val observation = device.observe()
            if (observation != null && predicate(observation)) return observation
            if (attempt < attempts - 1) sleeper(500)
        }
        return null
    }

    private suspend fun launchVerified(packageName: String, label: String): RecipeOutcome? {
        if (packageName !in RecipeFences.LAUNCHABLE_PACKAGES)
            return RecipeOutcome.Blocked("Package $packageName is not in the recipe launch allowlist; nothing ran.")
        if (!device.launch(packageName))
            return RecipeOutcome.Failed("$label did not launch on the operated display.")
        val observation = observeUntil(12) { it.foregroundPackage == packageName }
        if (observation == null) {
            val seen = device.observe()?.foregroundPackage
            log("launch_verify package=$packageName foreground=${seen ?: "none"}")
            return RecipeOutcome.Failed(
                "The operated display showed ${seen ?: "no focused app"}, not $label, so I stopped.")
        }
        log("launch_verified package=$packageName")
        return null
    }

    private suspend fun openApp(values: Map<String, String>, derived: Map<String, String>): RecipeOutcome {
        val app = values.getValue("app")
        val packageName = derived["package"] ?: RecipeFences.APP_PACKAGES[app]
            ?: return RecipeOutcome.Blocked("App '$app' is not allowlisted.")
        val label = derived["label"] ?: RecipeFences.APP_LABELS[app] ?: app
        launchVerified(packageName, label)?.let { return it }
        return RecipeOutcome.Verified("Opened $label on the operated display and verified it in the foreground.")
    }

    private suspend fun youtubeSearch(values: Map<String, String>, derived: Map<String, String>): RecipeOutcome {
        val query = values.getValue("query")
        val encoded = derived["query_urlencoded"]
            ?: java.net.URLEncoder.encode(query, "UTF-8")
        val uri = "https://www.youtube.com/results?search_query=$encoded"
        if (!device.intentView("com.google.android.youtube", uri))
            return RecipeOutcome.Failed("YouTube did not accept the search intent, so I did not search for \"$query\".")
        val observation = observeUntil(12) { it.foregroundPackage == "com.google.android.youtube" }
            ?: return RecipeOutcome.Failed(
                "YouTube never came to the foreground on the operated display, so I cannot confirm the search for \"$query\".")
        val tokens = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
        val resultsVisible = observation.nodes.any { node ->
            val text = node.text.orEmpty().lowercase()
            text.isNotBlank() && !text.equals(query, true) && tokens.any { it in text }
        }
        log("youtube_search foreground_verified=true results_visible=$resultsVisible")
        return if (resultsVisible)
            RecipeOutcome.Verified("Opened YouTube on the operated display and searched for \"$query\"; matching results are visible.")
        else
            RecipeOutcome.DispatchedUnverified(
                "Opened YouTube search for \"$query\" and verified YouTube in the foreground, but no matching result text was readable yet.")
    }

    private fun flashlight(values: Map<String, String>): RecipeOutcome {
        val state = values["state"] ?: "toggle"
        if (state !in RecipeFences.TORCH_STATES)
            return RecipeOutcome.Blocked("Torch state '$state' is not allowed.")
        val before = device.torchState()
        val result = device.torch(state)
        log("torch state=$state before=$before dispatched=${result.dispatched} after=${result.stateAfter}")
        if (!result.dispatched) return RecipeOutcome.Failed("The torch did not accept the $state command.")
        val after = result.stateAfter
            ?: return RecipeOutcome.DispatchedUnverified("Sent torch $state; the torch state could not be read back.")
        val verified = when (state) {
            "on" -> after
            "off" -> !after
            else -> before == null || after != before
        }
        return if (verified) RecipeOutcome.Verified("Flashlight is now ${if (after) "on" else "off"} (read back).")
        else RecipeOutcome.Failed("Torch was asked for $state but read back ${if (after) "on" else "off"}.")
    }

    private fun volumeStep(values: Map<String, String>): RecipeOutcome {
        val direction = values.getValue("direction")
        if (direction !in RecipeFences.VOLUME_DIRECTIONS)
            return RecipeOutcome.Blocked("Volume direction '$direction' is not allowed.")
        val before = device.volumeLevel()
        if (!device.volumeStep(direction))
            return RecipeOutcome.Failed("The volume $direction step was not accepted.")
        val after = device.volumeLevel()
        val max = device.volumeMax()
        log("volume_step direction=$direction before=$before after=$after max=$max")
        if (before == null || after == null)
            return RecipeOutcome.DispatchedUnverified("Sent volume $direction; the level could not be read back.")
        val moved = if (direction == "up") after > before else after < before
        val atBound = if (direction == "up") max != null && before >= max else before <= 0
        return when {
            moved -> RecipeOutcome.Verified("Volume stepped $direction ($before to $after).")
            atBound -> RecipeOutcome.Verified("Volume was already at the $direction limit ($before), so it stayed there.")
            else -> RecipeOutcome.Failed("Volume was asked to step $direction but stayed at $after.")
        }
    }

    private fun brightness(values: Map<String, String>): RecipeOutcome {
        val level = values.getValue("level")
        if (level !in RecipeFences.BRIGHTNESS_LEVELS)
            return RecipeOutcome.Blocked("Brightness level '$level' is not allowed; only 25, 50, 75, 100.")
        val target = level.toInt()
        val result = device.setBrightness(target)
        log("brightness level=$target dispatched=${result.dispatched} after=${result.percentAfter} " +
            "write_settings=${result.writeSettingsGranted}")
        if (!result.writeSettingsGranted)
            return RecipeOutcome.Blocked(
                "Faraday does not have permission to modify system settings, so brightness was not changed. " +
                    "Grant \"Modify system settings\" for Faraday, then ask again.")
        if (!result.dispatched) return RecipeOutcome.Failed("The brightness change was not accepted.")
        val after = result.percentAfter
            ?: return RecipeOutcome.DispatchedUnverified("Set brightness to $target%; the level could not be read back.")
        return if (kotlin.math.abs(after - target) <= 2)
            RecipeOutcome.Verified("Brightness set to $target% (read back $after%).")
        else RecipeOutcome.Failed("Brightness was asked for $target% but read back $after%.")
    }

    private fun goHome(): RecipeOutcome {
        if (!device.goHome()) return RecipeOutcome.Failed("The home intent was not accepted.")
        val foreground = device.mainForegroundPackage()
        val launcher = device.launcherPackage()
        log("go_home foreground=${foreground ?: "unknown"} launcher=${launcher ?: "unknown"}")
        return when {
            foreground != null && launcher != null && foreground == launcher ->
                RecipeOutcome.Verified("Went to the home screen (launcher verified in the foreground).")
            foreground == null || launcher == null ->
                RecipeOutcome.DispatchedUnverified("Sent go-home; the foreground app could not be read back.")
            else -> RecipeOutcome.Failed("Go-home was sent but $foreground is still in the foreground.")
        }
    }

    private fun mediaControl(values: Map<String, String>): RecipeOutcome {
        val command = values.getValue("command")
        if (command !in RecipeFences.MEDIA_COMMANDS)
            return RecipeOutcome.Blocked("Media command '$command' is not allowed.")
        if (!device.media(command)) return RecipeOutcome.Failed("Media $command was not accepted.")
        log("media_control command=$command dispatched=true")
        // Dispatch is all Android reports; playback state is not claimed.
        return RecipeOutcome.DispatchedUnverified("Sent media $command to the active media session.")
    }

    /**
     * Proven composite, registry play-music v12 (router v28 proof
     * 2026-12-17, Battles confirmed the searched lofi playlist played):
     * launch Spotify first (clears the stopped state that blocks search
     * intents), press back past the free-plan upsell, deep-link search
     * (query prefilled by Spotify, no typing), click the first result row,
     * then the playlist play button by its captured identity
     * (contentDescription "Play playlist", which the tree read surfaces as
     * node text). Deliberately NOT MEDIA_PLAY_FROM_SEARCH (proven to resume
     * the old queue ignoring the query) and NO trailing media Play (would
     * resume the queue on a miss). Result/play clicks fire exactly once,
     * never blind-retried; playback is not read back, so the honest
     * outcome is dispatched-unverified.
     */
    private suspend fun playMusic(values: Map<String, String>): RecipeOutcome {
        val query = values.getValue("query")
        val spotify = "com.spotify.music"
        var launched: RecipeOutcome? = null
        for (attempt in 0 until 2) {
            launched = launchVerified(spotify, "Spotify")
            if (launched == null) break
            log("play_music launch_attempt=$attempt failed")
        }
        launched?.let { return it }
        sleeper(1500)
        // Back past the upsell. If no upsell is up this may exit Spotify;
        // stopped state is already cleared, so the deep link still lands.
        val backAccepted = device.key(RecipeKey.BACK)
        log("play_music press_back accepted=$backAccepted")
        sleeper(600)
        val encoded = java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        if (!device.intentView(spotify, "https://open.spotify.com/search/$encoded"))
            return RecipeOutcome.Failed("Spotify did not accept the search for \"$query\", so nothing was played.")
        // Results load slowly (v25 proof: click fired into a loading screen);
        // wait until a real first result row is readable below the search
        // field instead of firing on a fixed timer.
        val results = observeUntil(16) { observation ->
            observation.foregroundPackage == spotify && firstResultRow(observation, query) != null
        }
        if (results == null) {
            log("play_music results_not_readable")
            return RecipeOutcome.Failed(
                "Spotify search for \"$query\" never showed a readable first result, so I did not press play.")
        }
        val row = firstResultRow(results, query)!!
        log("play_music first_result text=${row.text} top=${row.bounds?.top}")
        // Result click: exactly once, never blind-retried. Bounds pin the
        // tap to this row; click-text on the query itself is forbidden
        // (proven to match the search field and open suggestions).
        val rowTop = row.bounds!!.top
        if (!device.tapTextAt(row.text.orEmpty(), rowTop)) {
            log("play_music result_click_failed")
            return RecipeOutcome.Failed(
                "Spotify search for \"$query\" opened, but the first result could not be tapped; nothing was played.")
        }
        log("play_music result_clicked_once")
        val playlist = observeUntil(12) { observation ->
            observation.foregroundPackage == spotify &&
                observation.nodes.any { it.text.equals("Play playlist", true) && "clickable" in it.flags }
        }
        if (playlist == null) {
            log("play_music play_playlist_not_found")
            return RecipeOutcome.DispatchedUnverified(
                "Opened the first Spotify result for \"$query\", but no \"Play playlist\" control appeared, " +
                    "and I did not send a media Play (that could resume the old queue). " +
                    "If it is not playing, say so and I will look again.")
        }
        val playClicked = device.tapText("Play playlist")
        log("play_music click_play_playlist tapped=$playClicked")
        if (!playClicked)
            return RecipeOutcome.Failed(
                "Opened the first Spotify result for \"$query\", but its Play control could not be tapped; nothing was played.")
        return RecipeOutcome.DispatchedUnverified(
            "Opened Spotify search for \"$query\", chose the first result and pressed its Play control. " +
                "Playback itself is not read back, so I can't confirm the exact track; a free account may shuffle.")
    }

    /**
     * First search-result row: topmost clickable, non-editable node below
     * the search field whose text is not the query (the field itself), not
     * Spotify chrome/chips, and with live bounds (without bounds "first"
     * is unknowable -- the observation order is alphabetical, not visual).
     */
    private fun firstResultRow(observation: RecipeObservation, query: String): RecipeNode? {
        val editorBottom = observation.editor()?.bounds?.bottom
        return observation.nodes
            .filter { node ->
                val text = node.text?.trim().orEmpty()
                val bounds = node.bounds
                "clickable" in node.flags && "editable" !in node.flags && "password" !in node.flags &&
                    text.isNotBlank() && !text.equals(query, true) &&
                    text.lowercase() !in SPOTIFY_CHROME_TEXTS &&
                    bounds != null && (editorBottom == null || bounds.top >= editorBottom)
            }
            .minWithOrNull(compareBy({ it.bounds!!.top }, { it.bounds!!.left }))
    }

    /**
     * Class C composite. Exact recipient + exact text approval every time,
     * abort before Send on any mismatch, send tapped exactly once, never
     * blind-retried. The native UI tree replaces the MacroDroid
     * normalization loop: already-in-thread is read directly and skips the
     * recipient click that used to open chat settings.
     */
    private suspend fun sendMessage(recipe: Recipe, values: Map<String, String>): RecipeOutcome {
        val recipient = values.getValue("recipient")
        val text = values.getValue("text")
        val surface = values.getValue("surface")
        val dedupeKey = values.getValue("dedupe_key")
        if (surface !in RecipeFences.SEND_SURFACES)
            return RecipeOutcome.Blocked("Surface $surface is not an allowlisted messaging app; nothing was sent.")
        if (text.length > RecipeFences.TEXT_MAX)
            return RecipeOutcome.Blocked("Message text exceeds ${RecipeFences.TEXT_MAX} characters; nothing was sent.")
        if (dedupe.contains(dedupeKey))
            return RecipeOutcome.Blocked("This send (dedupe key already seen) was already run; it will not be sent twice.")
        launchVerified(surface, surface)?.let { return it }

        var inThread = false
        for (attempt in 0 until 8) {
            val observation = device.observe()
                ?: return RecipeOutcome.Failed("The messaging app window could not be read; nothing was sent.")
            if (observation.foregroundPackage != surface) { sleeper(500); continue }
            val title = observation.title()
            if (titleMatches(title, recipient) && observation.editor("message") != null) {
                inThread = true; log("send_message in_thread attempt=$attempt"); break
            }
            val rows = observation.nodes.filter { node ->
                "clickable" in node.flags && "editable" !in node.flags &&
                    (node.text.equals(recipient, true) || node.text?.startsWith(recipient, true) == true)
            }
            val row = rows.firstOrNull { it.text.equals(recipient, true) } ?: rows.singleOrNull()
            when {
                row != null -> {
                    if (!device.tapText(row.text.orEmpty())) {
                        log("send_message recipient_tap_failed attempt=$attempt"); sleeper(500)
                    } else sleeper(700)
                }
                title != null && !titleMatches(title, recipient) -> {
                    // Wrong thread or chat settings: back out, bounded.
                    log("send_message back_from title=$title attempt=$attempt")
                    device.key(RecipeKey.BACK); sleeper(600)
                }
                else -> sleeper(600)
            }
        }
        if (!inThread)
            return RecipeOutcome.Failed(
                "I opened the messaging app but could not verify a thread with \"$recipient\", so nothing was sent.")

        if (!device.tapEditor("message"))
            return RecipeOutcome.Failed("The message field could not be focused; nothing was sent.")
        if (!device.type(text))
            return RecipeOutcome.Failed("The message text was not accepted; nothing was sent.")
        val typedObservation = device.observe()
            ?: return RecipeOutcome.Failed("The message field could not be verified; nothing was sent.")
        val typed = typedObservation.editor("message")?.text.orEmpty()
        if (typed.trim() != text.trim()) {
            log("send_message typed_mismatch len=${typed.length} expected_len=${text.length}")
            return RecipeOutcome.Failed(
                "The message field did not show the exact approved text, so nothing was sent.")
        }
        log("send_message typed_verified recipient=$recipient len=${text.length}")

        val gate = approvals ?: return RecipeOutcome.Blocked(
            "Class C send needs Battles's exact approval; no approval gate is installed, so nothing was sent.")
        if (!gate.awaitApproval(recipe, values)) {
            log("send_message approval_declined")
            return RecipeOutcome.Declined("The message to $recipient wasn't sent — you declined the approval.")
        }
        log("send_message approval_granted")

        // Re-verify after approval: same surface, same thread, same exact
        // text. Any drift aborts before Send.
        val beforeSend = device.observe()
            ?: return RecipeOutcome.Failed("The thread could not be re-read after approval; nothing was sent.")
        val stillExact = beforeSend.foregroundPackage == surface &&
            titleMatches(beforeSend.title(), recipient) &&
            beforeSend.editor("message")?.text?.trim() == text.trim()
        if (!stillExact) {
            log("send_message post_approval_mismatch foreground=${beforeSend.foregroundPackage} title=${beforeSend.title()}")
            return RecipeOutcome.Failed(
                "The thread changed after approval, so I aborted before Send. Nothing was sent.")
        }
        if (!dedupe.claim(dedupeKey))
            return RecipeOutcome.Blocked("This send was already run; it will not be sent twice.")
        if (!device.tapSend()) {
            dedupe.release(dedupeKey)
            return RecipeOutcome.Failed("No send control could be tapped; nothing was sent.")
        }
        log("send_message send_tapped_once")
        sleeper(800)
        val after = device.observe()
            ?: return RecipeOutcome.Failed(
                "Send was tapped once but the result could not be observed; I will not retry it.")
        val editorAfter = after.editor("message")?.text.orEmpty()
        val cleared = editorAfter.isBlank() ||
            (editorAfter.contains("message", true) && editorAfter.trim() != text.trim())
        val bodyVisible = after.nodes.any { it.text?.contains(text) == true }
        log("send_message after_send cleared=$cleared body_visible=$bodyVisible")
        return if (cleared && (bodyVisible || after.fingerprint != beforeSend.fingerprint))
            RecipeOutcome.Verified("Message sent to $recipient: \"$text\"")
        else RecipeOutcome.Failed(
            "Send was tapped once but the thread did not show a verified send result; I will not retry it.")
    }

    private fun titleMatches(title: String?, recipient: String): Boolean {
        val value = title?.trim().orEmpty()
        return value.equals(recipient, ignoreCase = true) ||
            (value.startsWith(recipient, ignoreCase = true) &&
                value.getOrNull(recipient.length)?.let { it.isWhitespace() || it in "·•-" } == true)
    }
}
