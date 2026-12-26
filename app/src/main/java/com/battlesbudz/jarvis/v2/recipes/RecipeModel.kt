package com.battlesbudz.jarvis.v2.recipes

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Native port of the Phone Recipe Engine registry contract
 * (registry/schema/recipe.schema.json + tools/pre_common.py validate_recipe,
 * proven through MacroDroid scaffolding 2026-12-16/17; MacroDroid never ships).
 *
 * A recipe is data: name, side-effect class, typed inputs, an allowlisted
 * step list and how success is proven. Gemma only picks a recipe and fills
 * its slots; Kotlin validates everything and the deterministic executor
 * runs the state machine. The Battles 2026-12-20 decision 1 shell step is
 * class-C only and requires exact per-action approval before every run.
 */
enum class RecipeClass { A, B, C }
enum class RecipeStatus { DRAFT, PROVEN, BROKEN }
enum class RecipeIdempotency { SAFE_TO_REPEAT, RUN_ONCE }
enum class RecipeOnFailure { RETRY_ONCE, ESCALATE, ASK_BATTLES }
enum class RecipeInputType { STRING, INTEGER, DECIMAL, BOOLEAN }

data class RecipeInput(
    val name: String,
    val type: RecipeInputType,
    val required: Boolean,
    val maxLength: Int? = null,
    val pattern: String? = null,
    val enumValues: List<String>? = null,
    val min: Double? = null,
    val max: Double? = null,
    val default: String? = null,
    val sensitive: Boolean = false,
)

data class RecipeDerivedInput(val name: String, val from: String, val transform: String)

/** One allowlisted step: exactly one key, mirroring the JSON registry shape. */
data class RecipeStep(val type: String, val fields: Map<String, String> = emptyMap())

/** Marker-only screen contract used to normalize a recipe's starting UI state. */
data class RecipeScreenMarker(val kind: String, val value: String, val present: Boolean = true)
data class RecipeStartState(
    val packageName: String,
    val expected: String,
    val screens: Map<String, List<RecipeScreenMarker>>,
)

data class RecipeVerify(val type: String, val value: String)

data class RecipeStateMachine(
    val states: List<String>,
    val initial: String,
    val transitions: List<Transition>,
    val maxRetriesPerTransition: Int,
    val onUnknown: String,
) {
    data class Transition(val from: String, val check: String, val action: String, val to: String)
}

data class Recipe(
    val name: String,
    val version: Int,
    val title: String,
    val recipeClass: RecipeClass,
    val status: RecipeStatus,
    val idempotency: RecipeIdempotency,
    val onFailure: RecipeOnFailure,
    val approvalRequired: Boolean,
    val approvalPerAction: Boolean,
    val inputs: List<RecipeInput>,
    val derivedInputs: List<RecipeDerivedInput> = emptyList(),
    val steps: List<RecipeStep>,
    val verify: List<RecipeVerify>,
    val app: String? = null,
    val provenAgainst: String? = null,
    val notes: String? = null,
    val stateMachine: RecipeStateMachine? = null,
    val source: String = "bundled",
    val macroText: String? = null,
    val startState: RecipeStartState? = null,
) {
    fun input(name: String): RecipeInput? = inputs.firstOrNull { it.name == name }
}

/**
 * Fences carried over from the proven registry. The executor enforces these
 * regardless of what any recipe or model output says: valid package syntax
 * for general foreground operations, with class-C messaging still fenced to
 * approved messaging surfaces and exact per-action approval.
 */
object RecipeFences {
    /** Friendly names remain conveniences; launch and foreground operations accept any syntactically valid Android package.
     *  Class-C messaging remains restricted to SEND_SURFACES and exact per-action approval. */
    /** Friendly app-name shortcuts. Direct package names use validPackageName below. */
    val APP_PACKAGES: Map<String, String> = linkedMapOf(
        "clock" to "com.sec.android.app.clockpackage",
        "camera" to "com.sec.android.app.camera",
        "gallery" to "com.sec.android.gallery3d",
        "settings" to "com.android.settings",
        "calendar" to "com.samsung.android.calendar",
        "calculator" to "com.sec.android.app.popupcalculator",
        "chrome" to "com.android.chrome",
        "photos" to "com.google.android.apps.photos",
        "maps" to "com.google.android.apps.maps",
        "youtube" to "com.google.android.youtube",
        "spotify" to "com.spotify.music",
        "messenger" to "com.facebook.orca",
    )
    val APP_LABELS: Map<String, String> = linkedMapOf(
        "clock" to "Clock", "camera" to "Camera", "gallery" to "Gallery",
        "settings" to "Settings", "calendar" to "Calendar",
        "calculator" to "Calculator", "chrome" to "Chrome", "photos" to "Photos",
        "maps" to "Maps", "youtube" to "YouTube", "spotify" to "Spotify",
        "messenger" to "Messenger",
    )
    /** Send is class C, messaging surfaces only, exact-approval gated. */
    val SEND_SURFACES = setOf(
        "com.whatsapp", "com.facebook.orca", "org.telegram.messenger",
        "org.thoughtcrime.securesms", "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
    )
    val TORCH_STATES = setOf("on", "off", "toggle")
    val VOLUME_DIRECTIONS = setOf("up", "down")
    val MEDIA_COMMANDS = setOf("Play", "Pause", "Play/Pause", "Next", "Previous", "Stop")
    /** Valid integer brightness percentages. */
    fun validBrightnessLevel(value: String): Boolean = value.toIntOrNull()?.let { it in 0..100 } == true
    val INTENT_ACTIONS = setOf(
        "android.intent.action.VIEW",
        "android.media.action.MEDIA_PLAY_FROM_SEARCH",
        "android.media.action.IMAGE_CAPTURE",
        "android.intent.action.MAIN",
        "android.intent.action.SET_TIMER",
        "android.intent.action.SET_ALARM",
        "android.intent.action.SEND", "android.intent.action.INSERT",
        "android.intent.action.SHOW_ALARMS", "android.intent.action.DIAL",
        "android.intent.action.SENDTO", "android.intent.action.CREATE_NOTE",
    )
    const val TEXT_MAX = 500

    /** Android package syntax used for app launches and foreground surfaces. */
    val PACKAGE_NAME = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    fun validPackageName(value: String): Boolean = PACKAGE_NAME.matches(value)
}

