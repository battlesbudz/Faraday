package com.battlesbudz.jarvis.v2.voice

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Local text-only transcript journal for the optional always-listening feature. */
internal class AlwaysListeningTranscriptStore(private val file: File, private val nowMs: () -> Long = System::currentTimeMillis) {
    data class Entry(val id: String, val capturedAtMs: Long, val text: String)

    @Synchronized fun append(text: String): Entry? {
        val normalized = text.trim().takeIf(String::isNotEmpty) ?: return null
        val entries = readFresh().toMutableList()
        val entry = Entry(UUID.randomUUID().toString(), nowMs(), normalized)
        entries += entry
        write(entries)
        return entry
    }

    @Synchronized fun recent(): List<Entry> {
        val fresh = readFresh()
        write(fresh)
        return fresh
    }

    @Synchronized fun retrieve(query: String, limit: Int = 4): List<Entry> =
        TranscriptMemoryRetrieval.keyword(recent(), query, limit)

    @Synchronized fun erase() { file.delete() }

    private fun readFresh(): List<Entry> {
        if (!file.isFile) return emptyList()
        val cutoff = nowMs() - RETENTION_MS
        return runCatching {
            val rows = JSONArray(file.readText())
            (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val time = row.optLong("capturedAtMs", -1L)
                val text = row.optString("text").trim()
                if (time < cutoff || time > nowMs() || text.isEmpty()) null
                else Entry(row.optString("id"), time, text)
            }
        }.getOrDefault(emptyList())
    }

    private fun write(entries: List<Entry>) {
        file.parentFile?.mkdirs()
        val rows = JSONArray()
        entries.forEach { entry -> rows.put(JSONObject().put("id", entry.id)
            .put("capturedAtMs", entry.capturedAtMs).put("text", entry.text)) }
        val temporary = File(file.parentFile, ".${file.name}.${UUID.randomUUID()}.tmp")
        try {
            temporary.writeText(rows.toString())
            if (!temporary.renameTo(file)) throw IllegalStateException("Could not save transcript journal")
        } finally { temporary.delete() }
    }

    companion object { const val RETENTION_MS: Long = 30L * 24 * 60 * 60 * 1000 }
}

/** Pure ranking logic; an embedding retriever can be supplied without changing store semantics. */
internal object TranscriptMemoryRetrieval {
    fun keyword(entries: List<AlwaysListeningTranscriptStore.Entry>, query: String, limit: Int = 4): List<AlwaysListeningTranscriptStore.Entry> {
        if (limit <= 0) return emptyList()
        val queryTerms = terms(query)
        if (queryTerms.isEmpty()) return emptyList()
        return entries.mapNotNull { entry ->
            val entryTerms = terms(entry.text)
            val overlap = queryTerms.count { it in entryTerms }
            if (overlap == 0) null else entry to overlap
        }.sortedWith(compareByDescending<Pair<AlwaysListeningTranscriptStore.Entry, Int>> { it.second }
            .thenByDescending { it.first.capturedAtMs })
            .take(limit).map { it.first }
    }

    fun retrieve(entries: List<AlwaysListeningTranscriptStore.Entry>, query: String, limit: Int = 4,
                 embeddingSearch: ((String, List<AlwaysListeningTranscriptStore.Entry>, Int) -> List<AlwaysListeningTranscriptStore.Entry>)? = null) =
        embeddingSearch?.invoke(query, entries, limit) ?: keyword(entries, query, limit)

    private fun terms(text: String) = Regex("[\\p{L}\\p{N}]{3,}").findAll(text.lowercase()).map { it.value }.toSet()
}
