package com.battlesbudz.jarvis.v2.diagnostics

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Process-wide record of the backends requested for each LiteRT-LM initialization. */
object EngineBackendLog {
    private const val PREFERENCES_KEY = "engine_backend_records"
    private const val MAX_RECORDS = 32

    enum class Outcome { INITIALIZED, FAILED }

    data class Record(
        val timestampMs: Long,
        val modelId: String,
        val text: String,
        val vision: String,
        val audio: String,
        val outcome: Outcome,
        val errorClass: String? = null,
        val errorMessage: String? = null
    ) {
        fun line(): String = buildString {
            append("engineBackend atMs=$timestampMs model=${modelId.oneLine()} text=$text vision=$vision audio=$audio adapters=CPU(sdk-fixed) result=$outcome")
            if (outcome == Outcome.FAILED) append(" error=${errorClass ?: "Throwable"}: ${errorMessage.orEmpty().oneLine()}")
        }

        private fun String.oneLine() = replace('\n', ' ').replace('\r', ' ')

        fun json(maskString: (String) -> String = { it }): JSONObject = JSONObject().apply {
            put("timestampMs", timestampMs)
            put("modelId", maskString(modelId))
            put("requestedTextBackend", maskString(text))
            put("requestedVisionBackend", maskString(vision))
            put("requestedAudioBackend", maskString(audio))
            put("outcome", outcome.name)
            put("errorClass", errorClass?.let(maskString) ?: JSONObject.NULL)
            put("errorMessage", errorMessage?.let(maskString) ?: JSONObject.NULL)
        }
    }

    private val records = ArrayDeque<Record>()
    private var preferences: SharedPreferences? = null

    @Synchronized
    fun bindAndRestore(preferences: SharedPreferences) {
        this.preferences = preferences
        val restored = runCatching {
            val array = JSONArray(preferences.getString(PREFERENCES_KEY, "[]"))
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                Record(
                    timestampMs = item.getLong("timestampMs"),
                    modelId = item.getString("modelId"),
                    text = item.getString("requestedTextBackend"),
                    vision = item.getString("requestedVisionBackend"),
                    audio = item.getString("requestedAudioBackend"),
                    outcome = Outcome.valueOf(item.getString("outcome")),
                    errorClass = item.optString("errorClass").takeUnless { it.isBlank() || it == "null" },
                    errorMessage = item.optString("errorMessage").takeUnless { it.isBlank() || it == "null" }
                )
            }.takeLast(MAX_RECORDS)
        }.getOrDefault(emptyList())
        if (records.isEmpty()) records.addAll(restored)
        else restored.forEach { record -> if (records.none { it.timestampMs == record.timestampMs && it.modelId == record.modelId }) records.addFirst(record) }
        while (records.size > MAX_RECORDS) records.removeFirst()
        persist()
    }

    @Synchronized
    fun record(modelId: String, text: String, vision: String, audio: String, outcome: Outcome, error: Throwable? = null) {
        records.addLast(Record(System.currentTimeMillis(), modelId, text, vision, audio, outcome,
            error?.javaClass?.simpleName, error?.message))
        while (records.size > MAX_RECORDS) records.removeFirst()
        persist()
    }

    @Synchronized
    fun lines(): List<String> = records.map(Record::line)

    @Synchronized
    fun json(maskString: (String) -> String = { it }): JSONArray = JSONArray().also { array -> records.forEach { array.put(it.json(maskString)) } }

    private fun persist() {
        preferences?.edit()?.putString(PREFERENCES_KEY, json().toString())?.apply()
    }
}
