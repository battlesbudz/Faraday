package com.battlesbudz.jarvis.v2.diagnostics

import android.content.SharedPreferences
import org.json.JSONArray
import com.battlesbudz.jarvis.v2.actions.SecretRedactor

class DiagnosticRecorder(
    private val preferences: SharedPreferences,
    private val buildLabel: String = "unknown"
) {
    private val inferencePrompts = ArrayDeque<String>()
    private val entries = mutableListOf<String>()
    private val important = mutableListOf<String>()
    private val summaries = mutableListOf<String>()
    private val turnEvidence = linkedMapOf<String, String>()
    /**
     * Separate ring for app-control / tool / speaker events. On build 2328
     * the 48-entry summaries ring evicted the Facebook/Faraday turns before
     * export, leaving no evidence of what happened. Timing chatter in the
     * other rings can no longer evict these.
     */
    private val actionEvents = mutableListOf<String>()

    /** Conversation the live session's call belongs to; null for non-call sessions. */
    private var sessionConversationId: String? = null

    /**
     * Latest completed call per conversation, in archive order (oldest first):
     * when a call session ends, its snapshot moves here under its conversation
     * so Copy Diagnostics can still return that conversation's call after
     * later calls in other conversations have taken over the live session.
     */
    private val callArchive = linkedMapOf<String, String>()

    /** Separate retention: timing chatter cannot evict or truncate the model input. */
    fun recordInferencePrompt(entry: String) = synchronized(entries) {
        val safe = SecretRedactor.scrub(entry)
        inferencePrompts.addLast("atMs=${System.currentTimeMillis()}\n$safe")
        while (inferencePrompts.size > 48) inferencePrompts.removeFirst()
        preferences.edit().putString("diagnostics_inference_prompts",
            JSONArray().also { array -> inferencePrompts.forEach(array::put) }.toString()).apply()
    }

    private fun recordActionEventLocked(entry: String) {
        val safe = SecretRedactor.scrub(entry)
        if (!isActionEvent(safe)) return
        actionEvents.add("atMs=${System.currentTimeMillis()}\n${safe.take(700)}")
        while (actionEvents.size > MAX_ACTION_EVENTS) actionEvents.removeAt(0)
        val saved = JSONArray().also { array -> actionEvents.forEach(array::put) }
        preferences.edit().putString("diagnostics_action_events", saved.toString()).apply()
    }

    fun recordTurnEvidence(turn: String, category: String, entry: String) = synchronized(entries) {
        val safeTurn = SecretRedactor.scrub(turn)
        val safeCategory = SecretRedactor.scrub(category)
        val safeEntry = SecretRedactor.scrub(entry)
        recordActionEventLocked("$safeCategory $safeEntry")
        turnEvidence["$safeTurn/$safeCategory"] = "turn=$safeTurn $safeCategory atMs=${System.currentTimeMillis()}\n${safeEntry.take(1500)}"
        while (turnEvidence.keys.map { it.substringBefore('/') }.distinct().size > 32) {
            val oldest = turnEvidence.keys.first().substringBefore('/')
            turnEvidence.keys.removeAll { it.substringBefore('/') == oldest }
        }
        val saved = org.json.JSONObject().also { obj -> turnEvidence.forEach { (key, value) -> obj.put(key, value) } }
        preferences.edit().putString("diagnostics_turn_evidence", saved.toString()).apply()
    }
    private var sessionLabel = "Previous app runtime (may include earlier calls or chat)"

    fun startSession(label: String) = startSession(label, null)

    fun startSession(label: String, conversationId: String?) {
        archiveCurrentCall()
        synchronized(entries) {
            sessionLabel = "$label recordedByBuild=$buildLabel startedAtMs=${System.currentTimeMillis()}"
            sessionConversationId = conversationId
            inferencePrompts.clear()
            entries.clear()
            important.clear()
            summaries.clear()
            turnEvidence.clear()
            actionEvents.clear()
            val editor = preferences.edit().remove("diagnostics_inference_prompts").remove("diagnostics_turn_evidence").remove("diagnostics_summaries").remove("diagnostics_important").remove("diagnostics_action_events").putString("diagnostics_session", sessionLabel)
                .putString("diagnostics_call_archive", archivedCallsJson())
                .putString("diagnostics", "[]")
            if (conversationId == null) editor.remove("diagnostics_session_conversation")
            else editor.putString("diagnostics_session_conversation", conversationId)
            editor.apply()
        }
    }

    /**
     * The outgoing session, when it was a voice call, becomes its
     * conversation's retained latest call before the new session clears the
     * live collections. Retention stays bounded: one snapshot per
     * conversation, at most [MAX_ARCHIVED_CALLS] conversations.
     */
    private fun archiveCurrentCall() {
        val owner = synchronized(entries) { sessionConversationId } ?: return
        val wasCall = synchronized(entries) { sessionLabel.startsWith(CALL_LABEL_PREFIX) }
        if (!wasCall) return
        val text = snapshot()
        synchronized(entries) {
            callArchive.remove(owner)
            callArchive[owner] = text
            while (callArchive.size > MAX_ARCHIVED_CALLS) callArchive.remove(callArchive.keys.first())
            preferences.edit().putString("diagnostics_call_archive", archivedCallsJson()).apply()
        }
    }

    private fun archivedCallsJson(): String = JSONArray().also { array ->
        callArchive.forEach { (conversation, snapshot) ->
            array.put(org.json.JSONObject().put("conversation", conversation).put("snapshot", snapshot))
        }
    }.toString()

    /**
     * The latest recorded call belonging to [conversationId]: the live
     * session when it is that conversation's call, otherwise the retained
     * snapshot of its most recent completed call. Null when the conversation
     * has no recorded call — never another conversation's call.
     */
    internal fun snapshotForConversation(conversationId: String?): String? {
        if (conversationId == null) return null
        if (isLiveCallFor(conversationId)) return snapshot()
        return synchronized(entries) { callArchive[conversationId] }
    }

    /** True when the live session is [conversationId]'s own in-progress call. */
    fun isLiveCallFor(conversationId: String?): Boolean = synchronized(entries) {
        conversationId != null && conversationId == sessionConversationId &&
            sessionLabel.startsWith(CALL_LABEL_PREFIX)
    }

    /** Copy Diagnostics body for the open conversation: its call, or the plain no-call line. */
    internal fun exportForConversation(conversationId: String?): String =
        snapshotForConversation(conversationId) ?: NO_CALL_RECORDED_MESSAGE

    fun restore(): List<String> {
        val stored = preferences.getString("diagnostics", null).orEmpty()
        val restored = if (stored.isBlank()) {
            emptyList()
        } else {
            runCatching {
                val array = JSONArray(stored)
                (0 until array.length())
                    .map { array.getString(it) }
                    .filter { it.isNotBlank() }
                    .takeLast(256)
            }.getOrElse {
                stored.split("\n\n").filter { it.isNotBlank() }.takeLast(256)
            }
        }
        synchronized(entries) {
            inferencePrompts.clear()
            runCatching {
                val saved = JSONArray(preferences.getString("diagnostics_inference_prompts", "[]"))
                ((saved.length() - 48).coerceAtLeast(0) until saved.length()).forEach { inferencePrompts.addLast(saved.getString(it)) }
            }
            sessionLabel = preferences.getString("diagnostics_session", null) ?: sessionLabel
            sessionConversationId = preferences.getString("diagnostics_session_conversation", null)
            callArchive.clear()
            runCatching {
                val saved = JSONArray(preferences.getString("diagnostics_call_archive", "[]"))
                (0 until saved.length()).forEach { index ->
                    val item = saved.getJSONObject(index)
                    callArchive[item.getString("conversation")] = item.getString("snapshot")
                }
                while (callArchive.size > MAX_ARCHIVED_CALLS) callArchive.remove(callArchive.keys.first())
            }
            entries.clear()
            entries.addAll(restored)
            important.clear()
            runCatching {
                val saved = JSONArray(preferences.getString("diagnostics_important", "[]"))
                (0 until saved.length()).map { saved.getString(it).take(1200) }.takeLast(192)
            }.getOrDefault(emptyList()).forEach(important::add)
        }
        synchronized(entries) {
            summaries.clear()
            runCatching {
                val saved = JSONArray(preferences.getString("diagnostics_summaries", "[]"))
                (0 until saved.length()).map { saved.getString(it).take(1200) }.takeLast(192)
            }.getOrDefault(emptyList()).forEach(summaries::add)
        }
        synchronized(entries) {
            turnEvidence.clear()
            runCatching {
                val saved = org.json.JSONObject(preferences.getString("diagnostics_turn_evidence", "{}"))
                saved.keys().asSequence().toList().takeLast(256).forEach { key -> turnEvidence[key] = saved.getString(key).take(1700) }
            }
        }
        synchronized(entries) {
            actionEvents.clear()
            runCatching {
                val saved = JSONArray(preferences.getString("diagnostics_action_events", "[]"))
                (0 until saved.length()).map { saved.getString(it).take(700) }.takeLast(MAX_ACTION_EVENTS)
            }.getOrDefault(emptyList()).forEach(actionEvents::add)
        }
        return restored
    }

    /**
     * Live section appended to every [snapshot], supplied by the composition root
     * (JarvisRuntime binds the memory-embeddings probe). It is computed at snapshot
     * time, so an export always carries current values instead of a state stamped
     * when some earlier event happened to be recorded; both standard Copy
     * Diagnostics assembly sites build on [snapshot], so both inherit it. A
     * failing probe degrades to the plain snapshot rather than breaking the export.
     */
    @Volatile var liveSection: (() -> String?)? = null

    internal fun snapshot(): String {
        val body = synchronized(entries) {
            "Running build: $buildLabel\n$sessionLabel\n\nExact Gemma prompt submissions (latest 48; includes drafts and retries):\n${inferencePrompts.joinToString("\n\n")}\n\nRetained turn evidence (up to 32 turns):\n${turnEvidence.values.joinToString("\n\n")}\n\nApp-control, tool and speaker events (whole session, up to $MAX_ACTION_EVENTS):\n${actionEvents.joinToString("\n\n")}\n\nTiming and recognition summaries:\n${summaries.joinToString("\n\n")}\n\nCall actions and turns:\n${important.joinToString("\n\n")}\n\nRecent audio events:\n" + entries.takeLast(256).joinToString("\n\n")
                .ifBlank { "No runtime events in this session yet." }
        }
        val backendLines = EngineBackendLog.lines().ifEmpty { listOf("none recorded") }
        val backendSection = "Engine backend creations (latest 32):\n${backendLines.joinToString("\n")}"
        val section = runCatching { liveSection?.invoke() }.getOrNull()?.takeIf { it.isNotBlank() }
        return SecretRedactor.scrub(buildString {
            append(body).append("\n\n").append(backendSection)
            if (section != null) append("\n\n").append(section)
        })
    }

    // The share-safe twin of the internal raw snapshot.
    fun redactedTraceExport(): String = TraceExport.traceExport(snapshot(), System.currentTimeMillis())

    /**
     * Structured twin of [snapshot] for the Save diagnostics export: the same
     * sections and the same entry strings, as genuine JSON (build, generation
     * time, session, and one array per snapshot section) instead of flattened
     * text. The live section rides as its own field, exactly as the text
     * export appends it.
     */
    internal fun snapshotJson(): org.json.JSONObject {
        val section = runCatching { liveSection?.invoke() }.getOrNull()?.takeIf { it.isNotBlank() }
        val snapshot = synchronized(entries) {
            org.json.JSONObject().apply {
                put("build", buildLabel)
                put("generatedAtMs", System.currentTimeMillis())
                put("session", sessionLabel)
                put("inferencePrompts", JSONArray().also { array -> inferencePrompts.forEach(array::put) })
                put("turnEvidence", JSONArray().also { array -> turnEvidence.values.forEach(array::put) })
                put("actionEvents", JSONArray().also { array -> actionEvents.forEach(array::put) })
                put("summaries", JSONArray().also { array -> summaries.forEach(array::put) })
                put("callActionsAndTurns", JSONArray().also { array -> important.forEach(array::put) })
                put("recentAudioEvents", JSONArray().also { array -> entries.takeLast(256).forEach(array::put) })
                put("engineBackends", EngineBackendLog.json())
                put("liveSection", section ?: org.json.JSONObject.NULL)
            }
        }
        return scrubJson(snapshot) as org.json.JSONObject
    }

    /** Scrub leaf strings while preserving the JSON tree and its escaping. */
    private fun scrubJson(value: Any?): Any? = when (value) {
        is String -> SecretRedactor.scrub(value)
        is org.json.JSONObject -> org.json.JSONObject().also { safe ->
            value.keys().forEach { key -> safe.put(key, scrubJson(value.opt(key))) }
        }
        is JSONArray -> JSONArray().also { safe ->
            for (index in 0 until value.length()) safe.put(scrubJson(value.opt(index)))
        }
        else -> value
    }

    fun recordPreviousProcessExit(context: android.content.Context) {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching {
            val manager = context.getSystemService(android.app.ActivityManager::class.java) ?: return
            val exit = manager.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                .firstOrNull { it.pid != android.os.Process.myPid() } ?: return
            if (exit.timestamp <= preferences.getLong("previous_process_exit_at", 0)) return
            val reason = when (exit.reason) {
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
                android.app.ApplicationExitInfo.REASON_CRASH -> "managed_crash"
                android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
                android.app.ApplicationExitInfo.REASON_ANR -> "not_responding"
                else -> "reason_${exit.reason}"
            }
            val exitSummary = SecretRedactor.scrub("Previous Android process exit (not the current call): " +
                    "atMs=${exit.timestamp} reason=$reason status=${exit.status} " +
                    "pssKb=${exit.pss} rssKb=${exit.rss} description=${exit.description?.take(1000)}")
            preferences.edit().putLong("previous_process_exit_at", exit.timestamp)
                .putString("previous_process_exit", exitSummary)
                .apply()
        }
    }

    fun recordSummary(entry: String) = recordBounded(summaries, 192, "diagnostics_summaries", entry)

    fun recordImportant(entry: String) = recordBounded(important, 192, "diagnostics_important", entry)

    private fun recordBounded(list: MutableList<String>, cap: Int, key: String, entry: String) {
        val safe = SecretRedactor.scrub(entry)
        synchronized(entries) {
            recordActionEventLocked(safe)
            list.add("atMs=${System.currentTimeMillis()}\n${safe.take(1200)}")
            while (list.size > cap) list.removeAt(0)
            val saved = JSONArray().also { array -> list.forEach(array::put) }
            preferences.edit().putString(key, saved.toString()).apply()
        }
    }

    fun record(entry: String) {
        val safe = SecretRedactor.scrub(entry)
        synchronized(entries) {
            recordActionEventLocked(safe)
            entries.add("atMs=${System.currentTimeMillis()}\n${safe.take(1_200)}")
            while (entries.size > 256) entries.removeAt(0)
            val persisted = JSONArray().also { array ->
                entries.takeLast(256).forEach(array::put)
            }.toString()
            preferences.edit().putString("diagnostics", persisted).apply()
        }
    }

    companion object {
        /** Copy Diagnostics result when the open conversation has no recorded call. */
        const val NO_CALL_RECORDED_MESSAGE = "No call recorded for this conversation."

        private const val CALL_LABEL_PREFIX = "Voice Call "
        private const val MAX_ARCHIVED_CALLS = 8
        const val MAX_ACTION_EVENTS = 512

        private val ACTION_EVENT_MARKERS = listOf(
            "speaker_gate", "front door", "operated", "tool plan", "tool response",
            "toolcall", "tool call", "action route", "action turn", "app launch",
            "launch_verify", "early_prep", "taskended", "action_blocked",
            "action_refused", "open_app", "generation tool policy", "recipe",
        )

        fun isActionEvent(entry: String): Boolean {
            val lower = entry.lowercase()
            return ACTION_EVENT_MARKERS.any { it in lower }
        }
    }
}
