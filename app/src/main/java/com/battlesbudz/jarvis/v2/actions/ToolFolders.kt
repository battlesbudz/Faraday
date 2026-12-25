package com.battlesbudz.jarvis.v2.actions

/** Fixed model-visible bundles selected once for each classified turn. */
enum class ToolFolder { CHAT, PHONE, MEDIA, VISION, BROWSE, SANDBOX, FAILOPEN_ALL }

/** Folder membership is deliberately layered over MobileToolCatalog.all()'s runtime gates. */
object ToolFolders {
    /**
     * Membership order follows likelihood of use, most likely first: models read long inputs unevenly,
     * with primacy/recency advantage and a weaker middle, so ordering is free accuracy. If a folder grows
     * past ~30 tools, consider likelihood shortlisting; any narrowing must happen before the session exists,
     * never through staged model generations.
     */
    private val membership = linkedMapOf(
        ToolFolder.PHONE to listOf("open_app", "run_recipe", "navigate", "open_website", "open_settings", "screen_tap",
            "screen_type", "screen_scroll", "create_reminder", "show_schedule", "post_notification", "read_battery"),
        ToolFolder.MEDIA to listOf("media_control", "set_volume"),
        ToolFolder.VISION to listOf("screen_observe"),
        ToolFolder.BROWSE to listOf("web_search", "web_fetch", "browse_open", "browse_read", "browse_click",
            "browse_fill", "browse_submit", "browse_back", "browse_forward", "browse_handoff", "browse_login",
            "browse_keep_open"),
        ToolFolder.SANDBOX to listOf("run_in_sandbox"),
    )
    private val playback = Regex("(?i)\\b(play|pause|resume|stop|skip|next track|previous track|volume)\\b")
    private val visualQuestion = Regex("(?i)\\b(what can you see|what am i looking at|what is on (?:the )?screen|what's on (?:the )?screen|look at (?:this|the screen)|describe (?:this|the screen))\\b")

    /** Pure picker; nullable classification is kept distinct from a READ/CHAT verdict. */
    fun pick(classificationPresent: Boolean, classificationLabel: String?, actIntended: Boolean, toolsOffered: Boolean,
             plannedTool: String?, visualFrame: Boolean, transcript: String?,
             classificationCold: Boolean = false): ToolFolder {
        plannedTool?.let(::folderForTool)?.let { plannedFolder ->
            if (plannedFolder != ToolFolder.BROWSE || filter(plannedFolder).isNotEmpty()) return plannedFolder
        }
        if ((!classificationPresent || classificationCold) && transcript == null) return ToolFolder.FAILOPEN_ALL
        if (!classificationCold && (actIntended || toolsOffered && classificationLabel.equals("ACT", ignoreCase = true))) {
            if (playback.containsMatchIn(transcript.orEmpty())) return ToolFolder.MEDIA
            return ToolFolder.PHONE
        }
        if (visualFrame || visualQuestion.containsMatchIn(transcript.orEmpty())) return ToolFolder.VISION
        return ToolFolder.CHAT
    }

    fun folderForTool(name: String): ToolFolder? = membership.entries.firstOrNull { name in it.value }?.key

    fun names(folder: ToolFolder): Set<String> = when (folder) {
        ToolFolder.CHAT -> emptySet()
        ToolFolder.FAILOPEN_ALL -> MobileToolCatalog.all().mapTo(linkedSetOf()) { it.name }
        else -> membership[folder].orEmpty().toCollection(linkedSetOf())
    }

    /** Filter an already gated catalog without re-opening any runtime gate. */
    fun filter(folder: ToolFolder, gatedTools: List<MobileToolCatalog.Tool> = MobileToolCatalog.all()): List<MobileToolCatalog.Tool> {
        if (folder == ToolFolder.FAILOPEN_ALL) return gatedTools
        val available = gatedTools.associateBy { it.name }
        return membership[folder].orEmpty().mapNotNull(available::get)
    }

    internal fun declaredNames(folder: ToolFolder,
                               gatedTools: List<MobileToolCatalog.Tool> = MobileToolCatalog.all()): Set<String> =
        filter(folder, gatedTools).mapTo(linkedSetOf()) { it.name }

    internal fun allFixedMembershipNames(): List<String> = membership.values.flatten()
}
