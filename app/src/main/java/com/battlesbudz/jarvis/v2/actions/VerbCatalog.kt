package com.battlesbudz.jarvis.v2.actions

import org.json.JSONArray
import org.json.JSONObject

enum class VerbCategory(val wireName: String) {
    PERCEPTION("perception"), PHONE_ACTION("phone_action"),
    APP_SYSTEM("app_system"), WEB("web"), SANDBOX_FILES("sandbox_files"),
    INTERACTION("interaction"), KNOWLEDGE_MEMORY("knowledge_memory"),
    SCHEDULING_AGENTS_SETTINGS("scheduling_agents_settings")
}

enum class VerbAccess { READ, WRITE, CONTROL }
enum class VerbStatus { BUILT, MISSING, CANNOT_WORK }

data class VerbEntry(
    val name: String,
    val category: VerbCategory,
    val access: VerbAccess,
    val provider: String,
    val status: VerbStatus,
    val note: String,
)

data class VerbCategorySummary(
    val category: VerbCategory,
    val count: Int,
    val built: Int,
    val missing: Int,
    val cannotWork: Int,
    val verbs: List<String>,
)

object VerbCatalog {
    const val SOURCE_NOTE = "Source list is called 66 verbs but names 72; " +
        "this catalog accounts for all 72 named verbs."

