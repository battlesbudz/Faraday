package com.battlesbudz.jarvis.v2.ai

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import java.io.File

/** One named GPU creation configuration for the Omni LM decoder. */
internal class OmniGpuVariant(
    val id: String,
    /** One-line option summary, written verbatim into the prep log. */
    val summary: String,
    val gpuOptions: CompiledModel.GpuOptions,
)

internal object OmniGpuDecoderVariants {
    fun list(serializationDir: File, modelCacheKey: String): List<OmniGpuVariant> {
        fun variant(
            id: String,
            summary: String,
            precision: CompiledModel.GpuOptions.Precision? = null,
            allowSrcQuantizedFcConvOps: Boolean? = null,
            backend: CompiledModel.GpuOptions.Backend? = null,
        ) = OmniGpuVariant(
            id = id,
            summary = summary,
            gpuOptions = CompiledModel.GpuOptions(
                precision = precision,
                allowSrcQuantizedFcConvOps = allowSrcQuantizedFcConvOps,
                backend = backend,
                serializationDir = serializationDir.absolutePath,
                modelCacheKey = modelCacheKey,
                serializeProgramCache = true,
            ),
        )

        return listOf(
            variant(
                "fp16-qfc-cache", "fp16 qfc=true backend=auto cache=on",
                CompiledModel.GpuOptions.Precision.FP16, true,
            ),
            variant(
                "fp16-qfc-opencl", "fp16 qfc=true backend=opencl cache=on",
                CompiledModel.GpuOptions.Precision.FP16, true, CompiledModel.GpuOptions.Backend.OPENCL,
            ),
            variant(
                "fp16-qfc-opengl", "fp16 qfc=true backend=opengl cache=on",
                CompiledModel.GpuOptions.Precision.FP16, true, CompiledModel.GpuOptions.Backend.OPENGL,
            ),
            variant(
                "fp16acc-qfc", "fp16acc qfc=true backend=auto cache=on",
                CompiledModel.GpuOptions.Precision.FP16_WITH_FP32_ACCUM, true,
            ),
            variant(
                "fp16-noqfc", "fp16 qfc=false backend=auto cache=on",
                CompiledModel.GpuOptions.Precision.FP16, false,
            ),
            variant("default-qfc", "precision=default qfc=true backend=auto cache=on", allowSrcQuantizedFcConvOps = true),
        )
    }

    /**
     * The single construction site for decoder options: this decoder is only
     * offered to GPU, with no CPU variant in the list or other options site.
     */
    fun optionsFor(variant: OmniGpuVariant): CompiledModel.Options =
        CompiledModel.Options(Accelerator.GPU).apply { gpuOptions = variant.gpuOptions }
}

/**
 * Each trial constructs the full runner in a disposable probe process; the
 * winning variant is then constructed again in the app process for use by
 * the call. If that second construction dies natively, the prep log still has
 * the probe outcome and the app build's breadcrumbs up to its death. Attempts
 * are strictly sequential and each probe is killed before the next step, so
 * at most one probe-held decoder exists at a time.
 */
internal sealed class OmniGpuAttemptOutcome {
    data class Created(val elapsedMs: Long) : OmniGpuAttemptOutcome()
    data class Failed(val reason: String, val elapsedMs: Long) : OmniGpuAttemptOutcome()
    data class TimedOut(val boundMs: Long) : OmniGpuAttemptOutcome()
    data class ProcessDied(val evidence: String) : OmniGpuAttemptOutcome()
}

internal interface OmniGpuAttemptProbe {
    /**
     * Runs one variant's full LM runner construction in the probe process,
     * streaming its construction stage lines to [onStage]. Returns the
     * classified outcome and never throws for an attempt-level outcome; it
     * may throw [InterruptedException].
     */
    fun probe(variant: OmniGpuVariant, timeoutMs: Long, onStage: (String) -> Unit): OmniGpuAttemptOutcome
}

internal object OmniGpuDecoderCreation {
    /**
     * Each probe keeps the former 120-second CREATE_TIMEOUT_MS budget.
     * Kernel compilation for a graph this size may legitimately take tens of
     * seconds, and build 2092 was still silent at 103 seconds; a full bound per
     * variant separates a slow compile from a create that never returns.
     */
    const val ATTEMPT_TIMEOUT_MS = 120_000L

    fun <T : AutoCloseable> createFirst(
        variants: List<OmniGpuVariant>,
        attemptTimeoutMs: Long,
        onStage: (String) -> Unit,
        probe: OmniGpuAttemptProbe,
        create: (OmniGpuVariant) -> T,
    ): Pair<T, OmniGpuVariant> {
        variants.forEachIndexed { index, variant ->
            val attempt = index + 1
            onStage("stage1=decoderGpuAttemptStarted id=${variant.id} attempt=$attempt/${variants.size} options=${variant.summary}")
            when (val outcome = probe.probe(variant, attemptTimeoutMs, onStage)) {
                is OmniGpuAttemptOutcome.Created -> {
                    onStage("stage1=decoderGpuProbeCreated id=${variant.id} elapsedMs=${outcome.elapsedMs}")
                    val runner = create(variant)
                    onStage("stage1=decoderGpuVariantSelected id=${variant.id}")
                    return runner to variant
                }
                is OmniGpuAttemptOutcome.Failed ->
                    onStage("stage1=decoderGpuAttemptFailed id=${variant.id} elapsedMs=${outcome.elapsedMs} reason=${outcome.reason}")
                is OmniGpuAttemptOutcome.TimedOut ->
                    onStage("stage1=decoderGpuAttemptTimedOut id=${variant.id} boundMs=${outcome.boundMs}")
                is OmniGpuAttemptOutcome.ProcessDied ->
                    onStage("stage1=decoderGpuAttemptProcessDied id=${variant.id} ${outcome.evidence}")
            }
        }
        throw IllegalStateException(
            "GPU language model could not be created: all ${variants.size} GPU creation variants failed, timed out, or died with their probe process. The per-attempt outcomes are in the Omni prep log in diagnostics.",
        )
    }
}
