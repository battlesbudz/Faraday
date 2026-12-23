package com.battlesbudz.jarvis.v2.chat

import android.content.SharedPreferences
import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.diagnostics.ReplyMetrics
import com.battlesbudz.jarvis.v2.voice.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ConversationMessage(
    val id: String,
    val role: String,
    val text: String,
    val spoken: Boolean = false,
    val callId: String? = null,
    val contextText: String = text,
    val complete: Boolean = true,
    val attachment: ChatAttachment? = null,
    val actions: List<ActionReceipt> = emptyList(),
    /** Original final-input/checkpoint time; call updates retain it across late replacement. */
    val sourceTimestampMs: Long = System.currentTimeMillis(),
    /** Reply-owned timings survive streaming replacements, call sync and process restart. */
    val metrics: ReplyMetrics? = null,
    /** Native/call reply identity; display row IDs may instead use call/index. */
    val sourceReplyId: String? = null
)
data class ActionReceipt(val name: String, val message: String, val succeeded: Boolean)
data class ConversationThread(
    val id: String,
    val messages: List<ConversationMessage> = emptyList(),
    /** Private (incognito) threads are never persisted and never feed memory writes. */
    val isPrivate: Boolean = false,
) {
    val title: String get() = messages.firstOrNull { it.role == "You" }?.text?.take(60) ?: "New conversation"
}

/** One app-owned thread across text, calls, model switches and process recreation. */
class ConversationHistory(private val preferences: SharedPreferences) {
    private val threads = linkedMapOf<String, ConversationThread>()
    private val encodedThreads = mutableMapOf<String, Pair<List<ConversationMessage>, String>>()
    private val _current = MutableStateFlow(ConversationThread(UUID.randomUUID().toString()))
    val current = _current.asStateFlow()
    private var lastProgressSave = 0L
    init {
        runCatching {
            val saved = JSONArray(preferences.getString("threads", "[]"))
            for (i in 0 until saved.length()) {
                val t = saved.getJSONObject(i)
                val entries = t.getJSONArray("messages")
                val messages = (0 until entries.length()).map { n ->
                    val m = entries.getJSONObject(n)
                    ConversationMessage(m.getString("id"), m.getString("role"), m.getString("text"),
                        m.optBoolean("spoken"), m.optString("callId").takeIf { it.isNotBlank() },
                        m.optString("contextText", m.getString("text")), m.optBoolean("complete", true),
                        m.optJSONObject("attachment")?.let { a -> runCatching {
                            ChatAttachment(a.getString("uri"), AttachmentKind.valueOf(a.getString("kind")))
                        }.getOrNull() }, m.optJSONArray("actions")?.let { actions -> (0 until actions.length()).map { i ->
                            actions.getJSONObject(i).let { a -> ActionReceipt(a.getString("name"), a.getString("message"), a.getBoolean("succeeded")) }
                        } }.orEmpty(), m.optLong("sourceTimestampMs", System.currentTimeMillis()),
                        ReplyMetrics.read(m.optJSONObject("metrics")),
                        m.optString("sourceReplyId").takeUnless { it.isBlank() || it == "null" })
                }
                threads[t.getString("id")] = ConversationThread(t.getString("id"), messages)
            }
        }
        _current.value = threads[preferences.getString("active", null)] ?: threads.values.lastOrNull() ?: _current.value
        threads[_current.value.id] = _current.value
    }
    @Synchronized fun list(): List<ConversationThread> = threads.values.toList().asReversed()
    @Synchronized fun newConversation() {
        dropCurrentIfPrivate()
        _current.value = ConversationThread(UUID.randomUUID().toString())
        threads[_current.value.id] = _current.value
        persist()
    }
    /**
     * Start a private (incognito) conversation. The thread lives only in
     * memory: it is never written to disk, and leaving it (or the process)
     * drops it entirely.
     */
    @Synchronized fun newPrivateConversation() {
        dropCurrentIfPrivate()
        _current.value = ConversationThread(UUID.randomUUID().toString(), isPrivate = true)
        threads[_current.value.id] = _current.value
        // Deliberately no persist(): private threads must never touch disk.
    }
    /** True when the current thread is private. */
    @Synchronized fun isCurrentPrivate(): Boolean = _current.value.isPrivate
    /** Leaving a private thread drops it entirely: it lives only in memory. Callers hold the lock. */
    private fun dropCurrentIfPrivate() {
        if (_current.value.isPrivate) threads.remove(_current.value.id)
    }
    @Synchronized fun select(id: String) {
        if (id != _current.value.id) dropCurrentIfPrivate()
        threads[id]?.let { _current.value = it; persist() }
    }
    /**
     * Delete a conversation thread. Returns true if the thread existed and was
     * removed. If the deleted thread was the current one, the newest remaining
     * thread becomes current (or a fresh empty thread if none remain).
     */
    @Synchronized fun deleteConversation(id: String): Boolean {
        val removed = threads.remove(id) != null
        if (!removed) return false
        if (_current.value.id == id) {
            val next = threads.values.lastOrNull() ?: ConversationThread(UUID.randomUUID().toString())
            threads[next.id] = next
            _current.value = next
        }
        persist()
        return true
    }
    @Synchronized fun appendUser(text: String, attachment: ChatAttachment? = null): String {
        val id = UUID.randomUUID().toString()
        replace(_current.value.copy(messages = _current.value.messages + ConversationMessage(id, "You", text,
            spoken = attachment?.kind == AttachmentKind.AUDIO,
            contextText = text + (attachment?.let { "\n[${it.kind.name.lowercase()} attached to this message]" } ?: ""), attachment = attachment)))
        return id
    }
    /** Append a user message to an explicit thread without changing current selection. */
    @Synchronized fun appendUserTo(threadId: String, text: String, attachment: ChatAttachment? = null): String? {
        val thread = threads[threadId] ?: return null
        val id = UUID.randomUUID().toString()
        replace(thread.copy(messages = thread.messages + ConversationMessage(id, "You", text,
            spoken = attachment?.kind == AttachmentKind.AUDIO,
            contextText = text + (attachment?.let { "\n[${it.kind.name.lowercase()} attached to this message]" } ?: ""), attachment = attachment)))
        return id
    }

