package com.battlesbudz.jarvis.v2.ai

import com.google.ai.edge.litert.CompiledModel
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OmniGpuDecoderCreationTest {
    private class FakeRunner : AutoCloseable {
        @Volatile var closed = false
        override fun close() { closed = true }
    }

    private fun variants() = OmniGpuDecoderVariants.list(File("test-gpu-cache"), "test-key")

    @Test fun processDiedAttemptIsRecordedAndSequenceAdvances() {
        val variants = variants().take(3)
        val events = mutableListOf<String>()
        val runner = FakeRunner()
        val created = mutableListOf<OmniGpuVariant>()
        val probe = object : OmniGpuAttemptProbe {
            override fun probe(variant: OmniGpuVariant, timeoutMs: Long, onStage: (String) -> Unit) =
                when (variant) {
                    variants[0] -> { events += "probe:${variant.id}"; OmniGpuAttemptOutcome.ProcessDied("exitReason=low_memory status=0 pssKb=1 rssKb=2") }
                    variants[1] -> { events += "probe:${variant.id}"; OmniGpuAttemptOutcome.Created(50) }
                    else -> error("unexpected probe ${variant.id}")
                }
        }

        val selected = OmniGpuDecoderCreation.createFirst(variants, 120_000, events::add, probe) { variant ->
            created += variant
            runner
        }

        assertSame(runner, selected.first)
        assertSame(variants[1], selected.second)
        assertEquals(listOf(variants[1]), created)
        assertTrue(events.indexOfFirst { it.contains("decoderGpuAttemptStarted id=${variants[0].id}") } < events.indexOf("probe:${variants[0].id}"))
        assertTrue(events.any { it.contains("decoderGpuAttemptProcessDied id=${variants[0].id} exitReason=low_memory status=0 pssKb=1 rssKb=2") })
        assertTrue(events.any { it.contains("decoderGpuProbeCreated id=${variants[1].id} elapsedMs=50") })
        assertTrue(events.any { it.contains("decoderGpuVariantSelected id=${variants[1].id}") })
    }

    @Test fun firstSuccessWinsInDeclaredOrder() {
        val variants = variants().take(3)
        val events = mutableListOf<String>()
        val probed = mutableListOf<OmniGpuVariant>()
        val runner = FakeRunner()
        val probe = object : OmniGpuAttemptProbe {
            override fun probe(variant: OmniGpuVariant, timeoutMs: Long, onStage: (String) -> Unit): OmniGpuAttemptOutcome {
                events += "probe:${variant.id}"
                probed += variant
                return if (variant == variants[0]) OmniGpuAttemptOutcome.Failed("IllegalStateException:rejected", 12)
                else OmniGpuAttemptOutcome.Created(50)
            }
        }

        val selected = OmniGpuDecoderCreation.createFirst(variants, 120_000, events::add, probe) { runner }

        assertSame(variants[1], selected.second)
        assertEquals(listOf(variants[0], variants[1]), probed)
        assertFalse(events.any { it == "probe:${variants[2].id}" })
        assertTrue(events.any { it == "stage1=decoderGpuAttemptFailed id=${variants[0].id} elapsedMs=12 reason=IllegalStateException:rejected" })
    }

    @Test fun timeoutIsRecordedAndSequenceAdvances() {
        val variants = variants().take(2)
        val events = mutableListOf<String>()
        val runner = FakeRunner()
        val probe = object : OmniGpuAttemptProbe {
            override fun probe(variant: OmniGpuVariant, timeoutMs: Long, onStage: (String) -> Unit) =
                if (variant == variants[0]) OmniGpuAttemptOutcome.TimedOut(120_000)
                else OmniGpuAttemptOutcome.Created(50)
        }

        val selected = OmniGpuDecoderCreation.createFirst(variants, 120_000, events::add, probe) { runner }

        assertSame(variants[1], selected.second)
        assertTrue(events.any { it == "stage1=decoderGpuAttemptTimedOut id=${variants[0].id} boundMs=120000" })
    }

    @Test fun allAttemptsDeadThrowsTheHonestErrorWithEveryOutcomeRecorded() {
        val variants = variants()
        val events = mutableListOf<String>()
        var createInvoked = false
        val probe = object : OmniGpuAttemptProbe {
            override fun probe(variant: OmniGpuVariant, timeoutMs: Long, onStage: (String) -> Unit): OmniGpuAttemptOutcome {
                events += "probe:${variant.id}"
                return OmniGpuAttemptOutcome.ProcessDied("exitInfo=unavailable")
            }
        }

        val failure = runCatching {
            OmniGpuDecoderCreation.createFirst(variants, 120_000, events::add, probe) {
                createInvoked = true
                FakeRunner()
            }
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message?.startsWith("GPU language model could not be created") == true)
        assertTrue(failure?.message?.contains("probe process") == true)
        assertFalse(createInvoked)
        variants.forEach { variant ->
            assertEquals(1, events.count { it.contains("decoderGpuAttemptStarted id=${variant.id}") })
            assertEquals(1, events.count { it.contains("decoderGpuAttemptProcessDied id=${variant.id}") })
        }
    }

    @Test fun realBuildFailureAfterProbeSuccessPropagates() {
        val variants = variants().take(2)
        val failure = IllegalStateException("main build exploded")
        val probed = mutableListOf<OmniGpuVariant>()
        val probe = object : OmniGpuAttemptProbe {
            override fun probe(variant: OmniGpuVariant, timeoutMs: Long, onStage: (String) -> Unit): OmniGpuAttemptOutcome {
                probed += variant
                return OmniGpuAttemptOutcome.Created(50)
            }
        }

        val actual = runCatching {
            OmniGpuDecoderCreation.createFirst(variants, 120_000, {}, probe) { throw failure }
        }.exceptionOrNull()

        assertSame(failure, actual)
        assertEquals(listOf(variants[0]), probed)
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