/** Pure spill policy shared by the runtime watcher and JVM tests. */
object ImeSpillDecision {
    enum class Result { CLEAR, CONTAINED, RETRY, ESCALATE }

    fun isImeForeground(mainForeground: String?, imePackage: String?): Boolean {
        if (mainForeground.isNullOrBlank()) return false
        if (!imePackage.isNullOrBlank() && mainForeground == imePackage) return true
        val packageLower = mainForeground.lowercase()
        return listOf("inputmethod", "keyboard", "honeyboard", "swiftkey", "gboard", "latinime")
            .any { packageLower.contains(it) }
    }

    fun decide(imeDetected: Boolean, imeGoneAfterDismiss: Boolean, retries: Int, maxRetries: Int = 3): Result = when {
        !imeDetected -> Result.CLEAR
        imeGoneAfterDismiss -> Result.CONTAINED
        retries < maxRetries -> Result.RETRY
        else -> Result.ESCALATE
    }
}

/** Coordinate interaction belongs to the agent visual fallback, never to recipe JSON. */
internal object RecipeCoordinateSteps {
    private val coordinateKeys = setOf("x", "y", "x_percent", "y_percent", "start_x", "start_y", "end_x", "end_y",
        "start_x_percent", "start_y_percent", "end_x_percent", "end_y_percent", "x1", "y1", "x2", "y2")
    fun isCoordinateStep(step: RecipeStep): Boolean {
        val keys = step.fields.keys.map { it.lowercase() }.toSet()
        return step.type in setOf("ui_click_xy_percent", "swipe", "gesture") ||
            (step.type == "ui_click_fab" && keys.any { it in coordinateKeys || "percent" in it || it.startsWith("x_") || it.startsWith("y_") }) ||
            (step.type == "double_tap" && (keys.any { it in coordinateKeys || "percent" in it || it.startsWith("x_") || it.startsWith("y_") } ||
                (step.fields["text"] ?: step.fields["target_text"]).isNullOrBlank())) ||
            (step.type == "scroll" && keys.any { it in coordinateKeys || "percent" in it || it.startsWith("x_") || it.startsWith("y_") })
    }
}

/** Strict recipe validation, mirroring pre_common.validate_recipe. */
object RecipeValidator {
    private val NAME_RE = Regex("^[a-z][a-z0-9-]{1,63}$")
    private val INPUT_NAME_RE = Regex("^[a-z][a-z0-9_]{0,31}$")
    private val PLACEHOLDER_RE = Regex("\\{([a-z][a-z0-9_]*)\\}")
    val STEP_TYPES = setOf(
        "toast", "notification", "intent_view", "media_play_from_search",
        "open_url", "launch_app", "set_timer", "set_alarm", "torch",
        "ui_click", "ui_click_xy_percent", "take_picture", "swipe", "gesture", "type_text", "send_message", "sandbox_command",
        "open_thread", "focus_field", "press_back", "volume_step",
        "media_control", "go_home", "screenshot", "brightness",
        "long_press_text", "clipboard_write", "paste_clipboard",
        "dismiss_overlay", "click_text", "probe_state", "wait_seconds",
        "write_audit", "ui_click_identity", "ui_click_fab", "click_if_present",
        "node_action", "set_wheel", "global_action", "double_tap", "clear_text", "scroll", "repeat_until",
        "app_function_list",
        "press_key", "wait_for", "read_screen", "list_apps", "share_text", "calendar_event",
        "show_alarms", "dial", "compose_email", "create_note", "reminder", "drag_element", "finish_display",
        "read_file", "write_file", "search_files", "share_file", "settings_list", "settings_set",
        "profile_edit", "run_bundled_script", "spawn_agent", "web_capture", "web_evaluate_js", "web_site_mode", "web_script", "web_site_command",
        "ask_user", "handle_obstacle", "end_not_done", "list_users", "list_packages", "restart_app",
        "find_text", "list_elements", "extract_text", "dialog_state", "diagnose_screen", "get_location", "shell_command",
    )
    val VERIFY_TYPES = setOf("response_equals", "tree_contains", "foreground_package", "manual")
    val DERIVED_TRANSFORMS = setOf("url_encode", "app_package", "app_label")