    @Synchronized fun updateReply(threadId: String, id: String, text: String, complete: Boolean,
        actions: List<ActionReceipt> = emptyList()) {
        val thread = threads[threadId] ?: return
        val prior = thread.messages.firstOrNull { it.id == id }
        val savedActions = if (actions.isEmpty()) prior?.actions.orEmpty() else actions
        val receiptText = savedActions.joinToString(" ") { it.message }
        val visible = if (receiptText.isBlank() || text.contains(receiptText)) text
            else listOf(text, receiptText).filter { it.isNotBlank() }.joinToString("\n")
        val message = ConversationMessage(id, "Jarvis", visible, complete = complete,
            contextText = if (complete) visible else receiptText, actions = savedActions,
            sourceTimestampMs = prior?.sourceTimestampMs ?: System.currentTimeMillis(), metrics = (prior?.metrics ?: ReplyMetrics.unavailable).withOutputText(visible))
        val index = thread.messages.indexOfFirst { it.id == id }
        val entries = thread.messages.toMutableList()
        if (index < 0) entries += message else entries[index] = message
        replace(thread.copy(messages = entries), complete)
    }
    @Synchronized fun updateReplyMetrics(threadId: String, id: String, durable: Boolean = true, transform: (ReplyMetrics) -> ReplyMetrics) {
        val (thread, index, entries) = mutableEntries(threadId, id) ?: return
        entries[index] = entries[index].copy(metrics = transform(entries[index].metrics ?: ReplyMetrics.unavailable))
        replace(thread.copy(messages = entries), durable = durable)
    }

