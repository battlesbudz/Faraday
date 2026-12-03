package com.battlesbudz.jarvis.v2.voice

import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicBoolean

interface InterruptionKeywordDetector : AutoCloseable {
    val ready: Boolean
    val lastHitEvidence: String get() = "unavailable"
    val diagnosticSummary: String get() = "unavailable"
    fun accept(pcm: ByteArray): String?
}

/** Acoustic admission and retained PCM feeder. It has no transcript input or stop authority. */
class PauseGateAudioInput(
    private val input: AudioInput,
    private val createKeyword: () -> InterruptionKeywordDetector,
    private val createVad: () -> SpeechDetector,
    private val hasAudiblePlayback: () -> Boolean,
    private val onPause: (Long, Int, Boolean) -> Unit,
    private val log: (String) -> Unit = {},
    private val sustainedSpeechMs: Long = 240L,
) : AudioInput {
    private val resumeRequested = AtomicBoolean(false)
    @Volatile private var terminal = false
    fun resumeAfterPause() { resumeRequested.set(true) }
    fun stopPauseDetection() { terminal = true }
    init { require(input.sampleRateHz == 16_000 && input.channelCount == 1) }
    override val sampleRateHz get() = input.sampleRateHz
    override val channelCount get() = input.channelCount
    override val lastChunkCaptureTimeMs get() = input.lastChunkCaptureTimeMs
    override val bufferedAudioMs get() = input.bufferedAudioMs
    override val stoppedUnconsumedPcmBytes get() = input.stoppedUnconsumedPcmBytes
    override val captureNoiseProfile get() = input.captureNoiseProfile
    override val lastChunkSequence get() = input.lastChunkSequence
    override val priorAudioForKeywords get() = input.priorAudioForKeywords
    override fun deferConsumptionAcknowledgement() = input.deferConsumptionAcknowledgement()
    override fun acknowledgeConsumed(sequence: Long) = input.acknowledgeConsumed(sequence)
    override suspend fun start() = input.start()
    override suspend fun stop() = input.stop()

    override fun chunks() = flow {
        val keyword = createKeyword()
        val vad = createVad()
        val gate = CaptureSpeechGate()
        val evidence = CandidateSpeechEvidence()
        val onset = RollingAudioBuffer(maxDurationMs = 400)
        val episode = RollingAudioBuffer(maxDurationMs = InterruptionTiming.CANDIDATE_RETAIN_MS)
        var active = false
        var strongMs = 0L
        var feedingCapture = false
        var lastSpeechAt = Long.MIN_VALUE
        try {
            primeInterruptionKeywords(keyword, input.priorAudioForKeywords, log)
            input.chunks().collect { pcm ->
                if (feedingCapture) {
                    if (!terminal && resumeRequested.compareAndSet(true, false)) {
                        feedingCapture = false
                        active = false
                        strongMs = 0
                        evidence.reset()
                        episode.clear(); onset.clear()
                        emit(pcm)
                        return@collect
                    } else {
                        emit(pcm)
                        return@collect
                    }
                }
                // Before the first audible playback frame this is simply the next
                // ordinary user capture. It cannot request a pause or interruption.
                if (!hasAudiblePlayback()) { emit(pcm); return@collect }
                val now = input.lastChunkCaptureTimeMs ?: System.nanoTime() / 1_000_000
                val raw = vad.accept(pcm)
                val speech = gate.accept(raw, Pcm16Signal.measure(pcm).rms, now)
                val keywordHit = keyword.accept(pcm) != null
                if (active && lastSpeechAt != Long.MIN_VALUE && now - lastSpeechAt > InterruptionTiming.EPISODE_GAP_MS) {
                    active = false
                    strongMs = 0
                    evidence.reset()
                    episode.clear()
                }
                onset.append(pcm)
                if (speech.isSpeech && !active) {
                    active = true
                    episode.append(onset.snapshot())
                    strongMs = 0
                } else if (active) episode.append(pcm)
                evidence.observe(pcm.size, speech)
                strongMs = evidence.snapshot().strongMs
                if (speech.isSpeech) lastSpeechAt = now
                if (hasAudiblePlayback() && (strongMs >= sustainedSpeechMs || keywordHit)) {
                    feedingCapture = true
                    val snapshot = episode.snapshot()
                    onPause(now, snapshot.size, keywordHit)
                    log("barge_pause_trigger source=${if (keywordHit) "keyword_or_speech" else "sustained_speech"} strongMs=$strongMs retainedBytes=${snapshot.size}")
                    emit(snapshot)
                    episode.clear()
                    onset.clear()
                    return@collect
                }
                if (active && !speech.isSpeech && episode.sizeBytes() == 0L) active = false
                // Before a pause, audio remains private to this feeder. It cannot become a turn.
            }
        } finally {
            episode.clear(); onset.clear()
            try { vad.close() } finally { keyword.close() }
        }
    }
}
