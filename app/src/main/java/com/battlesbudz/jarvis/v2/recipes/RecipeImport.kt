package com.battlesbudz.jarvis.v2.recipes

import android.content.Context
import org.json.JSONObject
import com.battlesbudz.jarvis.v2.privilege.ShellCommandPolicy
import java.io.File

/** Validated import boundary for portable registry JSON recipe files. */
object RecipeImport {
    data class Imported(val recipe: Recipe)
    data class Rejected(val errors: List<String>)

    internal val executableSteps = setOf(
        "launch_app", "wait_seconds", "press_back", "intent_view", "ui_click",
        "click_text", "torch", "volume_step", "brightness", "go_home",
        "media_control", "write_audit", "open_thread", "focus_field",
        "type_text", "send_message", "sandbox_command", "swipe", "gesture", "ui_click_xy_percent", "ui_click_identity", "ui_click_fab", "click_if_present", "drag_element",
        "set_timer", "set_alarm", "toast", "notification", "media_play_from_search",
        "open_url", "take_picture", "screenshot", "long_press_text",
        "clipboard_write", "paste_clipboard", "dismiss_overlay", "probe_state",
        "node_action", "set_wheel", "global_action", "double_tap", "clear_text", "scroll",
        "press_key", "wait_for", "read_screen", "list_apps", "share_text", "calendar_event", "repeat_until",
        "app_function_list", "list_users", "list_packages", "restart_app",
        "show_alarms", "dial", "compose_email", "create_note", "reminder", "finish_display",
        "read_file", "write_file", "search_files", "share_file", "settings_list", "settings_set",
        "profile_edit", "run_bundled_script", "spawn_agent", "web_capture", "web_evaluate_js", "web_site_mode", "web_script", "web_site_command",
        "ask_user", "handle_obstacle", "end_not_done",
        "find_text", "list_elements", "extract_text", "dialog_state", "diagnose_screen", "get_location",
        "shell_command",
    )
    private val uiTargets = setOf("spotify-first-result-row", "spotify-playlist-play-button", "spotify-playlist-deeplink")

    fun parse(json: String): Imported? = when (val result = validate(json)) {
        is Validation.Accepted -> result.recipe.let(::Imported)
        is Validation.Rejected -> null
    }

    sealed interface Validation {
        data class Accepted(val recipe: Recipe) : Validation
        data class Rejected(val errors: List<String>) : Validation
    }

    fun validate(json: String): Validation = try {
        validateChecked(json)
    } catch (failure: Throwable) {
        Validation.Rejected(listOf("recipe validation failed: ${failure.javaClass.simpleName}"))
    }