    @Synchronized fun recordReplyAction(threadId: String, id: String, receipt: ActionReceipt) {
        val (thread, index, entries) = mutableEntries(threadId, id) ?: return
        val prior = entries[index]
        val actions = prior.actions + receipt // the runner, not receipt values, decides replay deduplication.
        val visible = listOf(prior.text, receipt.message).filter { it.isNotBlank() }.joinToString("\n")
        entries[index] = prior.copy(text = visible, contextText = actions.joinToString(" ") { it.message }, actions = actions,
            metrics = (prior.metrics ?: ReplyMetrics.unavailable).withOutputText(visible))
        replace(thread.copy(messages = entries))
    }

    /** Call snapshots replace their own entries, including late playback receipts; never duplicate them. */
    @Synchronized fun syncCall(call: VoiceCallRecord) {
        val threadId = call.conversationId ?: return
        val thread = threads[threadId] ?: return
        val messages = call.transcript.mapIndexed { index, entry ->
            ConversationMessage("${call.id}:$index", entry.role, entry.text, entry.role == "You" && entry.origin == TranscriptOrigin.SPOKEN, call.id,
                entry.forConversation()?.text.orEmpty(), entry.complete, sourceTimestampMs = entry.timestampMs,
                metrics = entry.metrics, sourceReplyId = entry.replyId)
        }
        val first = thread.messages.indexOfFirst { it.callId == call.id }
        val entries = thread.messages.filterNot { it.callId == call.id }.toMutableList()
        entries.addAll(if (first < 0) entries.size else first.coerceAtMost(entries.size), messages)
        replace(thread.copy(messages = entries), call.endedAtMs != null || call.transcript.lastOrNull()?.complete == true)
    }
    /** Older calls have no thread ID; import once when explicitly opened for text continuation. */
    @Synchronized fun openCall(call: VoiceCallRecord) {
        val id = call.conversationId ?: "legacy:${call.id}"
        val existing = threads.containsKey(id)
        if (!existing) threads[id] = ConversationThread(id)
        _current.value = threads.getValue(id)
        // Existing linked threads already receive authoritative store snapshots. A stale
        // history-screen selection must not roll back a late playback receipt.
        if (!existing) syncCall(call.copy(conversationId = id))
        persist()
    }
    @Synchronized fun removeCall(callId: String) {
        threads.values.toList().forEach { thread ->
            if (thread.messages.any { it.callId == callId })
                replace(thread.copy(messages = thread.messages.filterNot { it.callId == callId }))
        }
    }
    @Synchronized fun context(excludingCall: String? = null): List<ChatEntry> = context(_current.value.id, excludingCall)

    @Synchronized fun context(threadId: String, excludingCall: String? = null): List<ChatEntry> =
        threads[threadId]?.messages.orEmpty().filter { (excludingCall == null || it.callId != excludingCall) && it.contextText.isNotBlank() }
            .takeLast(128).map { ChatEntry(it.role, it.contextText) }

    /** Prompt context strictly before a message already appended for a queued turn. */
    @Synchronized fun contextBefore(threadId: String, messageId: String): List<ChatEntry> {
        val messages = threads[threadId]?.messages.orEmpty()
        val end = messages.indexOfFirst { it.id == messageId }.let { if (it < 0) messages.size else it }
        return messages.take(end).filter { it.contextText.isNotBlank() }.takeLast(128)
            .map { ChatEntry(it.role, it.contextText) }
    }

    /**
     * Keeps visible history but fences pre-mutation prompt context by stable text IDs and original
     * call-entry timestamps. A late checkpoint of old call audio stays excluded, while a new final
     * utterance in that still-active call remains available.
     */
    @Synchronized fun markMemoryContextCutoff(durable: Boolean = false): Boolean {
        var succeeded = true
        val now = System.currentTimeMillis()
        threads.values.forEach { thread ->
            val directIds = thread.messages.filter { it.callId == null }.map { it.id }
            val calls = thread.messages.mapNotNull { it.callId }.distinct().associateWith { now }
            val value = org.json.JSONObject().put("messages", org.json.JSONArray(directIds))
                .put("calls", org.json.JSONObject(calls))
            val edit = preferences.edit().putString("memory_cutoff:${thread.id}", value.toString())
            if (durable) succeeded = edit.commit() && succeeded else edit.apply()
        }
        return succeeded
    }