    val entries: List<VerbEntry> = listOf(
        VerbEntry("Observe", VerbCategory.PERCEPTION, VerbAccess.READ, "base: read_screen + probe_state steps, screen_observe tool", VerbStatus.BUILT, "Reads the current screen tree."),
        VerbEntry("ListElements", VerbCategory.PERCEPTION, VerbAccess.READ, "branch feature/perception-verbs: list_elements step", VerbStatus.BUILT, "Not on this base."),
        VerbEntry("Query", VerbCategory.PERCEPTION, VerbAccess.READ, "branch feature/perception-verbs: find_text step", VerbStatus.BUILT, "Not on this base."),
        VerbEntry("Collect", VerbCategory.PERCEPTION, VerbAccess.READ, "branch feature/perception-verbs: extract_text + list_elements steps", VerbStatus.BUILT, "Single screen only; collecting across screens or scrolls is still missing."),
        VerbEntry("PhoneRun", VerbCategory.PERCEPTION, VerbAccess.WRITE, "base: run_recipe tool + recipe executor", VerbStatus.BUILT, "Composite phone operation through a named recipe."),
        VerbEntry("PhoneFind", VerbCategory.PERCEPTION, VerbAccess.READ, "branch feature/perception-verbs: find_text step", VerbStatus.BUILT, "Not on this base."),
        VerbEntry("PhoneExtract", VerbCategory.PERCEPTION, VerbAccess.READ, "branch feature/perception-verbs: extract_text step", VerbStatus.BUILT, "Not on this base."),
        VerbEntry("PhoneDialog", VerbCategory.PERCEPTION, VerbAccess.READ, "branch feature/perception-verbs: dialog_state step", VerbStatus.BUILT, "Not on this base."),
        VerbEntry("PhoneEvent", VerbCategory.PERCEPTION, VerbAccess.READ, "none", VerbStatus.MISSING, "Needs an accessibility event stream; perception slice left it out."),
        VerbEntry("PhoneGesture", VerbCategory.PERCEPTION, VerbAccess.WRITE, "base: gesture, swipe, double_tap steps", VerbStatus.BUILT, "Composite gesture through recipe steps."),
        VerbEntry("PhoneCommand", VerbCategory.PERCEPTION, VerbAccess.WRITE, "branch feature/shell-command: shell_command step", VerbStatus.BUILT, "Class C with per-action approval; not on this base."),
        VerbEntry("Screenshot", VerbCategory.PERCEPTION, VerbAccess.READ, "base: screenshot step, global_action take_screenshot", VerbStatus.BUILT, "Operated or main screen capture."),
        VerbEntry("ViewPastScreens", VerbCategory.PERCEPTION, VerbAccess.READ, "none", VerbStatus.MISSING, "Needs stored past-screen captures to review."),
        VerbEntry("ViewUserScreen", VerbCategory.PERCEPTION, VerbAccess.READ, "none", VerbStatus.MISSING, "Needs a user-screen capture route into chat."),
        VerbEntry("Describe", VerbCategory.PERCEPTION, VerbAccess.READ, "none", VerbStatus.MISSING, "Vision describer for the operated screen; vision locator deferred by decision D-03."),
        VerbEntry("FindVisually", VerbCategory.PERCEPTION, VerbAccess.READ, "none", VerbStatus.MISSING, "Vision locator; deferred by decision D-03."),
        VerbEntry("Diagnose", VerbCategory.PERCEPTION, VerbAccess.READ, "branch feature/perception-verbs: diagnose_screen step", VerbStatus.BUILT, "Not on this base."),

        VerbEntry("Tap", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "base: ui_click, click_text, ui_click_identity steps, screen_tap tool; agent visual coordinate fallback is unavailable in this build", VerbStatus.BUILT, "Recipes use identities only; agent visual coordinates are an in-the-moment last resort and are never stored in recipes."),
        VerbEntry("TypeText", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "base: type_text step, screen_type tool", VerbStatus.BUILT, "Typing into the focused or named field."),
        VerbEntry("ClearText", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "base: clear_text step", VerbStatus.BUILT, "Clears a text field."),
        VerbEntry("Scroll", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "base: scroll step, screen_scroll tool", VerbStatus.BUILT, "Scrolls a container or screen."),
        VerbEntry("Swipe", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "base: swipe step", VerbStatus.BUILT, "Directional swipe."),
        VerbEntry("Back", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "base: press_back step, global_action back", VerbStatus.BUILT, "System back."),
        VerbEntry("PressKey", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "base: press_key step; branch feature/input-finish-9-10 adds ctrl keys", VerbStatus.BUILT, "Ctrl-key injection is on the branch, not this base."),

        VerbEntry("ListApps", VerbCategory.APP_SYSTEM, VerbAccess.READ, "base: list_apps step; branch feature/app-steps-7-8 adds list_packages", VerbStatus.BUILT, "Per-user package listing is on the branch."),
        VerbEntry("LaunchApp", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "base: launch_app step, open_app tool; branch feature/app-steps-7-8 adds user/clone launch", VerbStatus.BUILT, "Every app openable, no allowlist."),
        VerbEntry("OpenLink", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "base: intent_view and open_url steps, open_website tool", VerbStatus.BUILT, "Opens a link or view intent."),
        VerbEntry("ShareText", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "base: share_text step", VerbStatus.BUILT, "Sharing to a messaging surface is class C with per-action approval."),
        VerbEntry("AppAfterTask", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "branch feature/input-finish-9-10: finish_display step", VerbStatus.BUILT, "Keep-open and close sorting at task end; not on this base."),
        VerbEntry("SetAlarm", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "base: set_alarm step", VerbStatus.BUILT, "Sets a clock alarm."),
        VerbEntry("SetTimer", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "base: set_timer step", VerbStatus.BUILT, "Sets a countdown timer."),
        VerbEntry("ShowAlarms", VerbCategory.APP_SYSTEM, VerbAccess.READ, "base: show_alarms step", VerbStatus.BUILT, "Shows the clock alarms."),
        VerbEntry("AddCalendarEvent", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "base: calendar_event step", VerbStatus.BUILT, "Adds a calendar event through the calendar intent."),
        VerbEntry("SetWheel", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "recipe step set_wheel", VerbStatus.BUILT, "Sets NumberPicker wheels by bounded scroll steps with readback; calendar/clock-face pickers and custom wheels without range info fail plainly; main-screen route only, operated display route not yet."),

        VerbEntry("Navigate", VerbCategory.WEB, VerbAccess.WRITE, "base: browse_open tool (browser runtime gate off), open_website tool", VerbStatus.BUILT, "Model-visible only when the browser runtime is wired."),
        VerbEntry("ReadPage", VerbCategory.WEB, VerbAccess.READ, "base: web_fetch and browse_read tools (gates off); branch feature/hidden-browser reads one URL", VerbStatus.BUILT, "Gates keep it from the model until wired."),
        VerbEntry("EvaluateJs", VerbCategory.WEB, VerbAccess.WRITE, "branch feature/web-verbs: web_evaluate_js recipe step (hidden browser)", VerbStatus.BUILT, "Runs only the exact script Battles approved per action (class C) in the one-shot hidden browser; result capped 4000 chars; no saved scripts."),
        VerbEntry("SiteCommand", VerbCategory.WEB, VerbAccess.WRITE, "branch feature/script-sitecommand: web_site_command recipe step", VerbStatus.BUILT, "Per-host named commands (saved script or same-host URL) in workspace site-commands.txt; list is class B, add/remove/run require class C exact approval; blocked/chrome site modes are enforced on run."),
        VerbEntry("Tabs", VerbCategory.WEB, VerbAccess.CONTROL, "none", VerbStatus.MISSING, "Hidden browser is one-shot (WebView destroyed after each read); no persistent tab host to list or switch."),
        VerbEntry("Downloads", VerbCategory.WEB, VerbAccess.READ, "none", VerbStatus.MISSING, "Hidden browser has no download listener or downloads folder; nothing to list yet."),
        VerbEntry("Upload", VerbCategory.WEB, VerbAccess.WRITE, "none", VerbStatus.MISSING, "No file-chooser handling or staged-file upload path in the hidden browser."),
        VerbEntry("SiteMode", VerbCategory.WEB, VerbAccess.CONTROL, "branch feature/web-verbs: web_site_mode recipe step", VerbStatus.BUILT, "Per-host hidden/chrome/blocked stored in workspace site-modes.txt and enforced by web_capture/web_evaluate_js; chrome mode refuses hidden browsing and points at Chrome recipes, it does not auto-route."),
        VerbEntry("Script", VerbCategory.WEB, VerbAccess.WRITE, "branch feature/script-sitecommand: web_script recipe step", VerbStatus.BUILT, "Saved scripts live in workspace web-scripts/ (save/list/run/delete); running needs class C exact approval of the exact script and URL every time; blocked/chrome site modes are enforced."),
        VerbEntry("Interact", VerbCategory.WEB, VerbAccess.WRITE, "base: browse_click, browse_fill, browse_submit tools (browser runtime gate off)", VerbStatus.BUILT, "Model-visible only when the browser runtime is wired."),
        VerbEntry("Capture", VerbCategory.WEB, VerbAccess.READ, "branch feature/web-verbs: web_capture recipe step (hidden browser)", VerbStatus.BUILT, "Captures page title + visible text (capped) from the one-shot hidden browser; no screenshot/image capture."),
        VerbEntry("WaitFor", VerbCategory.WEB, VerbAccess.READ, "base: wait_for step", VerbStatus.BUILT, "Waits for exact on-screen text within a timeout."),
        VerbEntry("KeepOpen", VerbCategory.WEB, VerbAccess.WRITE, "branch feature/input-finish-9-10: finish_display keep_open", VerbStatus.BUILT, "Keeps an app open after a task; keeping a web page open is still missing."),

        VerbEntry("RunCommand", VerbCategory.SANDBOX_FILES, VerbAccess.WRITE, "base: run_in_sandbox tool", VerbStatus.BUILT, "One approved sandbox shell command per call."),
        VerbEntry("RunBundledScript", VerbCategory.SANDBOX_FILES, VerbAccess.WRITE, "branch feature/profile-bundled-verbs: run_bundled_script recipe step", VerbStatus.BUILT, "Runs only code-bundled JarvisScript registry entries with log/input host functions; no file, network, or shell access. Arbitrary scripts remain separate RunScript/run_in_sandbox surfaces."),
        VerbEntry("ReadFile", VerbCategory.SANDBOX_FILES, VerbAccess.READ, "branch feature/file-settings-verbs: read_file step (workspace-confined, redacted)", VerbStatus.BUILT, "Reads text files inside the Faraday workspace only."),
        VerbEntry("WriteFile", VerbCategory.SANDBOX_FILES, VerbAccess.WRITE, "branch feature/file-settings-verbs: write_file step (workspace-confined, class C approval)", VerbStatus.BUILT, "Writes text files inside the Faraday workspace only, after exact approval."),
        VerbEntry("SearchFiles", VerbCategory.SANDBOX_FILES, VerbAccess.READ, "branch feature/file-settings-verbs: search_files step (workspace-confined, redacted)", VerbStatus.BUILT, "Searches text files inside the Faraday workspace only."),
        VerbEntry("ShareFile", VerbCategory.SANDBOX_FILES, VerbAccess.WRITE, "branch feature/file-settings-verbs: share_file step (class C approval, cache-copy share)", VerbStatus.BUILT, "Shares a workspace file copy through the Android share chooser, after exact approval."),

        VerbEntry("Wait", VerbCategory.INTERACTION, VerbAccess.CONTROL, "base: wait_seconds step", VerbStatus.BUILT, "Plain timed wait inside a recipe."),
        VerbEntry("AskUser", VerbCategory.INTERACTION, VerbAccess.CONTROL, "branch feature/control-verbs: ask_user/handle_obstacle/end_not_done recipe steps", VerbStatus.BUILT, "Stops the run and surfaces the question in the outcome; no persistent needs-you queue or answer-and-resume yet."),
        VerbEntry("RequestConfirmation", VerbCategory.INTERACTION, VerbAccess.CONTROL, "base: class C per-action approval gate", VerbStatus.BUILT, "Approval is a gate, not yet a model verb."),
        VerbEntry("HandToUser", VerbCategory.INTERACTION, VerbAccess.CONTROL, "base: browse_handoff tool (browser runtime gate off), approval handoff", VerbStatus.BUILT, "Hands control back to Battles."),
        VerbEntry("HandleObstacle", VerbCategory.INTERACTION, VerbAccess.CONTROL, "branch feature/control-verbs: ask_user/handle_obstacle/end_not_done recipe steps", VerbStatus.BUILT, "Records the obstacle and stops per strategy; it does not clear the obstacle itself."),
        VerbEntry("EndNotDone", VerbCategory.INTERACTION, VerbAccess.CONTROL, "branch feature/control-verbs: ask_user/handle_obstacle/end_not_done recipe steps", VerbStatus.BUILT, "Stops the run honestly as not done."),

        VerbEntry("KnowledgeSearch", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "branch feature/knowledge-packs: pack store index and findByPackage", VerbStatus.BUILT, "Index lookup, not full-text search; not on this base."),
        VerbEntry("KnowledgeRead", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "branch feature/knowledge-packs: pack store read", VerbStatus.BUILT, "Not on this base."),
        VerbEntry("SkillSearch", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "branch feature/knowledge-packs: skill-kind packs in the store index", VerbStatus.BUILT, "No dedicated skill search verb; not on this base."),
        VerbEntry("SkillRead", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "branch feature/knowledge-packs: skill-kind pack read", VerbStatus.BUILT, "Not on this base."),
        VerbEntry("SkillSave", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.WRITE, "branch feature/knowledge-packs: pack store save", VerbStatus.BUILT, "Not on this base."),
        VerbEntry("MemorySearch", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "base: memory retrieval (hybrid lexical and semantic)", VerbStatus.BUILT, "Retrieval exists; not yet a model verb."),
        VerbEntry("MemorySave", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.WRITE, "base: automatic memory and memory store", VerbStatus.BUILT, "Saving exists; not yet a model verb."),
        VerbEntry("ProfileEdit", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.WRITE, "branch feature/profile-bundled-verbs: profile_edit recipe step", VerbStatus.BUILT, "Edits allowlisted fields in workspace profile.txt after exact class-C approval and readback; not yet injected into model context or the memory store."),
        VerbEntry("HistoryRead", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "base: conversation history", VerbStatus.BUILT, "History exists; not yet a model verb."),

        VerbEntry("ScheduleTask", VerbCategory.SCHEDULING_AGENTS_SETTINGS, VerbAccess.WRITE, "branch feature/triggers-scheduling: recipe schedules; base create_reminder tool", VerbStatus.BUILT, "In-app scheduling is on the branch."),
        VerbEntry("SpawnAgent", VerbCategory.SCHEDULING_AGENTS_SETTINGS, VerbAccess.CONTROL, "branch feature/spawn-agent-verb: spawn_agent recipe step", VerbStatus.BUILT, "Queues a bounded sub-agent in the runtime registry after exact class-C approval of title and task, then reads back that it is queued. No model runner is wired yet, so a queued agent does not start on its own."),
        VerbEntry("SettingsList", VerbCategory.SCHEDULING_AGENTS_SETTINGS, VerbAccess.READ, "branch feature/file-settings-verbs: settings_list step (torch, brightness, volume readbacks)", VerbStatus.BUILT, "Lists only the allowlisted Faraday phone-local settings."),
        VerbEntry("SettingsSet", VerbCategory.SCHEDULING_AGENTS_SETTINGS, VerbAccess.WRITE, "branch feature/file-settings-verbs: settings_set step (allowlist only, class C approval)", VerbStatus.BUILT, "Sets only torch, brightness, or volume, after exact approval. No system secure settings.")
    )

