package com.battlesbudz.jarvis.v2.voice

import java.io.File
import org.json.JSONObject

/** Phonon live events are segment scoped: a partial replaces only the active segment. */
class PhononTranscriber internal constructor(
    private val directory: File,
    private val live: Boolean = true,
    private val log: (String) -> Unit = {},
    modelSession: VoiceModelSession? = null,
    private val backend: PhononBackend = JniPhononBackend,
) : StreamingTranscriber {
    private val key = directory.absolutePath
    private val lease = modelSession?.phonon?.acquire(key) { loadModel() }
    private val model = lease?.value ?: loadModel()
    private var healthy = true
    private var closed = false
    private val clip = RollingAudioBuffer(AudioFormat(16_000), maxDurationMs = 15 * 60_000L)
    private val speechGate = ExternalSpeechGate.completePhrase()
    private val finalized = mutableListOf<String>()
    private var partial = ""
    private var streamFinished = false
    private var sealedTranscript = ""
    private var firstPartialMs: Long? = null
    private var audioMs = 0L
    private var decodeMs = 0L
    private var partialEvents = 0
    private var finalEvents = 0
    private var failureClass = "none"
    private var finalMs: Long? = null
    private var stream = 0L
    private var firstAudioAt: Long? = null
    init {
        if (live) try {
            stream = backend.open(model).also { check(it != 0L) { "Phonon stream open failed" } }
        } catch (t: Throwable) {
            if (lease != null) lease.finish(false) else backend.freeModel(model)
            throw t
        }
    }
    private val modelInfo = runCatching { JSONObject(backend.describe(model)).let {
        "runtime=${(backend as? JniPhononBackend)?.runtime() ?: "fake"} kernel=${it.optString("kernel", "unknown")} " +
            "threads=${it.optInt("threads", 0)} frontend=${it.optString("frontend", "unknown")}"
    } }.getOrDefault("runtime=unknown kernel=unknown threads=unknown frontend=unknown")

    private fun loadModel(): Long = backend.load(directory.absolutePath).also { check(it != 0L) { "Phonon model load failed" } }

    override val noTextSilenceMs: Long = 900
    override val segmentSoftLimitMs: Long = 27_000
    override val segmentHardLimitMs: Long = 30_000
    override val retryEmptyFinal: Boolean = false
    override val completedEndpointCue: CompletedEndpointCue? get() = null
    override fun observeSpeech(speech: Boolean) { if (!live) speechGate.observe(speech) }
    @Synchronized override fun accept(pcm: ByteArray): String = accept(pcm, true)
    @Synchronized override fun accept(pcm: ByteArray, allowPartial: Boolean): String {
        check(!closed)
        check(!streamFinished) { "Phonon stream is already finished" }
        if (pcm.isNotEmpty() && firstAudioAt == null) firstAudioAt = System.nanoTime()
        audioMs += pcm.size / 32L
        if (!live) { clip.append(speechGate.accept(pcm)); return "" }
        val events = try { backend.feed(stream, pcm.toPcm16()) } catch (t: Throwable) { failNative("feed", t) }
        for (event in events) {
            if (event.isEmpty()) continue
            val value = event.substring(1).trim()
            if (event[0] == 'F') { finalEvents++; if (value.isNotEmpty()) finalized += value; partial = "" }
            else { partialEvents++; partial = value; if (firstPartialMs == null) firstPartialMs = elapsedAudioMs() }
        }
        return joinCurrent()
    }
    private fun joinCurrent() = (finalized + listOfNotNull(partial.takeIf { it.isNotBlank() })).joinToString(" ").trim()
    @Synchronized override fun finish(): String {
        check(!closed)
        if (live) {
            if (streamFinished) return sealedTranscript
            val result = try { backend.closeStream(stream) } catch (t: Throwable) { failNative("close", t) }
            partial = ""; finalized.clear()
            if (result.isNotBlank()) finalized += result.trim()
            finalMs = elapsedAudioMs()
            sealedTranscript = finalized.joinToString(" ")
            backend.freeStream(stream); stream = 0L; streamFinished = true
            return sealedTranscript
        }
        val pcm = clip.snapshot()
        if (pcm.isEmpty()) return ""
        return decode(pcm)
    }
    @Synchronized override fun recover(pcm: ByteArray): String = if (pcm.isEmpty()) "" else decode(pcm)
    private fun decode(pcm: ByteArray): String {
        val before = System.nanoTime()
        return try { backend.transcribe(model, pcm.toPcm16()).also { finalMs = elapsedAudioMs() } }
        catch (t: Throwable) { healthy = false; failureClass = stageClass(t); throw t }
        finally { decodeMs += (System.nanoTime() - before) / 1_000_000 }
    }
    private fun failNative(stage: String, cause: Throwable? = null): Nothing {
        healthy = false; failureClass = stage
        throw IllegalStateException("Phonon $stage failed", cause)
    }
    private fun stageClass(t: Throwable): String = when {
        t.message?.contains("load", ignoreCase = true) == true -> "load"
        else -> "decode"
    }
    private fun elapsedAudioMs(): Long = firstAudioAt?.let { (System.nanoTime() - it) / 1_000_000 } ?: 0L
    @Synchronized override fun close() {
        if (closed) return
        try { if (stream != 0L) { backend.freeStream(stream); stream = 0 } }
        finally {
            if (lease != null) lease.finish(healthy) else backend.freeModel(model)
            closed = true; clip.clear(); speechGate.clear()
            log("phonon diagnostics $modelInfo audioMs=$audioMs firstPartialMs=${firstPartialMs ?: -1} " +
                "finalMs=${finalMs ?: -1} decodeMs=$decodeMs partialEvents=$partialEvents finalEvents=$finalEvents failure=$failureClass")
        }
    }
}
