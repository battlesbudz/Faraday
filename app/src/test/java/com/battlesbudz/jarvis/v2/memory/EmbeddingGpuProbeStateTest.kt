package com.battlesbudz.jarvis.v2.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class EmbeddingGpuProbeStateTest {
    @Test fun matrixTwoHasExactOrderedControlAndGpuVariants() {
        assertEquals(listOf(
            "cpu-control-len1024-cache", "gpu-len128-cache", "gpu-len1024-filescache",
            "gpu-benchmark-flag-len1024-cache", "gpu-main-thread-len1024-cache",
            "gpu-modelfd-len1024-cache", "gpu-after-gemma-len1024-cache",
        ), EmbeddingGpuProbeMatrix.variants.map { it.id })
        assertEquals("embedding-gpu-matrix-2", EmbeddingGpuProbeMatrix.VERSION)
        assertEquals(listOf(1024, 128, 1024, 1024, 1024, 1024, 1024), EmbeddingGpuProbeMatrix.variants.map { it.maxInputLength })
        assertTrue(EmbeddingGpuProbeMatrix.variants.all { it.cache })
        assertEquals(1, EmbeddingGpuProbeMatrix.variants.count { it.backend == "CPU" })
        assertEquals("CPU-CONTROL (diagnostic only)", EmbeddingGpuProbeMatrix.variants.first().summary().substringAfter("backend=").substringBefore(","))
        assertTrue(EmbeddingGpuProbeMatrix.variants.drop(1).all { it.backend == "GPU" && it.summary().contains("backend=GPU") })
        assertTrue(EmbeddingGpuProbeMatrix.variants.first().summary().contains("maxInputLength=1024,cache=fresh-cacheDir"))
        assertTrue(EmbeddingGpuProbeMatrix.variants[1].summary().contains("maxInputLength=128"))
        assertTrue(EmbeddingGpuProbeMatrix.variants[2].summary().contains("cache=fresh-filesDir/models/embedding-gpu-probe"))
        assertTrue(EmbeddingGpuProbeMatrix.variants[3].summary().contains("benchmarkFlag=true"))
        assertTrue(EmbeddingGpuProbeMatrix.variants[4].summary().contains("thread=main"))
        assertTrue(EmbeddingGpuProbeMatrix.variants[5].summary().contains("modelSource=modelFd"))
        assertTrue(EmbeddingGpuProbeMatrix.variants[6].summary().contains("afterGemma=gpu-initialized"))
        val oldFingerprint = "1+2|${EmbeddingModelCatalog.default.id}|${EmbeddingModelCatalog.default.expectedSha256}|embedding-gpu-matrix-1"
        val newFingerprint = "1+2|${EmbeddingModelCatalog.default.id}|${EmbeddingModelCatalog.default.expectedSha256}|${EmbeddingGpuProbeMatrix.VERSION}"
        assertFalse(EmbeddingGpuProbeState.isCompleteFor(EmbeddingGpuProbeState(status = "complete", fingerprint = oldFingerprint), newFingerprint))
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