    fun categories(): List<VerbCategorySummary> = VerbCategory.entries.map { category ->
        val verbs = byCategory(category)
        VerbCategorySummary(category, verbs.size,
            verbs.count { it.status == VerbStatus.BUILT },
            verbs.count { it.status == VerbStatus.MISSING },
            verbs.count { it.status == VerbStatus.CANNOT_WORK },
            verbs.map { it.name })
    }

    fun byCategory(category: VerbCategory): List<VerbEntry> = entries.filter { it.category == category }

    fun categoryNamed(wireName: String): VerbCategory? =
        VerbCategory.entries.firstOrNull { it.wireName == wireName }

    fun detail(name: String): VerbEntry? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun missing(): List<VerbEntry> = entries.filter { it.status == VerbStatus.MISSING }

    fun summaryJson(): String {
        val summaries = JSONArray()
        categories().forEach { summary ->
            summaries.put(JSONObject()
                .put("category", summary.category.wireName)
                .put("count", summary.count)
                .put("built", summary.built)
                .put("missing", summary.missing)
                .put("cannot_work", summary.cannotWork)
                .put("verbs", JSONArray(summary.verbs)))
        }
        val built = entries.count { it.status == VerbStatus.BUILT }
        val missing = entries.count { it.status == VerbStatus.MISSING }
        val cannotWork = entries.count { it.status == VerbStatus.CANNOT_WORK }
        return JSONObject().put("result", "ok").put("source_note", SOURCE_NOTE)
            .put("total", entries.size).put("built", built).put("missing", missing)
            .put("cannot_work", cannotWork).put("categories", summaries).toString()
    }

    fun categoryJson(wireName: String): String? {
        val category = categoryNamed(wireName) ?: return null
        val verbs = JSONArray()
        byCategory(category).forEach { verb ->
            verbs.put(JSONObject().put("name", verb.name)
                .put("access", verb.access.name.lowercase())
                .put("status", verb.status.name.lowercase()))
        }
        return JSONObject().put("result", "ok").put("category", category.wireName)
            .put("verbs", verbs).toString()
    }

    fun detailJson(name: String): String? {
        val verb = detail(name) ?: return null
        val item = JSONObject().put("name", verb.name).put("category", verb.category.wireName)
            .put("access", verb.access.name.lowercase()).put("provider", verb.provider)
            .put("status", verb.status.name.lowercase()).put("note", verb.note)
        return JSONObject().put("result", "ok").put("verb", item).toString()
    }
}