    private fun validateChecked(json: String): Validation {
        val parsed = when (val result = RecipeJson.parse(json)) {
            is RecipeJson.Result.Parsed -> result.recipe
            is RecipeJson.Result.Rejected -> return Validation.Rejected(result.errors)
        }
        val errors = mutableListOf<String>()
        parsed.steps.forEachIndexed { index, step ->
            if (step.type !in executableSteps) errors += "step $index: '${step.type}' is not supported by the import interpreter"
            if (RecipeCoordinateSteps.isCoordinateStep(step)) errors += "step $index: recipe coordinate actions are not supported; recipes use identities only"
            when (step.type) {
                "ui_click_xy_percent", "swipe", "gesture" -> errors += "step $index: coordinate-based UI actions are not supported"
                "double_tap" -> if ((step.fields["text"] ?: step.fields["target_text"]).isNullOrBlank() || step.fields.keys.any { it.endsWith("percent") })
                    errors += "step $index: double_tap needs an exact text target; coordinate taps are not supported"
                "scroll" -> {
                    if (step.fields["direction"] !in setOf("up", "down", "left", "right"))
                        errors += "step $index: scroll direction must be up/down/left/right"
                    if (step.fields.keys.any { it.endsWith("percent") }) errors += "step $index: coordinate-based scroll fallback is not supported"
                }
                "ui_click_fab" -> if (step.fields.keys != setOf("surface") ||
                    !allowedSurfaceValue(parsed, step.fields["surface"], emptySet()))
                    errors += "step $index: ui_click_fab needs only a valid surface package; percent fallback is not supported"
                "ui_click_identity" -> if (step.fields.keys != setOf("surface", "content_description") ||
                    step.fields["content_description"].isNullOrBlank() || !allowedSurfaceValue(parsed, step.fields["surface"], emptySet()))
                    errors += "step $index: ui_click_identity needs a valid surface and content_description"
                "repeat_until" -> {
                    val action = RecipeValidator.parseRepeatAction(step.fields["action"])
                    if (action == null) errors += "step $index: repeat_until action must be a single step object"
                    else if (action.type !in setOf("press_back", "click_text", "ui_click_identity", "click_if_present", "wait_seconds"))
                        errors += "step $index: repeat_until action '${action.type}' is not supported"
                    if (step.fields["max_attempts"]?.toIntOrNull()?.let { it in 1..20 } != true)
                        errors += "step $index: repeat_until max_attempts must be an integer from 1 to 20"
                }
                "get_location" -> if (step.fields["value"] != "true")
                    errors += "step $index: get_location accepts only true"
                "finish_display" -> step.fields["keep_open"].orEmpty().split(',').map { it.trim() }.filter { it.isNotBlank() }.forEach { packageName ->
                    if (!RecipeFences.validPackageName(packageName)) errors += "step $index: finish_display keep_open has invalid package syntax"
                }
                "ui_click" -> if (step.fields["target"] !in uiTargets)
                    errors += "step $index: ui_click target must be one of ${uiTargets.sorted()}"
                "wait_seconds" -> {
                    val seconds = (step.fields["value"] ?: step.fields["seconds"])?.toDoubleOrNull()
                    if (seconds == null || seconds < 0 || seconds > 30)
                        errors += "step $index: wait_seconds must be between 0 and 30"
                }
                "shell_command" -> {
                    val command = step.fields["command"] ?: step.fields["value"]
                    if (parsed.recipeClass != RecipeClass.C || !parsed.approvalRequired || !parsed.approvalPerAction)
                        errors += "step $index: shell_command requires class C and required per-action approval"
                    if (command.isNullOrBlank()) errors += "step $index: shell_command needs a non-blank command"
                    else if (!Regex("\\{[a-z][a-z0-9_]*}").containsMatchIn(command) && ShellCommandPolicy.invalidReason(command, ShellCommandPolicy.DEFAULT_TIMEOUT_MS) != null)
                        errors += "step $index: shell_command command is outside policy bounds"
                    val timeout = step.fields["timeout_ms"]
                    if (timeout != null && !timeout.matches(Regex("\\{[a-z][a-z0-9_]*}")) &&
                        timeout.toIntOrNull()?.let { it in ShellCommandPolicy.MIN_TIMEOUT_MS..ShellCommandPolicy.MAX_TIMEOUT_MS } != true)
                        errors += "step $index: shell_command timeout_ms is outside policy bounds"
                }
                "set_timer" -> {
                    val raw = step.fields["value"] ?: step.fields["seconds"]
                    if (!validIntegerSlotOrLiteral(parsed, raw, 1, 86400))
                        errors += "step $index: set_timer seconds must be an integer from 1 to 86400"
                    if (step.fields["label"]?.length?.let { it > 500 } == true)
                        errors += "step $index: set_timer label must be at most 500 characters"
                }
                "set_alarm" -> {
                    val raw = step.fields["value"] ?: step.fields["time"]
                    val valid = if (raw != null) {
                        val match = Regex("^(\\{[a-z][a-z0-9_]*}|[0-9]{1,2}):(\\{[a-z][a-z0-9_]*}|[0-9]{1,2})$").matchEntire(raw)
                        if (match == null) false else {
                            val hour = match.groupValues[1]
                            val minute = match.groupValues[2]
                            validIntegerSlotOrLiteral(parsed, hour, 0, 23) &&
                                validIntegerSlotOrLiteral(parsed, minute, 0, 59)
                        }
                    } else validIntegerSlotOrLiteral(parsed, step.fields["hour"], 0, 23) &&
                        validIntegerSlotOrLiteral(parsed, step.fields["minute"], 0, 59)
                    if (!valid) errors += "step $index: set_alarm needs hour 0..23 and minute 0..59"
                    if (step.fields["label"]?.length?.let { it > 500 } == true)
                        errors += "step $index: set_alarm label must be at most 500 characters"
                }
                "intent_view" -> {
                    val packageName = step.fields["package"].orEmpty()
                    if (!allowedPackageValue(parsed, packageName, emptySet()))
                        errors += "step $index: intent_view package has invalid package syntax"
                    if (step.fields["uri"].isNullOrBlank()) errors += "step $index: intent_view needs uri"
                }
                "toast" -> if ((step.fields["toast"] ?: step.fields["message"] ?: step.fields["text"] ?: step.fields["value"]).isNullOrBlank() ||
                    (step.fields["toast"] ?: step.fields["message"] ?: step.fields["text"] ?: step.fields["value"]).orEmpty().length > 500)
                    errors += "step $index: toast needs non-blank text up to 500 characters"
                "notification" -> {
                    if ((step.fields["title"] ?: step.fields["value"]).isNullOrBlank() &&
                        (step.fields["text"] ?: step.fields["message"]).isNullOrBlank()) errors += "step $index: notification needs a title or text"
                    if (listOf("title", "text", "message").any { (step.fields[it]?.length ?: 0) > 500 }) errors += "step $index: notification fields must be at most 500 characters"
                }
                "media_play_from_search" -> {
                    if (!allowedPackageValue(parsed, step.fields["package"].orEmpty(), emptySet())) errors += "step $index: media_play_from_search package has invalid package syntax"
                    if (step.fields["query"].isNullOrBlank() || step.fields["query"].orEmpty().length > 500) errors += "step $index: media_play_from_search needs a query up to 500 characters"
                }
                "open_url" -> {
                    val url = step.fields["url"] ?: step.fields["value"]
                    val valid = url?.let { raw -> if (raw.matches(Regex("\\{[a-z][a-z0-9_]*}"))) parsed.input(raw.substring(1, raw.length - 1)) != null else runCatching { java.net.URI(raw).scheme?.lowercase() in setOf("http", "https") && java.net.URI(raw).host != null }.getOrDefault(false) } == true
                    if (!valid) errors += "step $index: open_url needs an absolute http or https URL"
                    step.fields["package"]?.let { if (!allowedPackageValue(parsed, it, emptySet())) errors += "step $index: open_url package has invalid package syntax" }
                }
                "take_picture", "screenshot" -> {
                    val value = step.fields["value"]
                    if (value != null && value.lowercase() !in setOf("true", "1")) errors += "step $index: ${step.type} accepts only true or an empty object"
                }
                "swipe" -> {
                    val direction = step.fields["direction"]
                    val coordinateKeys = listOf("start_x", "start_y", "end_x", "end_y")
                    val explicit = coordinateKeys.any { it in step.fields }
                    if (direction != null && direction !in setOf("up", "down", "left", "right")) errors += "step $index: swipe direction must be up, down, left, or right"
                    if (direction == null && !explicit) errors += "step $index: swipe needs direction or explicit coordinates"
                    if (explicit && coordinateKeys.any { it !in step.fields }) errors += "step $index: swipe explicit coordinates must include start_x, start_y, end_x, and end_y"
                    coordinateKeys.forEach { key -> step.fields[key]?.let { raw ->
                        val slot = raw.matches(Regex("\\{[a-z][a-z0-9_]*}")) && parsed.input(raw.substring(1, raw.length - 1))?.type?.let { it == RecipeInputType.INTEGER || it == RecipeInputType.DECIMAL } == true
                        val n = raw.toDoubleOrNull(); if (!slot && (n == null || n !in 0.0..100.0)) errors += "step $index: swipe $key must be 0..100"
                    } }
                    step.fields["duration_ms"]?.let { raw -> val n=raw.toLongOrNull(); if(n==null||n !in 50..2000) errors += "step $index: swipe duration_ms must be 50..2000" }
                    step.fields["surface"]?.let { if (!allowedSurfaceValue(parsed, it, emptySet())) errors += "step $index: swipe surface has invalid package syntax" }
                }
                "long_press_text" -> {
                    if ((step.fields["target_text"] ?: step.fields["text"]).isNullOrBlank()) errors += "step $index: long_press_text needs text"
                    step.fields["surface"]?.let { if (!allowedSurfaceValue(parsed, it, emptySet())) errors += "step $index: long_press_text surface has invalid package syntax" }
                }
                "clipboard_write" -> if (step.fields["text"] == null || step.fields["text"]!!.length > 10000) errors += "step $index: clipboard_write needs text up to 10000 characters"
                "paste_clipboard", "dismiss_overlay", "probe_state" -> step.fields["surface"]?.let { if (!allowedSurfaceValue(parsed, it, emptySet())) errors += "step $index: ${step.type} surface has invalid package syntax" }
                "app_function_list" -> if (!allowedPackageValue(parsed, step.fields["package"].orEmpty(), emptySet()))
                    errors += "step $index: app_function_list needs a valid package or package input"
                "launch_app" -> {
                    val value = step.fields["value"] ?: step.fields["app"] ?: step.fields["package"].orEmpty()
                    if (!allowedPackageValue(parsed, value, emptySet(), friendlyNames = true))
                        errors += "step $index: launch_app value must be a friendly app name or valid package"
                    step.fields["user"]?.let { if (!validIntegerSlotOrLiteral(parsed, it, 0, 999)) errors += "step $index: launch_app user must be an integer from 0 to 999" }
                }
                "restart_app" -> {
                    val value = step.fields["value"] ?: step.fields["app"] ?: step.fields["package"].orEmpty()
                    if (!allowedPackageValue(parsed, value, emptySet(), friendlyNames = true)) errors += "step $index: restart_app package must be a friendly app name or valid package"
                    step.fields["user"]?.let { if (!validIntegerSlotOrLiteral(parsed, it, 0, 999)) errors += "step $index: restart_app user must be an integer from 0 to 999" }
                }
                "list_packages" -> step.fields["user"]?.let { if (!validIntegerSlotOrLiteral(parsed, it, 0, 999)) errors += "step $index: list_packages user must be an integer from 0 to 999" }
                "list_users" -> Unit
                "press_back" -> if (!allowedSurfaceValue(parsed, step.fields["surface"], emptySet()))
                    errors += "step $index: press_back surface has invalid package syntax"
                "click_text" -> {
                    val surface = step.fields["surface"]
                    if (!allowedSurfaceValue(parsed, surface, emptySet()))
                        errors += "step $index: click_text surface has invalid package syntax"
                    val text = step.fields["text"]
                    if (text.isNullOrBlank()) errors += "step $index: click_text needs exact text"
                }
                "click_if_present" -> {
                    if (!allowedSurfaceValue(parsed, step.fields["surface"], emptySet()))
                        errors += "step $index: click_if_present surface has invalid package syntax"
                    val description = step.fields["content_description"]
                    val text = step.fields["text"]
                    if ((description.isNullOrBlank() && text.isNullOrBlank()) ||
                        (description != null && text != null) ||
                        step.fields.keys.any { it !in setOf("surface", "content_description", "text", "verify_text") })
                        errors += "step $index: click_if_present needs exactly one non-blank content_description or text"
                }
                "drag_element" -> {
                    val surface = step.fields["surface"]
                    val description = step.fields["content_description"]
                    val text = step.fields["text"]
                    if (!allowedSurfaceValue(parsed, surface, emptySet()))
                        errors += "step $index: drag_element surface has invalid package syntax"
                    if ((description.isNullOrBlank() && text.isNullOrBlank()) ||
                        (description != null && text != null) ||
                        step.fields["direction"] !in setOf("up", "down") ||
                        step.fields.keys.any { it !in setOf("surface", "content_description", "text", "direction") })
                        errors += "step $index: drag_element needs exactly one non-blank content_description or text and direction up/down"
                }
                "open_thread", "send_message" -> if (!allowedSurfaceValue(
                    parsed, step.fields["surface"], RecipeFences.SEND_SURFACES))
                    errors += "step $index: ${step.type} surface is not allowlisted"
                "focus_field", "type_text" -> if (!allowedSurfaceValue(parsed, step.fields["surface"], emptySet()))
                    errors += "step $index: ${step.type} surface has invalid package syntax"
                "node_action" -> {
                    val actions = setOf("click","long_click","scroll_forward","scroll_backward","scroll_up","scroll_down","scroll_left","scroll_right","set_text","copy","cut","paste","select","clear_selection","expand","collapse","dismiss","focus","clear_focus","accessibility_focus","clear_accessibility_focus","next_at_movement_granularity","previous_at_movement_granularity","next_html_element","previous_html_element","set_selection","show_on_screen","ime_enter","set_progress","move_window","page_up","page_down","page_left","page_right","context_click","press_and_hold")
                    val action = step.fields["action"]
                    if (action !in actions) errors += "step $index: node_action unknown action '$action'"
                    if ((step.fields["text"] ?: step.fields["target_text"] ?: step.fields["view_id"]).isNullOrBlank()) errors += "step $index: node_action needs text, target_text, or view_id"
                    if (step.fields["surface"].isNullOrBlank()) errors += "step $index: node_action needs a surface package"
                    if (step.fields["surface"]?.let { !allowedSurfaceValue(parsed, it, emptySet()) } == true) errors += "step $index: node_action surface has invalid package syntax"
                    val numeric = when(action) { "set_progress" -> listOf("progress_value"); "move_window" -> listOf("x","y"); "set_selection" -> listOf("selection_start","selection_end"); else -> emptyList() }
                    numeric.forEach { k ->
                        val valid = if (action == "set_progress") step.fields[k]?.toFloatOrNull() != null
                            else step.fields[k]?.toIntOrNull() != null
                        if (!valid) errors += "step $index: node_action $action needs numeric $k"
                    }
                    if (action == "set_text" && step.fields["text_value"] == null) errors += "step $index: node_action set_text needs text_value"
                }
                "set_wheel" -> {
                    step.fields["surface"]?.let { if (!allowedSurfaceValue(parsed, it, emptySet())) errors += "step $index: set_wheel surface has invalid package syntax" }
                    val raw = step.fields["value"]
                    val valid = if (raw != null && Regex("\\{[a-z][a-z0-9_]*}").matches(raw))
                        parsed.input(raw.substring(1, raw.length - 1))?.type == RecipeInputType.INTEGER
                    else raw?.toIntOrNull() != null
                    if (!valid) errors += "step $index: set_wheel value must be an integer literal or declared INTEGER input"
                }
                "global_action" -> if (step.fields["action"] !in setOf("back","home","recents","notifications","quick_settings","power_dialog","toggle_split_screen","lock_screen","take_screenshot","keycode_headset_hook","accessibility_button","accessibility_button_chooser","accessibility_shortcut","dismiss_notification_shade","dpad_up","dpad_down","dpad_left","dpad_right","dpad_center")) errors += "step $index: global_action unknown action"
                "gesture" -> {
                    val duration = step.fields["duration_ms"]?.toLongOrNull()
                    if (duration == null || duration !in 50..5000) errors += "step $index: gesture duration_ms must be 50..5000"
                    val strokes = step.fields["paths"].orEmpty().split(';')
                    if (step.fields["paths"].isNullOrBlank() || strokes.size !in 1..5) errors += "step $index: gesture paths needs 1..5 strokes"
                    strokes.forEach { stroke -> val points=stroke.split('>'); if(points.size !in 2..50 || points.any { p -> val xy=p.split(','); xy.size!=2 || xy.any { it.toDoubleOrNull()?.let { n -> n in 0.0..100.0 } != true } }) errors += "step $index: gesture strokes need 2..50 x,y points in 0..100" }
                }
                "double_tap" -> if ((step.fields["text"] ?: step.fields["target_text"]).isNullOrBlank() && (step.fields["x_percent"]?.toDoubleOrNull()?.let { it in 0.0..100.0 } != true || step.fields["y_percent"]?.toDoubleOrNull()?.let { it in 0.0..100.0 } != true)) errors += "step $index: double_tap needs text or valid x_percent/y_percent"
                "clear_text", "read_screen" -> if (step.fields["surface"]?.let { !allowedSurfaceValue(parsed,it,emptySet()) } == true) errors += "step $index: ${step.type} surface has invalid package syntax"
                "find_text" -> {
                    if (step.fields["text"].isNullOrBlank()) errors += "step $index: find_text needs non-blank text"
                    if (step.fields["match"] != null && step.fields["match"] !in setOf("exact", "contains")) errors += "step $index: find_text match must be exact or contains"
                    if (step.fields["surface"]?.let { !allowedSurfaceValue(parsed,it,emptySet()) } == true) errors += "step $index: find_text surface has invalid package syntax"
                }
                "list_elements" -> {
                    val flags = setOf("clickable", "editable", "password", "focused", "checked", "selected", "scrollable", "long_clickable")
                    if (step.fields["filter"] != null && step.fields["filter"] !in flags) errors += "step $index: list_elements filter is unsupported"
                    if (step.fields["contains"] != null && step.fields["contains"].isNullOrBlank()) errors += "step $index: list_elements contains must be non-blank"
                    if (step.fields["limit"] != null && !validIntegerSlotOrLiteral(parsed, step.fields["limit"], 1, 200)) errors += "step $index: list_elements limit must be an integer from 1 to 200"
                    if (step.fields["surface"]?.let { !allowedSurfaceValue(parsed,it,emptySet()) } == true) errors += "step $index: list_elements surface has invalid package syntax"
                }
                "extract_text" -> {
                    if (listOf("contains", "view_id_contains").any { step.fields[it] != null && step.fields[it].isNullOrBlank() }) errors += "step $index: extract_text filters must be non-blank"
                    if (step.fields["surface"]?.let { !allowedSurfaceValue(parsed,it,emptySet()) } == true) errors += "step $index: extract_text surface has invalid package syntax"
                }
                "dialog_state", "diagnose_screen" -> if (step.fields["surface"]?.let { !allowedSurfaceValue(parsed,it,emptySet()) } == true) errors += "step $index: ${step.type} surface has invalid package syntax"
                "scroll" -> if (step.fields["direction"] !in setOf("up","down","left","right")) errors += "step $index: scroll direction must be up/down/left/right"
                "press_key" -> if (step.fields["key"] !in setOf("enter","backspace","delete","tab","escape","space","dpad_up","dpad_down","dpad_left","dpad_right","dpad_center","volume_up","volume_down","mute","media_play_pause","media_next","media_previous","ctrl_a","ctrl_c","ctrl_v","ctrl_x","ctrl_z")) errors += "step $index: press_key key is unsupported"
                "wait_for" -> { val t=step.fields["text"]; val ms=step.fields["timeout_ms"]?.toLongOrNull(); if(t.isNullOrBlank() || ms==null || ms !in 0..30000) errors += "step $index: wait_for needs text and timeout_ms 0..30000" }
                "share_text" -> { if(step.fields["text"].isNullOrBlank()) errors += "step $index: share_text needs non-blank text"; step.fields["package"]?.let { if(!allowedPackageValue(parsed,it,emptySet())) errors += "step $index: share_text package invalid"; if(it in RecipeFences.SEND_SURFACES && (parsed.recipeClass!=RecipeClass.C || !parsed.approvalRequired || !parsed.approvalPerAction)) errors += "step $index: sharing to a messaging surface requires class C per-action approval" } }
                "read_file", "write_file", "share_file" -> {
                    val path = step.fields["path"]
                    if (path.isNullOrBlank()) errors += "step $index: ${step.type} needs a non-blank path"
                    val literal = path?.takeUnless { Regex("\\{[a-z][a-z0-9_]*}").matches(it) }
                    if (literal != null && (WorkspaceFiles.isSecretName(literal) || literal.startsWith("/") || literal.startsWith("~") || Regex("^[A-Za-z]:").containsMatchIn(literal) || literal.split('/').any { it == ".." }))
                        errors += "step $index: ${step.type} path is not allowed"
                    if (step.type == "write_file" && (step.fields["text"] == null || step.fields["text"]!!.length > WorkspaceFiles.MAX_WRITE_CHARS))
                        errors += "step $index: write_file needs text up to ${WorkspaceFiles.MAX_WRITE_CHARS} characters"
                    if (step.type == "share_file") step.fields["package"]?.let { if (!it.startsWith("{") && !RecipeFences.validPackageName(it)) errors += "step $index: share_file package invalid" }
                }
                "search_files" -> {
                    val query = step.fields["query"]
                    if (query.isNullOrBlank() || query.length > 200) errors += "step $index: search_files needs a non-blank query up to 200 characters"
                    val subPath = step.fields["path"]?.takeUnless { Regex("\\{[a-z][a-z0-9_]*}").matches(it) }
                    if (subPath != null && (WorkspaceFiles.isSecretName(subPath) || subPath.startsWith("/") || subPath.startsWith("~") || Regex("^[A-Za-z]:").containsMatchIn(subPath) || subPath.split('/').any { it == ".." })) errors += "step $index: search_files path is not allowed"
                }
                "settings_set" -> {
                    val setting = step.fields["setting"]
                    if (setting.isNullOrBlank() || (!setting.startsWith("{") && setting !in FaradaySettings.NAMES)) errors += "step $index: settings_set setting is not allowlisted"
                    if (step.fields["value"] == null) errors += "step $index: settings_set needs a value"
                }
                "profile_edit" -> {
                    val field = step.fields["field"]
                    val value = step.fields["value"]
                    if (field.isNullOrBlank() || value == null) errors += "step $index: profile_edit needs field and value"
                    else ProfileStore.validate(field, value).forEach { errors += "step $index: profile_edit $it" }
                }
                "spawn_agent" -> SpawnAgentVerb.validate(step.fields)
                    .forEach { errors += "step $index: spawn_agent $it" }
                "web_capture" -> WebVerbs.validateCapture(step.fields).forEach { errors += "step $index: $it" }
                "web_evaluate_js" -> WebVerbs.validateEvaluate(step.fields).forEach { errors += "step $index: $it" }
                "web_site_mode" -> WebVerbs.validateSiteMode(step.fields).forEach { errors += "step $index: $it" }
                "web_script" -> WebScripts.validateScript(step.fields).forEach { errors += "step $index: $it" }
                "web_site_command" -> WebScripts.validateSiteCommand(step.fields).forEach { errors += "step $index: $it" }
                "run_bundled_script" -> {
                    val script = step.fields["script"]
                    if (script.isNullOrBlank()) errors += "step $index: run_bundled_script needs script"
                    else BundledScripts.validate(script, step.fields["input"]).forEach { errors += "step $index: run_bundled_script $it" }
                }
                "ask_user" -> ControlVerbs.validateAskUser(step.fields["question"], step.fields["options"])
                    .forEach { errors += "step $index: $it" }
                "handle_obstacle" -> ControlVerbs.validateHandleObstacle(step.fields["obstacle"], step.fields["strategy"])
                    .forEach { errors += "step $index: $it" }
                "end_not_done" -> ControlVerbs.validateEndNotDone(step.fields["reason"])
                    .forEach { errors += "step $index: $it" }
                "calendar_event" -> if(step.fields["title"].isNullOrBlank() || step.fields["begin_ms"]?.toLongOrNull()==null) errors += "step $index: calendar_event needs title and begin_ms"
                "sandbox_command" -> {
                    val command = step.fields["command"]
                    if (command.isNullOrBlank() || command.length > 8000 || command.any { it == '\u0000' || (it.isISOControl() && it !in "\n\t") })
                        errors += "step $index: sandbox_command needs a command of 1-8000 characters without control characters"
                    if (step.fields.keys.any { it !in setOf("command", "timeout_ms") })
                        errors += "step $index: sandbox_command has unknown fields"
                    step.fields["timeout_ms"]?.let { raw ->
                        val slotName = raw.takeIf { PLACEHOLDER.matches(it) }
                            ?.substring(1, raw.length - 1)
                        val valid = if (slotName == null) {
                            raw.toLongOrNull()?.let { it in 1000L..600000L } == true
                        } else parsed.input(slotName)?.type in setOf(RecipeInputType.INTEGER, RecipeInputType.STRING)
                        if (!valid)
                            errors += "step $index: sandbox_command timeout_ms must be an integer from 1000 to 600000"
                    }
                    if (parsed.recipeClass != RecipeClass.C || !parsed.approvalRequired || !parsed.approvalPerAction)
                        errors += "step $index: sandbox_command requires class C and required per-action approval"
                }
                "dial" -> if(step.fields["number"].isNullOrBlank() || !step.fields["number"].orEmpty().matches(Regex("[0-9+*#]+"))) errors += "step $index: dial number accepts only 0-9+*#"
                "compose_email" -> if(listOf("to","subject","body").none { !step.fields[it].isNullOrBlank() }) errors += "step $index: compose_email needs to, subject, or body"
                "create_note" -> if(listOf("text","title").none { !step.fields[it].isNullOrBlank() }) errors += "step $index: create_note needs text or title"
                "reminder" -> if(step.fields["text"].isNullOrBlank() || (step.fields["due_ms"] != null && step.fields["due_ms"]?.toLongOrNull()==null)) errors += "step $index: reminder needs text and optional integer due_ms"
            }
            if (step.type == "send_message" && (parsed.recipeClass != RecipeClass.C ||
                    !parsed.approvalRequired || !parsed.approvalPerAction))
                errors += "step $index: send_message requires class C and required per-action approval"
        }
        val perAction = parsed.steps.filter { step ->
            val action = step.fields["action"].orEmpty()
            step.type in setOf("write_file", "share_file", "settings_set", "profile_edit", "spawn_agent", "web_evaluate_js") ||
                (step.type == "web_site_mode" && (action == "set" || Regex("^\\{[a-z][a-z0-9_]*}$").matches(action))) ||
                (step.type == "web_script" && (action in setOf("save", "run", "delete") || Regex("^\\{[a-z][a-z0-9_]*}$").matches(action))) ||
                (step.type == "web_site_command" && (action in setOf("add", "remove", "run") || Regex("^\\{[a-z][a-z0-9_]*}$").matches(action)))
        }
        if (perAction.isNotEmpty() &&
            (parsed.recipeClass != RecipeClass.C || !parsed.approvalRequired || !parsed.approvalPerAction))
            parsed.steps.forEachIndexed { index, step -> if (step in perAction) errors += "step $index: ${step.type} requires class C per-action approval" }
        if (parsed.steps.any { it.type == "send_message" } && parsed.recipeClass != RecipeClass.C)
            errors += "send_message recipes must be class C with required per-action approval"
        if (parsed.steps.any { it.type == "send_message" }) {
            val requiredSendInputs = setOf("surface", "recipient", "text", "dedupe_key")
            val missing = requiredSendInputs - parsed.inputs.map { it.name }.toSet()
            if (missing.isNotEmpty()) errors += "send_message recipe is missing required inputs: ${missing.sorted()}"
        }
        // A sandbox command and a phone message cannot share one approval boundary.
        if (parsed.steps.any { it.type == "sandbox_command" } && parsed.steps.any { it.type == "send_message" })
            errors += "sandbox_command and send_message cannot be mixed in one recipe"
        return if (errors.isEmpty()) Validation.Accepted(parsed) else Validation.Rejected(errors.distinct())
    }