    @Synchronized fun contextAfterMemoryCutoff(excludingCall: String? = null): List<ChatEntry> {
        val thread = _current.value
        val cutoff = runCatching { org.json.JSONObject(preferences.getString("memory_cutoff:${thread.id}", "{}")) }
            .getOrDefault(org.json.JSONObject())
        val directIds = cutoff.optJSONArray("messages")?.let { array ->
            (0 until array.length()).mapTo(linkedSetOf()) { array.getString(it) }
        }.orEmpty()
        val calls = cutoff.optJSONObject("calls")
        return thread.messages.filter { message ->
            val callCutoff = message.callId?.let { calls?.optLong(it, Long.MIN_VALUE) } ?: Long.MIN_VALUE
            (message.callId == null && message.id !in directIds) ||
                (message.callId != null && message.sourceTimestampMs > callCutoff)
        }.filter { (excludingCall == null || it.callId != excludingCall) && it.contextText.isNotBlank() }
            .takeLast(128).map { ChatEntry(it.role, it.contextText) }
    }

    private fun mutableEntries(threadId: String, id: String) =
        threads[threadId]?.let { thread ->
            val index = thread.messages.indexOfFirst { it.id == id }
            if (index < 0) null else Triple(thread, index, thread.messages.toMutableList())
        }

    private fun replace(thread: ConversationThread, durable: Boolean = true) {
        threads[thread.id] = thread
        if (_current.value.id == thread.id) _current.value = thread
        val now = System.currentTimeMillis()
        if (!thread.isPrivate && (durable || now - lastProgressSave >= 500)) { persist(); lastProgressSave = now }
    }
    private fun persist() {
        // Private threads are ephemeral: never written to disk.
        val durableThreads = threads.values.filter { !it.isPrivate }
        val activeId = _current.value.id.takeIf { id -> durableThreads.any { it.id == id } }
            ?: durableThreads.lastOrNull()?.id
        val encoded = durableThreads.map { thread ->
            encodedThreads[thread.id]?.takeIf { it.first == thread.messages }?.second ?: run {
                val messages = JSONArray()
                thread.messages.forEach { m -> messages.put(JSONObject().put("id", m.id).put("role", m.role)
                    .put("text", m.text).put("spoken", m.spoken).put("callId", m.callId)
                    .put("contextText", m.contextText).put("complete", m.complete).put("sourceTimestampMs", m.sourceTimestampMs)
                    .put("metrics", m.metrics?.json()).put("sourceReplyId", m.sourceReplyId)
                    .put("attachment", m.attachment?.let { JSONObject().put("uri", it.uri).put("kind", it.kind.name) })
                    .put("actions", JSONArray().also { actions -> m.actions.forEach { action -> actions.put(JSONObject().put("name", action.name).put("message", action.message).put("succeeded", action.succeeded)) } })) }
                JSONObject().put("id", thread.id).put("messages", messages).toString().also {
                    encodedThreads[thread.id] = thread.messages to it
                }
            }
        }
        val durableIds = durableThreads.mapTo(hashSetOf()) { it.id }
        encodedThreads.keys.retainAll(durableIds)
        preferences.edit().putString("active", activeId).putString("threads", encoded.joinToString(prefix = "[", postfix = "]", separator = ",")).apply()
    }
}

/** Observe persisted/coalesced snapshots, never activity callbacks or provisional ASR hypotheses. */
class ConversationVoiceCallStore(private val delegate: VoiceCallStore, private val history: ConversationHistory) : VoiceCallStore {
    override fun list() = delegate.list()
    override fun save(call: VoiceCallRecord) { delegate.save(call); history.syncCall(call) }
    override fun delete(callId: String) { delegate.delete(callId); history.removeCall(callId) }
}
