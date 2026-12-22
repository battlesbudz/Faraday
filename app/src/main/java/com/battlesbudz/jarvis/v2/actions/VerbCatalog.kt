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
    const val SOURCE_NOTE = "Available phone and assistant capabilities."

    val entries: List<VerbEntry> = listOf(
        VerbEntry("Observe", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen reading", VerbStatus.BUILT, "Reads the current screen."),
        VerbEntry("ListElements", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen reading", VerbStatus.BUILT, "Lists visible screen elements."),
        VerbEntry("Query", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen search", VerbStatus.BUILT, "Finds text on screen."),
        VerbEntry("Collect", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen reading", VerbStatus.BUILT, "Collects text from the current screen."),
        VerbEntry("PhoneRun", VerbCategory.PERCEPTION, VerbAccess.WRITE, "Phone recipes", VerbStatus.BUILT, "Runs a named phone recipe."),
        VerbEntry("PhoneFind", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen search", VerbStatus.BUILT, "Finds text on screen."),
        VerbEntry("PhoneExtract", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen reading", VerbStatus.BUILT, "Extracts text from the current screen."),
        VerbEntry("PhoneDialog", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen reading", VerbStatus.BUILT, "Reads the current dialog state."),
        VerbEntry("PhoneEvent", VerbCategory.PERCEPTION, VerbAccess.READ, "Accessibility events", VerbStatus.MISSING, "Reads accessibility events."),
        VerbEntry("PhoneGesture", VerbCategory.PERCEPTION, VerbAccess.WRITE, "Phone gestures", VerbStatus.BUILT, "Performs a gesture on the phone."),
        VerbEntry("PhoneCommand", VerbCategory.PERCEPTION, VerbAccess.WRITE, "Phone commands", VerbStatus.BUILT, "Runs a phone command with approval."),
        VerbEntry("Screenshot", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen capture", VerbStatus.BUILT, "Captures the current screen."),
        VerbEntry("ViewPastScreens", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen capture", VerbStatus.MISSING, "Views saved screen captures."),
        VerbEntry("ViewUserScreen", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen capture", VerbStatus.MISSING, "Shows a screen capture in chat."),
        VerbEntry("Describe", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen description", VerbStatus.MISSING, "Describes the current screen."),
        VerbEntry("FindVisually", VerbCategory.PERCEPTION, VerbAccess.READ, "Visual search", VerbStatus.MISSING, "Finds an item visually on screen."),
        VerbEntry("Diagnose", VerbCategory.PERCEPTION, VerbAccess.READ, "Screen checks", VerbStatus.BUILT, "Checks the current screen."),

        VerbEntry("Tap", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "Screen taps", VerbStatus.BUILT, "Taps a screen item."),
        VerbEntry("TypeText", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "Text entry", VerbStatus.BUILT, "Types into a text field."),
        VerbEntry("ClearText", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "Text entry", VerbStatus.BUILT, "Clears a text field."),
        VerbEntry("Scroll", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "Screen scrolling", VerbStatus.BUILT, "Scrolls the screen."),
        VerbEntry("Swipe", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "Screen gestures", VerbStatus.BUILT, "Swipes in a direction."),
        VerbEntry("Back", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "System navigation", VerbStatus.BUILT, "Goes back."),
        VerbEntry("PressKey", VerbCategory.PHONE_ACTION, VerbAccess.WRITE, "Keyboard input", VerbStatus.BUILT, "Presses a key."),

        VerbEntry("ListApps", VerbCategory.APP_SYSTEM, VerbAccess.READ, "App list", VerbStatus.BUILT, "Lists apps on the phone."),
        VerbEntry("LaunchApp", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "App launch", VerbStatus.BUILT, "Opens an app."),
        VerbEntry("OpenLink", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "Android links", VerbStatus.BUILT, "Opens a link."),
        VerbEntry("ShareText", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "Android sharing", VerbStatus.BUILT, "Shares text through an Android app."),
        VerbEntry("AppAfterTask", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "App control", VerbStatus.BUILT, "Controls which app stays open after a task."),
        VerbEntry("SetAlarm", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "Clock", VerbStatus.BUILT, "Sets a clock alarm."),
        VerbEntry("SetTimer", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "Clock", VerbStatus.BUILT, "Sets a countdown timer."),
        VerbEntry("ShowAlarms", VerbCategory.APP_SYSTEM, VerbAccess.READ, "Clock", VerbStatus.BUILT, "Shows clock alarms."),
        VerbEntry("AddCalendarEvent", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "Calendar", VerbStatus.BUILT, "Adds a calendar event."),
        VerbEntry("SetWheel", VerbCategory.APP_SYSTEM, VerbAccess.WRITE, "Phone recipes", VerbStatus.BUILT, "Changes a supported picker value."),

        VerbEntry("Navigate", VerbCategory.WEB, VerbAccess.WRITE, "Web browsing", VerbStatus.BUILT, "Opens a web page."),
        VerbEntry("ReadPage", VerbCategory.WEB, VerbAccess.READ, "Web browsing", VerbStatus.BUILT, "Reads a web page."),
        VerbEntry("EvaluateJs", VerbCategory.WEB, VerbAccess.WRITE, "Web scripts", VerbStatus.BUILT, "Runs an approved script in a web page."),
        VerbEntry("SiteCommand", VerbCategory.WEB, VerbAccess.WRITE, "Website commands", VerbStatus.BUILT, "Runs a saved command for a website."),
        VerbEntry("Tabs", VerbCategory.WEB, VerbAccess.CONTROL, "Web browsing", VerbStatus.MISSING, "Manages browser tabs."),
        VerbEntry("Downloads", VerbCategory.WEB, VerbAccess.READ, "Web browsing", VerbStatus.MISSING, "Lists browser downloads."),
        VerbEntry("Upload", VerbCategory.WEB, VerbAccess.WRITE, "Web browsing", VerbStatus.MISSING, "Uploads a file to a website."),
        VerbEntry("SiteMode", VerbCategory.WEB, VerbAccess.CONTROL, "Website settings", VerbStatus.BUILT, "Sets how a website is opened."),
        VerbEntry("Script", VerbCategory.WEB, VerbAccess.WRITE, "Web scripts", VerbStatus.BUILT, "Saves and runs web scripts with approval."),
        VerbEntry("Interact", VerbCategory.WEB, VerbAccess.WRITE, "Web browsing", VerbStatus.BUILT, "Clicks links and fills web forms."),
        VerbEntry("Capture", VerbCategory.WEB, VerbAccess.READ, "Web browsing", VerbStatus.BUILT, "Reads a page title and visible text."),
        VerbEntry("WaitFor", VerbCategory.WEB, VerbAccess.READ, "Screen reading", VerbStatus.BUILT, "Waits for text to appear on screen."),
        VerbEntry("KeepOpen", VerbCategory.WEB, VerbAccess.WRITE, "App control", VerbStatus.BUILT, "Keeps an app open after a task."),

        VerbEntry("RunCommand", VerbCategory.SANDBOX_FILES, VerbAccess.WRITE, "Sandbox", VerbStatus.BUILT, "Runs an approved command in the sandbox."),
        VerbEntry("RunBundledScript", VerbCategory.SANDBOX_FILES, VerbAccess.WRITE, "Bundled scripts", VerbStatus.BUILT, "Runs a bundled script."),
        VerbEntry("ReadFile", VerbCategory.SANDBOX_FILES, VerbAccess.READ, "Workspace files", VerbStatus.BUILT, "Reads text files in the Faraday workspace."),
        VerbEntry("WriteFile", VerbCategory.SANDBOX_FILES, VerbAccess.WRITE, "Workspace files", VerbStatus.BUILT, "Writes text files in the Faraday workspace with approval."),
        VerbEntry("SearchFiles", VerbCategory.SANDBOX_FILES, VerbAccess.READ, "Workspace files", VerbStatus.BUILT, "Searches text files in the Faraday workspace."),
        VerbEntry("ShareFile", VerbCategory.SANDBOX_FILES, VerbAccess.WRITE, "Workspace files", VerbStatus.BUILT, "Shares a workspace file with approval."),

        VerbEntry("Wait", VerbCategory.INTERACTION, VerbAccess.CONTROL, "Phone recipes", VerbStatus.BUILT, "Waits for a set time."),
        VerbEntry("AskUser", VerbCategory.INTERACTION, VerbAccess.CONTROL, "User interaction", VerbStatus.BUILT, "Asks you a question and stops the run."),
        VerbEntry("RequestConfirmation", VerbCategory.INTERACTION, VerbAccess.CONTROL, "User approval", VerbStatus.BUILT, "Requests your approval before an action."),
        VerbEntry("HandToUser", VerbCategory.INTERACTION, VerbAccess.CONTROL, "User interaction", VerbStatus.BUILT, "Returns control to you."),
        VerbEntry("HandleObstacle", VerbCategory.INTERACTION, VerbAccess.CONTROL, "User interaction", VerbStatus.BUILT, "Records an obstacle and stops the run."),
        VerbEntry("EndNotDone", VerbCategory.INTERACTION, VerbAccess.CONTROL, "User interaction", VerbStatus.BUILT, "Stops the run and reports that it is unfinished."),

        VerbEntry("KnowledgeSearch", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "Knowledge", VerbStatus.BUILT, "Searches available knowledge."),
        VerbEntry("KnowledgeRead", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "Knowledge", VerbStatus.BUILT, "Reads available knowledge."),
        VerbEntry("SkillSearch", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "Skills", VerbStatus.BUILT, "Searches available skills."),
        VerbEntry("SkillRead", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "Skills", VerbStatus.BUILT, "Reads an available skill."),
        VerbEntry("SkillSave", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.WRITE, "Skills", VerbStatus.BUILT, "Saves a skill."),
        VerbEntry("MemorySearch", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "Memory", VerbStatus.BUILT, "Searches saved memory."),
        VerbEntry("MemorySave", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.WRITE, "Memory", VerbStatus.BUILT, "Saves information to memory."),
        VerbEntry("ProfileEdit", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.WRITE, "Profile", VerbStatus.BUILT, "Edits approved profile fields."),
        VerbEntry("HistoryRead", VerbCategory.KNOWLEDGE_MEMORY, VerbAccess.READ, "Conversation history", VerbStatus.BUILT, "Reads conversation history."),

        VerbEntry("ScheduleTask", VerbCategory.SCHEDULING_AGENTS_SETTINGS, VerbAccess.WRITE, "Scheduling", VerbStatus.BUILT, "Schedules a task."),
        VerbEntry("SpawnAgent", VerbCategory.SCHEDULING_AGENTS_SETTINGS, VerbAccess.CONTROL, "Task queue", VerbStatus.BUILT, "Queues an approved task."),
        VerbEntry("SettingsList", VerbCategory.SCHEDULING_AGENTS_SETTINGS, VerbAccess.READ, "Phone settings", VerbStatus.BUILT, "Lists supported phone settings."),
        VerbEntry("SettingsSet", VerbCategory.SCHEDULING_AGENTS_SETTINGS, VerbAccess.WRITE, "Phone settings", VerbStatus.BUILT, "Changes torch, brightness, or volume with approval.")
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