    fun validate(recipe: Recipe): List<String> {
        val errors = mutableListOf<String>()
        if (!NAME_RE.matches(recipe.name)) errors += "name must be a lowercase slug (a-z, 0-9, hyphen)"
        if (recipe.version < 1) errors += "version must be an integer >= 1"
        if (recipe.title.isBlank()) errors += "title must be a non-empty string"
        if (recipe.recipeClass == RecipeClass.C && !(recipe.approvalRequired && recipe.approvalPerAction))
            errors += "class C recipes must require your approval for each action"
        if (recipe.recipeClass != RecipeClass.C && recipe.approvalRequired)
            errors += "class ${recipe.recipeClass} recipes must not require per-action approval"
        val inputNames = recipe.inputs.map { it.name }
        if (inputNames.distinct().size != inputNames.size) errors += "input names must be unique"
        for (input in recipe.inputs) {
            if (!INPUT_NAME_RE.matches(input.name))
                errors += "input name '${input.name}' must be lowercase snake_case"
            if (input.type == RecipeInputType.STRING) {
                val ml = input.maxLength
                if (ml == null || ml !in 1..500)
                    errors += "input ${input.name}: string inputs need max_length 1-500"
                input.pattern?.let { pattern ->
                    runCatching { Regex(pattern) }.onFailure {
                        errors += "input ${input.name}: pattern is not a valid regex"
                    }
                }
                input.enumValues?.let { values ->
                    if (values.isEmpty() || values.any { it.isEmpty() })
                        errors += "input ${input.name}: enum must be a non-empty list of strings"
                }
            }
            if (input.min != null && input.max != null && input.min > input.max)
                errors += "input ${input.name}: min must not exceed max"
            input.default?.let { default ->
                checkValue(input, default).forEach { errors += "input ${input.name}: bad default: $it" }
            }
        }
        for (derived in recipe.derivedInputs) {
            if (derived.name in inputNames)
                errors += "derived input ${derived.name} collides with a declared input"
            val source = recipe.input(derived.from)
            if (source == null) {
                errors += "derived input ${derived.name}: 'from' must name a declared input"
                continue
            }
            if (derived.transform !in DERIVED_TRANSFORMS) {
                errors += "derived input ${derived.name}: transform must be one of $DERIVED_TRANSFORMS"
                continue
            }
            if (derived.transform == "app_package" || derived.transform == "app_label") {
                val enum = source.enumValues.orEmpty()
                val bad = enum.filter { it !in RecipeFences.APP_PACKAGES.keys && !RecipeFences.validPackageName(it) }
                if (bad.isNotEmpty()) errors += "derived input ${derived.name}: source contains invalid app names/packages (bad: $bad)"
            }
        }
        if (recipe.idempotency == RecipeIdempotency.RUN_ONCE && recipe.input("dedupe_key") == null)
            errors += "run_once recipes must declare a dedupe_key input"
        if (recipe.steps.isEmpty()) errors += "steps must be a non-empty list"
        recipe.startState?.let { start ->
            if (!RecipeFences.validPackageName(start.packageName)) errors += "start_state package must be a valid package name"
            if (start.expected !in setOf("list", "editor", "menu", "dialog")) errors += "start_state expected must be list, editor, menu, or dialog"
            if (start.expected !in start.screens || start.screens[start.expected].orEmpty().isEmpty())
                errors += "start_state must define at least one marker for its expected screen"
            start.screens.forEach { (screen, markers) ->
                if (screen !in setOf("list", "editor", "menu", "dialog")) errors += "start_state screen '$screen' is not supported"
                if (markers.isEmpty()) errors += "start_state screen '$screen' needs markers"
                if (markers.none { it.present }) errors += "start_state screen '$screen' needs at least one present marker"
                markers.forEach { marker ->
                    if (marker.kind !in setOf("text", "content_description", "resource_id")) errors += "start_state marker kind must be text, content_description, or resource_id"
                    if (marker.value.isBlank() || marker.value.length > 200) errors += "start_state marker value must be non-blank and at most 200 characters"
                }
            }
        }
        val declared = inputNames.toSet() + recipe.derivedInputs.map { it.name }
        var answerAvailable = false
        recipe.steps.forEachIndexed { index, step ->
            if (step.type !in STEP_TYPES)
                errors += "step $index: step type '${step.type}' is not allowed (allowlist: $STEP_TYPES)"
            if (step.type == "intent_view" && step.fields["uri"].isNullOrBlank())
                errors += "step $index: intent_view needs a uri string"
            if (step.type == "media_play_from_search" &&
                (step.fields["package"].isNullOrBlank() || step.fields["query"].isNullOrBlank()))
                errors += "step $index: media_play_from_search needs package and query strings"
            if (step.type == "app_function_list" && step.fields["package"].isNullOrBlank())
                errors += "step $index: app_function_list needs a package string or input"
            if (RecipeCoordinateSteps.isCoordinateStep(step))
                errors += "step $index: coordinate-based UI actions are not supported"
            if (step.type == "ui_click_fab" && (step.fields.keys != setOf("surface") ||
                    step.fields["surface"].isNullOrBlank() ||
                    (!RecipeFences.validPackageName(step.fields["surface"].orEmpty()) && !Regex("\\{[a-z][a-z0-9_]*}").matches(step.fields["surface"].orEmpty()))))
                errors += "step $index: ui_click_fab needs only a valid surface package; percent fallback is not supported"
            if (step.type == "ui_click_identity" && (step.fields.keys != setOf("surface", "content_description") ||
                    step.fields["content_description"].isNullOrBlank() ||
                    (!RecipeFences.validPackageName(step.fields["surface"].orEmpty()) && !Regex("\\{[a-z][a-z0-9_]*}").matches(step.fields["surface"].orEmpty()))))
                errors += "step $index: ui_click_identity needs a valid surface and content_description"
            if (step.type == "send_message" && recipe.recipeClass != RecipeClass.C)
                errors += "step $index: send_message is class C only"
            if (step.type == "drag_element") {
                val fields = step.fields
                val targetCount = listOf("text", "content_description").count { !fields[it].isNullOrBlank() }
                val surface = fields["surface"]
                if (fields.keys.any { it !in setOf("surface", "text", "content_description", "direction") } ||
                    surface.isNullOrBlank() || !RecipeFences.validPackageName(surface) || targetCount != 1 ||
                    fields["direction"] !in setOf("up", "down"))
                    errors += "step $index: drag_element needs a valid surface, exactly one text or content_description, and direction up/down"
            }
            if (step.type == "shell_command") {
                if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction)
                    errors += "step $index: shell_command requires class C and required per-action approval"
                val command = step.fields["command"] ?: step.fields["value"]
                if (command.isNullOrBlank()) errors += "step $index: shell_command needs a non-blank command"
                else if (!PLACEHOLDER_RE.containsMatchIn(command) && com.battlesbudz.jarvis.v2.privilege.ShellCommandPolicy.invalidReason(command, com.battlesbudz.jarvis.v2.privilege.ShellCommandPolicy.DEFAULT_TIMEOUT_MS) != null)
                    errors += "step $index: shell_command command is outside policy bounds"
                val timeout = step.fields["timeout_ms"]
                if (timeout != null && !timeout.matches(PLACEHOLDER_RE) && timeout.toIntOrNull()?.let { it in com.battlesbudz.jarvis.v2.privilege.ShellCommandPolicy.MIN_TIMEOUT_MS..com.battlesbudz.jarvis.v2.privilege.ShellCommandPolicy.MAX_TIMEOUT_MS } != true)
                    errors += "step $index: shell_command timeout_ms is outside policy bounds"
            }
            if (step.type == "sandbox_command") {
                if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction)
                    errors += "step $index: sandbox_command requires class C and required per-action approval"
                val command = step.fields["command"]
                if (command.isNullOrBlank() || command.length > 8000 || command.any { it == '\u0000' || (it.isISOControl() && it !in "\n\t") })
                    errors += "step $index: sandbox_command needs a command of 1-8000 characters without control characters"
                step.fields["timeout_ms"]?.let { timeout ->
                    val slotName = timeout.takeIf { it.matches(Regex("\\{[a-z][a-z0-9_]*}")) }
                        ?.let { it.substring(1, it.length - 1) }
                    val slot = slotName?.let { name -> recipe.input(name)?.type?.let {
                        it == RecipeInputType.INTEGER || it == RecipeInputType.STRING
                    } == true } ?: true
                    if (!slot || (slotName == null && timeout.toIntOrNull()?.let { it in 1000..600000 } != true))
                        errors += "step $index: sandbox_command timeout_ms must be an integer from 1000 to 600000"
                }
                if (step.fields.keys.any { it !in setOf("command", "timeout_ms") })
                    errors += "step $index: sandbox_command has unknown fields"
            }
            if (step.type == "node_action" && step.fields["action"] !in setOf("click","long_click","scroll_forward","scroll_backward","scroll_up","scroll_down","scroll_left","scroll_right","set_text","copy","cut","paste","select","clear_selection","expand","collapse","dismiss","focus","clear_focus","accessibility_focus","clear_accessibility_focus","next_at_movement_granularity","previous_at_movement_granularity","next_html_element","previous_html_element","set_selection","show_on_screen","ime_enter","set_progress","move_window","page_up","page_down","page_left","page_right","context_click","press_and_hold"))
                errors += "step $index: node_action has an unknown action"
            if (step.type == "node_action" && step.fields["surface"].isNullOrBlank())
                errors += "step $index: node_action needs a surface package"
            if (step.type == "node_action" && (step.fields["text"] ?: step.fields["target_text"] ?: step.fields["view_id"]).isNullOrBlank())
                errors += "step $index: node_action needs an exact text or resource ID target"
            if (step.type == "global_action" && step.fields["action"] !in setOf("back","home","recents","notifications","quick_settings","power_dialog","toggle_split_screen","lock_screen","take_screenshot","keycode_headset_hook","accessibility_button","accessibility_button_chooser","accessibility_shortcut","dismiss_notification_shade","dpad_up","dpad_down","dpad_left","dpad_right","dpad_center"))
                errors += "step $index: global_action has an unknown action"
            if (step.type == "scroll" && step.fields["direction"] !in setOf("up", "down", "left", "right"))
                errors += "step $index: scroll direction must be up/down/left/right"
            if (step.type == "press_key" && step.fields["key"] !in setOf("enter","backspace","delete","tab","escape","space","dpad_up","dpad_down","dpad_left","dpad_right","dpad_center","volume_up","volume_down","mute","media_play_pause","media_next","media_previous","ctrl_a","ctrl_c","ctrl_v","ctrl_x","ctrl_z"))
                errors += "step $index: press_key has an unsupported key"
            if (step.type == "finish_display") step.fields["keep_open"].orEmpty().split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { packageName ->
                if (!RecipeFences.validPackageName(packageName)) errors += "step $index: finish_display keep_open has invalid package syntax"
            }
            if (step.type == "share_text" && step.fields["package"] in RecipeFences.SEND_SURFACES &&
                (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction))
                errors += "step $index: sharing to a messaging surface requires class C per-action approval"
            if (step.type == "repeat_until") {
                val requiredFields = setOf("action", "surface", "max_attempts")
                val verificationFields = setOf("verify_text", "verify_identity")
                if (!step.fields.keys.containsAll(requiredFields) ||
                    step.fields.keys.any { it !in requiredFields && it !in verificationFields } ||
                    step.fields.keys.intersect(verificationFields).size != 1)
                    errors += "step $index: repeat_until needs exactly action, one verify_text or verify_identity, surface, and max_attempts"
                val verifyCount = listOf("verify_text", "verify_identity").count { !step.fields[it].isNullOrBlank() }
                if (verifyCount != 1) errors += "step $index: repeat_until needs exactly one non-blank verify_text or verify_identity"
                val surface = step.fields["surface"]
                if (surface.isNullOrBlank() || !RecipeFences.validPackageName(surface))
                    errors += "step $index: repeat_until surface must be a valid package name"
                val attempts = step.fields["max_attempts"]?.toIntOrNull()
                if (attempts == null || attempts !in 1..20)
                    errors += "step $index: repeat_until max_attempts must be an integer from 1 to 20"
                val nested = parseRepeatAction(step.fields["action"])
                if (nested == null) errors += "step $index: repeat_until action must be one single step object"
                else if (nested.type == "repeat_until")
                    errors += "step $index: repeat_until action cannot recurse"
                else if (nested.type !in REPEAT_ACTION_TYPES)
                    errors += "step $index: repeat_until action '${nested.type}' is not allowed"
                else {
                    val nestedAllowed = when (nested.type) {
                        "press_back" -> nested.fields.keys.all { it == "surface" }
                        "click_text" -> nested.fields.keys.all { it in setOf("surface", "text") } && !nested.fields["text"].isNullOrBlank()
                        "ui_click_identity" -> nested.fields.keys == setOf("surface", "content_description") &&
                            !nested.fields["content_description"].isNullOrBlank()
                        "click_if_present" -> nested.fields.keys.all { it in setOf("surface", "text", "content_description") } &&
                            (nested.fields["text"].isNullOrBlank() xor nested.fields["content_description"].isNullOrBlank())
                        "wait_seconds" -> nested.fields.keys.size == 1 && (nested.fields["value"] ?: nested.fields["seconds"])
                            ?.toDoubleOrNull()?.let { it in 0.0..30.0 } == true
                        else -> false
                    }
                    if (!nestedAllowed) errors += "step $index: repeat_until action fields are invalid"
                    if (nested.fields.values.flatMap { PLACEHOLDER_RE.findAll(it).map { match -> match.groupValues[1] }.toList() }
                            .any { it !in declared && !(it == "answer" && answerAvailable) })
                        errors += "step $index: repeat_until action has an undeclared placeholder"
                    nested.fields["surface"]?.let { nestedSurface ->
                        if (!nestedSurface.startsWith("{") && nestedSurface != surface)
                            errors += "step $index: repeat_until action surface must match repeat_until surface"
                    }
                }
            }
            val siteModeAction = step.fields["action"].orEmpty()
            val siteModeMayWrite = step.type == "web_site_mode" &&
                (siteModeAction == "set" || Regex("^\\{[a-z][a-z0-9_]*}$").matches(siteModeAction))
            val webScriptMayWrite = step.type == "web_script" && (siteModeAction in setOf("save", "run", "delete") || Regex("^\\{[a-z][a-z0-9_]*}$").matches(siteModeAction))
            val siteCommandMayWrite = step.type == "web_site_command" && (siteModeAction in setOf("add", "remove", "run") || Regex("^\\{[a-z][a-z0-9_]*}$").matches(siteModeAction))
            if ((step.type in setOf("write_file", "share_file", "settings_set", "profile_edit", "spawn_agent", "web_evaluate_js") || siteModeMayWrite || webScriptMayWrite || siteCommandMayWrite) &&
                (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction))
                errors += "step $index: ${step.type} requires class C per-action approval"
            if (step.type == "web_capture") WebVerbs.validateCapture(step.fields).forEach { errors += "step $index: $it" }
            if (step.type == "set_wheel") SetWheelVerb.validate(step.fields, requireTarget = false).forEach { errors += "step $index: $it" }
            if (step.type == "web_evaluate_js") WebVerbs.validateEvaluate(step.fields).forEach { errors += "step $index: $it" }
            if (step.type == "web_site_mode") WebVerbs.validateSiteMode(step.fields).forEach { errors += "step $index: $it" }
            if (step.type == "web_script") WebScripts.validateScript(step.fields).forEach { errors += "step $index: $it" }
            if (step.type == "web_site_command") WebScripts.validateSiteCommand(step.fields).forEach { errors += "step $index: $it" }
            if (step.type == "profile_edit") {
                val field = step.fields["field"]
                val value = step.fields["value"]
                if (field.isNullOrBlank() || value == null) errors += "step $index: profile_edit needs field and value"
                else ProfileStore.validate(field, value).forEach { errors += "step $index: profile_edit $it" }
            }
            if (step.type == "spawn_agent")
                SpawnAgentVerb.validate(step.fields).forEach { errors += "step $index: spawn_agent $it" }
            if (step.type == "run_bundled_script") {
                val script = step.fields["script"]
                val input = step.fields["input"]
                if (script.isNullOrBlank()) errors += "step $index: run_bundled_script needs script"
                else BundledScripts.validate(script, input).forEach { errors += "step $index: run_bundled_script $it" }
            }
            val path = step.fields["path"]
            val literalPath = path?.takeUnless { Regex("\\{[a-z][a-z0-9_]*}").matches(it) }
            if (step.type in setOf("read_file", "write_file", "share_file")) {
                if (path.isNullOrBlank()) errors += "step $index: ${step.type} needs a non-blank path"
                if (literalPath != null && (WorkspaceFiles.isSecretName(literalPath) || literalPath.startsWith("/") || literalPath.startsWith("~") || Regex("^[A-Za-z]:").containsMatchIn(literalPath) || literalPath.split('/').any { it == ".." }))
                    errors += "step $index: ${step.type} path is not allowed"
            }
            if (step.type == "write_file" && (step.fields["text"] == null || step.fields["text"]!!.length > WorkspaceFiles.MAX_WRITE_CHARS))
                errors += "step $index: write_file needs text up to ${WorkspaceFiles.MAX_WRITE_CHARS} characters"
            if (step.type == "search_files") {
                val query = step.fields["query"]
                if (query.isNullOrBlank() || query.length > 200) errors += "step $index: search_files needs a non-blank query up to 200 characters"
                val subPath = step.fields["path"]?.takeUnless { Regex("\\{[a-z][a-z0-9_]*}").matches(it) }
                if (subPath != null && (WorkspaceFiles.isSecretName(subPath) || subPath.startsWith("/") || subPath.startsWith("~") || Regex("^[A-Za-z]:").containsMatchIn(subPath) || subPath.split('/').any { it == ".." }))
                    errors += "step $index: search_files path is not allowed"
            }
            if (step.type == "settings_set") {
                val setting = step.fields["setting"]
                if (setting.isNullOrBlank() || (!setting.startsWith("{") && setting !in FaradaySettings.NAMES)) errors += "step $index: settings_set setting is not allowlisted"
                if (step.fields["value"] == null) errors += "step $index: settings_set needs a value"
            }
            when (step.type) {
                "ask_user" -> ControlVerbs.validateAskUser(step.fields["question"], step.fields["options"])
                    .forEach { errors += "step $index: $it" }
                "handle_obstacle" -> ControlVerbs.validateHandleObstacle(step.fields["obstacle"], step.fields["strategy"])
                    .forEach { errors += "step $index: $it" }
                "end_not_done" -> ControlVerbs.validateEndNotDone(step.fields["reason"])
                    .forEach { errors += "step $index: $it" }
            }
            placeholders(step.fields.values).forEach { placeholder ->
                if (placeholder !in declared && !(placeholder == "answer" && answerAvailable))
                    errors += "step $index: placeholder {$placeholder} is not a declared input"
            }
            if (step.type == "ask_user" ||
                (step.type == "handle_obstacle" && step.fields["strategy"] == "ask_user"))
                answerAvailable = true
        }
        if (recipe.steps.any { it.type == "sandbox_command" } && recipe.steps.any { it.type == "send_message" })
            errors += "sandbox_command and send_message cannot be mixed in one recipe"
        if (recipe.verify.isEmpty() && recipe.startState == null) errors += "verify must be a non-empty list unless start_state supplies the verification contract"
        recipe.verify.forEachIndexed { index, check ->
            if (check.type !in VERIFY_TYPES) errors += "verify $index: type '${check.type}' is not allowed"
            placeholders(listOf(check.value)).forEach { placeholder ->
                if (placeholder !in declared && !(placeholder == "answer" && answerAvailable))
                    errors += "verify $index: placeholder {$placeholder} is not a declared input"
            }
        }
        recipe.stateMachine?.let { machine ->
            if (machine.states.isEmpty() || machine.states.any { it.isBlank() })
                errors += "state_machine.states must be non-empty strings"
            if (machine.initial !in machine.states)
                errors += "state_machine.initial must be a declared state"
            if (machine.maxRetriesPerTransition !in 0..2)
                errors += "state_machine.max_retries_per_transition must be 0-2"
            if (machine.onUnknown != "abort_escalate")
                errors += "state_machine.on_unknown must be abort_escalate"
            if (machine.transitions.isEmpty())
                errors += "state_machine.transitions must be non-empty"
            machine.transitions.forEachIndexed { index, transition ->
                if (transition.from !in machine.states || transition.to !in machine.states)
                    errors += "state_machine transition $index references undeclared state"
            }
        }
        if (recipe.status == RecipeStatus.PROVEN && recipe.provenAgainst.isNullOrBlank())
            errors += "proven_against must include a brief description"
        return errors
    }

    private val REPEAT_ACTION_TYPES = setOf("press_back", "click_text", "ui_click_identity", "click_if_present", "wait_seconds")

    /** Decode the one-key object carried by repeat_until.action. */
    internal fun parseRepeatAction(raw: String?): RecipeStep? {
        return try {
            val obj = raw?.let(::JSONObject) ?: return null
            val keys = obj.keys().asSequence().toList()
            if (keys.size != 1) return null
            val type = keys.single()
            val value = obj.opt(type) as? JSONObject ?: return null
            val fields = linkedMapOf<String, String>()
            val iterator = value.keys()
            while (iterator.hasNext()) {
                val key = iterator.next()
                val item = value.opt(key)
                if (item !is String && item !is Number && item !is Boolean) return null
                fields[key] = item.toString()
            }
            RecipeStep(type, fields)
        } catch (_: Throwable) { null }
    }

    private fun placeholders(values: Collection<String>): Set<String> =
        values.flatMap { PLACEHOLDER_RE.findAll(it).map { match -> match.groupValues[1] } }.toSet()

    /** One slot value against its declared spec; empty means acceptable. */
    fun checkValue(input: RecipeInput, value: String): List<String> {
        val errors = mutableListOf<String>()
        when (input.type) {
            RecipeInputType.STRING -> {
                if (value.length > (input.maxLength ?: 500))
                    errors += "longer than max_length ${input.maxLength}"
                if (value.any { it.code < 32 || it.code == 127 })
                    errors += "contains control characters"
                input.pattern?.let { pattern ->
                    val matches = runCatching { Regex(pattern).matches(value) }.getOrElse {
                        errors += "has an invalid required pattern"
                        true // The validator already reports the malformed pattern; do not leak its exception.
                    }
                    if (!matches) errors += "does not match the required pattern"
                }
                input.enumValues?.let { if (value !in it) errors += "must be one of $it" }
            }
            RecipeInputType.INTEGER -> {
                val parsed = value.toLongOrNull()
                if (parsed == null) errors += "must be an integer" else {
                    input.min?.let { if (parsed < it) errors += "below min $it" }
                    input.max?.let { if (parsed > it) errors += "above max $it" }
                }
            }
            RecipeInputType.DECIMAL -> {
                val parsed = value.toDoubleOrNull()
                if (parsed == null || !parsed.isFinite()) errors += "must be a number" else {
                    input.min?.let { if (parsed < it) errors += "below min $it" }
                    input.max?.let { if (parsed > it) errors += "above max $it" }
                }
            }
            RecipeInputType.BOOLEAN ->
                if (value != "true" && value != "false") errors += "must be true or false"
        }
        return errors
    }
}

