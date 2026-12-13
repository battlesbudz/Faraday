package com.battlesbudz.jarvis.v2.runtime.turn

import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.ai.TurnOrchestrator
import com.battlesbudz.jarvis.v2.chat.ConversationHistory
import com.battlesbudz.jarvis.v2.diagnostics.DiagnosticRecorder
import com.battlesbudz.jarvis.v2.memory.ConversationMemorySource
import com.battlesbudz.jarvis.v2.runtime.FinalVoiceInputResolver
import com.battlesbudz.jarvis.v2.runtime.RuntimeVoiceResources
import com.battlesbudz.jarvis.v2.voice.AsrComparisonStore
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive

/** Produces final recognition evidence or a deliberate quiet/echo/control exit before dispatch. */
internal class VoiceTurnRecognition(
    private val call: VoiceCallAccess,
    private val conversation: VoiceConversationAccess,
    private val resources: RuntimeVoiceResources,
    private val conversationHistory: ConversationHistory,
    private val memory: VoiceMemoryAccess,
    private val turnOrchestrator: TurnOrchestrator,
    private val diagnosticRecorder: DiagnosticRecorder,
    private val asrComparisonStore: AsrComparisonStore
) {
    suspend fun recognize(request: VoiceTurnRequest, prepared: PreparedVoiceTurn, observation: VoiceTurnObservation, lifetime: VoiceTurnLifetime): VoiceStageResult<FinalizedVoiceTurn> {
        val inputBoundary = lifetime.capturedInputBoundary ?: call.state.inputQueue.captionBoundary(prepared.expectedCallId)
        val inputRevision = lifetime.capturedInputRevision
        if (prepared.correction == null) {
            // The ASR owner retains a begun utterance. A typed draft can hand off the
            // microphone only before speech starts; otherwise it stays FIFO behind that
            // immutable final input, so neither source is discarded or double-run.
            val captureFinished = lifetime.scope.async { prepared.activeCapture.awaitTurnCompletion() }
            val typedAvailable = lifetime.scope.async { call.state.inputQueue.awaitAvailable(prepared.expectedCallId) }
            val typedWon = kotlinx.coroutines.selects.select<Boolean> {
                captureFinished.onAwait { false }
                typedAvailable.onAwait { true }
            }
            if (typedWon && !prepared.activeCapture.hasSpeech) {
                observation.outcome = com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome.CANCELLED
                observation.failure = "typed_input_handoff"
                prepared.activeCapture.stop()
                captureFinished.cancelAndJoin()
                lifetime.finalMessage = "Typed Voice Call input accepted; processing it now."
                return VoiceStageResult.Finished(lifetime.finalMessage)
            }
            typedAvailable.cancelAndJoin()
            if (!captureFinished.isCompleted) captureFinished.await()
        }
        if (prepared.correction == null) {
            observation.benchmark.configuration("final_asr_status", prepared.activeCapture.finalAsrStatus)
            observation.benchmark.configuration("caption_finalization_reason", prepared.activeCapture.captionFinalizationReason)
        }
        observation.turnTrace.mark(com.battlesbudz.jarvis.v2.voice.VoiceTurnTrace.Stage.RECOGNITION_FINALIZED)
        observation.benchmark.mark("recognition_finalized")
        if (prepared.correction == null) {
            // Read only after the existing capture join. These are captured-frame
            // speech bounds and the accepted proposal, not recognition completion.
            prepared.activeCapture.firstSpeechCaptureAtMs?.let { observation.benchmark.markAt("speech_started", it) }
            prepared.activeCapture.endpointDecisionAtNs?.let { observation.benchmark.markAt("endpoint_decided", it / 1_000_000) }
            observation.benchmark.configuration("capture_overlap_scope",
                "same_java_clock;first_to_last_detected_speech_span_includes_internal_pauses;not_voiced_cpu_time")
        }
        val endpointAt = System.nanoTime()
        observation.telemetry.finalReadyAt.set(endpointAt)
        val audioBytes = prepared.correction?.wav ?: prepared.activeCapture.stop()
        val speculativeCaptureConfirmed = lifetime.nativeSpeculation?.confirmCapture(
            prepared.activeCapture.nativePauseCertificate, audioBytes) == true
        if (lifetime.nativeSpeculation?.consumedEncoder == true) {
            observation.benchmark.configuration("native_speculation_capture", if (speculativeCaptureConfirmed)
                "certified_frozen_candidate" else "full_recording_fallback")
            if (!speculativeCaptureConfirmed) lifetime.nativeSpeculation?.beforeNativeMutation()
        }
        (prepared.correction?.speechEndedAtMs ?: prepared.activeCapture.lastSpeechAtMs)?.let {
            observation.telemetry.speechEndedAt.set(it)
            observation.benchmark.markAt("speech_ended", it)
            observation.telemetry.publishLiveMetrics { metrics -> metrics.speechEnded(it) }
        }
        if (prepared.correction == null) observation.turnTrace.mark(com.battlesbudz.jarvis.v2.voice.VoiceTurnTrace.Stage.CAPTURE_CONSUMER_RELEASED)
        kotlin.coroutines.coroutineContext.ensureActive()
        if (call.controller.currentCallId() != prepared.expectedCallId) {
            throw kotlinx.coroutines.CancellationException("voice_call_changed_during_recognition")
        }
        val asrTranscript = prepared.correction?.transcript ?: prepared.activeCapture.finalTranscript
        // One observation of evidence that ALREADY exists after the existing capture join.
        // Missing final evidence stays missing; this check cannot refresh or finalize ASR.
        val rejectedByPlaybackEcho = asrTranscript.isNotBlank() && resources.resources.rejectsFollowupEcho(
            asrTranscript, prepared.correction?.firstSpeechCaptureAtMs ?: prepared.activeCapture.firstSpeechCaptureAtMs)
        val snapshotOwner = com.battlesbudz.jarvis.v2.voice.FinalWhisperFarewellSnapshot.Owner(
            prepared.expectedCallId, request.asrTurnId, inputRevision ?: -1L)
        fun currentSnapshotOwner() = call.controller.currentInputRevision(prepared.expectedCallId)?.let {
            com.battlesbudz.jarvis.v2.voice.FinalWhisperFarewellSnapshot.Owner(prepared.expectedCallId, request.asrTurnId, it)
        }
        val finalWhisperSnapshot = com.battlesbudz.jarvis.v2.voice.FinalWhisperFarewellSnapshot.capture(
            snapshotOwner, currentSnapshotOwner(),
            isWhisper = request.asrEngine == com.battlesbudz.jarvis.v2.voice.AsrEngine.WHISPER &&
                (prepared.correction == null || prepared.correction.handoff != null &&
                    prepared.correction.finalAsrEngineId == request.asrEngine.id),
            transcript = asrTranscript,
            finalAsrStatus = prepared.correction?.finalAsrStatus ?: prepared.activeCapture.finalAsrStatus,
            captionFinalizationReason = prepared.correction?.captionFinalizationReason ?: prepared.activeCapture.captionFinalizationReason,
            recognitionIssue = prepared.correction?.recognitionIssue ?: prepared.activeCapture.recognitionIssue,
            rejectedByPlaybackEcho = rejectedByPlaybackEcho)
        if (prepared.directAudioTurn) {
            val ended = call.state.inputQueue.publishWithoutNextInput(inputBoundary) {
                synchronized(call.controller) {
                    val goodbye = finalWhisperSnapshot.farewellIfCurrent(currentSnapshotOwner())
                    goodbye != null && call.controller.finishInputIfCurrent(prepared.expectedCallId,
                        snapshotOwner.inputRevision, goodbye)
                }.also { if (it) call.state.inputQueue.end(prepared.expectedCallId) }
            }
            if (ended) {
                observation.benchmark.configuration("request_scope", "already_final_whisper_goodbye")
                call.events.returnToWake(prepared.expectedCallId)
                lifetime.finalMessage = com.battlesbudz.jarvis.v2.voice.VoiceCallPolicy.ENDED_PREFIX + " goodbye."
                return VoiceStageResult.Finished(lifetime.finalMessage)
            }
        }
        if (prepared.correction == null) observation.telemetry.hypothesis = asrTranscript
        val audioIsComplete = prepared.correction?.audioIsComplete ?: prepared.activeCapture.audioIsComplete
        var recognitionIssue = prepared.correction?.recognitionIssue ?: prepared.activeCapture.recognitionIssue
        if (prepared.directAudioTurn) {
            // Caption errors are not audio understanding failures. Only the retained
            // recording's completeness/capacity may block this native audio request.
            observation.benchmark.configuration("caption_recognition_issue", recognitionIssue ?: "none")
            recognitionIssue = com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.retainedAudioIssue(
                recognitionIssue, requireNotNull(prepared.engine).audioEnabled, audioIsComplete, audioBytes.size)
        }
        val finalizedCaptionPreview = com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.liveTranscript.value
        if (call.state.capture === prepared.activeCapture) call.state.capture = null
        if (prepared.directAudioTurn) call.events.post {
            // Retire this capture's provisional preview at its endpoint. A later
            // interruption may already own a new preview; never clear that text.
            if (call.controller.currentCallId() == prepared.expectedCallId) {
                com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.liveTranscript.compareAndSet(finalizedCaptionPreview, "")
            }
        }
        call.status("Processing your Voice Call turn locally…")
        if (prepared.correction == null && !prepared.activeCapture.hasSpeech) {
            observation.outcome = com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome.NO_SPEECH
            diagnosticRecorder.record("Voice call inactivity: capture window completed; armed session retained")
            lifetime.finalMessage = com.battlesbudz.jarvis.v2.voice.CallLifetimePolicy.waitingStatus()
            return VoiceStageResult.Finished(lifetime.finalMessage)
        }
        if (prepared.correction == null && rejectedByPlaybackEcho) {
            observation.outcome = com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome.REJECTED
            observation.failure = "own_playback_echo_followup"
            observation.benchmark.configuration("echo_rejection_scope", "playback_tail_onset_and_all_clauses_match")
            prepared.incremental.close()
            call.events.post { com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.liveTranscript.value = "" }
            diagnosticRecorder.recordImportant("Voice input rejected: own playback echo in handoff tail; microphone sensitivity unchanged.")
            lifetime.finalMessage = "Voice Call is listening — speak now."
            return VoiceStageResult.Finished(lifetime.finalMessage)
        }
        // Final ASR text belongs on screen immediately, before pending input processing is joined.
        if (!prepared.directAudioTurn && asrTranscript.isNotBlank()) call.events.post {
            if (call.controller.currentCallId() == prepared.expectedCallId) call.events.transcript("You", asrTranscript, true)
        }
        diagnosticRecorder.recordSummary("Voice recognition turn=${request.asrTurnId} path=${if (prepared.correction == null) "normal" else "after_keyword"} " +
            "engine=${request.asrEngine.id} asrChars=${asrTranscript.length} gemmaTranscriptionFallback=${asrTranscript.isBlank()} " +
            "speechGate=engine_default")
        val sealStarted = System.nanoTime()
        prepared.incremental.seal()
        val preparedText = prepared.incremental.takeIf { !prepared.directAudioTurn && asrTranscript.isNotBlank() && recognitionIssue == null }
        if (preparedText == null) prepared.incremental.close()
        observation.turnTrace.mark(com.battlesbudz.jarvis.v2.voice.VoiceTurnTrace.Stage.PREPARATION_SEALED)
        observation.benchmark.mark("preparation_sealed")
        diagnosticRecorder.recordSummary("Voice pipeline turn=${request.asrTurnId} stage=preparation_sealed " +
            "workMs=${(System.nanoTime() - sealStarted) / 1_000_000} " +
            "sinceEndpointMs=${(System.nanoTime() - endpointAt) / 1_000_000}")
        val resolvedInput = prepared.engine?.let { liteRt -> FinalVoiceInputResolver(
            engine = com.battlesbudz.jarvis.v2.runtime.LiteRtFinalVoiceTranscriptionEngine(liteRt),
            resetConversation = { reason -> conversation.reset(reason) },
            benchmark = observation.benchmark, turnTrace = observation.turnTrace,
            recordDiagnostic = diagnosticRecorder::recordImportant, reportStatus = call::status
        ).resolve(asrTranscript, audioBytes, prepared.directAudioTurn, recognitionIssue, request.asrEngine.label,
            requireWordConfirmation = prepared.correction == null &&
                prepared.activeCapture.followupAdmittedWithoutLiveWords,
            residentCallContext = prepared.callSessionReusable)
        } ?: com.battlesbudz.jarvis.v2.runtime.ResolvedVoiceInput(asrTranscript,
            recognitionIssue ?: if (asrTranscript.isBlank()) "whisper_transcript_unavailable" else null)
        val resolvedTranscript = resolvedInput.text
        recognitionIssue = resolvedInput.recognitionIssue
        observation.failure = recognitionIssue
        if (recognitionIssue != null) observation.outcome = com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome.REJECTED
        if (com.battlesbudz.jarvis.v2.voice.TranscriptContent.isSoundOnly(resolvedTranscript)) {
            observation.outcome = com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome.NO_SPEECH
            prepared.incremental.close()
            diagnosticRecorder.recordImportant("Voice input: nonverbal_candidate ignored=true source=audio_fallback destination=none")
            lifetime.finalMessage = "Voice Call is listening — speak now."
            return VoiceStageResult.Finished(lifetime.finalMessage)
        }
        val transcript = com.battlesbudz.jarvis.v2.voice.TranscriptContent.speech(resolvedTranscript)
        diagnosticRecorder.recordTurnEvidence(request.asrTurnId, "recognition_text",
            if (prepared.directAudioTurn)
                "engine=${request.asrEngine.id} audioOnlyResolution=audio_only recognizerOutput=$asrTranscript " +
                    "transcriptionFallback=${asrTranscript.isBlank()} audioComplete=$audioIsComplete"
            else "engine=${request.asrEngine.id} transcriptionFallback=${asrTranscript.isBlank()} audioComplete=$audioIsComplete\n" +
                "asr=$asrTranscript\nresolved=$transcript")
        if (asrTranscript.isBlank()) {
            diagnosticRecorder.recordTurnEvidence(request.asrTurnId, "recognition_decode",
                (prepared.activeCapture.finalRecognitionEvidence ?: "attempted=0 decoded=0 emptyReason=no_segments noSpeechMeasure=unavailable") +
                    " finalAsrStatus=${prepared.correction?.finalAsrStatus ?: prepared.activeCapture.finalAsrStatus}" +
                    " captionFinalizationReason=${prepared.correction?.captionFinalizationReason ?: prepared.activeCapture.captionFinalizationReason}")
            diagnosticRecorder.recordImportant("Voice audio fallback finished: chars=${transcript.length} source=gemma")
        }
        if (prepared.correction == null) diagnosticRecorder.recordTurnEvidence(request.asrTurnId, "caption_finalization",
            "finalAsrStatus=${prepared.activeCapture.finalAsrStatus} captionFinalizationReason=${prepared.activeCapture.captionFinalizationReason}")
        if (!prepared.directAudioTurn && recognitionIssue == null && transcript.isNotBlank()) {
            memory.capture(prepared.correction?.utteranceId ?: request.asrTurnId, conversationHistory.current.value.id,
                prepared.expectedCallId, if (prepared.correction?.origin == com.battlesbudz.jarvis.v2.voice.TranscriptOrigin.TYPED)
                    ConversationMemorySource.TEXT else ConversationMemorySource.VOICE,
                transcript, prepared.correction?.capturedAtMs ?: System.currentTimeMillis())
        }
        if (recognitionIssue == null && com.battlesbudz.jarvis.v2.voice.VoiceCallPolicy.isGoodbye(transcript)) {
            observation.outcome = com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome.COMPLETE
            observation.benchmark.configuration("request_scope", "voice_control_goodbye")
            prepared.incremental.close()
            call.controller.appendTranscript("You", transcript)
            call.events.returnToWake(prepared.expectedCallId)
            if (!prepared.directAudioTurn && transcript != asrTranscript) call.events.post { call.events.transcript("You", transcript, true) }
            diagnosticRecorder.record("Voice call ended reason=spoken_goodbye")
            lifetime.finalMessage = com.battlesbudz.jarvis.v2.voice.VoiceCallPolicy.ENDED_PREFIX + " goodbye."
            return VoiceStageResult.Finished(lifetime.finalMessage)
        }
        if (recognitionIssue == null && com.battlesbudz.jarvis.v2.voice.VoiceStopRequest.matches(transcript)) {
            observation.outcome = com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkOutcome.COMPLETE
            observation.benchmark.configuration("request_scope", "voice_control_stop")
            prepared.incremental.close()
            call.controller.appendTranscript("You", transcript)
            conversation.reset("recognition_cleanup")
            diagnosticRecorder.recordImportant("Voice control: stop_reply source=final_transcript call_remains_active=true")
            lifetime.finalMessage = "Voice Call is listening — speak now."
            return VoiceStageResult.Finished(lifetime.finalMessage)
        }
        asrComparisonStore.update(request.asrTurnId, "prepared", false)
        val transcriptDisposition = prepared.activeCapture.finalTranscriptDisposition
        diagnosticRecorder.recordTurnEvidence(request.asrTurnId, "recognition_transcript_landing",
            "asrTranscriptChars=${asrTranscript.length} disposition=$transcriptDisposition " +
                "decodeEvidence=${prepared.activeCapture.finalRecognitionEvidence ?: "unavailable"}")
        if (prepared.directAudioTurn) {
            diagnosticRecorder.record("Direct audio resolution\nmode=audio_only captureId=${request.asrTurnId}\n" +
                "recognizerOutput=${asrTranscript ?: "absent"}\ntranscriptDisposition=$transcriptDisposition\n" +
                "audioBytes=${audioBytes.size} prepared=false")
        } else {
            diagnosticRecorder.record("Voice ASR final\ntext=$transcript\naudioBytes=${audioBytes.size}\n" +
                "prepared=false inputMode=incremental_text audioForAnswer=false")
        }
        if (!prepared.directAudioTurn && transcript != asrTranscript) call.events.post {
            if (call.controller.currentCallId() == prepared.expectedCallId) call.events.transcript("You", transcript, true)
        }
        diagnosticRecorder.recordSummary("Voice pipeline turn=${request.asrTurnId} stage=reply_dispatch " +
            "sinceEndpointMs=${(System.nanoTime() - endpointAt) / 1_000_000}")
        // Action mode is entered only after final ASR and the shared strict plan. It keeps
        // native work on acceptedVoiceActions while this turn owns an ASR-only follow-up pump.
        val initialActionPlan = if (!prepared.directAudioTurn && recognitionIssue == null)
            turnOrchestrator.plan(transcript, prepared.voiceHistory.map { it.role to it.text }).actionPlan
            else ActionTurnPlan.NotAction
        var provisionalSession: com.battlesbudz.jarvis.v2.voice.VoicePrefillSession? = null
        val provisional = lifetime.provisionalAudio
        val captureForAudio = lifetime.nativeAudioCapture
        val canFinalizeProvisional = prepared.directAudioTurn && recognitionIssue == null &&
            lifetime.nativeSpeculation?.consumedEncoder != true
        if (provisional != null && lifetime.nativeSpeculation?.consumedEncoder == true) {
            provisional.disable("disabled_speculation")
        }
        val sealedNativeAudio = if (prepared.directAudioTurn && recognitionIssue == null &&
            lifetime.nativeSpeculation?.consumedEncoder != true) {
            captureForAudio?.sealAfterCaptureJoined(audioBytes,
                prepared.activeCapture.endpointDecisionAtNs, prepared.activeCapture.retainedPreRollSampleCount)
        } else null
        if (provisional != null && canFinalizeProvisional && provisional.isAlive && sealedNativeAudio != null) {
            try {
                val sealed = sealedNativeAudio.content
                provisionalSession = provisional.complete(sealed.projectedRows(),
                    sealed.audioTokenCount, sealed.embeddingWidth)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Throwable) {
                provisional.disable("sealed_rows_unavailable:${error.javaClass.simpleName}")
            }
        }
        if (provisionalSession != null) {
            val sealed = sealedNativeAudio?.content
            if (sealed == null || provisional?.matchesSealedShape(sealed.audioTokenCount, sealed.embeddingWidth) != true) {
                runCatching { provisionalSession?.close() }
                provisional?.disable("sealed_identity_mismatch")
                provisionalSession = null
            }
        }
        if (provisional != null && provisionalSession == null && provisional.deadReason == null)
            provisional.disable("provisional_session_unavailable")
        if (captureForAudio != null && provisionalSession == null) {
            val reason = provisional?.deadReason ?: when {
                lifetime.provisionalAudioAdmissionReason != null -> lifetime.provisionalAudioAdmissionReason!!
                lifetime.nativeSpeculation?.consumedEncoder == true -> "disabled_speculation"
                prepared.correction != null -> "correction_turn"
                prepared.callSessionReusable -> "persistent_call"
                else -> "no_preview"
            }
            val outcome = if (provisional == null) "not_offered" else "discarded"
            if (lifetime.provisionalAudioSummaryRecorded.compareAndSet(false, true))
                diagnosticRecorder.recordSummary("provisional_audio outcome=$outcome reason=$reason " +
                    "rowsFed=${provisional?.rowsFed ?: 0} chunks=${provisional?.chunksFed ?: 0}")
        }
        kotlin.coroutines.coroutineContext.ensureActive()
        val earlyPrep = lifetime.earlyPrep?.resultIfReady()
        diagnosticRecorder.recordSummary("early_prep offered=${earlyPrep != null} partialChars=${earlyPrep?.partialText?.length ?: 0}")
        return VoiceStageResult.Ready(FinalizedVoiceTurn(transcript, asrTranscript, audioBytes, audioIsComplete,
            recognitionIssue, preparedText, endpointAt, initialActionPlan, sealedNativeAudio?.content,
            sealedNativeAudio?.timing,
            lifetime.nativeSpeculation?.takeIf { it.consumedEncoder }, earlyPrep,
            provisionalSession, provisional?.expectedPrompt,
            provisional?.rowsFed ?: 0, provisional?.chunksFed ?: 0,
            provisional?.deadReason ?: if (provisionalSession == null && provisional != null) "provisional_session_unavailable" else null,
            provisional?.let { it::previewIsStillCurrent } ?: { false }))
    }
}
