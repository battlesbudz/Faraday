package com.battlesbudz.jarvis.v2.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EngineCreationContractTest {
    private class FakeEngine {
        var closed = false
    }

    @Test fun gpuCreationAttemptsExactlyOnceWithGpuRequested() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val engine = FakeEngine()
        val result = runSingleBackendAttempt(true,
            construct = { gpu -> attempts += gpu; engine },
            initialize = {}, close = { it.closed = true })
        assertSame(engine, result)
        assertEquals(listOf(true), attempts)
        assertFalse(engine.closed)
    }

    @Test fun gpuInitializationFailureClosesAndRethrowsWithoutCpuAttempt() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val engine = FakeEngine()
        val error = IllegalStateException("gpu failed")
        try {
            runSingleBackendAttempt(true,
                construct = { gpu -> attempts += gpu; engine },
                initialize = { throw error }, close = { it.closed = true })
            fail("initialization should fail")
        } catch (actual: IllegalStateException) { assertSame(error, actual) }
        assertEquals(listOf(true), attempts)
        assertTrue(engine.closed)
    }

    @Test fun laterCreationForSameModelStillRequestsGpuAfterFailure() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val error = IllegalStateException("first GPU failure")
        try {
            runSingleBackendAttempt(true, { gpu -> attempts += gpu; FakeEngine() }, { throw error }, { it.closed = true })
        } catch (actual: IllegalStateException) { assertSame(error, actual) }
        runSingleBackendAttempt(true, { gpu -> attempts += gpu; FakeEngine() }, {}, { it.closed = true })
        assertEquals(listOf(true, true), attempts)
    }

    @Test fun cpuCreationMakesOneCpuAttemptAndRethrowsFailure() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val error = IllegalStateException("cpu failed")
        try {
            runSingleBackendAttempt(false, { gpu -> attempts += gpu; FakeEngine() }, { throw error }, { it.closed = true })
            fail("initialization should fail")
        } catch (actual: IllegalStateException) { assertSame(error, actual) }
        assertEquals(listOf(false), attempts)
    }

    @Test fun cancellationDuringInitializationPropagatesAndCloses() = runBlocking {
        val engine = FakeEngine()
        val cancelled = CancellationException("cancelled")
        try {
            runSingleBackendAttempt(true, { engine }, { throw cancelled }, { it.closed = true })
            fail("initialization should cancel")
        } catch (actual: CancellationException) { assertSame(cancelled, actual) }
        assertTrue(engine.closed)
    }

    @Test fun requestedBackendsMatchTheCatalogContract() {
        assertEquals(RequestedEngineBackends(RequestedBackend.GPU, RequestedBackend.GPU, RequestedBackend.CPU),
            requestedEngineBackends(useGpu = true, visionEnabled = true, audioEnabled = true))
        assertEquals(RequestedEngineBackends(RequestedBackend.CPU, RequestedBackend.NONE, RequestedBackend.NONE),
            requestedEngineBackends(useGpu = false, visionEnabled = false, audioEnabled = false))
    }
}