/** Exact YouTube skip control labels accepted during an operated keep-alive hold. */
object YouTubeAdSkipMatcher {
    val LABELS: Set<String> = setOf("Skip", "Skip ad", "Skip Ads")
    fun matches(label: String?): Boolean = label != null && label in LABELS
}

sealed interface RecipeInputValidation {
    /** Canonical slot values with defaults applied, plus computed derived inputs. */
    data class Valid(val values: Map<String, String>, val derived: Map<String, String>) : RecipeInputValidation
    data class Rejected(val reason: String) : RecipeInputValidation
}

/**
 * Slot validation before anything runs: unknown slots, missing required
 * slots, over-length strings, control characters and out-of-enum values are
 * all rejected. The model fills slots; it never widens them.
 */
object RecipeInputs {
    fun validate(recipe: Recipe, slots: Map<String, String>): RecipeInputValidation {
        val unknown = slots.keys - recipe.inputs.map { it.name }.toSet()
        if (unknown.isNotEmpty())
            return RecipeInputValidation.Rejected(
                "Recipe ${recipe.name} has no slot(s) ${unknown.sorted()}; declared slots are " +
                    recipe.inputs.joinToString { it.name } + ".")
        val values = linkedMapOf<String, String>()
        for (input in recipe.inputs) {
            val raw = slots[input.name]
            if (raw == null) {
                when {
                    input.default != null -> values[input.name] = input.default
                    input.required -> return RecipeInputValidation.Rejected(
                        "Recipe ${recipe.name} needs slot '${input.name}'.")
                    else -> Unit
                }
                continue
            }
            val errors = RecipeValidator.checkValue(input, raw)
            if (errors.isNotEmpty())
                return RecipeInputValidation.Rejected(
                    "Recipe ${recipe.name} slot '${input.name}': ${errors.joinToString("; ")}.")
            values[input.name] = raw
        }
        val derived = linkedMapOf<String, String>()
        for (spec in recipe.derivedInputs) {
            val source = values[spec.from] ?: continue
            derived[spec.name] = when (spec.transform) {
                "url_encode" -> URLEncoder.encode(source, "UTF-8")
                "app_package" -> RecipeFences.APP_PACKAGES[source.lowercase()]
                    ?: source.takeIf(RecipeFences::validPackageName)
                    ?: return RecipeInputValidation.Rejected("App/package '$source' has invalid package syntax.")
                "app_label" -> RecipeFences.APP_LABELS[source.lowercase()] ?: source
                else -> return RecipeInputValidation.Rejected("Unknown derived transform ${spec.transform}.")
            }
        }
        return RecipeInputValidation.Valid(values, derived)
    }

