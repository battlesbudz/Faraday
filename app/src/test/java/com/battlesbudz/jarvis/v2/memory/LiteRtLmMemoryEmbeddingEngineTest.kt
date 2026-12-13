package com.battlesbudz.jarvis.v2.memory

import com.battlesbudz.jarvis.v2.diagnostics.EngineBackendLog
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Contract tests for the production LiteRT-LM binding. The native runtime cannot
 * run in JVM tests (it loads the LiteRT-LM native library), so the runtime is
 * faked at the [EmbeddingRuntimeFactory] seam; everything above that seam —
 * presence checks, the SHA-256 integrity gate, lazy single creation, width
 * validation, failure latching — is the real binding code. The final test runs
 * the indexer live through the real binding against a real ledger.
 */
class LiteRtLmMemoryEmbeddingEngineTest {
    private var now = 1_700_000_000_000L

    /** A spec small enough to "install" in a test: 128 bytes of fixed content. */
    private val modelBytes = ByteArray(128) { (it * 7 % 251).toByte() }
    private val testSpec = EmbeddingModelSpec(
        id = "embeddinggemma-2-text-270m",
        fileName = "test-model.litertlm",
        downloadUrl = "https://example.invalid/test-model.litertlm",
        expectedSha256 = sha256Hex(modelBytes),
        downloadBytes = modelBytes.size.toLong(),
        outputDimension = 768,
        storedDimension = 256,
    )

    private object NoTransfer : EmbeddingTransfer {
        override suspend fun download(
            url: String,
            temporary: File,
            expectedSha256: String?,
            onProgress: (Long, Long) -> Unit,
        ) = Unit
    }

    private class FakeRuntime(
        private val width: Int = 768,
        private val failOnEmbedCall: Int = -1,
    ) : EmbeddingRuntime {
        var embedCalls = 0
        var closed = false
        override fun embed(text: String): FloatArray {
            embedCalls++
            if (embedCalls == failOnEmbedCall) throw IllegalStateException("native boom")
            val raw = FloatArray(width)
            if (width > 2) {
                raw[0] = (text.hashCode() % 89 + 100).toFloat()
                raw[1] = text.length.toFloat()
                raw[2] = 1f
            }
            return raw
        }
        override fun close() { closed = true }
    }

    private class Harness(
        val runtime: FakeRuntime = FakeRuntime(),
    ) {
        val dir: File = Files.createTempDirectory("embedding-engine").toFile()
        val store = EmbeddingModelStore(dir, NoTransfer)
        var createCalls = 0
        var maxInputLength = 0
        var nowMs = 0L
        lateinit var spec: EmbeddingModelSpec
        lateinit var engine: LiteRtLmMemoryEmbeddingEngine

        fun install(bytes: ByteArray) {
            store.fileFor(spec).writeBytes(bytes)
        }
    }

    private fun harness(runtime: FakeRuntime = FakeRuntime(), createError: Exception? = null): Harness {
        val h = Harness(runtime)
        h.spec = testSpec
        h.engine = LiteRtLmMemoryEmbeddingEngine(
            h.store,
            testSpec,
            EmbeddingRuntimeFactory { _, _, maxInputLength ->
                h.createCalls++
                h.maxInputLength = maxInputLength
                createError?.let { throw it }
                runtime
            },
            clockMs = { h.nowMs },
        )
        return h
    }

    private fun backendRecordsForModel(): List<JSONObject> = EngineBackendLog.json().let { array ->
        (0 until array.length()).map { array.getJSONObject(it) }
            .filter { it.getString("modelId") == testSpec.id }
    }

    @Test fun missingModelReportsUnavailableWithReasonAndEmbedThrows() {
        val recordsBefore = backendRecordsForModel().size
        val h = harness()
        assertFalse(h.engine.available)
        assertEquals("Embedding model is not installed.", h.engine.unavailableReason)
        assertThrows(EmbeddingEngineUnavailable::class.java) {
            h.engine.embed("title: none | text: x", EmbeddingRole.DOCUMENT)
        }
        assertEquals(0, h.createCalls)
        assertEquals(recordsBefore, backendRecordsForModel().size)
    }

