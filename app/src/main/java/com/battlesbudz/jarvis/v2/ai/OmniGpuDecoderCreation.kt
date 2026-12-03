package com.battlesbudz.jarvis.v2.ai

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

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
 * Diagnostic build wart accepted openly: a timed-out attempt's thread may
 * stay wedged inside native create for the life of the process. It is a
 * daemon, so it cannot keep the process alive; its late result is closed by
 * its own thread and never used. The next variant creates a second decoder
 * while the wedged one may still hold GPU resources. The prep log makes each
 * attempt's fate visible, and a timeout is never presented as success.
 */
internal object OmniGpuDecoderCreation {
    /**
     * Each native create keeps the former 120-second CREATE_TIMEOUT_MS budget.
     * Kernel compilation for a graph this size may legitimately take tens of
     * seconds, and build 2092 was still silent at 103 seconds; a full bound per
     * variant separates a slow compile from a create that never returns.
     */
    const val ATTEMPT_TIMEOUT_MS = 120_000L

    fun <T : AutoCloseable> createFirst(
        variants: List<OmniGpuVariant>,
        attemptTimeoutMs: Long,
        onStage: (String) -> Unit,
        create: (OmniGpuVariant) -> T,
    ): Pair<T, OmniGpuVariant> {
        variants.forEachIndexed { index, variant ->
            val attempt = index + 1
            val abandoned = AtomicBoolean(false)
            val executor = Executors.newSingleThreadExecutor { task ->
                Thread(task, "Jarvis-Omni-GpuAttempt-${variant.id}").apply { isDaemon = true }
            }
            onStage("stage1=decoderGpuAttemptStarted id=${variant.id} attempt=$attempt/${variants.size} options=${variant.summary}")
            val startedAt = System.nanoTime()
            val future = executor.submit(Callable<T?> {
                val value = create(variant)
                if (abandoned.get()) {
                    runCatching { value.close() }
                    onStage("stage1=decoderGpuAttemptLateReturnClosed id=${variant.id}")
                    null
                } else {
                    value
                }
            })
            try {
                // A null is impossible here: the only callable path that returns
                // null is marked abandoned after this caller has timed out.
                val value = checkNotNull(future.get(attemptTimeoutMs, TimeUnit.MILLISECONDS)) {
                    "GPU attempt returned null before timeout"
                }
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                onStage("stage1=decoderGpuAttemptCreated id=${variant.id} elapsedMs=$elapsedMs")
                onStage("stage1=decoderGpuVariantSelected id=${variant.id}")
                executor.shutdown()
                return value to variant
            } catch (failure: ExecutionException) {
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                val cause = failure.cause ?: failure
                onStage("stage1=decoderGpuAttemptFailed id=${variant.id} elapsedMs=$elapsedMs reason=${cause.javaClass.simpleName}:${cause.message ?: "unknown"}")
                executor.shutdown()
            } catch (failure: TimeoutException) {
                abandoned.set(true)
                executor.shutdownNow()
                onStage("stage1=decoderGpuAttemptTimedOut id=${variant.id} boundMs=$attemptTimeoutMs")
            } catch (failure: InterruptedException) {
                abandoned.set(true)
                executor.shutdownNow()
                Thread.currentThread().interrupt()
                throw failure
            } catch (failure: Throwable) {
                executor.shutdownNow()
                throw failure
            }
        }
        throw IllegalStateException(
            "GPU language model could not be created: all ${variants.size} GPU creation variants failed or timed out. The per-attempt outcomes are in the Omni prep log in diagnostics.",
        )
    }
}
