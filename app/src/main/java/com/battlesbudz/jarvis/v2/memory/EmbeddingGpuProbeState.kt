package com.battlesbudz.jarvis.v2.memory

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Round 2 follows the initialize-time deaths in every round-1 GPU variant. The ordered matrix
 * bisects loading path, cache location, global benchmark flag, thread, modelFd, and GPU-stack-first.
 */
internal data class EmbeddingGpuProbeVariant(
    val id: String,
    val maxInputLength: Int?,
    val cache: Boolean,
    val backend: String = "GPU",
    val cacheLocation: String = "cacheDir",
    val benchmarkFlag: Boolean = false,
    val mainThread: Boolean = false,
    val modelFd: Boolean = false,
    val afterGemma: Boolean = false,
) {
    fun summary(): String = buildString {
        append("maxInputLength=").append(maxInputLength ?: "omitted")
        append(",cache=").append(if (cache) "fresh-$cacheLocation" else "null")
        append(",activation=default,backend=").append(if (backend == "CPU") "CPU-CONTROL (diagnostic only)" else backend)
        if (benchmarkFlag) append(",benchmarkFlag=true")
        if (mainThread) append(",thread=main")
        if (modelFd) append(",modelSource=modelFd")
        if (afterGemma) append(",afterGemma=gpu-initialized")
    }
}

internal object EmbeddingGpuProbeMatrix {
    const val VERSION = "embedding-gpu-matrix-2"
    val variants = listOf(
        EmbeddingGpuProbeVariant("cpu-control-len1024-cache", 1024, true, backend = "CPU"),
        EmbeddingGpuProbeVariant("gpu-len128-cache", 128, true),
        EmbeddingGpuProbeVariant("gpu-len1024-filescache", 1024, true, cacheLocation = "filesDir/models/embedding-gpu-probe"),
        EmbeddingGpuProbeVariant("gpu-benchmark-flag-len1024-cache", 1024, true, benchmarkFlag = true),
        EmbeddingGpuProbeVariant("gpu-main-thread-len1024-cache", 1024, true, mainThread = true),
        EmbeddingGpuProbeVariant("gpu-modelfd-len1024-cache", 1024, true, modelFd = true),
        EmbeddingGpuProbeVariant("gpu-after-gemma-len1024-cache", 1024, true, afterGemma = true),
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