    @Test fun wrongLengthFileIsNotInstalledAndRuntimeIsNeverCreated() {
        val recordsBefore = backendRecordsForModel().size
        val h = harness()
        h.install(ByteArray(64) { 1 })
        assertFalse(h.engine.available)
        assertThrows(EmbeddingEngineUnavailable::class.java) {
            h.engine.embed("x", EmbeddingRole.DOCUMENT)
        }
        assertEquals(0, h.createCalls)
        assertEquals(recordsBefore, backendRecordsForModel().size)
    }

    @Test fun corruptModelFailsIntegrityBeforeAnyRuntimeCreation() {
        val recordsBefore = backendRecordsForModel().size
        val h = harness()
        h.install(ByteArray(modelBytes.size) { 9 })
        // Presence (length) passes, so the cheap availability check is optimistic;
        // the integrity gate must refuse before the native runtime is created.
        assertTrue(h.engine.available)
        val error = assertThrows(EmbeddingEngineUnavailable::class.java) {
            h.engine.embed("x", EmbeddingRole.DOCUMENT)
        }
        assertTrue(error.message!!.contains("integrity"))
        assertEquals(0, h.createCalls)
        assertEquals(recordsBefore, backendRecordsForModel().size)
        // Not latched: replacing the file with the pinned bytes recovers the engine.
        h.install(modelBytes)
        assertEquals(768, h.engine.embed("x", EmbeddingRole.DOCUMENT).size)
    }

    @Test fun installedModelEmbedsAtModelWidthAndReusesOneRuntime() {
        val recordsBefore = backendRecordsForModel().size
        val h = harness()
        h.install(modelBytes)
        assertTrue(h.engine.available)
        assertNull(h.engine.unavailableReason)
        val first = h.engine.embed("title: none | text: Lives in Watertown", EmbeddingRole.DOCUMENT)
        assertEquals(768, first.size)
        h.engine.embed("task: search result | query: where do I live", EmbeddingRole.QUERY)
        assertEquals(1, h.createCalls)
        assertEquals(2048, h.maxInputLength)
        assertEquals(2, h.runtime.embedCalls)
        val recordsAfter = backendRecordsForModel()
        assertEquals(recordsBefore + 1, recordsAfter.size)
        val created = recordsAfter.last()
        assertEquals("GPU", created.getString("requestedTextBackend"))
        assertEquals("NONE", created.getString("requestedVisionBackend"))
        assertEquals("NONE", created.getString("requestedAudioBackend"))
        assertEquals("INITIALIZED", created.getString("outcome"))
        val matchingLines = EngineBackendLog.lines().filter { it.contains("model=${testSpec.id} ") }
        assertEquals(recordsAfter.size, matchingLines.size)
        assertTrue(matchingLines.last().contains("text=GPU vision=NONE audio=NONE"))
        assertTrue(matchingLines.last().endsWith("result=INITIALIZED"))
    }

    @Test fun memoryPressureReleasesAndCooldownDefersLazyRecreation() {
        val h = harness()
        h.install(modelBytes)
        h.engine.embed("first", EmbeddingRole.QUERY)
        assertEquals(1, h.createCalls)
        h.engine.releaseForMemoryPressure()
        assertTrue(h.runtime.closed)
        assertFalse(h.engine.available)
        assertEquals("Embedding engine cooling down after memory pressure.", h.engine.unavailableReason)
        val blocked = assertThrows(EmbeddingEngineUnavailable::class.java) {
            h.engine.embed("during cooldown", EmbeddingRole.QUERY)
        }
        assertEquals("Embedding engine cooling down after memory pressure.", blocked.message)
        assertEquals(1, h.createCalls)
        h.nowMs += 60_000
        assertTrue(h.engine.available)
        h.engine.embed("after cooldown", EmbeddingRole.QUERY)
        assertEquals(2, h.createCalls)
    }

