package com.battlesbudz.jarvis.v2.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class OmniLmPathSelectionTest {
    @Test fun eligibleGpuSuccessDoesNotBuildCpu() {
        var cpuCalled = false
        var fallbackCalled = false

        val selected = OmniLmPathSelection.create(
            gpuEligible = true,
            createGpu = { "gpu-runner" },
            createCpu = { cpuCalled = true; "cpu-runner" },
            onFallback = { fallbackCalled = true },
        )

        assertEquals("gpu-runner", selected.first)
        assertEquals(OmniLmPathSelection.GPU_LABEL, selected.second)
        assertFalse(cpuCalled)
        assertFalse(fallbackCalled)
    }

    @Test fun eligibleGpuFailureReportsExactErrorAndBuildsCpu() {
        val failure = IllegalStateException("GPU delegate rejected graph")
        var reported: Throwable? = null

        val selected = OmniLmPathSelection.create(
            gpuEligible = true,
            createGpu = { throw failure },
            createCpu = { "cpu-runner" },
            onFallback = { reported = it },
        )

        assertEquals("cpu-runner", selected.first)
        assertEquals(OmniLmPathSelection.CPU_LABEL, selected.second)
        assertSame(failure, reported)
    }

    @Test fun ineligiblePathNeverBuildsGpu() {
        var gpuCalled = false

        val selected = OmniLmPathSelection.create(
            gpuEligible = false,
            createGpu = { gpuCalled = true; "gpu-runner" },
            createCpu = { "cpu-runner" },
            onFallback = { error("unexpected fallback") },
        )

        assertEquals("cpu-runner", selected.first)
        assertEquals(OmniLmPathSelection.CPU_LABEL, selected.second)
        assertFalse(gpuCalled)
    }

    @Test fun cpuFailureAfterGpuFailurePropagates() {
        val cpuFailure = IllegalArgumentException("CPU create failed")
        val actual = runCatching {
            OmniLmPathSelection.create(
                gpuEligible = true,
                createGpu = { error("GPU create failed") },
                createCpu = { throw cpuFailure },
                onFallback = {},
            )
        }.exceptionOrNull()

        assertSame(cpuFailure, actual)
    }
}
