package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.delay

private const val SYNTHETIC_ROW_BODY_TAP_FLAG = "synthetic_row_body_tap"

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
    suspend fun toast(message: String): Boolean = false
    suspend fun clipboardWrite(text: String): Boolean = false
    suspend fun pasteFromClipboard(): Boolean = false
    suspend fun longPressText(text: String): Boolean = false
    suspend fun tapPoint(x: Int, y: Int): Boolean = false
    suspend fun tapPercent(xPercent: Double, yPercent: Double): Boolean = false
    suspend fun swipePercent(startX: Double, startY: Double, endX: Double, endY: Double, durationMs: Long): Boolean = false
    suspend fun sendIntent(action: String, data: String?, packageName: String?, extras: Map<String, String>, flags: Int): Boolean = false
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
            "recent searches", "see all", "more options", "top result", "episodes",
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
            if (recipe.source == "macro" && recipe.macroText != null)
                MacroDroidMacro.execute(recipe, values, device, sleeper, ::log)
            else if (recipe.source == "imported") executeImported(recipe, values, validated.derived)
            else when (recipe.name) {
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

    /** Imported recipes are data interpreted through the same narrow device API.
     * A class-C send delegates the complete proven composite so approval,
     * dedupe and post-approval re-verification stay one indivisible path. */
    private suspend fun executeImported(
        recipe: Recipe, values: Map<String, String>, derived: Map<String, String>,
    ): RecipeOutcome {
        if (recipe.steps.any { it.type == "send_message" })
            return sendMessage(recipe, values + derived)
        var readbackVerified = false
        val slots = values + derived
        fun expand(value: String): String = Regex("\\{([a-z][a-z0-9_]*)\\}")
            .replace(value) { slots[it.groupValues[1]] ?: "" }
        for ((index, step) in recipe.steps.withIndex()) {
            val fields = step.fields.mapValues { expand(it.value) }
            val outcome = when (step.type) {
                "launch_app" -> {
                    val raw = fields["value"] ?: fields["app"] ?: fields["package"].orEmpty()
                    val packageName = RecipeFences.APP_PACKAGES[raw.lowercase()] ?: raw
                    val label = RecipeFences.APP_LABELS[raw.lowercase()] ?: raw
                    val failure = launchVerified(packageName, label)
                    if (failure == null) { readbackVerified = true; RecipeOutcome.Verified("Opened $label and verified it in the foreground.") }
                    else failure
                }
                "wait_seconds" -> {
                    val seconds = (fields["value"] ?: fields["seconds"])?.toDoubleOrNull()
                        ?: return RecipeOutcome.Failed("Imported step $index has invalid wait_seconds.")
                    if (seconds !in 0.0..30.0) return RecipeOutcome.Failed("Imported step $index wait_seconds is outside 0..30.")
                    sleeper((seconds * 1000).toLong())
                    RecipeOutcome.DispatchedUnverified("Waited ${seconds}s.")
                }
                "press_back" -> {
                    val surface = fields["surface"].orEmpty()
                    if (!RecipeFences.validPackageName(surface))
                        return RecipeOutcome.Blocked("Imported press_back surface is not a valid package name.")
                    val foreground = device.observe()?.foregroundPackage
                    if (foreground != surface && foreground != device.launcherPackage())
                        return RecipeOutcome.Failed("Press-back surface changed to $foreground; stopped.")
                    val sent = device.key(RecipeKey.BACK)
                    val normalizedExit = foreground == device.launcherPackage() ||
                        (!sent && device.observe()?.foregroundPackage == device.launcherPackage())
                    log("imported_step=$index press_back accepted=$sent")
                    if (!sent && !normalizedExit) RecipeOutcome.Failed("Back was not accepted.")
                    else RecipeOutcome.DispatchedUnverified("Pressed back; an exited surface is normalized.")
                }
                "intent_view" -> {
                    val pkg = fields["package"].orEmpty()
                    if (!RecipeFences.validPackageName(pkg))
                        return RecipeOutcome.Blocked("Imported intent package is not a valid package name.")
                    val uri = fields["uri"].orEmpty()
                    if (uri.isBlank() || !device.intentView(pkg, uri)) RecipeOutcome.Failed("VIEW intent was not accepted.")
                    else if (observeUntil(5) { it.foregroundPackage == pkg } != null) { readbackVerified = true; RecipeOutcome.Verified("Intent target foreground verified.") }
                    else { val seen=device.observe()?.foregroundPackage; log("imported_verify intent_view expected=$pkg foreground=${seen ?: "none"}"); RecipeOutcome.Failed("Intent target did not reach the foreground; saw ${seen ?: "no focused app"}.") }
                }
                "ui_click" -> {
                    val expected = "com.spotify.music"
                    val observation = observeUntil(5) { it.foregroundPackage == expected }
                    if (observation == null) { val seen=device.observe()?.foregroundPackage; log("imported_verify ui_click expected=$expected foreground=${seen ?: "none"}"); return RecipeOutcome.Failed("Spotify is not foreground for imported UI selection; saw ${seen ?: "no focused app"}.") }
                    val target = fields["target"]
                    val node = when (target) {
                        "spotify-first-result-row" -> firstResultRow(
                            observation,
                            values["query"].orEmpty(),
                            fields["exclude_text_prefixes"].orEmpty()
                                .split(',').map { it.trim() }.filter { it.isNotEmpty() },
                            logCandidates = true,
                        )
                        "spotify-playlist-play-button" -> playlistPlayButton(observation)
                        else -> return RecipeOutcome.Blocked("Imported ui_click target is not allowlisted.")
                    } ?: return RecipeOutcome.Failed("Imported UI target '$target' was not readable.")
                    val ok = tapSelectedNode(node)
                    log("imported_step=$index ui_click target=$target text=${node.text} bounds_top=${node.bounds?.top} tapped=$ok")
                    if (ok) RecipeOutcome.DispatchedUnverified("Tapped imported UI target once.") else RecipeOutcome.Failed("Imported UI target tap failed.")
                }
                "ui_click_xy_percent" -> {
                    val x = fields["x_percent"]?.toDoubleOrNull(); val y = fields["y_percent"]?.toDoubleOrNull()
                    if (x == null || y == null || x !in 0.0..100.0 || y !in 0.0..100.0) RecipeOutcome.Blocked("ui_click_xy_percent percents invalid.")
                    else if (device.tapPercent(x, y)) RecipeOutcome.DispatchedUnverified("Tapped XY percent once.")
                    else RecipeOutcome.Failed("XY percent tap failed.")
                }
                "ui_click_identity" -> {
                    val desc = fields["content_description"].orEmpty()
                    if (desc.isBlank()) RecipeOutcome.Blocked("ui_click_identity needs content_description.")
                    else if (device.tapText(desc)) RecipeOutcome.DispatchedUnverified("Tapped identity once.")
                    else RecipeOutcome.Failed("Identity tap failed.")
                }
                "click_text" -> {
                    val surface = fields["surface"].orEmpty(); val text = fields["text"].orEmpty()
                    if (!RecipeFences.validPackageName(surface)) return RecipeOutcome.Blocked("click_text surface is not a valid package name.")
                    if (text.isBlank()) return RecipeOutcome.Blocked("click_text needs exact text.")
                    val observation = device.observe()
                    if (observation?.foregroundPackage != surface) return RecipeOutcome.Failed("click_text surface is not foreground.")
                    if (observation.nodes.none { (it.text == text || it.viewId == text) && "clickable" in it.flags }) return RecipeOutcome.Failed("Exact clickable text '$text' was not readable.")
                    if (device.tapText(text)) RecipeOutcome.DispatchedUnverified("Tapped '$text' once.") else RecipeOutcome.Failed("Tap '$text' failed.")
                }
                "set_timer" -> {
                    val raw = fields["value"] ?: fields["seconds"] ?: ""
                    val seconds = raw.toIntOrNull()
                    if (seconds == null || seconds !in 1..86400)
                        return RecipeOutcome.Blocked("set_timer seconds must be an integer from 1 to 86400.")
                    val label = fields["label"].orEmpty().takeIf { it.isNotBlank() }
                    val extras = linkedMapOf(
                        "android.intent.extra.alarm.LENGTH" to "\u00013:$seconds",
                        "android.intent.extra.alarm.SKIP_UI" to "\u00012:false",
                    )
                    if (label != null) extras["android.intent.extra.alarm.MESSAGE"] = label
                    val accepted = device.sendIntent("android.intent.action.SET_TIMER", null, null, extras, 0)
                    log("imported_step=$index set_timer seconds=$seconds label=${label?.take(40) ?: "none"} accepted=$accepted")
                    if (accepted) RecipeOutcome.DispatchedUnverified("Timer intent dispatched.")
                    else RecipeOutcome.Failed("Timer intent was rejected.")
                }
                "set_alarm" -> {
                    val raw = fields["value"] ?: fields["time"]
                    val parts = if (raw != null) raw.split(":", limit = 2) else emptyList()
                    val hour = (parts.getOrNull(0) ?: fields["hour"]).orEmpty().toIntOrNull()
                    val minute = (parts.getOrNull(1) ?: fields["minute"]).orEmpty().toIntOrNull()
                    if (hour == null || hour !in 0..23 || minute == null || minute !in 0..59)
                        return RecipeOutcome.Blocked("set_alarm requires hour 0..23 and minute 0..59.")
                    val label = fields["label"].orEmpty().takeIf { it.isNotBlank() }
                    val extras = linkedMapOf(
                        "android.intent.extra.alarm.HOUR" to "\u00013:$hour",
                        "android.intent.extra.alarm.MINUTES" to "\u00013:$minute",
                        "android.intent.extra.alarm.SKIP_UI" to "\u00012:false",
                    )
                    if (label != null) extras["android.intent.extra.alarm.MESSAGE"] = label
                    val accepted = device.sendIntent("android.intent.action.SET_ALARM", null, null, extras, 0)
                    log("imported_step=$index set_alarm hour=$hour minute=$minute label=${label?.take(40) ?: "none"} accepted=$accepted")
                    if (accepted) RecipeOutcome.DispatchedUnverified("Alarm intent dispatched.")
                    else RecipeOutcome.Failed("Alarm intent was rejected.")
                }
                "torch" -> flashlight(mapOf("state" to (fields["state"] ?: fields["value"]).orEmpty()))
                "volume_step" -> volumeStep(mapOf("direction" to (fields["direction"] ?: fields["value"]).orEmpty()))
                "brightness" -> brightness(mapOf("level" to (fields["level"] ?: fields["value"]).orEmpty()))
                "media_control" -> mediaControl(mapOf("command" to fields["command"].orEmpty().ifBlank { fields["value"].orEmpty() }))
                "go_home" -> goHome()
                "write_audit" -> { log("imported_step=$index audit=${fields["value"].orEmpty()}"); RecipeOutcome.DispatchedUnverified("Recorded audit evidence.") }
                "open_thread" -> {
                    val surface = fields["surface"].orEmpty(); val recipient = fields["recipient"].orEmpty()
                    if (surface !in RecipeFences.SEND_SURFACES) return RecipeOutcome.Blocked("open_thread surface is not allowlisted.")
                    val observation = device.observe()
                    if (observation?.foregroundPackage != surface) return RecipeOutcome.Failed("Messaging surface is not foreground.")
                    if (observation.nodes.none { it.text == recipient && "clickable" in it.flags && "editable" !in it.flags })
                        return RecipeOutcome.Failed("Exact clickable recipient '$recipient' was not readable.")
                    if (device.tapText(recipient)) RecipeOutcome.DispatchedUnverified("Tapped recipient once.") else RecipeOutcome.Failed("Recipient tap failed.")
                }
                "focus_field" -> {
                    val surface = fields["surface"].orEmpty()
                    if (!RecipeFences.validPackageName(surface)) return RecipeOutcome.Blocked("focus_field surface is not a valid package name.")
                    if (device.observe()?.foregroundPackage != surface) return RecipeOutcome.Failed("focus_field surface is not foreground.")
                    if (!device.tapEditor("message")) RecipeOutcome.Failed("Field could not be focused.")
                    else RecipeOutcome.DispatchedUnverified("Focused field.")
                }
                "type_text" -> {
                    val surface = fields["surface"].orEmpty()
                    if (!RecipeFences.validPackageName(surface)) return RecipeOutcome.Blocked("type_text surface is not a valid package name.")
                    if (device.observe()?.foregroundPackage != surface) return RecipeOutcome.Failed("type_text surface is not foreground.")
                    val text = fields["value"] ?: fields["text"].orEmpty()
                    if (!device.type(text)) RecipeOutcome.Failed("Text was not accepted.") else {
                        val observed = device.observe()
                        val editor = observed?.editor(fields["field"] ?: "message")
                        if (editor != null && editor.text == text) { readbackVerified = true; RecipeOutcome.Verified("Typed text read back exactly.") }
                        else RecipeOutcome.DispatchedUnverified("Typed text; exact editor readback was unavailable.")
                    }
                }
                "send_message" -> sendMessage(recipe, values + derived)
                else -> RecipeOutcome.Failed("Unsupported imported step '${step.type}'.")
            }
            if (outcome is RecipeOutcome.Verified) readbackVerified = true
            log("imported_step=$index type=${step.type} outcome=${outcome.javaClass.simpleName} message=${outcome.message}")
            if (outcome !is RecipeOutcome.Verified && outcome !is RecipeOutcome.DispatchedUnverified) return outcome
        }
        val foregroundCheck = recipe.verify.firstOrNull { it.type == "foreground_package" }
        if (foregroundCheck != null && device.observe()?.foregroundPackage == expand(foregroundCheck.value)) {
            log("imported_verify foreground_package=passed")
            return RecipeOutcome.Verified("Imported recipe ${recipe.name} completed and foreground verification passed.")
        }
        return if (readbackVerified) RecipeOutcome.Verified("Imported recipe ${recipe.name} completed with device readback.")
        else RecipeOutcome.DispatchedUnverified("Imported recipe ${recipe.name} steps were dispatched; no final device readback proves the requested result.")
    }

    private suspend fun observeUntil(
        attempts: Int,
        onObservation: (RecipeObservation?) -> Unit = {},
        predicate: (RecipeObservation) -> Boolean,
    ): RecipeObservation? {
        repeat(attempts) { attempt ->
            val observation = device.observe()
            onObservation(observation)
            if (observation != null && predicate(observation)) return observation
            if (attempt < attempts - 1) sleeper(500)
        }
        return null
    }

    private suspend fun launchVerified(packageName: String, label: String): RecipeOutcome? {
        if (!RecipeFences.validPackageName(packageName))
            return RecipeOutcome.Blocked("Package '$packageName' has invalid Android package syntax; nothing ran.")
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

    private suspend fun launchVerifiedWithRetries(packageName: String, label: String): RecipeOutcome? {
        var result: RecipeOutcome? = null
        repeat(2) { attempt ->
            result = launchVerified(packageName, label)
            if (result == null) return null
            log("launch_retry package=$packageName attempt=${attempt + 1} failed")
        }
        return result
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
        var lastObservation: RecipeObservation? = null
        var attemptsUsed = 0
        var foregroundSeen = false
        val observation = observeUntil(24, onObservation = { current ->
            attemptsUsed++
            if (current?.foregroundPackage == "com.google.android.youtube") foregroundSeen = true
            if (current != null) lastObservation = current
        }) { current ->
            current.foregroundPackage == "com.google.android.youtube" && youtubeResultsVisible(current, query)
        }
        val finalObservation = observation ?: lastObservation
        val foregroundVerified = foregroundSeen || finalObservation?.foregroundPackage == "com.google.android.youtube"
        val resultsVisible = finalObservation?.let {
            it.foregroundPackage == "com.google.android.youtube" && youtubeResultsVisible(it, query)
        } == true
        log("youtube_search foreground_verified=$foregroundVerified results_visible=$resultsVisible attempts=$attemptsUsed")
        return if (resultsVisible)
            RecipeOutcome.Verified("Opened YouTube on the operated display and searched for \"$query\"; matching results are visible.")
        else if (foregroundVerified)
            RecipeOutcome.DispatchedUnverified(
                "Opened YouTube search for \"$query\" and verified YouTube in the foreground, but no matching result text was readable yet.")
        else RecipeOutcome.Failed(
            "YouTube never came to the foreground on the operated display, so I cannot confirm the search for \"$query\".")
    }

    private fun youtubeResultsVisible(observation: RecipeObservation, query: String): Boolean {
        val tokens = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
        return observation.nodes.any { node ->
            val text = node.text.orEmpty().lowercase()
            text.isNotBlank() && !text.equals(query, true) && tokens.any { it in text }
        }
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

    private suspend fun volumeStep(values: Map<String, String>): RecipeOutcome {
        val direction = values.getValue("direction")
        if (direction !in RecipeFences.VOLUME_DIRECTIONS)
            return RecipeOutcome.Blocked("Volume direction '$direction' is not allowed.")
        val before = device.volumeLevel()
        if (!device.volumeStep(direction))
            return RecipeOutcome.Failed("The volume $direction step was not accepted.")
        val max = device.volumeMax()
        if (before == null) {
            log("volume_step direction=$direction before=unreadable dispatched=true attempts=0 final=unreadable")
            return RecipeOutcome.DispatchedUnverified("Sent volume $direction; the level could not be read back.")
        }
        var after: Int? = null
        var attempts = 0
        for (attempt in 0 until 8) {
            attempts++
            after = device.volumeLevel()
            val current = after
            log("volume_step direction=$direction before=$before attempt=$attempts after=${current ?: "unreadable"} max=$max")
            if (current == null) {
                log("volume_step direction=$direction final=unreadable attempts=$attempts")
                return RecipeOutcome.DispatchedUnverified("Sent volume $direction; the level could not be read back.")
            }
            val movedNow = if (direction == "up") current > before else current < before
            if (movedNow) break
            if (attempt < 7) sleeper(125)
        }
        val final = after ?: return RecipeOutcome.DispatchedUnverified("Sent volume $direction; the level could not be read back.")
        log("volume_step direction=$direction final=$final attempts=$attempts max=$max")
        val moved = if (direction == "up") final > before else final < before
        val atBound = if (direction == "up") max != null && before >= max else before <= 0
        return when {
            moved -> RecipeOutcome.Verified("Volume stepped $direction ($before to $final).")
            atBound -> RecipeOutcome.Verified("Volume was already at the $direction limit ($before), so it stayed there.")
            else -> RecipeOutcome.Failed("Volume was asked to step $direction but stayed at $final.")
        }
    }

    private fun brightness(values: Map<String, String>): RecipeOutcome {
        val level = values.getValue("level")
        val target = level.toIntOrNull()?.takeIf { it in 0..100 }
            ?: return RecipeOutcome.Blocked("Brightness level '$level' must be an integer from 0 to 100.")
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
        sleeper(5000)
        // Back past the upsell. If no upsell is up this may exit Spotify;
        // stopped state is already cleared, so the deep link still lands.
        val backAccepted = device.key(RecipeKey.BACK)
        log("play_music press_back accepted=$backAccepted (exit/fence rejection normalized)")
        sleeper(2000)
        val encoded = java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        if (!device.intentView(spotify, "https://open.spotify.com/search/$encoded"))
            return RecipeOutcome.Failed("Spotify did not accept the search for \"$query\", so nothing was played.")
        val searchSurface = device.observe()
        if (searchSurface?.foregroundPackage != spotify)
            return RecipeOutcome.Failed("Spotify did not reach the foreground for the search; nothing was played.")
        sleeper(8000)
        // The proven flow uses a fixed settle. Only a short, bounded re-read
        // follows it; never keep polling a screen that did not render a row.
        val results = observeUntil(5) { it.foregroundPackage == spotify && firstResultRow(it, query) != null }
        if (results == null) {
            device.observe()?.let { firstResultRow(it, query, logCandidates = true) }
            log("play_music results_not_readable")
            return RecipeOutcome.Failed(
                "Spotify search for \"$query\" never showed a readable first result, so I did not press play.")
        }
        val row = firstResultRow(results, query, logCandidates = true)!!
        log("play_music first_result text=${row.text} top=${row.bounds?.top}")
        // Result click: exactly once, never blind-retried. Bounds pin the
        // tap to this row; click-text on the query itself is forbidden
        // (proven to match the search field and open suggestions).
        val rowTop = row.bounds!!.top
        if (!tapSelectedNode(row)) {
            log("play_music result_click_failed")
            return RecipeOutcome.Failed(
                "Spotify search for \"$query\" opened, but the first result could not be tapped; nothing was played.")
        }
        log("play_music result_clicked_once")
        sleeper(6000)
        val playlist = device.observe()?.takeIf { observation ->
            observation.foregroundPackage == spotify && playlistPlayButton(observation) != null
        }
        val playNode = playlist?.let(::playlistPlayButton)
        if (playNode == null) {
            log("play_music play_playlist_not_found")
            return RecipeOutcome.DispatchedUnverified(
                "Opened the first Spotify result for \"$query\", but no \"Play playlist\" control appeared, " +
                    "and I did not send a media Play (that could resume the old queue). " +
                    "If it is not playing, say so and I will look again.")
        }
        val playClicked = device.tapTextAt("Play playlist", playNode.bounds!!.top)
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
    private fun firstResultRow(
        observation: RecipeObservation,
        query: String,
        excludeTextPrefixes: List<String> = emptyList(),
        logCandidates: Boolean = false,
    ): RecipeNode? {
        val editor = observation.editor()
        val queryAnchor = if (editor?.bounds == null) observation.nodes
            .filter { it.text?.trim() == query.trim() && it.bounds != null }
            .minByOrNull { it.bounds!!.top } else null
        val anchorKind = if (editor?.bounds != null) "editor" else if (queryAnchor != null) "query" else "none"
        val anchorBottom = editor?.bounds?.bottom ?: queryAnchor?.bounds?.bottom ?: 0
        val screenBottom = observation.nodes.mapNotNull { it.bounds?.bottom }.maxOrNull() ?: 0
        val nowPlaying = { node: RecipeNode ->
            val marker = "${node.text.orEmpty()} ${node.viewId.orEmpty()}".lowercase()
            marker.contains("now playing") || marker.contains("now_playing") ||
                marker.contains("now-playing") || marker.contains("nowplaying") ||
                marker.contains("mini-player") || marker.contains("mini player") || marker.contains("mini_player") ||
                marker.contains("miniplayer") || marker.contains("player_bar") ||
                marker.contains("player-bar") || marker.contains("player bar") || marker.contains("playerbar")
        }
        fun rejectionReason(node: RecipeNode): String? {
            val text = node.text?.trim().orEmpty()
            val bounds = node.bounds ?: return "below_results_region"
            return when {
                "editable" in node.flags || "password" in node.flags -> "editable"
                text.equals(query, true) -> "query"
                text.lowercase() in SPOTIFY_CHROME_TEXTS -> "chrome"
                text.startsWith("Add ", true) || text.startsWith("Remove ", true) ||
                    text.contains("to My Library", true) || text.contains("More options", true) -> "action_row"
                text.lowercase().startsWith("connect to a device") || text.lowercase().startsWith("connect a device") ||
                    (node.viewId.orEmpty().contains("connect", true) && node.viewId.orEmpty().contains("device", true)) -> "player_bar"
                excludeTextPrefixes.any { prefix -> text.startsWith(prefix, true) } -> "excluded_prefix"
                nowPlaying(node) -> "player_bar"
                text.equals("Item added", true) || text.equals("Added", true) || text.startsWith("Item added", true) ||
                    listOf("add_to_", "add-to-", "library_add", "checkmark").any { it in "${text} ${node.viewId.orEmpty()}".lowercase() } ||
                    Regex("(^|[/_.-])check([/_.-]|$)").containsMatchIn(node.viewId.orEmpty().lowercase()) -> "library_control"
                bounds.top.toDouble() >= screenBottom * 0.78 -> "below_results_region"
                bounds.top < anchorBottom -> "above_anchor"
                else -> null
            }
        }
        val ordered = observation.nodes.filter {
            "clickable" in it.flags && !it.text.isNullOrBlank() && it.bounds != null
        }.sortedWith(compareBy({ it.bounds!!.top }, { it.bounds!!.left }))
        val eligible = ordered.filter { rejectionReason(it) == null }
        val chosen = eligible.firstOrNull()
        if (logCandidates) {
            fun sanitize(value: String, limit: Int): String = value
                .replace(Regex("[\\p{Cntrl}\\r\\n]+"), " ").take(limit)
            log("first_result_row anchor=$anchorKind anchor_bottom=$anchorBottom screen_bottom=$screenBottom " +
                "candidate_count=${ordered.size} eligible_count=${eligible.size} " +
                "chosen=${chosen?.text?.let { sanitize(it.trim(), 80) } ?: "none"} " +
                "top=${chosen?.bounds?.top ?: "none"}")
            ordered.take(16).forEachIndexed { rank, node ->
                val reason = rejectionReason(node)
                val verdict = if (node === chosen) "chosen" else if (reason == null) "eligible" else "rejected:$reason"
                log("first_result_candidate rank=${rank + 1} text=${sanitize(node.text.orEmpty().trim(), 80)} " +
                    "top=${node.bounds!!.top} bottom=${node.bounds.bottom} left=${node.bounds.left} " +
                    "view_id=${sanitize(node.viewId.orEmpty(), 80)} verdict=$verdict")
            }
        }
        if (chosen != null) return chosen
        val anchorButton = observation.nodes.asSequence()
            .filter { node ->
                val bounds = node.bounds
                "clickable" in node.flags && node.viewId.orEmpty().endsWith(":id/add_button") &&
                    bounds != null && bounds.top >= anchorBottom &&
                    bounds.top.toDouble() < screenBottom * 0.78 && bounds.left > 0 && !nowPlaying(node)
            }
            .sortedWith(compareBy({ it.bounds!!.top }, { it.bounds!!.left }))
            .firstOrNull()
        val buttonBounds = anchorButton?.bounds
        if (buttonBounds != null) {
            val tapX = buttonBounds.left / 2
            val tapY = (buttonBounds.top + buttonBounds.bottom) / 2
            if (tapX < buttonBounds.left) {
                if (logCandidates)
                    log("first_result_row anchor_button top=${buttonBounds.top} left=${buttonBounds.left} tap_x=$tapX tap_y=$tapY")
                return RecipeNode(
                    text = null,
                    viewId = "synthetic_row_body_tap",
                    className = anchorButton.className,
                    flags = setOf(SYNTHETIC_ROW_BODY_TAP_FLAG),
                    bounds = RecipeBounds(tapX, tapY, tapX, tapY),
                )
            }
        }
        return null
    }

    private suspend fun tapSelectedNode(node: RecipeNode): Boolean {
        val bounds = node.bounds ?: return false
        return if (SYNTHETIC_ROW_BODY_TAP_FLAG in node.flags)
            device.tapPoint(bounds.left, bounds.top)
        else device.tapTextAt(node.text ?: "Play playlist", bounds.top)
    }

    private fun playlistPlayButton(observation: RecipeObservation): RecipeNode? {
        val screenBottom = observation.nodes.mapNotNull { it.bounds?.bottom }.maxOrNull() ?: return null
        return observation.nodes.firstOrNull { node ->
            val marker = "${node.text.orEmpty()} ${node.viewId.orEmpty()}".lowercase()
            val bounds = node.bounds
            "clickable" in node.flags && bounds != null && bounds.top.toDouble() < screenBottom * 0.85 &&
                !marker.contains("now playing") && !marker.contains("now_playing") &&
                !marker.contains("now-playing") && !marker.contains("nowplaying") &&
                !marker.contains("mini-player") && !marker.contains("mini player") && !marker.contains("mini_player") &&
                !marker.contains("miniplayer") &&
                (node.text == "Play playlist" || node.viewId == "Play playlist")
        }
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
        // Exact v16 send_flow.py normalization: launch verified -> back ->
        // back -> relaunch verified, with a 2s settle after each step.
        // Messenger treats back fence rejection/exit as normalized state.
        if (surface == "com.facebook.orca") {
            launchVerifiedWithRetries(surface, surface)?.let { return it }
            sleeper(2000)
            repeat(2) { index ->
                val accepted = device.key(RecipeKey.BACK)
                log("send_message v16 normalize_back index=$index accepted=$accepted")
                sleeper(2000)
            }
            launchVerifiedWithRetries(surface, surface)?.let { return it }
            sleeper(2000)
        } else {
            launchVerified(surface, surface)?.let { return it }
        }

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
