package com.battlesbudz.jarvis.v2.voice

/**
 * Guest prefill for one fresh direct-audio turn. The sealed conversation
 * remains authoritative; any uncertainty closes this session and selects it.
 */
internal class ProvisionalAudioPrefill(
    private val previewUserText: String,
    private val createSession: () -> VoicePrefillSession,
    private val previewIsCurrent: () -> Boolean = { true },
) : AutoCloseable {
    private var session: VoicePrefillSession? = null
    private var nextRow = 0
    private var embeddingWidth: Int? = null
    private var started = false
    private var complete = false
    private var closed = false

    var rowsFed: Int = 0
        private set
    var chunksFed: Int = 0
        private set
    var deadReason: String? = null
        private set
    val isAlive: Boolean
        get() {
            if (started && !complete && !closed && deadReason == null && session != null &&
                !runCatching { previewIsCurrent() }.getOrDefault(false)) fail("preview_context_stale")
            return started && !complete && !closed && deadReason == null && session != null
        }
    val expectedPrompt: String get() = previewUserText
    val nextRowIndex: Int get() = nextRow
    fun previewIsStillCurrent(): Boolean = previewIsCurrent()
    fun matchesSealedShape(totalRows: Int, width: Int): Boolean =
        complete && nextRow == totalRows && embeddingWidth == width

    fun start() {
        if (started || deadReason != null || closed) return
        try {
            check(previewIsCurrent()) { "preview_context_stale" }
            val created = createSession()
            session = created
            created.append(previewUserText)
            started = true
        } catch (error: Throwable) {
            fail(reason("start_failed", error))
        }
    }

    /** Takes ownership of snapshot.values, including when the feeder is already dead. */
    fun onRows(snapshot: RetainedPcmEncoderWorker.ProvisionalRows) {
        val values = snapshot.values
        if (!isAlive) { values.fill(0f); return }
        try {
            require(previewIsCurrent()) { "preview_context_stale" }
            val rowCount = snapshot.totalRows - snapshot.firstRow
            require(snapshot.firstRow == nextRow) { "provisional_row_order" }
            require(rowCount > 0 && values.isNotEmpty() && values.size % rowCount == 0) {
                "provisional_row_shape"
            }
            require(snapshot.totalRows >= snapshot.firstRow + rowCount) { "provisional_total_rows" }
            val width = values.size / rowCount
            require(embeddingWidth == null || embeddingWidth == width) { "provisional_width_changed" }
            embeddingWidth = width
            require(width > 0) { "provisional_width_empty" }
            require(values.size == rowCount * width) { "provisional_row_shape" }
            requireNotNull(session).appendAudioChunk(values, rowCount, width,
                includeBeginMarker = snapshot.firstRow == 0, includeEndMarker = false)
            rowsFed += rowCount
            chunksFed++
            nextRow = snapshot.totalRows
        } catch (error: Throwable) {
            val name = error.message?.substringBefore('\n')
            val shapeReason = name?.takeIf { it in setOf(
                "provisional_row_order", "provisional_row_shape", "provisional_total_rows",
                "provisional_width_changed", "provisional_width_empty", "preview_context_stale") }
            fail(shapeReason ?: reason("provisional_append_failed", error))
        } finally {
            values.fill(0f)
        }
    }

    /** [sealedRows] is the complete row-major tokenCount x embeddingWidth matrix. */
    fun complete(sealedRows: FloatArray, totalRows: Int, embeddingWidth: Int): VoicePrefillSession? {
        if (!isAlive) { sealedRows.fill(0f); return null }
        if (!previewIsCurrent()) {
            sealedRows.fill(0f)
            fail("preview_context_stale")
            return null
        }
        if (this.embeddingWidth != null && this.embeddingWidth != embeddingWidth) {
            sealedRows.fill(0f)
            fail("sealed_width_mismatch")
            return null
        }
        if (totalRows < nextRow) {
            sealedRows.fill(0f)
            fail("sealed_rows_shorter_than_provisional")
            return null
        }
        if (embeddingWidth <= 0 || totalRows < 1 || sealedRows.size != totalRows * embeddingWidth) {
            sealedRows.fill(0f)
            fail("sealed_row_shape")
            return null
        }
        this.embeddingWidth = embeddingWidth
        val remaining = totalRows - nextRow
        if (remaining == 0) {
            sealedRows.fill(0f)
            fail("provisional_end_marker_unplaceable")
            return null
        }
        val tail = sealedRows.copyOfRange(nextRow * embeddingWidth, totalRows * embeddingWidth)
        sealedRows.fill(0f)
        return appendFinalChunk(tail, remaining, embeddingWidth)
    }

    fun disable(reason: String) {
        if (deadReason == null) fail(reason)
    }

    private fun appendFinalChunk(values: FloatArray, rowCount: Int, width: Int): VoicePrefillSession? {
        return try {
            requireNotNull(session).appendAudioChunk(values, rowCount, width,
                includeBeginMarker = nextRow == 0, includeEndMarker = true)
            nextRow += rowCount
            complete = true
            session
        } catch (error: Throwable) {
            fail(reason("final_append_failed", error))
            null
        } finally {
            values.fill(0f)
        }
    }

    private fun fail(reason: String) {
        if (deadReason == null) deadReason = reason
        runCatching { session?.close() }
        session = null
        closed = true
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { session?.close() }
        session = null
    }

    private fun reason(prefix: String, error: Throwable): String =
        "$prefix:${error.message?.substringBefore('\n')?.take(96) ?: error.javaClass.simpleName}"
}