    private val PLACEHOLDER = Regex("^\\{[a-z][a-z0-9_]*}$")

    private fun allowedPackageValue(
        recipe: Recipe, value: String, allowed: Set<String>, friendlyNames: Boolean = false,
    ): Boolean {
        fun valid(candidate: String): Boolean = candidate in allowed ||
            (allowed.isEmpty() && RecipeFences.validPackageName(candidate)) ||
            (friendlyNames && candidate.lowercase() in RecipeFences.APP_PACKAGES)
        return if (value.startsWith("{") && value.endsWith("}")) {
            val inputName = value.substring(1, value.length - 1)
            val input = recipe.input(inputName)
            val derived = recipe.derivedInputs.firstOrNull { it.name == inputName && it.transform == "app_package" }
            val enum = input?.enumValues ?: derived
                ?.let { spec -> recipe.input(spec.from)?.enumValues?.mapNotNull { candidate ->
                    RecipeFences.APP_PACKAGES[candidate.lowercase()] ?: candidate.takeIf(RecipeFences::validPackageName)
                } }
            when {
                enum != null -> enum.isNotEmpty() && enum.all(::valid)
                derived != null -> true // The app_package transform rejects invalid runtime input.
                input != null && allowed.isEmpty() -> true // Runtime package syntax is checked after expansion.
                else -> false
            }
        } else valid(value)
    }

