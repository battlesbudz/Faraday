package com.battlesbudz.jarvis.v2.ai

import com.battlesbudz.jarvis.v2.voice.VoicePrefillSession
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkSubmission
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkWarmState
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/**
 * Gemma 4 text-only session using v0.12.0 incremental prefill.
 * The catalog's pinned E2B/E4B artifacts use a Jinja template, with no legacy
 * Session prompt affixes. Session adds BOS; we supply the no-tool turn delimiters.
 * Recheck this contract before changing models or SDK (see voice pipeline docs).
 */
internal interface VoiceNativeCallback {
    fun onNext(response: String)
    fun onDone()
    fun onError(throwable: Throwable)
}

internal interface VoiceNativeSession : AutoCloseable {
    fun runPrefill(input: List<String>)
    /** Snapshot synthesis: prefill one image into the pending turn. */
    fun runPrefillImage(imageBytes: ByteArray)
    /**
     * Route B: prefill one chunk of a sealed utterance's encoder rows into
     * the pending turn. The begin marker rides only the first chunk and the
     * projected end marker only the last, mirroring the sealed route's
     * single payload. Sessions without the bridge's preprocessed-audio
     * entry throw [UnsupportedOperationException].
     */
    fun runPrefillAudio(rows: FloatArray, tokenCount: Int, embeddingWidth: Int,
                        includeBeginMarker: Boolean, includeEndMarker: Boolean) {
        throw UnsupportedOperationException("This native session cannot accept preprocessed audio")
    }
    fun generateContentStream(input: List<String>, callback: VoiceNativeCallback)
    fun cancelProcess()
    /** Includes native callbacks returning; terminal notification alone is insufficient. */
    fun awaitIdle()
}

