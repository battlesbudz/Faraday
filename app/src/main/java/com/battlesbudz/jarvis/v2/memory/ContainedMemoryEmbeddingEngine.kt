package com.battlesbudz.jarvis.v2.memory

/** Main-process guard for this diagnostic build: no request can invoke the native runtime. */
internal class ContainedMemoryEmbeddingEngine(
    private val store: EmbeddingModelStore,
    private val spec: EmbeddingModelSpec = EmbeddingModelCatalog.default,
) : MemoryEmbeddingEngine {
    override val modelId: String = spec.id
    override val available: Boolean = false
    override val unavailableReason: String
        get() = store.fileFor(spec).let { if (it.isFile && it.length() == spec.downloadBytes) CONTAINED else MODEL_MISSING }

    override fun embed(text: String, role: EmbeddingRole): FloatArray =
        throw EmbeddingEngineUnavailable(unavailableReason ?: CONTAINED)

    companion object {
        const val MODEL_MISSING = "Embedding model is not installed or failed integrity verification."
        const val CONTAINED = "GPU embedding creation is contained in probe processes in this build; see Embedding GPU probe diagnostics. No CPU fallback."
    }
}