    private fun allowedSurfaceValue(recipe: Recipe, value: String?, allowed: Set<String>): Boolean =
        value != null && allowedPackageValue(recipe, value, allowed)

    private fun validIntegerSlotOrLiteral(recipe: Recipe, raw: String?, min: Int, max: Int): Boolean {
        if (raw == null) return false
        if (raw.startsWith("{") && raw.endsWith("}")) {
            val input = recipe.input(raw.substring(1, raw.length - 1)) ?: return false
            return input.type == RecipeInputType.INTEGER || input.type == RecipeInputType.STRING
        }
        val value = raw.toIntOrNull() ?: return false
        return value in min..max
    }
}

data class RecipeImportResult(val name: String? = null, val version: Int? = null, val errors: List<String> = emptyList()) {
    val imported: Boolean get() = name != null && errors.isEmpty()
}

fun recipeImportVersionError(name: String, version: Int, bundledVersion: Int, importedVersion: Int): String? {
    val active = maxOf(bundledVersion, importedVersion)
    return if (version < active) "version $version is below active version $active for $name" else null
}

/** Filesystem-backed imports survive APK updates and are visible on the next registry read. */
class RecipeImportStore(context: Context) {
    private val directory = File(context.filesDir, "recipes-imported")

    @Synchronized fun loadAll(): List<Recipe> = try { directory.listFiles()
        .orEmpty().filter { it.isFile && (it.extension.equals("json", true) || it.extension.equals("macro", true)) }
        .mapNotNull { file -> runCatching {
            val text = file.readText()
            if (file.extension.equals("macro", true)) (MacroDroidMacro.parse(text) as? MacroDroidMacro.Result.Accepted)?.recipe
            else RecipeImport.parse(text)?.recipe
        }.getOrNull() }
        .sortedWith(compareBy<Recipe> { it.name }.thenBy { it.version })
    } catch (_: Throwable) { emptyList() }

