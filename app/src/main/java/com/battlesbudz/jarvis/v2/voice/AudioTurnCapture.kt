package com.battlesbudz.jarvis.v2.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Who arbitrates this capture's endpoint. LEGACY retains the historical Smart
 * Turn arbitration against AdaptiveTurnEnd cue targets. DEADLINE is the fused
 * floor/ceiling policy used by conversation and reply/barge-in captures: sane
 * Smart Turn probability and transcript completeness can end at the 300 ms
 * floor, while unresolved/conflicting signals wait through the 600 ms ceiling.
 * Strong-negative evidence then continues the turn with classified-quiet
 * protection; absent evidence ends at the ceiling. Other captures stay LEGACY.
 */
enum class TurnStopPolicy { LEGACY, DEADLINE }

/** Captures one speech turn, with bounded idle pre-roll and no raw audio on disk. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AudioTurnCapture(
    private val input: AudioInput,
    private val scope: CoroutineScope,
    private val createDetector: () -> SpeechDetector,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val log: (String) -> Unit = {},
    private val createTranscriber: (() -> StreamingTranscriber)? = null,
    private val onPartialTranscript: (String) -> Unit = {},
    private val onMetrics: (AsrCaptureMetrics, String) -> Unit = { _, _ -> },
    private val trailingSilenceMs: Long? = null,
    private val onRecognitionRecovery: (Boolean) -> Unit = {},
    private val allowAudioOnlyTurns: Boolean = false,
    private val guardFollowupSpeech: Boolean = false,
    private val initialConfirmedSpeech: () -> String = { "" },
    private val onSpeechResumed: () -> Unit = {},
    private val turnEnd: TurnEndDetector = AdaptiveTurnEnd(),
    private val captureDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val maxAudioDurationMs: Int = 25_000,
    private val rejectAtAudioLimit: Boolean = false,
    /** Display-only recognition cannot veto acoustically confirmed native audio. */
    private val captionOnly: Boolean = false,
    private val onAcousticDecision: (ByteArray, SpeechDecision, SpeechDecision, Double) -> Unit = { _, _, _, _ -> },
    private val retainedPcmObserver: RetainedPcmObserver? = null,
    private val shadowObserver: CaptureShadowObserver? = null,
    /** Pure verdict over already-final evidence; rejection reuses this capture's existing reset path. */
    private val rejectFinalCandidate: (String, Long?) -> Boolean = { _, _ -> false },
    private val nowNs: () -> Long = System::nanoTime,
    private val nativePauseObserver: NativePauseObserver? = null,
    private val nativePauseTurnId: String = "",
    private val nativePauseGeneration: Long = 0,
    private val canUseNativePause: (Long?) -> Boolean = { false },
    private val canUseSmartTurn: (Long?) -> Boolean = { false },
    private val turnStopPolicy: TurnStopPolicy = TurnStopPolicy.LEGACY,
    /** Conversation captures only: whether final-candidate echo rejection requires
     * the final transcript for this onset (the playback-tail eligibility that also
     * closes the Smart Turn route gate). Captures whose acceptance never judges a
     * transcript leave it unset. */
    private val needsFinalTranscript: (Long?) -> Boolean = { false }
) {
    // Observer failures cannot escape into the PCM owner; endpoint advice is separately fenced.
    private inline fun shadow(action: (CaptureShadowObserver) -> Unit) {
        shadowObserver?.let { runCatching { action(it) } }
    }
    private val endpointObserver = (shadowObserver as? CaptureEndpointObserver)?.takeIf { it.controlsEndpoint }
    private val nativePause = nativePauseObserver?.let { NativePauseCapture(it, nativePauseTurnId, nativePauseGeneration) }
    /** Only published by stop(), after capture's collector and VAD producer have joined. */
    @Volatile var nativePauseCertificate: NativePauseCertificate? = null
        private set
    private val pcm = RollingAudioBuffer(maxDurationMs = maxAudioDurationMs.toLong())
    private var capturedPcmBytes = 0L
    val audioIsComplete: Boolean get() = capturedPcmBytes <= maxAudioDurationMs.toLong() * 32
    @Volatile var recognitionIssue: String? = null
        private set
    private val preRoll = RollingAudioBuffer(AudioFormat(input.sampleRateHz), maxDurationMs = 1200)
    private val recoveryAudio = RollingAudioBuffer(AudioFormat(input.sampleRateHz), maxDurationMs = 25_000)
    private val lifecycle = Mutex()
    private var collectionJob: Job? = null
    private var detector: SpeechDetector? = null
    private var transcriber: StreamingTranscriber? = null
    @Volatile var finalTranscript: String = ""
        private set
    @Volatile var finalRecognitionEvidence: String? = null
        private set
    /** Records whether the endpoint transcriber produced a final recognition result. */
    @Volatile var finalAsrStatus: String = "pending"
    /** Explains when a finalized decode was intentionally represented as an empty transcript. */
    @Volatile var finalTranscriptDisposition: String = "pending"
        private set
    @Volatile var captionFinalizationReason: String = "not_attempted"
        private set
    /** A guarded follow-up candidate accepted with no word evidence (sustained
     * strong audio alone; see FollowupSpeechEvidence.hasWordEvidence). Such a
     * turn may not be answered until recognition confirms real words by
     * transcription. Set only on the accepted candidate; a discarded candidate
     * resets it together with its evidence. */
    @Volatile var followupAdmittedWithoutLiveWords: Boolean = false
        private set
    private var lastPartial = ""
    private var partialUpdates = 0
    private var firstSpeechAt: Long? = null
    private var firstPartialAfterSpeechMs: Long? = null
    private var captureReadyMs = 0L
    private val turnCompleted = CompletableDeferred<Boolean>()
    private var stopped = false
    private fun newTranscriber(): StreamingTranscriber? = createTranscriber?.let { SegmentedTranscriber(it, log) }
    private val quietEvidence = QuietSpeechEvidence()
    @Volatile var firstSpeechCaptureAtMs: Long? = null
        private set
    @Volatile var lastSpeechAtMs: Long? = null
        private set
    /** Final accepted endpoint proposal, before recognizer finalization. Never last speech. */
    @Volatile var endpointDecisionAtNs: Long? = null
        private set
    /** Actual retained onset buffer, including the confirming frame, in PCM samples. */
    @Volatile var retainedPreRollSampleCount: Int? = null
        private set
    @Volatile private var endRequested = false
    @Volatile private var discardCandidateRequested = false
    /** Reject the currently fed barge candidate while keeping this capture and microphone alive. */
    fun discardCandidate() { discardCandidateRequested = true }
    fun finishNow() { shadow { it.onPriority("explicit_stop") }; nativePause?.invalidate(NativePauseInvalidation.ENDPOINT_REJECTED); endRequested = true }
    fun yieldMicrophone() { shadow { it.close() }; nativePause?.invalidate(NativePauseInvalidation.CANCELLED); turnCompleted.completeExceptionally(MicrophoneBusyException()) }
    @Volatile var hasSpeech: Boolean = false
        private set

    suspend fun start(initialSilenceTimeoutMs: Long? = VoiceCallPolicy.CALL_INACTIVITY_MS) = lifecycle.withLock {
        check(!stopped && collectionJob == null) { "Audio capture is already started or stopped." }
        check(input.sampleRateHz == 16_000 && input.channelCount == 1) { "VAD requires 16 kHz mono audio." }
        // Start the hardware first; AndroidAudioInput buffers PCM even without a collector.
        // Model construction must not erase speech spoken during microphone preparation.
        val captureRequestedAt = nowMs()
        input.start()
        val activeDetector = createDetector()
        detector = activeDetector
        val loadStartedAt = nowMs()
        transcriber = newTranscriber()
        var modelLoadMs = nowMs() - loadStartedAt
        val startedAt = nowMs()
        val speechQueue = CaptureSpeechQueue(input, activeDetector, nowMs, log, dispatcher = captureDispatcher, onDecision = onAcousticDecision,
            onRawDecision = { nativePause?.observeRaw(it) })
        speechQueue.targetSilenceMs = trailingSilenceMs ?: transcriber?.noTextSilenceMs ?: 3000L
        var audioBytes = 0L
        var asrInputStartSample = 0L
        var lastSpeechSample = 0L
        val completedCues = NativeCaptionEndpointCueTracker()
        val completedCueEnd = AdaptiveTurnEnd()
        val nativeSpeechEvidence = CandidateSpeechEvidence()
        var lastNativeEligibilityReason = ""
        var nativeEligibleFrames = 0
        var nativeUncoveredEndpointFrames = 0
        var nativeProposalCount = 0
        var decodeMs = 0L
        var maxDecodeChunkMs = 0L
        var emptyCandidates = 0
        // Full re-decodes of this candidate's retained audio (complete-turn and
        // empty-stream recovery share the budget). Reset when the candidate is
        // discarded or genuinely resumed speech reopens the endpoint.
        var asrRecoveryAttempts = 0
        // Presentation-only record for the diagnostics Endpointing block: every
        // proposed endpoint this turn that was deferred or invalidated, in order.
        val endpointDeferrals = mutableListOf<String>()
        // The last real verdict (COMPLETE/CONTINUE) the analyzer produced for
        // the current pause, with its probability. Metrics report this, not
        // the final frame's raw state: a frame evaluated after the verdict
        // can read PENDING/FALLBACK and would misreport a judged pause as
        // "no verdict" (the build-1697 specimen: CONTINUE p=0.34 exported
        // as no verdict). Reset whenever confirmed speech ends the pause.
        var lastVerdictState: CaptureEndpointState? = null
        var lastVerdictProbability: Float? = null
        var fusedWaitDeferred = false
        var fusedContinueDeferred = false
        var fusedMetrics: SmartTurnEndpointPolicy.FusedDecision? = null
        var deferredPartialChunks = 0
        var finalDecodeMs = 0L
        val recognitionBudget = CaptureRecognitionBudget()
        var maxRecognitionBacklogMs = 0L
        val acousticMetrics = CaptureAcousticAccumulator()
        val recognitionWork = AsrRecognitionWorkLedger()
        var lastSpeechAt = startedAt
        var lastLevelLogAt = startedAt
        var pendingEndpoint = false
        var resumedProposalSegmentCount: Int? = null
        var finalNativeEndpointGuard: AdaptiveTurnEnd.Decision? = null
        var quietEvidenceUsed = false
        var unconfirmedOnsetAt: Long? = null
        val followupEvidence = FollowupSpeechEvidence()
        var initialEvidenceAvailable = true
        val pendingAudio = RollingAudioBuffer(maxDurationMs = maxAudioDurationMs.toLong())
        var endpointGateFiredAtMs: Long? = null
        log("capture_started vad=silero threshold=0.5 speechConfirmationMs=96 " +
            "speechGate=confirmed_acoustic_v4 noiseWindowMs=3000 noiseCalibrationMs=200 weakNoiseRatio=1.8 strongNoiseRatio=1.1 partialPolicy=work_paced_v1 " +
            "endpointing=${if (trailingSilenceMs == null) "adaptive" else "fixed"} " +
            "trailingSilenceMs=$trailingSilenceMs initialSilenceTimeoutMs=$initialSilenceTimeoutMs audioWindowMs=$maxAudioDurationMs maxTurnMs=${if (rejectAtAudioLimit) maxAudioDurationMs else 120000}")
        captureReadyMs = nowMs() - captureRequestedAt
        collectionJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                var acceptedTurn: Boolean? = null
                val wake = Channel<Unit>(Channel.CONFLATED)
                endpointObserver?.setEndpointReadyListener { wake.trySend(Unit) }
                var lastFrame: CaptureSpeechQueue.Frame? = null
                val frames = if (endpointObserver == null) speechQueue.frames() else channelFlow<CaptureSpeechQueue.Frame?> {
                    val wakeJob = launch { wake.receiveAsFlow().collect { send(null) } }
                    try { speechQueue.frames().collect { send(it) } } finally { wakeJob.cancel() }
                }.buffer(Channel.RENDEZVOUS)
                try { frames.transformWhile { emit(it); acceptedTurn == null && !turnCompleted.isCompleted }.collect { event ->
                    if (turnCompleted.isCompleted) return@collect
                    val isModelWake = event == null
                    val frame = event?.also { lastFrame = it } ?: lastFrame ?: return@collect
                    val chunk = frame.pcm
                    if (discardCandidateRequested) {
                        discardCandidateRequested = false
                        hasSpeech = false
                        finalTranscript = ""
                        synchronized(pcm) { pcm.clear(); capturedPcmBytes = 0; preRoll.clear() }
                        followupEvidence.reset(); followupAdmittedWithoutLiveWords = false
                        initialEvidenceAvailable = false; recoveryAudio.clear(); asrRecoveryAttempts = 0
                        pendingEndpoint = false; pendingAudio.clear(); recognitionIssue = null
                        retainedPreRollSampleCount = null
                        firstSpeechCaptureAtMs = null; firstSpeechAt = null; lastSpeechAtMs = null
                        firstPartialAfterSpeechMs = null; lastPartial = ""
                        lastSpeechAt = startedAt
                        endpointGateFiredAtMs = null
                        quietEvidence.reset(); quietEvidenceUsed = false; turnEnd.reset()
                        nativeSpeechEvidence.reset(); completedCues.reset(); completedCueEnd.reset()
                        asrInputStartSample = audioBytes / 2
                        shadow { it.onInvalidated("candidate_discarded") }
                        nativePause?.invalidate(NativePauseInvalidation.CANDIDATE_DISCARDED)
                        if (nativePause?.encoderFrozen != true) retainedPcmObserver?.onCandidateDiscarded()
                        transcriber?.let { previous ->
                            previous.close()
                            recognitionWork.retain(previous.recognitionWorkMetrics)
                        }
                        transcriber = newTranscriber()
                        log("followup_candidate_rejected microphone=kept_open reason=barge_pause_resumed")
                    }
                    val signal = Pcm16Signal.measure(chunk)
                    val decision = frame.decision
                    val rawPossibleSpeech = frame.rawDecision.probability >= 0.15f
                    val now = nowMs()
                    val audioAt = frame.capturedAtMs
                    var awaitingConfirmation = unconfirmedOnsetAt?.let { audioAt - it < 96 } == true
                    if (!isModelWake) {
                        speechQueue.consumed(frame)
                        audioBytes += chunk.size
                        recoveryAudio.append(chunk)
                        acousticMetrics.record(signal, decision, frame.noiseFloorRms)
                        nativeSpeechEvidence.observe(chunk.size, decision)
                        // Give a possible onset one confirmation window before sealing.
                        // It cannot refresh lastSpeechAt or reopen ASR on its own.
                        if (!decision.isSpeech && decision.probability >= 0.5f) {
                            if (unconfirmedOnsetAt == null) unconfirmedOnsetAt = audioAt
                        } else unconfirmedOnsetAt = null
                        awaitingConfirmation = unconfirmedOnsetAt?.let { audioAt - it < 96 } == true
                        if (decision.isSpeech) {
                            endpointGateFiredAtMs = null
                            // Confirmed speech ends the pause the latched
                            // verdict and fused deferrals belonged to.
                            lastVerdictState = null
                            lastVerdictProbability = null
                            fusedWaitDeferred = false
                            fusedContinueDeferred = false
                            fusedMetrics = null
                        }
                        // Raw weak VAD is visible to the observer on every frame, but it
                        // revokes a native pause only after confirmed speech has ended.
                        // Onset confirmation and pre-speech noise cannot revoke a proposal.
                        if (hasSpeech && audioAt > lastSpeechAt && !decision.isSpeech && rawPossibleSpeech) {
                            nativePause?.invalidate(NativePauseInvalidation.RESUMED_OR_UNCERTAIN_AUDIO)
                        }
                        var resumedAudio: ByteArray? = null
                        if (pendingEndpoint) pendingAudio.append(chunk)
                        // Only confirmed speech invalidates a pending endpoint. Raw VAD
                        // risk or unclassified coverage on a frame the confirmed decision
                        // calls non-speech must not throw away a finalization: that audio
                        // already holds the seal through the finalization drain below
                        // (requiresNativeEndpointDrain), and invalidating on it let weak
                        // noise cycle defer/invalidate/recovery for a whole turn
                        // (build 1697, call ee63fa69). A genuine onset still invalidates
                        // once the detector confirms it (96 ms confirmation window).
                        if (pendingEndpoint && decision.isSpeech) {
                            // Finalization may have sealed ASR while awaiting the
                            // endpoint frontier. Reopen only that actual sealed
                            // owner; the ordinary old-pause path remains unsealed.
                            val segmented = transcriber as? SegmentedTranscriber
                            if (segmented?.isSealed == true) segmented.resumeAfterEndpoint()
                            resumedProposalSegmentCount = segmented?.segments
                            pendingEndpoint = false
                            asrRecoveryAttempts = 0
                            finalNativeEndpointGuard = null
                            resumedAudio = pendingAudio.snapshot(); pendingAudio.clear()
                            onSpeechResumed()
                            endpointDeferrals += "resumed_speech"
                            log("turn_endpoint_invalidated reason=resumed_speech")
                        }
                        var retainedAudio: ByteArray? = null
                        var retainedWindowRolled = false
                        synchronized(pcm) {
                            if (hasSpeech) {
                                pcm.append(chunk)
                                if (retainedPcmObserver != null || nativePause != null || shadowObserver != null) retainedAudio = chunk.copyOf()
                                val wasComplete = audioIsComplete
                                capturedPcmBytes += chunk.size
                                if (wasComplete && !audioIsComplete) {
                                    retainedWindowRolled = true
                                    onSpeechResumed()
                                    log("audio_window_rolled full_request_text_required=true speculation_invalidated=true")
                                }
                            } else {
                                preRoll.append(chunk)
                            }
                            if (decision.isSpeech) {
                                if (hasSpeech && audioAt - lastSpeechAt >= 180) onSpeechResumed()
                                if (!hasSpeech) {
                                    firstSpeechAt = now
                                    firstSpeechCaptureAtMs = audioAt
                                    val acceptedPreRoll = preRoll.snapshot()
                                    pcm.append(acceptedPreRoll)
                                    retainedPreRollSampleCount = (pcm.sizeBytes() / 2).toInt()
                                    if (retainedPcmObserver != null || nativePause != null || shadowObserver != null) retainedAudio = pcm.snapshot()
                                    capturedPcmBytes = pcm.sizeBytes()
                                    preRoll.clear()
                                    log("speech_started vad=silero elapsedMs=${now - startedAt}")
                                }
                                hasSpeech = true
                                lastSpeechAt = audioAt
                                lastSpeechAtMs = audioAt
                                lastSpeechSample = audioBytes / 2
                            }
                        }
                        // Observe the retained request, not raw/VAD frames. The copied
                        // bytes leave the PCM lock before any external queue admission.
                        if (retainedWindowRolled) {
                            shadow { it.onInvalidated("window_rolled") }
                            nativePause?.invalidate(NativePauseInvalidation.WINDOW_ROLLED)
                            retainedPcmObserver?.onCaptureInvalidated(RetainedPcmObserver.Invalidation.WINDOW_ROLLED)
                        }
                        if (audioIsComplete) retainedAudio?.let {
                            shadow { observer -> observer.onPcm(it, audioBytes / 2) }
                            nativePause?.retain(it)
                            if (nativePause?.encoderFrozen != true) retainedPcmObserver?.onPcm(it)
                        }
                        // Offer the bounded model worker BEFORE optional caption decoding. It
                        // shares this retained PCM, but never blocks capture or owns Gemma.
                        fun endpointFrame(corroborated: Boolean = false) = CaptureShadowFrame(
                            audioBytes / 2, audioAt * 1_000_000L, hasSpeech,
                            decision.isSpeech || rawPossibleSpeech || corroborated ||
                                frame.rawDecision.rawCoverage == null,
                            (audioAt - lastSpeechAt).coerceAtLeast(0), maxOf(speechQueue.bufferedAudioMs, input.bufferedAudioMs))
                        shadow { it.onFrame(endpointFrame()) }
                        // ASR receives every frame from microphone startup. VAD controls
                        // submission and endpointing, not whether initial words reach the recognizer.
                        val decodeStartedAt = nowMs()
                        if (!pendingEndpoint) transcriber?.observeSpeech(decision.isSpeech)
                        val backlogMs = speechQueue.bufferedAudioMs
                        maxRecognitionBacklogMs = maxOf(maxRecognitionBacklogMs, backlogMs)
                        val allowPartial = recognitionBudget.allows(decodeStartedAt, backlogMs) &&
                            !(hasSpeech && decision.probability < 0.15f)
                        if (!pendingEndpoint && !allowPartial) deferredPartialChunks++
                        val segmentsBefore = (transcriber as? SegmentedTranscriber)?.segments
                        val partial = if (pendingEndpoint) null else transcriber?.accept(resumedAudio ?: chunk, allowPartial)?.let {
                            // An unchanged cached hypothesis is not fresh evidence of speech
                            // in a queued or silent frame. Finalization still consumes all PCM.
                            val committed = (transcriber as? SegmentedTranscriber)?.segments != segmentsBefore
                            if (!allowPartial && !committed) null else if (TranscriptContent.isSoundOnly(it)) "" else TranscriptContent.speech(it)
                        }
                        currentCoroutineContext().ensureActive()
                        if (turnCompleted.isCompleted) return@collect
                        val chunkDecodeMs = nowMs() - decodeStartedAt
                        if (!pendingEndpoint) recognitionBudget.completed(decodeStartedAt, nowMs())
                        decodeMs += chunkDecodeMs
                        maxDecodeChunkMs = maxOf(maxDecodeChunkMs, chunkDecodeMs)
                        // Stable words corroborate weak whisper VAD; blank/noisy audio cannot
                        // qualify on amplitude alone. Strong VAD retains its existing fast path.
                        val corroborated = quietEvidence.accept(if (allowPartial) partial else null, decision.probability, audioAt, hasSpeech)
                        followupEvidence.observe(decision.speechSamples?.times(2) ?: chunk.size, decision.probability, partial?.takeIf { it.isNotBlank() } ?: initialConfirmedSpeech().takeIf { initialEvidenceAvailable && it.isNotBlank() }, corroborated, decision.isSpeech)
                        if (corroborated) {
                            quietEvidenceUsed = true
                            nativePause?.invalidate(NativePauseInvalidation.RESUMED_OR_UNCERTAIN_AUDIO)
                        }
                        if (hasSpeech && corroborated) {
                            if (audioAt - lastSpeechAt >= 180) onSpeechResumed()
                            lastSpeechAt = audioAt
                            lastSpeechAtMs = audioAt
                            lastSpeechSample = audioBytes / 2
                            // Corroborated words are speech: the pause the
                            // latched verdict and fused deferrals belonged to is over.
                            lastVerdictState = null
                            lastVerdictProbability = null
                            fusedWaitDeferred = false
                            fusedContinueDeferred = false
                            fusedMetrics = null
                        }
                        if (!hasSpeech && corroborated) {
                            var acceptedPreRoll: ByteArray? = null
                            synchronized(pcm) {
                                firstSpeechAt = now
                                    firstSpeechCaptureAtMs = audioAt
                                val onsetPcm = preRoll.snapshot()
                                pcm.append(onsetPcm)
                                retainedPreRollSampleCount = (pcm.sizeBytes() / 2).toInt()
                                if (retainedPcmObserver != null || nativePause != null || shadowObserver != null) acceptedPreRoll = pcm.snapshot()
                                capturedPcmBytes = pcm.sizeBytes()
                                preRoll.clear()
                                hasSpeech = true
                                lastSpeechAt = audioAt
                                lastSpeechAtMs = audioAt
                                lastSpeechSample = audioBytes / 2
                            }
                            acceptedPreRoll?.let {
                                shadow { observer -> observer.onPcm(it, audioBytes / 2) }
                                nativePause?.retain(it)
                                if (nativePause?.encoderFrozen != true) retainedPcmObserver?.onPcm(it)
                            }
                            log("speech_started source=asr_and_vad probability=${decision.probability} preRollMs=1200")
                        }
                        val smartFrame = endpointFrame(corroborated)
                        shadow { it.onFrame(smartFrame) }
                        val cue = if (captionOnly && nativePause != null) transcriber?.completedEndpointCue else null
                        if (hasSpeech && partial != null) publishPartial(partial)
                        if (captionOnly && nativePause != null && completedCues.update(cue,
                                lastSpeechSample - asrInputStartSample, now, completedCueEnd)) {
                            log("native_endpoint_cue source=completed_asr coveredSamples=${cue?.coveredAudioSamples} " +
                                "latestSpeechSample=${lastSpeechSample - asrInputStartSample} speechClockUnchanged=true")
                        }
                    }
                    val currentSmartFrame = CaptureShadowFrame(audioBytes / 2, audioAt * 1_000_000L,
                        hasSpeech, decision.isSpeech || rawPossibleSpeech ||
                            frame.rawDecision.rawCoverage == null || lastSpeechAt == audioAt,
                        (audioAt - lastSpeechAt).coerceAtLeast(0), maxOf(speechQueue.bufferedAudioMs, input.bufferedAudioMs))
                    shadow { it.onFrame(currentSmartFrame) }
                    val smartDecision = runCatching { endpointObserver?.endpointDecision(currentSmartFrame) }
                        .getOrNull() ?: CaptureEndpointDecision(CaptureEndpointState.FALLBACK)
                    val smartState = smartDecision.state
                    if (smartState == CaptureEndpointState.COMPLETE || smartState == CaptureEndpointState.CONTINUE) {
                        lastVerdictState = smartState; lastVerdictProbability = smartDecision.probability
                    }
                    val rawCoverage = frame.rawDecision.rawCoverage
                    val exactCollectorCoverage = rawCoverage != null && rawCoverage.receivedPcmBytes == audioBytes &&
                        rawCoverage.classifiedThroughSample * 2 == audioBytes
                    val segmentCount = (transcriber as? SegmentedTranscriber)?.segments
                    val unsegmented = segmentCount == null || segmentCount == 0 ||
                        segmentCount == resumedProposalSegmentCount
                    val nativeAcousticEligibility = NativePauseEndpointPolicy.eligibility(hasSpeech,
                        nativeSpeechEvidence.snapshot().strongMs, quietEvidenceUsed, audioAt - lastSpeechAt,
                        frame.rawDecision.rawCoverage, awaitingConfirmation, speechQueue.bufferedAudioMs, audioIsComplete)
                    val nativeVerdictEligible = captionOnly && unsegmented && canUseNativePause(firstSpeechCaptureAtMs) &&
                        nativeAcousticEligibility.allowed
                    val nativeEligibility = nativeAcousticEligibility.let {
                        if (!captionOnly || nativePause == null || !unsegmented || !canUseNativePause(firstSpeechCaptureAtMs))
                            NativePauseEndpointPolicy.Eligibility(false, "route_or_playback_guard") else it }
                    val legacyEndpoint = trailingSilenceMs?.let { AdaptiveTurnEnd.Decision(it, "fixed") }
                        ?: turnEnd.decision(now).let {
                            if (it.cue == "no_transcript") it.copy(silenceMs = transcriber?.noTextSilenceMs ?: it.silenceMs) else it
                        }
                    val baseEndpoint = finalNativeEndpointGuard ?: if (trailingSilenceMs != null) legacyEndpoint
                        else if (captionOnly && nativePause != null && unsegmented) completedCues.decision(
                            legacyEndpoint, lastSpeechSample - asrInputStartSample,
                            completedCueEnd.decision(now).takeIf {
                                (exactCollectorCoverage && nativeEligibility.allowed) || it.silenceMs >= legacyEndpoint.silenceMs
                            }) else legacyEndpoint
                    val acousticEndpoint = if (trailingSilenceMs == null) NativePauseEndpointPolicy.decision(
                        baseEndpoint, nativeEligibility, frame.rawDecision.rawCoverage, audioBytes, legacyEndpoint) else baseEndpoint
                    // Smart Turn observes retained PCM, independently of ASR segment seams.
                    // Caption retirement and native speculation keep their separate guards.
                    val smartRouteAllowed = (!captionOnly || unsegmented) && finalNativeEndpointGuard == null &&
                        audioIsComplete && canUseSmartTurn(firstSpeechCaptureAtMs)
                    // A Smart Turn verdict needs only a real speech span covered by
                    // its snapshot. Caption text cannot veto COMPLETE; native routes
                    // separately require exact raw coverage of any retained suffix.
                    val smartEligibility = NativePauseEndpointPolicy.smartTurnSanity(hasSpeech,
                        smartDecision.modelThroughSample, lastSpeechSample)
                    val legacyArbitratedEndpoint = SmartTurnEndpointPolicy.decision(acousticEndpoint, smartDecision,
                        smartEligibility, smartRouteAllowed, rawCoverage, audioBytes, audioAt - lastSpeechAt,
                        lastSpeechSample, bindVerdict = !captionOnly)
                    // DEADLINE fuses sane acoustic probability, transcript completeness,
                    // and the 300–600 ms bounds. A missing analyzer is simply absent evidence.
                    val fused = if (turnStopPolicy == TurnStopPolicy.DEADLINE) {
                        val completeness = SmartTurnEndpointPolicy.transcriptCompleteness(legacyEndpoint.cue)
                        SmartTurnEndpointPolicy.fusedDecision(
                            smartDecision,
                            smartEligibility, audioBytes, lastSpeechSample, completeness,
                            (audioAt - lastSpeechAt).coerceAtLeast(0))
                    } else null
                    fusedMetrics = fused
                    val endpoint = fused?.decision ?: legacyArbitratedEndpoint
                    if (fused?.decision?.cue == "fused_wait" && !fusedWaitDeferred &&
                        audioAt - lastSpeechAt >= SmartTurnEndpointPolicy.FUSED_FLOOR_MS) {
                        fusedWaitDeferred = true
                        endpointDeferrals += "fused_wait"
                        log("fused_wait targetSilenceMs=${SmartTurnEndpointPolicy.FUSED_CEILING_MS}")
                    }
                    if (fused?.decision?.cue == "smart_turn_continue" && !fusedContinueDeferred) {
                        fusedContinueDeferred = true
                        endpointDeferrals += "fused_continue"
                        log("fused_continue factor=${fused.factor}")
                    }
                    val smartComplete = endpoint.cue == "smart_turn_complete" ||
                        endpoint.cue == SmartTurnEndpointPolicy.CUE_FUSED_TRANSCRIPT_COMPLETE
                    // Smart-Turn COMPLETE binds on the ASR route or under DEADLINE;
                    // native caption captures keep their eligibility and transcript gates.
                    val boundedDeadlineBinding = turnStopPolicy == TurnStopPolicy.DEADLINE &&
                        endpoint.cue == SmartTurnEndpointPolicy.CUE_FUSED_CEILING && exactCollectorCoverage
                    val smartVerdictBinding = (smartComplete &&
                        (turnStopPolicy == TurnStopPolicy.DEADLINE || !captionOnly)) || boundedDeadlineBinding
                    if (nativeEligibility.allowed) nativeEligibleFrames++
                    if (nativeEligibility.allowed && !exactCollectorCoverage) nativeUncoveredEndpointFrames++
                    val nativeReason = if (nativeEligibility.allowed && !exactCollectorCoverage)
                        "raw_tail_unclassified" else nativeEligibility.reason
                    if (nativePause != null && nativeReason != lastNativeEligibilityReason) {
                        lastNativeEligibilityReason = nativeReason
                        log("native_pause_eligibility reason=$nativeReason baseCue=${baseEndpoint.cue} " +
                            "endpointCue=${endpoint.cue} rawCoveredSamples=${frame.rawDecision.rawCoverage?.classifiedThroughSample} " +
                            "collectedSamples=${audioBytes / 2}")
                    }
                    if (nativePause?.canPropose == true && nativeEligibility.allowed && !pendingEndpoint &&
                        SmartTurnEndpointPolicy.permitsSpeculation(smartState) &&
                        // Its independent certificate still requires raw coverage. Do not spend
                        // the encoder for a same-event model endpoint that cannot certify it.
                        (smartState != CaptureEndpointState.COMPLETE || exactCollectorCoverage) &&
                        // DEADLINE spends the encoder only on an analyzer-confirmed
                        // pause; LEGACY also proposes on the adaptive base cues.
                        (smartComplete || (turnStopPolicy != TurnStopPolicy.DEADLINE &&
                            NativePauseEndpointPolicy.permitsProposal(baseEndpoint)))) {
                        shadow { it.onPriority("gemma_speculation") }
                        val snapshot = synchronized(pcm) { pcm.snapshot() }
                        if (nativePause.propose(snapshot, audioBytes / 2, nowNs())) {
                            nativeProposalCount++
                            log("native_pause_frozen samples=${snapshot.size / 2} captureBoundary=${audioBytes / 2} policy=native_frozen_pause_raw_coverage_v1")
                        }
                    }
                    speechQueue.targetSilenceMs = endpoint.silenceMs
                    val endpointSilenceMs = SmartTurnEndpointPolicy.silenceEvidenceMs(endpoint,
                        rawCoverage, audioBytes, lastSpeechSample, audioAt - lastSpeechAt)
                    if (hasSpeech && endpointSilenceMs >= endpoint.silenceMs && !awaitingConfirmation &&
                        endpointGateFiredAtMs == null) {
                        endpointGateFiredAtMs = now
                        log("capture_speech_end_wall_ms=${lastSpeechAtMs ?: audioAt}")
                        log("capture_endpoint_gate_fired speechEndToGateMs=${(now - (lastSpeechAtMs ?: now)).coerceAtLeast(0)} " +
                            "recognitionBacklogMs=${speechQueue.bufferedAudioMs}")
                    }
                    if (hasSpeech && endpointSilenceMs >= endpoint.silenceMs && !awaitingConfirmation &&
                        speechQueue.bufferedAudioMs > 0 && !smartVerdictBinding && !pendingEndpoint) {
                        // Mark the audio-time endpoint immediately. Subsequent classified
                        // frames drain without optional partial ASR work; sealing still waits
                        // for the exact collector frontier below.
                        pendingEndpoint = true
                        pendingAudio.clear()
                        log("capture_endpoint_drain_priority enabled=true backlogMs=${speechQueue.bufferedAudioMs}")
                    }
                    var reason = when {
                        endRequested -> "explicit_stop"
                        // A model-ready wake only replays the last classified frame.
                        // On an eligible native COMPLETE at that same PCM boundary,
                        // let the next real frame enter the retained audio before sealing.
                        // The verdict remains latched and is evaluated again on that frame.
                        captionOnly && transcriber != null && turnStopPolicy != TurnStopPolicy.DEADLINE && isModelWake &&
                            smartComplete && nativeVerdictEligible &&
                            smartDecision.modelThroughSample == audioBytes / 2 -> null
                        hasSpeech && endpointSilenceMs >= endpoint.silenceMs &&
                            !awaitingConfirmation && (speechQueue.bufferedAudioMs == 0L || smartVerdictBinding) -> "trailing_silence"
                        rejectAtAudioLimit && hasSpeech && capturedPcmBytes >= maxAudioDurationMs.toLong() * 32 -> "audio_input_limit"
                        hasSpeech && capturedPcmBytes >= 120L * 32_000 -> "utterance_capacity"
                        !hasSpeech && initialSilenceTimeoutMs != null && now - lastSpeechAt >= initialSilenceTimeoutMs -> "initial_silence"
                        else -> null
                    }
                    if (reason != null && !turnCompleted.isCompleted) {
                        shadow { it.onPriority("endpoint_finalization") }
                        if (reason != "trailing_silence") nativePause?.invalidate(NativePauseInvalidation.ENDPOINT_REJECTED)
                        // This proposal can still be invalidated by new speech or
                        // final recognition. Publish it only with the accepted candidate.
                        val proposedEndpointAtNs = nowNs()
                        val finalizeStartedAt = nowMs()
                        // The word-evidence rule binds only where the transcript is the
                        // request. On captionOnly captures the retained audio is the
                        // request and Gemma judges it, so sustained strong audio still
                        // admits (see FollowupSpeechEvidence.acceptsAudioOnly).
                        val acousticAccepted = !guardFollowupSpeech || !hasSpeech ||
                            if (captionOnly) followupEvidence.acceptsAudioOnly() else followupEvidence.accepts()
                        if (guardFollowupSpeech && hasSpeech && !pendingEndpoint) {
                            log("followup_speech_evidence accepted=$acousticAccepted ${followupEvidence.diagnostic()}")
                        }
                        if (guardFollowupSpeech && hasSpeech && acousticAccepted) {
                            followupAdmittedWithoutLiveWords = !followupEvidence.hasWordEvidence()
                        }
                        currentCoroutineContext().ensureActive()
                        if (turnCompleted.isCompleted) return@collect
                        if (!acousticAccepted) {
                            log("followup_candidate_rejected microphone=kept_open elapsedMs=${now - startedAt}")
                            onSpeechResumed()
                            hasSpeech = false
                            finalTranscript = ""
                            synchronized(pcm) { pcm.clear(); capturedPcmBytes = 0; preRoll.clear() }
                            shadow { it.onInvalidated("candidate_discarded") }
                            nativePause?.invalidate(NativePauseInvalidation.CANDIDATE_DISCARDED)
                            if (nativePause?.encoderFrozen != true) retainedPcmObserver?.onCandidateDiscarded()
                            retainedPreRollSampleCount = null
                            followupEvidence.reset(); followupAdmittedWithoutLiveWords = false; initialEvidenceAvailable = false; recoveryAudio.clear(); asrRecoveryAttempts = 0
                            lastVerdictState = null
                            lastVerdictProbability = null
                            fusedWaitDeferred = false
                            fusedContinueDeferred = false
                            fusedMetrics = null
                            pendingEndpoint = false; resumedProposalSegmentCount = null; finalNativeEndpointGuard = null
                            pendingAudio.clear(); recognitionIssue = null
                            firstSpeechCaptureAtMs = null; firstSpeechAt = null; firstPartialAfterSpeechMs = null; lastPartial = ""
                            quietEvidence.reset(); quietEvidenceUsed = false; turnEnd.reset()
                            nativeSpeechEvidence.reset(); completedCues.reset(); completedCueEnd.reset(); asrInputStartSample = audioBytes / 2
                            transcriber?.let { previous ->
                                previous.close()
                                recognitionWork.retain(previous.recognitionWorkMetrics)
                            }
                            transcriber = null
                            if (initialSilenceTimeoutMs != null && now - startedAt >= initialSilenceTimeoutMs) {
                                turnCompleted.complete(false)
                                return@collect
                            }
                            transcriber = newTranscriber()
                            lastSpeechAt = startedAt
                            lastSpeechAtMs = null
                            return@collect
                        }
                        if (hasSpeech) {
                            val finishAt = nowMs()
                            // Smart Turn COMPLETE remains the stop authority. Every available
                            // transcriber still produces the transcript of record here.
                            val smartCaptionComplete = captionOnly && unsegmented && smartComplete &&
                                reason == "trailing_silence"
                            captionFinalizationReason = when {
                                reason != "trailing_silence" -> "endpoint_$reason"
                                smartCaptionComplete -> "smart_turn_complete_native_audio_finalized"
                                captionOnly && pendingEndpoint -> "pending_endpoint"
                                !captionOnly -> "authoritative_asr"
                                !audioIsComplete -> "incomplete_audio"
                                quietEvidenceUsed -> "quiet_asr_evidence"
                                followupEvidence.strongMs < 240 -> "short_strong_audio"
                                needsFinalTranscript(firstSpeechCaptureAtMs) -> "route_or_playback_guard"
                                captionOnly && !unsegmented -> "worker_busy_or_unsupported"
                                captionOnly -> "clean_native_idle_finalized"
                                else -> "worker_busy_or_unsupported"
                            }
                            // At a guarded endpoint post-proposal frames were held outside
                            // ASR. Feed that tail into the transcriber before the final
                            // record below. The proposal that made this endpoint pending
                            // may already have sealed the transcriber with its own
                            // finish(): reopen that sealed owner exactly as the
                            // resumed-speech path above does, so the rescued tail
                            // becomes a fresh final segment instead of throwing
                            // against the seal. Confirmed resumed speech moves the
                            // buffer into resumedAudio earlier in this frame; that
                            // transition is mutually exclusive with this rescue.
                            val rescuePendingTail = pendingEndpoint && reason != "trailing_silence"
                            if (rescuePendingTail) {
                                val segmented = transcriber as? SegmentedTranscriber
                                if (segmented != null) {
                                    val tail = pendingAudio.snapshot()
                                    if (segmented.isSealed) segmented.resumeAfterEndpoint()
                                    transcriber?.observeSpeech(true)
                                    if (tail.isNotEmpty()) transcriber?.accept(tail, allowPartial = false)
                                }
                                pendingAudio.clear()
                                pendingEndpoint = false
                                resumedProposalSegmentCount = null
                                finalNativeEndpointGuard = null
                            }
                            // Provisional display words never become final request/echo/control
                            // evidence. Native PCM is already the request on this eligible path.
                            val rawFinal = transcriber?.finish().orEmpty().trim()
                            finalAsrStatus = if (transcriber == null) "unavailable" else "finalized"
                            if (captionOnly) log("caption_finalization reason=$captionFinalizationReason " +
                                "newFinalDecodeSkipped=false finalAsrStatus=$finalAsrStatus " +
                                "strongAudioMs=${followupEvidence.strongMs}")
                            finalDecodeMs += nowMs() - finishAt
                            currentCoroutineContext().ensureActive()
                            if (turnCompleted.isCompleted) return@collect
                            // Weak/ineligible native audio keeps the final-caption cue
                            // gate even when Smart Turn supplied the short proposal.
                            // DEADLINE never lets the final transcript defer or
                            // re-lengthen an endpoint: it is an ingredient of the
                            // seal (produced by finish() above), never a re-judgment.
                            if (reason == "trailing_silence" && turnStopPolicy != TurnStopPolicy.DEADLINE &&
                                !smartVerdictBinding && (!smartComplete || (captionOnly && !nativeVerdictEligible)) &&
                                endpoint.silenceMs < legacyEndpoint.silenceMs &&
                                rawFinal.isNotBlank() && !TranscriptContent.isSoundOnly(rawFinal)) {
                                val finalCue = AdaptiveTurnEnd().also { it.update(TranscriptContent.speech(rawFinal), nowMs()) }.decision(nowMs())
                                if (finalCue.cue in setOf("unfinished", "uncertain", "explicit_hesitation") &&
                                    audioAt - lastSpeechAt < finalCue.silenceMs) {
                                    nativePause?.invalidate(NativePauseInvalidation.ENDPOINT_REJECTED)
                                    turnEnd.update(TranscriptContent.speech(rawFinal), nowMs())
                                    finalNativeEndpointGuard = finalCue
                                    completedCues.reset(); completedCueEnd.reset()
                                    pendingEndpoint = true; pendingAudio.clear()
                                    endpointDeferrals += "final_caption_${finalCue.cue}"
                                    log("native_endpoint_deferred reason=final_caption_${finalCue.cue} targetSilenceMs=${finalCue.silenceMs}")
                                    return@collect
                                }
                            }
                            recognitionIssue = if (reason == "audio_input_limit") "gemma_audio_request_exceeds_limit"
                                else (transcriber as? SegmentedTranscriber)?.issue
                                    ?: if (reason == "utterance_capacity") "utterance_capacity" else null
                            if (reason == "audio_input_limit" || reason == "utterance_capacity") {
                                nativePause?.invalidate(NativePauseInvalidation.AUDIO_LIMIT)
                                retainedPcmObserver?.onCaptureInvalidated(RetainedPcmObserver.Invalidation.AUDIO_LIMIT)
                            }
                            if (!audioIsComplete && rawFinal.isBlank()) recognitionIssue = "missing_long_transcript"
                            // ASR finalization can take time. Consume new possible speech
                            // or unclassified hardware audio before accepting an old endpoint.
                            // Already classified silence alone cannot invalidate it. Retain the
                            // final words as a segment and continue on the same hardware reader.
                            fun frontierDrainPending(): Boolean =
                                (if (nativePause != null || endpointObserver != null) speechQueue.requiresNativeEndpointDrain(audioBytes) else speechQueue.requiresEndpointDrain(audioAt)) &&
                                (transcriber is SegmentedTranscriber || endpointObserver != null) ||
                                    // The ready-listener re-enters this owner with the last
                                    // classified frame; it cannot pull PCM already queued by
                                    // the microphone producer. On native LEGACY COMPLETE,
                                    // keep the seal pending while the reader still reports an
                                    // unacknowledged frontier so that frame is classified and
                                    // retained before the next endpoint evaluation.
                                    (captionOnly && turnStopPolicy != TurnStopPolicy.DEADLINE && smartComplete &&
                                        input.stoppedUnconsumedPcmBytes?.let { it > 0 } == true)
                            fun needsFinalizationDrain(): Boolean = reason == "trailing_silence" &&
                                (if (smartVerdictBinding && smartComplete)
                                    // COMPLETE seals the current audio boundary. Any
                                    // hardware audio captured after this boundary stays
                                    // in the input's session history for the next reader;
                                    // do not add queue or ASR time to a quiet endpoint.
                                    false
                                else if (smartVerdictBinding)
                                    // The verdict keeps endpoint authority, but the seal still
                                    // waits out the pipeline frontier: queued or unclassified
                                    // audio can hold a continuation of this turn that finish()
                                    // has not seen, and sealing over it would drop those words
                                    // from the request or split them into a separate turn. Only
                                    // classified silence may be left behind.
                                    frontierDrainPending()
                                else (speechQueue.bufferedAudioMs > 0 || smartComplete || endpoint.cue == "smart_turn_continue") &&
                                    frontierDrainPending())
                            if (needsFinalizationDrain()) {
                                if (!pendingEndpoint) {
                                    pendingAudio.clear()
                                    endpointDeferrals += "audio_arrived_during_finalization"
                                    log("turn_endpoint_deferred reason=audio_arrived_during_finalization")
                                }
                                pendingEndpoint = true
                                return@collect
                            }
                            var resolvedFinal = rawFinal
                            var recoveryAttempted = false
                            if (audioIsComplete && transcriber?.let { mayRetryAfterEmptyFinal(it, rawFinal) } != false &&
                                recognitionIssue in setOf("unrecognized_segment", "segment_boundary_uncertain") &&
                                asrRecoveryAttempts < MAX_ASR_RECOVERY_ATTEMPTS) {
                                val completePcm = synchronized(pcm) { pcm.snapshot() }
                                asrRecoveryAttempts++
                                log("asr_recovery_started reason=$recognitionIssue source=complete_turn attempt=$asrRecoveryAttempts audioMs=${completePcm.size / 32}")
                                val recoveryStarted = nowMs()
                                recoveryAttempted = true
                                val recovered = transcriber?.recover(completePcm).orEmpty().trim()
                                finalDecodeMs += nowMs() - recoveryStarted
                                currentCoroutineContext().ensureActive()
                                if (recovered.isNotBlank() && !TranscriptContent.isSoundOnly(recovered)) {
                                    resolvedFinal = recovered
                                    recognitionIssue = null
                                    log("asr_recovery_finished source=complete_turn accepted=true chars=${recovered.length}")
                                } else log("asr_recovery_finished source=complete_turn accepted=false")
                            } else if (audioIsComplete && recognitionIssue in setOf("unrecognized_segment", "segment_boundary_uncertain")) {
                                // The per-candidate budget is spent: another full re-decode
                                // of the same retained audio cannot change the outcome, and
                                // an unbounded retry loop is what ate the build-1697
                                // follow-up turn. The turn completes below with its issue
                                // recorded; downstream decides from the retained audio
                                // (caption route) or the clarify path (ASR route).
                                log("asr_recovery_skipped reason=attempt_budget attempts=$asrRecoveryAttempts issue=$recognitionIssue")
                            }
                            val nonverbal = TranscriptContent.isSoundOnly(resolvedFinal)
                            finalTranscript = if (nonverbal) "" else TranscriptContent.speech(resolvedFinal)
                            finalTranscriptDisposition = when {
                                nonverbal -> "sound_event_caption_blanked"
                                finalTranscript.isBlank() -> "final_decode_empty"
                                else -> "final_decode_text"
                            }
                            if (nonverbal) log((if (captionOnly) "nonverbal_caption" else "nonverbal_candidate") +
                                " ignored=true destination=${if (captionOnly) "retained_audio" else "none"} microphone=kept_open " +
                                "final_transcript_disposition=$finalTranscriptDisposition finalizedDecodeChars=${resolvedFinal.length}")
                            if (transcriber != null && transcriber?.retryEmptyFinal != false && finalTranscript.isBlank() && !allowAudioOnlyTurns && !nonverbal && recognitionIssue == null &&
                                asrRecoveryAttempts < MAX_ASR_RECOVERY_ATTEMPTS) {
                                val candidate = recoveryAudio.snapshot()
                                val recoveryAt = nowMs()
                                asrRecoveryAttempts++
                                log("asr_recovery_started candidateAudioMs=${candidate.size / 32} reason=empty_stream source=full_capture_window nativeVad=bypassed attempt=$asrRecoveryAttempts")
                                onRecognitionRecovery(true)
                                try {
                                    recoveryAttempted = true
                                    finalTranscript = TranscriptContent.speech(transcriber?.recover(candidate).orEmpty())
                                    log("asr_recovery_finished chars=${finalTranscript.length} elapsedMs=${nowMs() - recoveryAt}")
                                } finally {
                                    onRecognitionRecovery(false)
                                }
                            }
                            // Recovery is another native decode over an earlier snapshot.
                            // Its completed words cannot seal speech that arrived meanwhile.
                            // A bound COMPLETE skips the ordinary finalization drain so
                            // quiet audio queued after its boundary cannot add latency.
                            // Recovery is different: it decoded an earlier PCM snapshot,
                            // so any audio that arrived while it ran must be classified
                            // before this request is sealed or its words could be lost.
                            if (recoveryAttempted && frontierDrainPending()) {
                                if (!pendingEndpoint) pendingAudio.clear()
                                pendingEndpoint = true
                                endpointDeferrals += "audio_arrived_during_recovery"
                                log("turn_endpoint_deferred reason=audio_arrived_during_recovery")
                                return@collect
                            }
                            finalRecognitionEvidence = transcriber?.recognitionEvidence
                            // Playback-echo rejection judges the final transcript: the
                            // caller's verdict here and the recognition stage downstream
                            // both require it, which is why the caption omission above
                            // honors the route gate. A direct-audio capture with captions
                            // off has no transcriber, so no transcript can ever exist for
                            // it; when this onset is inside the window where echo
                            // rejection requires the transcript, the candidate is
                            // unverifiable as non-echo and is rejected through this same
                            // path instead of submitting retained playback audio as the
                            // request. The verdict still bound the stop above; only
                            // acceptance changes, as with every echo rejection here.
                            val unverifiableEchoCandidate = captionOnly && transcriber == null &&
                                needsFinalTranscript(firstSpeechCaptureAtMs)
                            val finalCandidateRejected = recognitionIssue == null &&
                                (rejectFinalCandidate(finalTranscript, firstSpeechCaptureAtMs) || unverifiableEchoCandidate)
                            if (finalCandidateRejected || (!captionOnly && transcriber != null && finalTranscript.isBlank() && (!allowAudioOnlyTurns || nonverbal) && recognitionIssue == null) ||
                                (captionOnly && transcriber != null && nonverbal && recognitionIssue == null)) {
                                emptyCandidates++
                                hasSpeech = false
                                if (finalCandidateRejected) {
                                    endRequested = false
                                    finalTranscript = ""
                                    finalAsrStatus = "pending"
                                    finalTranscriptDisposition = "candidate_rejected_before_transcript"
                                    captionFinalizationReason = "not_attempted"
                                    log("final_candidate_rejected policy=existing_playback_echo microphone=kept_open")
                                }
                                // A new word may be starting in the final, not-yet-confirmed
                                // VAD frame. Replay the tail into the replacement recognizer.
                                val tail = synchronized(pcm) {
                                    val recorded = pcm.snapshot()
                                    val retained = recorded.copyOfRange((recorded.size - 38_400).coerceAtLeast(0), recorded.size)
                                    pcm.clear(); capturedPcmBytes = 0
                                    preRoll.clear()
                                    preRoll.append(retained)
                                    retained
                                }
                                shadow { it.onInvalidated("candidate_discarded") }
                                nativePause?.invalidate(NativePauseInvalidation.CANDIDATE_DISCARDED)
                                if (nativePause?.encoderFrozen != true) retainedPcmObserver?.onCandidateDiscarded()
                                retainedPreRollSampleCount = null
                                firstSpeechCaptureAtMs = null; firstSpeechAt = null
                                firstPartialAfterSpeechMs = null
                                lastPartial = ""
                                pendingEndpoint = false
                                resumedProposalSegmentCount = null
                                finalNativeEndpointGuard = null
                                lastVerdictState = null
                                lastVerdictProbability = null
                                fusedWaitDeferred = false
                                fusedContinueDeferred = false
                                fusedMetrics = null
                                asrRecoveryAttempts = 0
                                turnEnd.reset()
                                followupEvidence.reset()
                                followupAdmittedWithoutLiveWords = false
                                initialEvidenceAvailable = false
                                quietEvidence.reset()
                                quietEvidenceUsed = false
                                nativeSpeechEvidence.reset(); completedCues.reset(); completedCueEnd.reset(); asrInputStartSample = audioBytes / 2 - tail.size / 2
                                onSpeechResumed()
                                log("empty_speech_candidate ignored=true count=$emptyCandidates microphone=kept_open inactivitySince=last_detected_speech")
                                if (initialSilenceTimeoutMs == null || nowMs() - (if (nonverbal) startedAt else lastSpeechAt) < initialSilenceTimeoutMs) {
                                    decodeMs += nowMs() - finalizeStartedAt
                                    // Finish seals an ASR stream, so replace only that stream/engine.
                                    // The microphone keeps buffering opening words during model reload.
                                    val previous = transcriber
                                    transcriber = null
                                    previous?.close()
                                    if (previous != null) recognitionWork.retain(previous.recognitionWorkMetrics)
                                    val reloadAt = nowMs()
                                    transcriber = newTranscriber()
                                    recoveryAudio.clear()
                                    recoveryAudio.append(tail)
                                    if (tail.isNotEmpty()) transcriber?.accept(tail)
                                    modelLoadMs += nowMs() - reloadAt
                                    return@collect
                                }
                                reason = "initial_silence"
                            }
                            if (hasSpeech && finalTranscript.isBlank() && allowAudioOnlyTurns && recognitionIssue == null) {
                                log("audio_only_turn speechDetected=true destination=gemma")
                            }
                            // The owner seals against finalTranscript. Sending it as a new
                            // partial would cancel a matching draft immediately before seal.
                            log("asr_final chars=${finalTranscript.length} segments=${(transcriber as? SegmentedTranscriber)?.segments} " +
                                "audioComplete=$audioIsComplete issue=$recognitionIssue")
                        }
                        val endpointAuthority = when {
                            endpoint.cue == "smart_turn_complete" || endpoint.cue == SmartTurnEndpointPolicy.CUE_FUSED_TRANSCRIPT_COMPLETE ||
                                endpoint.cue == "smart_turn_continue" -> "smart_turn"
                            endpoint.cue == SmartTurnEndpointPolicy.CUE_FUSED_CEILING -> "fused_ceiling"
                            finalNativeEndpointGuard != null -> "guard"
                            else -> "fallback"
                        }
                        onMetrics(AsrCaptureMetrics(modelLoadMs, captureReadyMs, audioBytes / 32,
                            decodeMs, maxDecodeChunkMs, firstPartialAfterSpeechMs, partialUpdates,
                            nowMs() - finalizeStartedAt, reason, emptyCandidates,
                            lastSpeechAtMs?.let { (finalizeStartedAt - it).coerceAtLeast(0) },
                            endpoint.silenceMs, endpoint.cue, acousticMetrics.snapshot(),
                            maxRecognitionBacklogMs, recognitionBudget.largestWorkMs, finalDecodeMs,
                            recognitionWork.withActive(transcriber?.recognitionWorkMetrics, transcriber != null),
                            endpointAuthority = endpointAuthority,
                            silenceWaitedMs = endpointSilenceMs,
                            smartTurnState = if (endpointObserver != null)
                                (lastVerdictState ?: smartState).name else null,
                            smartTurnProbability = if (lastVerdictState != null)
                                lastVerdictProbability else smartDecision.probability,
                            endpointDeferrals = endpointDeferrals.toList(),
                            transcriptCompleteness = fusedMetrics?.completeness?.name?.lowercase(),
                            fusedDecidingFactor = fusedMetrics?.factor,
                            fusedBoundApplied = fusedMetrics?.bound), finalTranscript)
                        log("capture_endpoint_timing reason=$reason " +
                            "speechEndToFinalMs=${lastSpeechAtMs?.let { (nowMs() - it).coerceAtLeast(0) }} " +
                            "silenceDetectedToFinalMs=${speechQueue.latestSilenceDetectedAtMs?.takeIf { it >= lastSpeechAt }?.let { (nowMs() - it).coerceAtLeast(0) }} " +
                            "finalDecodeMs=$finalDecodeMs deferredPartialChunks=$deferredPartialChunks " +
                            "maxRecognitionWorkMs=${recognitionBudget.largestWorkMs} maxRecognitionBacklogMs=$maxRecognitionBacklogMs " +
                            "recognitionBacklogMs=${speechQueue.bufferedAudioMs} asrRecoveryAttempts=$asrRecoveryAttempts")
                        if (nativePause != null) log("native_pause_capture_summary eligibleFrames=$nativeEligibleFrames " +
                            "uncoveredEndpointFrames=$nativeUncoveredEndpointFrames proposals=$nativeProposalCount " +
                            "finalCue=${endpoint.cue} targetSilenceMs=${endpoint.silenceMs}")
                        if (endpointObserver != null || turnStopPolicy == TurnStopPolicy.DEADLINE) log("smart_turn_endpoint state=$smartState cue=${endpoint.cue} " +
                            "modelThroughSample=${smartDecision.modelThroughSample} retainedThroughSample=${audioBytes / 2} " +
                            "modelWake=$isModelWake decisionAtNs=$proposedEndpointAtNs speechEndMs=$lastSpeechAt " +
                            "silenceEvidenceMs=$endpointSilenceMs captureSilenceMs=${audioAt - lastSpeechAt} " +
                            "eligibility=${smartEligibility.reason} routeAllowed=$smartRouteAllowed " +
                            "completeness=${fusedMetrics?.completeness?.name?.lowercase()} " +
                            "factor=${fusedMetrics?.factor} bound=${fusedMetrics?.bound}")
                        endpointDecisionAtNs = proposedEndpointAtNs.takeIf { hasSpeech }
                        acceptedTurn = hasSpeech
                        log("turn_endpoint reason=$reason elapsedMs=${now - startedAt} " +
                            "silenceMs=${audioAt - lastSpeechAt} endpointCue=${endpoint.cue} " +
                            "targetSilenceMs=${endpoint.silenceMs} speechDetected=$hasSpeech")
                    } else if (now - lastLevelLogAt >= 1_000L) {
                        lastLevelLogAt = now
                        log("capture_level vad=silero rms=${signal.rms.toInt()} peak=${signal.peak} " +
                            "probability=${decision.probability} speech=${decision.isSpeech} speechDetected=$hasSpeech " +
                            "silenceMs=${audioAt - lastSpeechAt} processingLagMs=${(nowMs() - audioAt).coerceAtLeast(0)} " +
                            "recognitionBacklogMs=${speechQueue.bufferedAudioMs}")
                    }
                }
                } finally { endpointObserver?.setEndpointReadyListener(null); wake.close() }
                // flowOn's producer is cancelled and joined before the owner can
                // borrow the next reader. Prefetched but unacknowledged PCM stays
                // in the call session's history for that reader.
                if (acceptedTurn != null) {
                    log("capture_turn_finalized gateToFinalizedMs=${endpointGateFiredAtMs?.let { (nowMs() - it).coerceAtLeast(0) } ?: "unobserved"}")
                    turnCompleted.complete(acceptedTurn!!)
                }
                else if (!turnCompleted.isCompleted) {
                    nativePause?.invalidate(NativePauseInvalidation.CAPTURE_FAILED)
                    shadow { it.onInvalidated("capture_failed"); it.close() }
                    retainedPcmObserver?.onCaptureInvalidated(RetainedPcmObserver.Invalidation.CAPTURE_FAILED)
                    turnCompleted.completeExceptionally(IllegalStateException("Microphone stream ended before the turn completed."))
                }
            } catch (cancelled: CancellationException) {
                shadow { it.onInvalidated("cancelled"); it.close() }
                runCatching { nativePause?.invalidate(NativePauseInvalidation.CANCELLED) }
                runCatching { retainedPcmObserver?.onCaptureInvalidated(RetainedPcmObserver.Invalidation.CANCELLED) }
                turnCompleted.cancel()
                throw cancelled
            } catch (error: Throwable) {
                shadow { it.onInvalidated("capture_failed"); it.close() }
                // Deliver model/stream failures to the owner, not the Activity's uncaught handler.
                runCatching { nativePause?.invalidate(NativePauseInvalidation.CAPTURE_FAILED) }
                runCatching { retainedPcmObserver?.onCaptureInvalidated(RetainedPcmObserver.Invalidation.CAPTURE_FAILED) }
                turnCompleted.completeExceptionally(error)
            }
        }
        log("capture_ready pcmStartupMs=300 totalReadyMs=$captureReadyMs asrLoadMs=$modelLoadMs")
    }

    suspend fun awaitTurnCompletion(): Boolean = turnCompleted.await()

    suspend fun stop(): ByteArray = withContext(NonCancellable) {
        lifecycle.withLock {
            if (!stopped) {
                stopped = true
                shadow { it.close() }
                val backlogBeforeStop = input.bufferedAudioMs
                try {
                    input.stop()
                } finally {
                    collectionJob?.cancel()
                    collectionJob?.join()
                    collectionJob = null
                    nativePauseCertificate = nativePause?.certificateAfterJoin(
                        synchronized(pcm) { pcm.snapshot() }, endpointDecisionAtNs,
                        maxOf(backlogBeforeStop, input.bufferedAudioMs,
                            if (input.stoppedUnconsumedPcmBytes == 0L) 0L else 1L))
                    turnCompleted.cancel()
                    try { transcriber?.close() } finally { detector?.close() }
                    transcriber = null
                    detector = null
                    recoveryAudio.clear()
                    log("capture_stopped speechDetected=$hasSpeech")
                }
            }
            synchronized(pcm) {
                WavEncoder.pcm16Mono(if (hasSpeech) pcm.snapshot() else preRoll.snapshot(), input.sampleRateHz)
            }
        }
    }

    private fun publishPartial(text: String) {
        val partial = text.trim()
        turnEnd.update(partial, nowMs())
        if (partial.isNotBlank() && partial != lastPartial) {
            lastPartial = partial
            partialUpdates++
            if (firstPartialAfterSpeechMs == null) {
                firstPartialAfterSpeechMs = firstSpeechAt?.let { (nowMs() - it).coerceAtLeast(0) }
            }
            log("asr_partial chars=${partial.length} truncated=${partial.length > 900} text=${partial.take(900)}")
            onPartialTranscript(partial)
        }
    }

    private companion object {
        const val MAX_TURN_BYTES = 25 * 16_000 * 2
        /** Per-candidate cap on full re-decodes of the retained audio. One rescue
         * attempt is the designed path; one more covers a drain-deferred retry.
         * Beyond that the same audio cannot decode differently, so the turn
         * completes with its recognition issue instead of looping. */
        const val MAX_ASR_RECOVERY_ATTEMPTS = 2
    }
}
