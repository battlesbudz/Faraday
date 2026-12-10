package com.battlesbudz.jarvis.v2.memory

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The matrix is ordered and versioned because its order is part of the evidence. */
internal data class EmbeddingGpuProbeVariant(
    val id: String,
    val maxInputLength: Int?,
    val cache: Boolean,
    val activation: String? = null,
) {
    fun summary(): String = "maxInputLength=${maxInputLength ?: "omitted"},cache=${if (cache) "fresh" else "null"},activation=${activation ?: "default"},backend=GPU"
}

internal object EmbeddingGpuProbeMatrix {
    const val VERSION = "embedding-gpu-matrix-1"
    val variants = listOf(
        EmbeddingGpuProbeVariant("current-8192-nocache-default", 8192, false),
        EmbeddingGpuProbeVariant("len1024-nocache-default", 1024, false),
        EmbeddingGpuProbeVariant("len8192-cache-default", 8192, true),
        EmbeddingGpuProbeVariant("len1024-cache-default", 1024, true),
        EmbeddingGpuProbeVariant("len1024-cache-float32", 1024, true, "FLOAT32"),
        EmbeddingGpuProbeVariant("len1024-cache-float16", 1024, true, "FLOAT16"),
        EmbeddingGpuProbeVariant("len-omitted-cache-default", null, true),
        EmbeddingGpuProbeVariant("len512-cache-default", 512, true),
    )
}

internal data class EmbeddingGpuProbeAttempt(
    val id: String,
    val config: String,
    val outcome: String = "not_run",
    val elapsedMs: Long? = null,
    val lastStage: String? = null,
    val reason: String? = null,
    val exitEvidence: String? = null,
)

internal data class EmbeddingGpuProbeState(
    val status: String = "not_run",
    val fingerprint: String? = null,
    val build: String? = null,
    val model: String = EmbeddingModelCatalog.default.id,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val reason: String? = null,
    val attempts: List<EmbeddingGpuProbeAttempt> = EmbeddingGpuProbeMatrix.variants.map { EmbeddingGpuProbeAttempt(it.id, it.summary()) },
) {
    fun diagnostics(): String = buildString {
        append("Embedding GPU probe: status=").append(status)
        if (fingerprint != null) append(" fingerprint=").append(fingerprint)
        if (build != null) append(" build=").append(build)
        append(" model=").append(model)
        if (startedAt != null) append(" startedAt=").append(startedAt)
        if (finishedAt != null) append(" finishedAt=").append(finishedAt)
        if (reason != null) append(" reason=").append(clean(reason))
        attempts.forEach { a ->
            append("\n  ").append(a.id).append(" config={").append(a.config).append("} outcome=").append(a.outcome)
            append(" elapsedMs=").append(a.elapsedMs ?: "unknown").append(" lastStage=").append(a.lastStage ?: "none")
            if (a.reason != null) append(" reason=").append(clean(a.reason))
            if (a.exitEvidence != null) append(" exitInfo=").append(clean(a.exitEvidence))
        }
    }

    fun toJson() = JSONObject().put("status", status).put("fingerprint", fingerprint).put("build", build)
        .put("model", model).put("startedAt", startedAt).put("finishedAt", finishedAt).put("reason", reason)
        .put("attempts", JSONArray().also { array -> attempts.forEach { a ->
            array.put(JSONObject().put("id", a.id).put("config", a.config).put("outcome", a.outcome)
                .put("elapsedMs", a.elapsedMs).put("lastStage", a.lastStage).put("reason", a.reason).put("exitEvidence", a.exitEvidence))
        } })

    companion object {
        fun fromJson(o: JSONObject) = EmbeddingGpuProbeState(
            status = o.optString("status", "not_run"), fingerprint = o.optString("fingerprint").ifBlank { null },
            build = o.optString("build").ifBlank { null }, model = o.optString("model", EmbeddingModelCatalog.default.id),
            startedAt = o.takeIf { it.has("startedAt") && !it.isNull("startedAt") }?.optLong("startedAt"),
            finishedAt = o.takeIf { it.has("finishedAt") && !it.isNull("finishedAt") }?.optLong("finishedAt"),
            reason = o.optString("reason").ifBlank { null }, attempts = o.optJSONArray("attempts")?.let { array ->
                (0 until array.length()).map { i -> array.getJSONObject(i).let { a -> EmbeddingGpuProbeAttempt(
                    a.optString("id"), a.optString("config"), a.optString("outcome", "not_run"),
                    a.takeIf { it.has("elapsedMs") && !it.isNull("elapsedMs") }?.optLong("elapsedMs"),
                    a.optString("lastStage").ifBlank { null }, a.optString("reason").ifBlank { null }, a.optString("exitEvidence").ifBlank { null }) }
            } } ?: emptyList(),
        )
        fun isCompleteFor(state: EmbeddingGpuProbeState, fingerprint: String): Boolean =
            state.status == "complete" && state.fingerprint == fingerprint
        internal fun clean(value: String) = value.replace(Regex("\\s+"), " ").trim().take(200)
    }
}

internal class EmbeddingGpuProbeStateStore(private val file: File) {
    @Synchronized fun read(): EmbeddingGpuProbeState = runCatching {
        if (!file.isFile) EmbeddingGpuProbeState() else EmbeddingGpuProbeState.fromJson(JSONObject(file.readText()))
    }.getOrDefault(EmbeddingGpuProbeState())
    @Synchronized fun write(state: EmbeddingGpuProbeState) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeText(state.toJson().toString())
        if (!temporary.renameTo(file)) { file.delete(); check(temporary.renameTo(file)) { "Unable to persist GPU probe evidence" } }
    }
}