    /** Audit-safe rendering: sensitive and personal values expose length only. */
    fun redacted(recipe: Recipe, values: Map<String, String>): String =
        values.entries.joinToString(",") { (name, value) ->
            val personal = name.lowercase() in PERSONAL_NAMES
            if (recipe.input(name)?.sensitive == true || personal) "$name=len${value.length}" else "$name=$value"
        }

    private val PERSONAL_NAMES = setOf("recipient", "text", "query", "message", "body", "title", "subject", "search_query", "transcript")
}

/**
 * JSON import of a registry recipe file. Unknown fields are ignored for
 * forward compatibility; wrong interpreted types and missing required
 * fields are rejected, then the bundled registry validator runs.
 */
object RecipeJson {
    private val REQUIRED = setOf(
        "name", "version", "title", "class", "status", "idempotency",
        "inputs", "steps", "verify", "on_failure", "approval",
    )
    private val OPTIONAL = setOf("app", "proven_against", "derived_inputs", "notes", "exec", "state_machine", "start_state")

    sealed interface Result {
        data class Parsed(val recipe: Recipe) : Result
        data class Rejected(val errors: List<String>) : Result
    }

    fun parse(json: String): Result = try {
        parseChecked(json)
    } catch (failure: Throwable) {
        Result.Rejected(listOf("recipe JSON is malformed: ${failure.javaClass.simpleName}"))
    }