    @Synchronized fun importRecipe(jsonText: String): RecipeImportResult = try {
        importRecipeChecked(jsonText)
    } catch (_: Throwable) { RecipeImportResult(errors = listOf("could not import recipe")) }

    private fun importRecipeChecked(jsonText: String): RecipeImportResult {
        if (MacroDroidMacro.isMacroText(jsonText)) {
            val parsed = when (val result = MacroDroidMacro.parse(jsonText)) {
                is MacroDroidMacro.Result.Accepted -> result.recipe
                is MacroDroidMacro.Result.Rejected -> return RecipeImportResult(errors = result.errors)
            }
            return storeText(parsed, jsonText, "macro")
        } else {
            val recipe = when (val result = RecipeImport.validate(jsonText)) {
                is RecipeImport.Validation.Accepted -> result.recipe
                is RecipeImport.Validation.Rejected -> return RecipeImportResult(errors = result.errors)
            }
            return storeText(recipe, jsonText, "json")
        }
    }

    private fun storeText(recipe: Recipe, text: String, extension: String): RecipeImportResult {
        var temp: File? = null
        return try {
            val bundledVersion = RecipeRegistry.all.firstOrNull { it.name == recipe.name }?.version ?: 0
            val importedVersion = loadAll().filter { it.name == recipe.name }.maxOfOrNull { it.version } ?: 0
            recipeImportVersionError(recipe.name, recipe.version, bundledVersion, importedVersion)?.let {
                return RecipeImportResult(errors = listOf(it))
            }
            if (!directory.exists() && !directory.mkdirs())
                return RecipeImportResult(errors = listOf("could not create imported recipes directory"))
            val target = File(directory, "${recipe.name}-v${recipe.version}.$extension")
            val writing = File(directory, target.name + ".tmp")
            temp = writing
            writing.writeText(text)
            if (!writing.renameTo(target)) { writing.copyTo(target, overwrite = true); writing.delete() }
            RecipeImportResult(recipe.name, recipe.version)
        } catch (failure: Throwable) {
            runCatching { temp?.delete() }
            RecipeImportResult(errors = listOf("could not store recipe: ${failure.javaClass.simpleName}"))
        }
    }
}

fun mergedRecipeRegistry(imported: List<Recipe>): List<Recipe> {
    val bundledByName = RecipeRegistry.all.associateBy { it.name }
    val importsByName = imported.filter { it.status != RecipeStatus.BROKEN }.groupBy { it.name }
        .mapValues { (_, versions) -> versions.maxBy { it.version } }
        .filter { (name, recipe) -> recipe.version >= (bundledByName[name]?.version ?: 0) }
    return (RecipeRegistry.all.filter { it.name !in importsByName } + importsByName.values)
        .sortedBy { it.name }
}
