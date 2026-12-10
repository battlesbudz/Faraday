package com.battlesbudz.jarvis.v2.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class EmbeddingGpuProbeStateTest {
    @Test fun matrixHasExactOrderedGpuVariants() {
        assertEquals(listOf(
            "current-8192-nocache-default", "len1024-nocache-default", "len8192-cache-default",
            "len1024-cache-default", "len1024-cache-float32", "len1024-cache-float16",
            "len-omitted-cache-default", "len512-cache-default",
        ), EmbeddingGpuProbeMatrix.variants.map { it.id })
        assertEquals(listOf(8192, 1024, 8192, 1024, 1024, 1024, null, 512), EmbeddingGpuProbeMatrix.variants.map { it.maxInputLength })
        assertEquals(listOf(false, false, true, true, true, true, true, true), EmbeddingGpuProbeMatrix.variants.map { it.cache })
        assertTrue(EmbeddingGpuProbeMatrix.variants.all { it.summary().contains("backend=GPU") })
        assertEquals(listOf(null, null, null, null, "FLOAT32", "FLOAT16", null, null), EmbeddingGpuProbeMatrix.variants.map { it.activation })
    }

    @Test fun stateRoundTripsCompletionFingerprintAndExitEvidence() {
        val state = EmbeddingGpuProbeState(
            status = "complete", fingerprint = "fp", build = "1+2", startedAt = 10, finishedAt = 20,
            attempts = listOf(EmbeddingGpuProbeAttempt("v", "backend=GPU", "process_died", 90, "initialize_start", "native stop", "native_crash status=11 pssKb=4 rssKb=5")),
        )
        val restored = EmbeddingGpuProbeState.fromJson(state.toJson())
        assertEquals("complete", restored.status)
        assertEquals("fp", restored.fingerprint)
        assertEquals("process_died", restored.attempts.single().outcome)
        val line = restored.diagnostics()
        assertTrue(line.contains("lastStage=initialize_start"))
        assertTrue(line.contains("native_crash status=11"))
        assertTrue(line.contains("fingerprint=fp"))
        assertTrue(EmbeddingGpuProbeState.isCompleteFor(restored, "fp"))
        assertFalse(EmbeddingGpuProbeState.isCompleteFor(restored, "new-fingerprint"))
        assertFalse(EmbeddingGpuProbeState.isCompleteFor(EmbeddingGpuProbeState(status = "running", fingerprint = "fp"), "fp"))
    }

    @Test fun diagnosticsShowsNotRunAndRunningClearlyAndStorePersists() {
        assertTrue(EmbeddingGpuProbeState().diagnostics().contains("status=not_run"))
        assertTrue(EmbeddingGpuProbeState(status = "running", fingerprint = "fp").diagnostics().contains("status=running fingerprint=fp"))
        val file = Files.createTempDirectory("gpu-probe-state").resolve("probe.json").toFile()
        val store = EmbeddingGpuProbeStateStore(file)
        store.write(EmbeddingGpuProbeState(status = "complete", fingerprint = "f"))
        assertEquals("f", store.read().fingerprint)
        file.parentFile.deleteRecursively()
    }

    @Test fun containedEngineStaysUnavailableAndPreservesMissingModelReason() {
        val root = Files.createTempDirectory("gpu-contained").toFile()
        val engine = ContainedMemoryEmbeddingEngine(EmbeddingModelStore(root, EmbeddingTransfer { _, _, _, _ -> error("unused") }))
        assertFalse(engine.available)
        assertEquals(ContainedMemoryEmbeddingEngine.MODEL_MISSING, engine.unavailableReason)
        try { engine.embed("probe", EmbeddingRole.CLASSIFICATION); throw AssertionError("expected unavailable") }
        catch (error: EmbeddingEngineUnavailable) { assertEquals(ContainedMemoryEmbeddingEngine.MODEL_MISSING, error.message) }
        root.deleteRecursively()
    }
}