    @Test fun runtimeStartFailureLatchesAndStopsRetrying() {
        val recordsBefore = backendRecordsForModel().size
        val creationError = IllegalArgumentException("distinctive GPU creation failure")
        val h = harness(createError = creationError)
        h.install(modelBytes)
        val unavailable = assertThrows(EmbeddingEngineUnavailable::class.java) {
            h.engine.embed("x", EmbeddingRole.DOCUMENT)
        }
        assertFalse(h.engine.available)
        assertEquals("Embedding runtime failed to start (IllegalArgumentException).", unavailable.message)
        assertEquals(unavailable.message, h.engine.unavailableReason)
        assertThrows(EmbeddingEngineUnavailable::class.java) { h.engine.embed("x", EmbeddingRole.DOCUMENT) }
        assertEquals(1, h.createCalls)
        val recordsAfter = backendRecordsForModel()
        assertEquals(recordsBefore + 1, recordsAfter.size)
        val failed = recordsAfter.last()
        assertEquals("GPU", failed.getString("requestedTextBackend"))
        assertEquals("NONE", failed.getString("requestedVisionBackend"))
        assertEquals("NONE", failed.getString("requestedAudioBackend"))
        assertEquals("FAILED", failed.getString("outcome"))
        assertEquals("IllegalArgumentException", failed.getString("errorClass"))
        assertEquals("distinctive GPU creation failure", failed.getString("errorMessage"))
        val failureLine = EngineBackendLog.lines().last { it.contains("model=${testSpec.id} ") }
        assertTrue(failureLine.contains("text=GPU vision=NONE audio=NONE"))
        assertTrue(failureLine.endsWith("result=FAILED error=IllegalArgumentException: distinctive GPU creation failure"))
    }

    @Test fun wrongWidthOutputFailsTheEngineInsteadOfFlowingDownstream() {
        val h = harness(runtime = FakeRuntime(width = 256))
        h.install(modelBytes)
        val error = assertThrows(EmbeddingEngineUnavailable::class.java) {
            h.engine.embed("x", EmbeddingRole.DOCUMENT)
        }
        assertTrue(error.message!!.contains("256"))
        assertFalse(h.engine.available)
        assertTrue(h.runtime.closed)
    }

    @Test fun midStreamRuntimeFailureLatchesAfterEarlierSuccesses() {
        val h = harness(runtime = FakeRuntime(failOnEmbedCall = 2))
        h.install(modelBytes)
        assertEquals(768, h.engine.embed("x", EmbeddingRole.DOCUMENT).size)
        assertThrows(EmbeddingEngineUnavailable::class.java) { h.engine.embed("x", EmbeddingRole.DOCUMENT) }
        assertFalse(h.engine.available)
        assertTrue(h.runtime.closed)
    }

    @Test fun indexerGoesLiveThroughTheRealBindingWithAFakeRuntime() {
        val h = harness()
        h.install(modelBytes)
        val service = MemoryEmbeddingService(h.engine, testSpec)
        val ledger = File(Files.createTempDirectory("memory-ledger").toFile(), "memory-os.json")
        val os = MemoryOs(ledger) { now }
        val vectors = FakeVectorStore()
        val indexer = MemoryEmbeddingIndexer(os, vectors, service) { now }

        val record = os.propose(MemoryProposal("Lives in Watertown", MemorySource("a", "manual", now))).memory!!
        assertEquals(MemoryOutcome.APPROVED, os.approve(record.id).outcome)
        os.propose(MemoryProposal("Still pending", MemorySource("b", "manual", now)))

        val report = indexer.sync()
        assertNull(report.error)
        assertTrue(report.engineAvailable)
        assertEquals(1, report.embedded)
        assertEquals(0, report.pending)
        assertEquals(256, vectors.rows[record.id]!!.vector.size)
        assertEquals(
            "Memory embeddings: model=embeddinggemma-2-text-270m dim=256 vectors=1 pending=0 engine=available",
            report.diagnosticsLine(testSpec.id, testSpec.storedDimension, 1),
        )

        val second = indexer.sync()
        assertEquals(0, second.embedded)
        assertEquals(1, second.upToDate)
        assertEquals(1, h.createCalls)
    }

    private class FakeVectorStore : MemoryVectorStore {
        val rows = linkedMapOf<String, MemoryVectorEntry>()
        override fun read(modelId: String) = MemoryVectorStore.Read(rows.values.filter { it.modelId == modelId })
        override fun put(entry: MemoryVectorEntry): Boolean { rows[entry.memoryId] = entry; return true }
        override fun remove(memoryIds: Collection<String>): Boolean { memoryIds.forEach { rows.remove(it) }; return true }
        override fun storedBytes(): Long = rows.values.sumOf { it.vector.size * 4L }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