    private fun parseChecked(json: String): Result {
        val root = JSONObject(json)
        val errors = mutableListOf<String>()
        val keys = root.keys().asSequence().toSet()
        (REQUIRED - keys).sorted().forEach { errors += "missing required field: $it" }
        for (field in listOf("app", "proven_against", "notes"))
            if (root.has(field) && root.opt(field) !is String) errors += "$field must be a string"
        for (field in listOf("derived_inputs", "state_machine", "start_state"))
            if (root.has(field) && root.opt(field) !is JSONObject) errors += "$field must be an object"
        // Registry files evolve independently. Unknown fields are ignored;
        // required fields and every field we interpret remain type checked.
        if (errors.isNotEmpty()) return Result.Rejected(errors)

        fun string(field: String): String? =
            (root.opt(field) as? String).also { if (it == null) errors += "$field must be a string" }
        val name = string("name").orEmpty()
        val rawVersion = root.opt("version") as? Number
        val version = rawVersion?.toInt()?.takeIf { rawVersion.toDouble() == it.toDouble() }
            .also { if (it == null) errors += "version must be an integer >= 1" } ?: 0
        val recipeClass = when (string("class")) {
            "A" -> RecipeClass.A; "B" -> RecipeClass.B; "C" -> RecipeClass.C
            else -> { errors += "class must be one of A, B, C"; RecipeClass.A }
        }
        val status = when (string("status")) {
            "draft" -> RecipeStatus.DRAFT; "proven" -> RecipeStatus.PROVEN; "broken" -> RecipeStatus.BROKEN
            else -> { errors += "status must be one of draft, proven, broken"; RecipeStatus.DRAFT }
        }
        val idempotency = when (string("idempotency")) {
            "safe_to_repeat" -> RecipeIdempotency.SAFE_TO_REPEAT
            "run_once" -> RecipeIdempotency.RUN_ONCE
            else -> { errors += "idempotency must be one of safe_to_repeat, run_once"; RecipeIdempotency.SAFE_TO_REPEAT }
        }
        val onFailure = when (string("on_failure")) {
            "retry_once" -> RecipeOnFailure.RETRY_ONCE
            "escalate" -> RecipeOnFailure.ESCALATE
            "ask_battles" -> RecipeOnFailure.ASK_BATTLES
            else -> { errors += "on_failure must be one of retry_once, escalate, ask_battles"; RecipeOnFailure.ESCALATE }
        }
        val approval = root.optJSONObject("approval")
        if (approval == null || approval.opt("required") !is Boolean || approval.opt("per_action") !is Boolean)
            errors += "approval must contain boolean required and per_action fields"

        val inputs = mutableListOf<RecipeInput>()
        val inputsJson = root.optJSONObject("inputs")
        if (inputsJson == null) errors += "inputs must be an object" else {
            inputsJson.keys().asSequence().sorted().forEach { inputName ->
                val spec = inputsJson.optJSONObject(inputName)
                if (spec == null) { errors += "input $inputName: spec must be an object"; return@forEach }
                val typeRaw = spec.opt("type") as? String
                if (typeRaw == null) errors += "input $inputName: type must be a string"
                val type = when (typeRaw) {
                    "string" -> RecipeInputType.STRING
                    "integer" -> RecipeInputType.INTEGER
                    "decimal" -> RecipeInputType.DECIMAL
                    "boolean" -> RecipeInputType.BOOLEAN
                    else -> { errors += "input $inputName: type must be one of string, integer, decimal, boolean"
                        RecipeInputType.STRING }
                }
                val required = spec.opt("required") as? Boolean
                if (required == null) errors += "input $inputName: required must be true or false"
                if (spec.has("max_length") && spec.opt("max_length") !is Number) errors += "input $inputName: max_length must be a number"
                if (spec.has("pattern") && spec.opt("pattern") !is String) errors += "input $inputName: pattern must be a string"
                if (spec.has("enum") && spec.opt("enum") !is JSONArray) errors += "input $inputName: enum must be a list"
                spec.optJSONArray("enum")?.let { array ->
                    for (enumIndex in 0 until array.length())
                        if (array.opt(enumIndex) !is String) errors += "input $inputName: enum $enumIndex must be a string"
                }
                for (bound in listOf("min", "max"))
                    if (spec.has(bound) && spec.opt(bound) !is Number) errors += "input $inputName: $bound must be a number"
                if (spec.has("default") && spec.opt("default") !== JSONObject.NULL && spec.opt("default") !is String && spec.opt("default") !is Number && spec.opt("default") !is Boolean)
                    errors += "input $inputName: default must be a scalar"
                if (spec.has("sensitive") && spec.opt("sensitive") !is Boolean) errors += "input $inputName: sensitive must be true or false"
                inputs += RecipeInput(
                    name = inputName,
                    type = type,
                    required = required ?: true,
                    // String slots have a safe bounded default when a registry
                    // omits max_length. An explicit value is still validated
                    // against the normal 1..500 limit below.
                    maxLength = (spec.opt("max_length") as? Number)?.toInt()
                        ?: if (type == RecipeInputType.STRING) 500 else null,
                    pattern = spec.opt("pattern") as? String,
                    enumValues = spec.optJSONArray("enum")?.let { array ->
                        (0 until array.length()).map { array.optString(it) }
                    },
                    min = (spec.opt("min") as? Number)?.toDouble(),
                    max = (spec.opt("max") as? Number)?.toDouble(),
                    default = spec.opt("default")?.takeUnless { it === JSONObject.NULL }?.toString(),
                    sensitive = spec.optBoolean("sensitive", false),
                )
            }
        }
        val derived = mutableListOf<RecipeDerivedInput>()
        root.optJSONObject("derived_inputs")?.let { derivedJson ->
            derivedJson.keys().asSequence().sorted().forEach { derivedName ->
                val spec = derivedJson.optJSONObject(derivedName)
                if (spec == null) { errors += "derived input $derivedName must be an object"; return@forEach }
                if (spec.has("from") && spec.opt("from") !is String) errors += "derived input $derivedName from must be a string"
                if (spec.has("transform") && spec.opt("transform") !is String) errors += "derived input $derivedName transform must be a string"
                derived += RecipeDerivedInput(
                    derivedName, spec.optString("from"), spec.optString("transform"),
                )
            }
        }
        fun singleKeyObjects(field: String): List<Pair<String, Any?>> {
            val array = root.optJSONArray(field)
            if (array == null) { errors += "$field must be a non-empty list"; return emptyList() }
            return (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index)
                val itemKeys = item?.keys()?.asSequence()?.toList().orEmpty()
                val labelWithAlarmOrTimer = field == "steps" && item != null &&
                    itemKeys.size == 2 && ("set_timer" in itemKeys || "set_alarm" in itemKeys) && "label" in itemKeys
                if (labelWithAlarmOrTimer) {
                    val stepType = if ("set_timer" in itemKeys) "set_timer" else "set_alarm"
                    stepType to JSONObject().put("value", item!!.opt(stepType)).put("label", item!!.opt("label"))
                } else if (item == null || itemKeys.size != 1) {
                    errors += "$field $index: each entry must have exactly one key"; null
                } else itemKeys.single() to item.opt(itemKeys.single())
            }
        }
        val steps = singleKeyObjects("steps").mapIndexed { index, (type, value) ->
            val fields = when (value) {
                is JSONObject -> value.keys().asSequence().mapNotNull { key ->
                    val fieldValue = value.opt(key)
                    when (fieldValue) {
                        is String, is Number, is Boolean -> key to fieldValue.toString()
                        is JSONArray -> if (type == "ui_click" && key == "exclude_text_prefixes") {
                            val prefixes = (0 until fieldValue.length()).map { fieldValue.opt(it) }
                            if (prefixes.all { it is String }) key to prefixes.joinToString(",")
                            else {
                                errors += "steps $index: field $key must contain only strings"
                                null
                            }
                        } else {
                            errors += "steps $index: field $key must be a string, number, or boolean"
                            null
                        }
                        is JSONObject -> if (type == "repeat_until" && key == "action" || (type == "intent_view" && key == "extras") ||
                            (type == "ui_click_identity" && key == "xy_point")) {
                            key to fieldValue.toString()
                        } else {
                            errors += "steps $index: field $key must be a string, number, or boolean"
                            null
                        }
                        else -> { errors += "steps $index: field $key must be a string, number, or boolean"; null }
                    }
                }.toMap()
                is JSONArray -> { errors += "steps $index: value must be an object or scalar"; emptyMap() }
                null, JSONObject.NULL -> { errors += "steps $index: value must not be null"; emptyMap() }
                else -> mapOf("value" to value.toString())
            }
            RecipeStep(type, fields)
        }
        val verify = singleKeyObjects("verify").mapIndexed { index, (type, value) ->
            if (value == null || value === JSONObject.NULL || value is JSONObject || value is JSONArray)
                errors += "verify $index: value must be a scalar"
            RecipeVerify(type, value?.takeUnless { it === JSONObject.NULL }?.toString().orEmpty())
        }
        val stateMachine = root.optJSONObject("state_machine")?.let { machine ->
            val states = machine.optJSONArray("states")?.let { array ->
                (0 until array.length()).map { array.optString(it) }
            }.orEmpty()
            val transitions = machine.optJSONArray("transitions")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    val item = array.optJSONObject(index) ?: return@mapNotNull null
                    RecipeStateMachine.Transition(
                        item.optString("from"), item.optString("check"),
                        item.optString("action"), item.optString("to"),
                    )
                }
            }.orEmpty()
            RecipeStateMachine(
                states = states,
                initial = machine.optString("initial"),
                transitions = transitions,
                maxRetriesPerTransition = machine.optInt("max_retries_per_transition", -1),
                onUnknown = machine.optString("on_unknown"),
            )
        }
        val startState = root.optJSONObject("start_state")?.let { start ->
            val packageName = start.opt("package") as? String
            val expected = start.opt("expected") as? String
            if (packageName == null) errors += "start_state package must be a string"
            if (expected == null) errors += "start_state expected must be a string"
            val screens = linkedMapOf<String, List<RecipeScreenMarker>>()
            val screensJson = start.optJSONObject("screens")
            if (screensJson == null) errors += "start_state screens must be an object" else {
                screensJson.keys().asSequence().sorted().forEach { screen ->
                    val array = screensJson.optJSONArray(screen)
                    if (array == null) { errors += "start_state screen $screen must be a marker list"; return@forEach }
                    val markers = mutableListOf<RecipeScreenMarker>()
                    for (markerIndex in 0 until array.length()) {
                        val marker = array.optJSONObject(markerIndex)
                        if (marker == null) { errors += "start_state screen $screen marker $markerIndex must be an object"; continue }
                        if (marker.keys().asSequence().any { it !in setOf("kind", "value", "present") })
                            errors += "start_state screen $screen marker $markerIndex accepts only kind, value, and present"
                        val kind = marker.opt("kind") as? String
                        val value = marker.opt("value") as? String
                        val present = marker.opt("present") as? Boolean
                        if (kind == null) errors += "start_state screen $screen marker $markerIndex kind must be a string"
                        if (value == null) errors += "start_state screen $screen marker $markerIndex value must be a string"
                        if (marker.has("present") && present == null) errors += "start_state screen $screen marker $markerIndex present must be true or false"
                        if (kind != null && value != null) markers += RecipeScreenMarker(kind, value, present ?: true)
                    }
                    screens[screen] = markers
                }
            }
            if (start.keys().asSequence().any { it !in setOf("package", "expected", "screens") })
                errors += "start_state accepts only package, expected, and screens"
            if (packageName != null && expected != null) RecipeStartState(packageName, expected, screens) else null
        }
        val recipe = Recipe(
            name = name,
            version = version,
            title = string("title").orEmpty(),
            recipeClass = recipeClass,
            status = status,
            idempotency = idempotency,
            onFailure = onFailure,
            approvalRequired = approval?.optBoolean("required", false) ?: false,
            approvalPerAction = approval?.optBoolean("per_action", false) ?: false,
            inputs = inputs,
            derivedInputs = derived,
            steps = steps,
            verify = verify,
            app = root.opt("app") as? String,
            provenAgainst = root.opt("proven_against") as? String,
            notes = root.opt("notes") as? String,
            stateMachine = stateMachine,
            source = "imported",
            startState = startState,
        )
        errors += RecipeValidator.validate(recipe)
        return if (errors.isEmpty()) Result.Parsed(recipe) else Result.Rejected(errors)
    }
}