internal class LiteRtVoicePrefillSession(private val session: VoiceNativeSession,
    private val benchmarkModelId: String? = null,
    private val benchmarkPurpose: PipelineBenchmarkPurpose = PipelineBenchmarkPurpose.UNKNOWN,
    private val benchmarkSink: (PipelineBenchmarkSubmission) -> Unit = {},
    private val benchmarkInitializationMs: Long? = null,
    private val onBenchmarkNativeWorkStarted: () -> Unit = {},
    private val onInferenceProgress: (InferenceProgress) -> Unit = {}) : VoicePrefillSession {
    private data class AudioChunk(
        val startRow: Int,
        val rowCount: Int,
        val includeBeginMarker: Boolean,
        val includeEndMarker: Boolean,
    )

    private companion object { const val CHUNK_ROWS = 72 }

    private fun planAudioChunks(totalRows: Int, chunkRows: Int = CHUNK_ROWS): List<AudioChunk> {
        require(totalRows >= 1) { "An utterance must produce at least one audio token" }
        require(chunkRows >= 1) { "Chunk size must be positive" }
        val chunks = mutableListOf<AudioChunk>()
        var start = 0
        while (start < totalRows) {
            val count = minOf(chunkRows, totalRows - start)
            chunks += AudioChunk(
                startRow = start,
                rowCount = count,
                includeBeginMarker = start == 0,
                includeEndMarker = start + count == totalRows,
            )
            start += count
        }
        return chunks
    }

    private val accessLock = Any()
    private var nativeBorrowed = false
    private var started = false
    private var closed = false
    private var decoding = false
    private var prefillNanos = 0L
    private var prefillChunks = 0
    private var promptChars = 0
    private var prefillFailure: Throwable? = null
    private var prefillReported = false
    /** Snapshot synthesis: bytes of the one image appended to this turn. */
    private var appendedImageBytes = 0
    /** Route B: audio tokens appended to this turn; at most one payload per turn. */
    private var appendedAudioTokens = 0
    /** Route B: true once a chunk carrying the projected end marker landed. */
    private var audioPayloadComplete = false
    override fun append(text: String) {
        synchronized(accessLock) {
            check(!closed && !decoding && !nativeBorrowed && prefillFailure == null)
            nativeBorrowed = true
        }
        val chunk = (if (!started) "<|turn>user\n" else "") + text
        val began = System.nanoTime()
        promptChars += text.length
        prefillChunks++
        try {
            onBenchmarkNativeWorkStarted()
            session.runPrefill(listOf(chunk))
            started = true
        } catch (error: Throwable) {
            prefillFailure = error
            throw error
        } finally {
            prefillNanos += (System.nanoTime() - began).coerceAtLeast(0)
            synchronized(accessLock) { nativeBorrowed = false }
        }
    }
    /**
     * Snapshot synthesis: the turn's one image, appended after the final
     * text chunk and before [decode], so it lands inside the user turn.
     * Requires a started session (the question's text went first — an
     * image-only turn is not a shape this pipeline submits) and at most
     * one image per session. A native rejection is recorded as the
     * session's prefill failure and thrown, so the caller's fallback can
     * regenerate with the image on the conversation route.
     */
    override fun appendImage(imageBytes: ByteArray) {
        synchronized(accessLock) {
            check(!closed && !decoding && !nativeBorrowed && prefillFailure == null)
            check(started) { "Snapshot image requires the question text to be prefilled first" }
            check(appendedImageBytes == 0) { "Only one snapshot image per turn" }
            nativeBorrowed = true
        }
        val began = System.nanoTime()
        prefillChunks++
        try {
            onBenchmarkNativeWorkStarted()
            session.runPrefillImage(imageBytes)
            appendedImageBytes = imageBytes.size
        } catch (error: Throwable) {
            prefillFailure = error
            throw error
        } finally {
            prefillNanos += (System.nanoTime() - began).coerceAtLeast(0)
            synchronized(accessLock) { nativeBorrowed = false }
        }
    }
    /**
     * Route B (Option B): the turn's sealed audio, appended after the final
     * text and before [decode], in the spike-proven chunk plan (72-row,
     * step-aligned chunks; begin marker on the first, projected end marker
     * on the last). Requires a started session (the turn's text went first —
     * an audio-only turn is not a shape this pipeline submits), no image on
     * the turn, and at most one audio payload per session. A native
     * rejection is recorded as the session's prefill failure and thrown, so
     * the caller's fallback can regenerate on the sealed Conversation route
     * with the same rows.
     */
    override fun appendAudio(rows: FloatArray, tokenCount: Int, embeddingWidth: Int) {
        require(tokenCount >= 1 && embeddingWidth >= 1 && rows.size == tokenCount * embeddingWidth) {
            "Sealed audio rows must be a tokenCount x embeddingWidth matrix"
        }
        synchronized(accessLock) {
            check(!closed && !decoding && !nativeBorrowed && prefillFailure == null)
            check(started) { "Route B audio requires the turn text to be prefilled first" }
            check(appendedImageBytes == 0) { "Route B audio turns never carry a snapshot image" }
            check(appendedAudioTokens == 0) { "Only one audio payload per turn" }
        }
        for (chunk in planAudioChunks(tokenCount)) {
            val slice = rows.copyOfRange(chunk.startRow * embeddingWidth,
                (chunk.startRow + chunk.rowCount) * embeddingWidth)
            appendAudioChunk(slice, chunk.rowCount, embeddingWidth,
                chunk.includeBeginMarker, chunk.includeEndMarker)
        }
    }

    /**
     * Route B (Option A): one chunk of the turn's audio payload, fed in row
     * order as rows become available. Marker discipline is enforced, not
     * assumed: the begin marker must ride the first chunk (and only it), and
     * no chunk may follow the chunk that carried the end marker — so any
     * interleaving of provisional and finalization chunks assembles exactly
     * the payload [appendAudio] would have built in one call. A native
     * rejection is recorded as the session's prefill failure and thrown,
     * poisoning the session like any other failed prefill: a caller feeding
     * provisionally must discard it and answer on the sealed route.
     */
    override fun appendAudioChunk(rows: FloatArray, tokenCount: Int, embeddingWidth: Int,
                                  includeBeginMarker: Boolean, includeEndMarker: Boolean) {
        require(tokenCount >= 1 && embeddingWidth >= 1 && rows.size == tokenCount * embeddingWidth) {
            "Audio chunk rows must be a tokenCount x embeddingWidth matrix"
        }
        synchronized(accessLock) {
            check(!closed && !decoding && !nativeBorrowed && prefillFailure == null)
            check(started) { "Route B audio requires the turn text to be prefilled first" }
            check(appendedImageBytes == 0) { "Route B audio turns never carry a snapshot image" }
            check(!audioPayloadComplete) { "The turn's audio payload is already complete" }
            check(includeBeginMarker == (appendedAudioTokens == 0)) {
                "The begin marker rides only the turn's first audio chunk"
            }
            nativeBorrowed = true
        }
        val began = System.nanoTime()
        prefillChunks++
        try {
            onBenchmarkNativeWorkStarted()
            session.runPrefillAudio(rows, tokenCount, embeddingWidth,
                includeBeginMarker, includeEndMarker)
            appendedAudioTokens += tokenCount
            if (includeEndMarker) audioPayloadComplete = true
        } catch (error: Throwable) {
            prefillFailure = error
            throw error
        } finally {
            prefillNanos += (System.nanoTime() - began).coerceAtLeast(0)
            synchronized(accessLock) { nativeBorrowed = false }
        }
    }
    override suspend fun decode(onToken: (String) -> Unit): GenerationResult {
        currentCoroutineContext().ensureActive()
        synchronized(accessLock) {
            check(started && !closed && !decoding && !nativeBorrowed && prefillFailure == null)
            decoding = true
            nativeBorrowed = true
        }
        // Native v0.12.0 GenerateContentStream calls RunPrefillAsync, which rejects
        // an empty input list. Submit the final turn boundary through that call,
        // exactly once, instead of prefilling it and requesting an empty decode.
        val finalInput = listOf("<turn|>\n<|turn>model\n")
        val began = System.nanoTime()
        val benchmark = NativeInferenceBenchmark(benchmarkModelId, benchmarkPurpose,
            PipelineBenchmarkWarmState.UNKNOWN,
            if (appendedImageBytes > 0) "incremental_image_text"
            else if (appendedAudioTokens > 0) "incremental_audio_text" else "incremental_text",
            imageBytes = appendedImageBytes, initializationMs = benchmarkInitializationMs,
            sink = benchmarkSink)
        val tokens = Channel<String>(Channel.UNLIMITED)
        val ownerJob = currentCoroutineContext()[Job]
        var completed = false
        var first: Long? = null
        val rawFirstReported = java.util.concurrent.atomic.AtomicBoolean(false)
        var events = 0
        var rawChars = 0
        var nativeSubmitMs: Long? = null
        val firstCallbackAt = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE)
        var benchmarkOutcome = PipelineBenchmarkOutcome.ERROR
        var benchmarkError: Throwable? = null
        val text = StringBuilder()
        val visible = GemmaSessionText { chunk ->
            if (chunk.isNotEmpty()) benchmark.measurement.visibleText()
            text.append(chunk); onToken(chunk)
        }
        try {
            try {
                currentCoroutineContext().ensureActive()
                // This is the native submission, after final prefill has completed.
                onInferenceProgress(InferenceProgress(submittedAtMs = System.nanoTime() / 1_000_000))
                val nativeSubmitBeganAt = System.nanoTime()
                benchmark.measurement.submissionStarted(nativeSubmitBeganAt)
                onBenchmarkNativeWorkStarted()
                try { session.generateContentStream(finalInput, object : VoiceNativeCallback {
                    override fun onNext(response: String) {
                        val callbackAt = benchmark.measurement.callback(response.isNotEmpty())
                        firstCallbackAt.compareAndSet(Long.MIN_VALUE, callbackAt)
                        if (response.isNotEmpty() && rawFirstReported.compareAndSet(false, true))
                            onInferenceProgress(InferenceProgress(firstRawTokenAtMs = System.nanoTime() / 1_000_000))
                        tokens.trySend(response)
                    }
                    override fun onDone() { benchmark.measurement.terminal(); tokens.close() }
                    override fun onError(throwable: Throwable) { benchmark.measurement.terminal(); tokens.close(throwable) }
                }) } finally {
                    benchmark.measurement.submitted(nativeSubmitBeganAt)
                    nativeSubmitMs = (System.nanoTime() - nativeSubmitBeganAt) / 1_000_000
                }
            } catch (error: Throwable) { benchmark.measurement.terminal(); throw error }
            for (token in tokens) {
                benchmark.measurement.consumed(token.isNotEmpty())
                if (token.isNotEmpty()) {
                    if (first == null) first = System.nanoTime()
                    events++
                    rawChars += token.length
                    check(rawChars <= 32_000) { "Voice response exceeded the output budget" }
                    visible.accept(token)
                }
            }
            visible.finish()
            benchmark.measurement.consumerDrained()
            completed = true
        } catch (error: Throwable) {
            benchmarkError = error
            benchmarkOutcome = if (error is CancellationException) PipelineBenchmarkOutcome.CANCELLED else PipelineBenchmarkOutcome.ERROR
            throw error
        } finally {
            try {
                withContext(NonCancellable) {
                    var cancelFailure: Throwable? = null
                    if (!completed || ownerJob?.isActive == false) {
                        try { session.cancelProcess() } catch (error: Throwable) { cancelFailure = error }
                    }
                    try { session.awaitIdle() }
                    catch (error: Throwable) {
                        cancelFailure?.takeUnless { it === error }?.let(error::addSuppressed)
                        throw error
                    }
                    cancelFailure?.let { throw it }
                }
                if (completed && ownerJob?.isActive != false) benchmarkOutcome = PipelineBenchmarkOutcome.COMPLETE
                else if (benchmarkError == null) throw CancellationException("Voice turn cancelled while draining")
            } catch (cleanupError: Throwable) {
                if (benchmarkError != null) {
                    if (cleanupError !== benchmarkError) benchmarkError.addSuppressed(cleanupError)
                } else {
                    benchmarkError = cleanupError
                    benchmarkOutcome = if (cleanupError is CancellationException)
                        PipelineBenchmarkOutcome.CANCELLED else PipelineBenchmarkOutcome.ERROR
                    throw cleanupError
                }
            } finally {
                try {
                    tokens.cancel()
                    benchmark.finish(benchmarkOutcome, text.length, promptChars, events,
                        prefillMs = prefillNanos / 1_000_000, prefillChunks = prefillChunks, error = benchmarkError)
                } finally { synchronized(accessLock) { nativeBorrowed = false } }
            }
        }
        val ended = System.nanoTime()
        val estimatedTokens = (text.length + 3) / 4
        val decodeNs = first?.let { ended - it } ?: 0
        return GenerationResult(text.toString(), first?.let { (it - began) / 1_000_000 } ?: -1,
            if (decodeNs > 0) estimatedTokens * 1e9 / decodeNs else null,
            outputTokens = estimatedTokens, totalGenerationTimeMs = (ended - began) / 1_000_000,
            streamEvents = events, nativeSubmitMs = nativeSubmitMs,
            firstCallbackMs = firstCallbackAt.get().takeUnless { it == Long.MIN_VALUE }?.let { (it - began) / 1_000_000 })
    }
    override fun close() {
        synchronized(accessLock) {
            if (closed) return
            check(!nativeBorrowed) { "Native Session borrowers must join before close" }
            nativeBorrowed = true
        }
        try {
            session.close()
            synchronized(accessLock) { closed = true }
        } catch (error: Throwable) {
            prefillFailure = prefillFailure ?: error
            throw error
        } finally {
            try {
                if (!decoding && !prefillReported && (prefillChunks > 0 || prefillFailure != null)) {
                    prefillReported = true
                    NativeInferenceBenchmark(benchmarkModelId, PipelineBenchmarkPurpose.DRAFT,
                        PipelineBenchmarkWarmState.UNKNOWN, "incremental_prefill_only",
                        initializationMs = benchmarkInitializationMs, sink = benchmarkSink).finish(
                        if (prefillFailure == null) PipelineBenchmarkOutcome.CANCELLED else PipelineBenchmarkOutcome.ERROR,
                        outputChars = 0, promptChars = promptChars, streamEvents = 0,
                        prefillMs = prefillNanos / 1_000_000, prefillChunks = prefillChunks, error = prefillFailure,
                        generationAttempted = false)
                }
            } finally { synchronized(accessLock) { nativeBorrowed = false } }
        }
    }
}
