package com.battlesbudz.jarvis.v2.ai

import com.google.ai.edge.litert.CompiledModel
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OmniGpuDecoderCreationTest {
    private class FakeRunner : AutoCloseable {
        @Volatile var closed = false
        override fun close() { closed = true }
    }

    private fun variants() = OmniGpuDecoderVariants.list(File("test-gpu-cache"), "test-key")

    @Test fun firstSuccessWinsInDeclaredOrder() {
        val variants = variants().take(3)
        val invoked = mutableListOf<OmniGpuVariant>()
        val stages = mutableListOf<String>()
        val runner = FakeRunner()

        val selected = OmniGpuDecoderCreation.createFirst(variants, 1_000, stages::add) { variant ->
            invoked += variant
            if (variant == variants[0]) error("delegate rejected")
            runner
        }

        assertSame(runner, selected.first)
        assertSame(variants[1], selected.second)
        assertEquals(listOf(variants[0], variants[1]), invoked)
        assertTrue(stages.any { it.contains("decoderGpuAttemptFailed id=${variants[0].id}") })
        assertTrue(stages.any { it.contains("decoderGpuVariantSelected id=${variants[1].id}") })
    }

    @Test fun timeoutAbandonsAttemptAndProceeds() {
        val variants = variants().take(2)
        val release = CountDownLatch(1)
        val lateRunner = FakeRunner()
        val stages = mutableListOf<String>()

        val selected = OmniGpuDecoderCreation.createFirst(variants, 150, stages::add) { variant ->
            if (variant == variants[0]) {
                try {
                    check(release.await(10, TimeUnit.SECONDS)) { "late create safeguard expired" }
                } catch (interrupted: InterruptedException) {
                    check(release.await(10, TimeUnit.SECONDS)) { "late create safeguard expired" }
                }
                lateRunner
            } else {
                FakeRunner()
            }
        }

        assertSame(variants[1], selected.second)
        assertTrue(stages.any { it.contains("decoderGpuAttemptTimedOut id=${variants[0].id}") })
        release.countDown()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!lateRunner.closed && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue("late result was not closed", lateRunner.closed)
    }

    @Test fun allVariantsFailThrowsTheHonestError() {
        val variants = variants().take(3)
        val invoked = mutableListOf<OmniGpuVariant>()

        val failure = runCatching {
            OmniGpuDecoderCreation.createFirst(variants, 1_000, {}) { variant ->
                invoked += variant
                error("rejected ${variant.id}")
            }
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message?.startsWith("GPU language model could not be created") == true)
        assertEquals(variants, invoked)
    }

    @Test fun variantListIntegrity() {
        val serializationDir = Files.createTempDirectory("omni-gpu-cache-").toFile()
        val variants = OmniGpuDecoderVariants.list(serializationDir, "test-key")

        assertEquals(6, variants.size)
        assertEquals(
            listOf("fp16-qfc-cache", "fp16-qfc-opencl", "fp16-qfc-opengl", "fp16acc-qfc", "fp16-noqfc", "default-qfc"),
            variants.map { it.id },
        )
        assertEquals(variants.size, variants.map { it.id }.toSet().size)
        variants.forEach { variant ->
            assertEquals(true, variant.gpuOptions.serializeProgramCache)
            assertEquals(serializationDir.absolutePath, variant.gpuOptions.serializationDir)
            assertEquals("test-key", variant.gpuOptions.modelCacheKey)
            assertSame(variant.gpuOptions, OmniGpuDecoderVariants.optionsFor(variant).gpuOptions)
        }
        assertEquals(CompiledModel.GpuOptions.Backend.OPENCL, variants[1].gpuOptions.backend)
        assertEquals(false, variants[4].gpuOptions.allowSrcQuantizedFcConvOps)
        assertEquals(null, variants[5].gpuOptions.precision)
        assertEquals(CompiledModel.GpuOptions.Precision.FP16_WITH_FP32_ACCUM, variants[3].gpuOptions.precision)
    }
}
