package com.battlesbudz.jarvis.v2.runtime.turn

import android.content.Context
import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder
import com.battlesbudz.jarvis.v2.ai.ModelStore
import com.battlesbudz.jarvis.v2.ai.createResidentEngine
import com.battlesbudz.jarvis.v2.chat.ConversationHistory
import com.battlesbudz.jarvis.v2.conversation.ConversationSessionState
import com.battlesbudz.jarvis.v2.conversation.ConversationWork
import com.battlesbudz.jarvis.v2.diagnostics.DiagnosticRecorder
import com.battlesbudz.jarvis.v2.runtime.RuntimeVoiceResources
import com.battlesbudz.jarvis.v2.runtime.VoiceCapturePlan
import com.battlesbudz.jarvis.v2.runtime.VoiceTurnCaptureFactory
import com.battlesbudz.jarvis.v2.runtime.VoiceTurnOutputFactory
import com.battlesbudz.jarvis.v2.voice.TtsModelStore
import com.battlesbudz.jarvis.v2.voice.VoiceSessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Whether a prepared turn's engine must be vision-capable for snapshot
 * synthesis. Call turns key capability to the MODEL, never to the video
 * toggle sampled at preparation: every call starts with the toggle off and
 * the snapshot decision reads it live at finalization, so a toggle-keyed
 * sample structurally disables the first turn and any turn whose toggle
 * flips mid-question. Comparison trials are not calls and keep the
 * historical toggle sample.
 */
internal fun snapshotVisionCapability(supportsVision: Boolean, comparisonTrial: Boolean,
                                      videoToggleOn: Boolean): Boolean =
    supportsVision && (!comparisonTrial || videoToggleOn)

/** Pause drafting shares prefill's ASR-contention ceiling; capture completeness is checked at sealing. */
internal fun speculationAdmissible(directAudio: Boolean, hasCorrection: Boolean,
                                  earlyReady: Boolean, backlogMs: Long, thermalStatus: Int): Boolean =
    directAudio && !hasCorrection && earlyReady &&
        backlogMs <= com.battlesbudz.jarvis.v2.voice.VoiceWorkScheduler.PREFILL_BACKLOG_LIMIT_MS &&
        thermalStatus < 5

internal data class CallEngineResidency(val outcome: String, val reason: String, val rebuild: Boolean)

/** The call borrows the conversation owner's resident engine when its frozen capabilities can serve it. */
internal fun callEngineResidency(modelMatches: Boolean, audioEnabled: Boolean, audioRequired: Boolean,
                                 visionEnabled: Boolean, visionRequired: Boolean,
                                 nativeClosed: Boolean = false, nativeQuarantined: Boolean = false): CallEngineResidency {
    val reason = when {
        nativeQuarantined -> "native_quarantined"
        nativeClosed -> "native_closed"
        !modelMatches -> "model_mismatch"
        audioRequired && !audioEnabled -> "audio_capability_missing"
        visionRequired && !visionEnabled -> "vision_capability_missing"
        else -> null
    }
    return if (reason == null) CallEngineResidency("adopted_resident", "resident_satisfies_requirements", false)
    else CallEngineResidency("rebuilt", reason, true)
}

/** Prepares native/call resources and a started capture; lifetime cleanup owns every acquired handle. */
internal class VoiceTurnPreparation(
    private val context: Context,
    private val call: VoiceCallAccess,
    private val nativeState: ConversationSessionState,
    private val conversation: VoiceConversationAccess,
    private val modelStore: ModelStore,
    private val ttsModels: TtsModelStore,
    private val resources: RuntimeVoiceResources,
    private val conversationHistory: ConversationHistory,
    private val dialogue: VoiceDialogueContext,
    private val promptBuilder: ConversationPromptBuilder,
    private val memory: VoiceMemoryAccess,
    private val diagnosticRecorder: DiagnosticRecorder,
    private val earlyPrepFactory: ((kotlinx.coroutines.CoroutineScope, () -> Boolean, Boolean) -> com.battlesbudz.jarvis.v2.conversation.EarlyTurnPrepper?)? = null
) {
    companion object {
        private val nativePauseGenerations = java.util.concurrent.atomic.AtomicLong()
        /** Bind ownership before checkpoint/diagnostic/microphone setup can fail. */
        internal fun beginOwnedCall(
            controller: com.battlesbudz.jarvis.v2.voice.VoiceSessionController,
            conversationId: String,
            lifetime: VoiceTurnLifetime,
        ): com.battlesbudz.jarvis.v2.voice.VoiceCallRecord = synchronized(controller) {
            // A replacement that appeared during wake must never be adopted.
            if (controller.currentCallId() != null) {
                throw kotlinx.coroutines.CancellationException("voice_call_replaced_during_wake")
            }
            try {
                controller.beginCall(conversationId)
            } finally {
                // beginCall sets the identity before saving its checkpoint.
                lifetime.expectedResourceCall = controller.currentCallId()
            }
        }
    }

    suspend fun prepare(request: VoiceTurnRequest, observation: VoiceTurnObservation, lifetime: VoiceTurnLifetime): PreparedVoiceTurn {
        var directAudioTurn = request.directAudioTurn
        while (com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.paused.value) {
            call.status("Paused — microphone off. Tap Resume microphone to listen again.")
            kotlinx.coroutines.delay(250)
        }
        // Unknown holders alone do not block a call start; capture proves whether Android silences Faraday.
        com.battlesbudz.jarvis.v2.voice.MicrophoneHandoff.awaitCallStart(
            com.battlesbudz.jarvis.v2.voice.MicrophoneInterruptionMonitor.CALL_START_TIMEOUT_MS)
        check(lifetime.modelLease.acquireWhenIdle(ConversationWork.activeJobs.get() == 0)) {
            "Another model operation is still finishing. Please try again in a moment."
        }
        call.state.playback.value = com.battlesbudz.jarvis.v2.voice.VoicePlaybackFrame()
        observation.turnTrace.mark(com.battlesbudz.jarvis.v2.voice.VoiceTurnTrace.Stage.COLD_SETUP_STARTED)
        call.status(if (request.captionAsrEnabled) "Preparing speech recognition…" else "Preparing audio understanding…")
        val replyAsrEnabled = request.captionAsrEnabled
        // Reply interruption confirmation uses this ordinary capture's recognizer,
        // independently of whether the resulting turn is captioned for the model.
        // No comparison trials exist post-sweep, so the reply capture always
        // runs its own recognizer (the trial clause can never fire).
        val replyCaptureAsrEnabled = true
        val asrDirectory = if (replyCaptureAsrEnabled) request.asrEngine.prepare(context, call::status) else null
        observation.benchmark.configuration("asr_work_scope", when {
            replyAsrEnabled -> "caption_and_reply_capture"
            replyCaptureAsrEnabled -> "reply_capture_transcript_of_record"
            else -> "disabled_audio_comparison"
        })
        observation.benchmark.configuration("reply_capture_asr", replyCaptureAsrEnabled.toString())
        val persistedSpeechEngine = com.battlesbudz.jarvis.v2.voice.AsrEngine.selected(context)
        val persistedCaptionEngine = com.battlesbudz.jarvis.v2.voice.VoiceInputMode.captionEngine(context)
        val phononRelevant = persistedSpeechEngine == com.battlesbudz.jarvis.v2.voice.AsrEngine.PHONON ||
            persistedCaptionEngine == com.battlesbudz.jarvis.v2.voice.AsrEngine.PHONON ||
            request.asrEngine == com.battlesbudz.jarvis.v2.voice.AsrEngine.PHONON
        val phononStage = if (phononRelevant) com.battlesbudz.jarvis.v2.voice.PhononModelStore(context).installState()?.stage ?: "not_started" else null
        diagnosticRecorder.record("Voice ASR speech_selected=${persistedSpeechEngine.id} caption_selected=${persistedCaptionEngine?.id ?: "off"} " +
            "actual=${request.asrEngine.id} mode=${if (request.directAudioTurn) "gemma_audio_captions" else "transcribed_text"}" +
            (phononStage?.let { " phonon_stage=$it" } ?: "") + " turn=${request.asrTurnId}")
        check(modelStore.verifyIntegrity(modelStore.selectedModel())) { "The selected model failed integrity verification." }
        val selectedSpec = modelStore.selectedModel()
        val smartTurnModelFile = com.battlesbudz.jarvis.v2.voice.smartturn.SmartTurnSettings.store(context).availableFile()
        val comparisonLoadStarted = System.nanoTime()
        observation.benchmark.mark("llm_setup_started")
        // Snapshot synthesis: the turn's engine must be vision-capable
        // whenever the selected model supports vision, NOT keyed to the
        // video toggle's state at preparation time. Every call starts
        // with the toggle OFF (runVoiceTurn's onCallBegan resets it; the
        // toggle lives on the call screen), so a toggle sample taken
        // here is always false for a call's first turn and stale for any
        // turn where the user flips the toggle while speaking — yet the
        // snapshot decision reads the toggle LIVE at finalization. That
        // mismatch made turn 1 structurally incapable of attaching its
        // snapshot (build 1624: engine_not_vision_capable). Keying
        // capability to the model instead makes it follow the toggle at
        // finalization: toggling video on mid-call attaches on that same
        // turn, toggling off takes the summary path, and the engine is
        // built once per call, never rebuilt mid-question. Comparison
        // trials are not calls and keep the toggle sample.
        val snapshotVisionWanted = snapshotVisionCapability(
            supportsVision = selectedSpec.supportsVision,
            comparisonTrial = false,
            videoToggleOn = com.battlesbudz.jarvis.v2.voice.VoiceSessionUi.videoEnabled.value
        )
        val previousEngine = nativeState.engine
        val residency = if (previousEngine == null) null else callEngineResidency(
            modelMatches = previousEngine.modelId == selectedSpec.id,
            audioEnabled = previousEngine.audioEnabled,
            audioRequired = directAudioTurn || selectedSpec.supportsAudio,
            visionEnabled = previousEngine.visionEnabled,
            visionRequired = snapshotVisionWanted,
            nativeClosed = previousEngine.isNativeClosed,
            nativeQuarantined = previousEngine.isNativeQuarantined
        )
        val engineRecreated = previousEngine == null || residency?.rebuild == true
        if (engineRecreated) {
            nativeState.engine?.close()
            nativeState.engine = null
            nativeState.engine = createResidentEngine(
                selectedSpec, modelStore.fileFor(selectedSpec).path,
                modelStore.engineCacheRoot().path, visionRequired = snapshotVisionWanted
            )
        }
        val engine = requireNotNull(nativeState.engine)
        val setupMs = (System.nanoTime() - comparisonLoadStarted) / 1_000_000
        val engineOutcome = if (previousEngine == null) "created" else if (engineRecreated) "rebuilt" else "adopted_resident"
        val engineReason = when {
            previousEngine == null -> "resident_empty"
            engineRecreated -> requireNotNull(residency).reason
            else -> "resident_satisfies_requirements"
        }
        diagnosticRecorder.recordSummary("Engine residency: site=voice_call outcome=$engineOutcome reason=$engineReason " +
            "initializeMs=$setupMs model=${engine.modelId}")
        if (directAudioTurn) check(engine.audioEnabled) { "Select an audio-capable Gemma model for Gemma audio understanding." }
        observation.engine = engine
        observation.benchmark.mark("llm_setup_finished")
        observation.benchmark.metric("llm_setup_ms", setupMs)
        engine.onBenchmarkSubmission = observation.benchmark::submission
        engine.benchmarkPurpose = com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose.ANSWER
        // Persistent call conversation: a direct-audio follow-up turn in the
        // same call keeps the resident native conversation — persona,
        // call-start memory packet and dialogue were prefilled once and stay
        // loaded — instead of rebuilding it per turn. Every condition that
        // would make the resident context foreign or unsafe (a different or
        // not-yet-begun call, a recreated or closed engine, no resident
        // context, a pending confirmed-history rebuild, quarantine, a
        // comparison trial) falls back to the fresh-conversation path below,
        // which is byte-for-byte the previous behavior.
        var callSessionReusable = directAudioTurn && !engineRecreated &&
            nativeState.hasContext && dialogue.isCurrentCall(call.controller.currentCallId()) &&
            !engine.requiresConfirmedHistoryRebuild && !engine.isNativeQuarantined && !engine.isNativeClosed
        if (!callSessionReusable) {
            conversation.reset("voice_preparation_rebuild")
            if (directAudioTurn) engine.setToolsEnabled(false)
            nativeState.characters = 0
        }
        val ttsDirectory = ttsModels.ensureReady(request.ttsEngine, call::status)
        val followupBoundary = resources.resources.consumeFollowupBoundary()
        var input = resources.resources.borrowMicrophone("command", followupBoundary,
            communication = call.controller.currentCallId() != null)
        lifetime.microphone = input
        if (call.controller.currentCallId() == null) {
            observation.turnTrace.mark(com.battlesbudz.jarvis.v2.voice.VoiceTurnTrace.Stage.WAKE_WAIT_STARTED)
            val wakeDirectory = com.battlesbudz.jarvis.v2.voice.WakeWordModelStore(context).ensureReady(call::status)
            com.battlesbudz.jarvis.v2.voice.PassiveWakeListener(wakeDirectory,
                log = { diagnosticRecorder.record("Voice wake: $it") },
                onReady = {
                    call.status("Waiting for Hey Jarvis — microphone active")
                    if (call.state.returnToWakeCuePending.getAndSet(false)) lifetime.scope.launch {
                        com.battlesbudz.jarvis.v2.voice.VoiceCues.play(
                            com.battlesbudz.jarvis.v2.voice.VoiceCues.Cue.WAKE_LISTENING,
                            log = { diagnosticRecorder.recordImportant(it) })
                    }
                }).use { wake ->
                input.start()
                call.status("Preparing wake detector — microphone warming up…")
                wake.awaitWake(input)
            }
            beginOwnedCall(call.controller, conversationHistory.current.value.id, lifetime)
                .also { call.events.startDiagnostics("Voice Call ${it.id}") }
            input.stop()
            input = resources.resources.borrowMicrophone("command", communication = true)
            lifetime.microphone = input
            diagnosticRecorder.recordImportant("Wake word detected: Hey Jarvis. ASR and call audio start now.")
            lifetime.wokeThisTurn = true
            call.status("Hey Jarvis detected — getting ready to listen…")
        }
        val expectedCallId = call.controller.currentCallId()
            ?: throw kotlinx.coroutines.CancellationException("voice_call_ended_during_preparation")
        lifetime.expectedResourceCall = expectedCallId
        val smartTurnPreparationJob = lifetime.scope.coroutineContext[kotlinx.coroutines.Job]
        resources.smartTurn.prepareCall(
            expectedCallId = expectedCallId,
            model = smartTurnModelFile,
            ownerIsCurrent = { smartTurnPreparationJob?.isActive == true && call.state.armed &&
                call.controller.currentCallId() == expectedCallId },
        )
        lifetime.capturedInputBoundary = call.state.inputQueue.captionBoundary(expectedCallId)
        lifetime.capturedInputRevision = call.controller.currentInputRevision(expectedCallId)
        observation.benchmark.configuration("capture_profile", resources.appliedSpeechCaptureProfile.id)
        observation.benchmark.configuration("microphone_source_requested", if (resources.appliedSpeechCaptureProfile.communicationInput && android.os.Build.VERSION.SDK_INT >= 31) "VOICE_COMMUNICATION" else "VOICE_RECOGNITION")
        observation.benchmark.configuration("noise_suppression_requested", resources.appliedSpeechCaptureProfile.noiseSuppression.toString())
        observation.benchmark.configuration("echo_cancellation_requested", "true")
        observation.benchmark.configuration("effect_status_provenance", "requested_settings_actual_effects_in_microphone_diagnostics")
        val resourceKey = "$expectedCallId:${request.asrEngine.id}:${request.ttsEngine.id}"
        val models = resources.resources.modelsFor(resourceKey)
        dialogue.enterCall(expectedCallId)
        val provenance = call.controller.contextProvenance() +
            " sharedConversationId=${conversationHistory.current.value.id} sharedThreadEntries=${conversationHistory.current.value.messages.size}"
        var submissionIndex = 0
        engine.onPromptSubmitted = { submitted, audioSize ->
                diagnosticRecorder.recordInferencePrompt(
                "turn=${request.asrTurnId} submission=${++submissionIndex} model=${engine.modelId} " +
                    "mode=${if (audioSize > 0) "audio_text" else "text"} audioBytes=$audioSize " +
                    "audioCorrectionCount=not_observable promptChars=${submitted.length}\n" +
                    provenance + "\n${engine.inputContextDescription()}\nsummaryChars=${dialogue.summaryCharacters()}\n" +
                    "--- Exact submitted text begins ---\n$submitted\n--- Exact submitted text ends ---")
        }
        val voiceHistory = (conversationHistory.context(excludingCall = expectedCallId) +
            call.controller.conversationContext().map { ChatEntry(it.role, it.text) }).takeLast(24)
        // Audio-only trials retain keyword/VAD interruption without warming a recognizer.
        diagnosticRecorder.recordSummary("Voice TTS turn=${request.asrTurnId} engine=${request.ttsEngine.id} " +
            "speechPolicy=piper-natural-v1")
        val output = VoiceTurnOutputFactory(
            context, diagnosticRecorder, onPlayback = { call.state.playback.value = it }
        ).create(request.asrTurnId, ttsDirectory, request.ttsEngine, models, resources.resources,
            onDelivery = { delivery ->
                lifetime.finalSpeechDelivery.set(delivery)
                call.controller.updateDelivery(expectedCallId, delivery)
                com.battlesbudz.jarvis.v2.voice.NormalReplyPlayback.from(
                    request.asrTurnId, delivery, System.nanoTime() / 1_000_000
                )?.let { lifetime.normalReplyPlayback.complete(it) }
            }, onMetrics = observation.telemetry::recordTts, onTiming = observation.benchmark::markAt)
        lifetime.output = output
        call.state.output = output
        output.setInterrupted(com.battlesbudz.jarvis.v2.voice.MicrophoneHandoff.interrupted.value)
        // Queue native Piper initialization on the call's exclusive TTS worker. This remains
        // optional to capture admission: microphone_ready never waits for the warm-up job.
        com.battlesbudz.jarvis.v2.voice.launchCallTtsWarmup(lifetime.scope, models.ttsDispatcher) {
            try { output.preloadForCall() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Throwable) { diagnosticRecorder.record("Voice TTS call warm-up failed: ${error.message}") }
        }
        // Preload Piper while listening; this channel stays empty until final validation.
        lifetime.speechJob = lifetime.scope.launch(Dispatchers.Default) {
            try {
                output.speak(lifetime.speechChunks.receiveAsFlow().filter {
                    val binding = lifetime.answerMemoryBinding.get()
                    binding == null ||
                        (memory.delivery.binding.get() === binding && memory.fence.isValid(binding.ticket) && binding.context.isCurrent())
                }) {
                    observation.telemetry.recordFirstPlayback(expectedCallId, call.controller)
                    call.status("Jarvis is speaking…")
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Throwable) {
                diagnosticRecorder.record("Voice TTS failure: ${error.message}")
                call.status("Voice playback failed: ${error.message}")
            }
        }
        val incremental = com.battlesbudz.jarvis.v2.voice.IncrementalVoiceInput(
            lifetime.scope, promptBuilder.voiceInputPrefix(voiceHistory, (selectedSpec.contextTokens ?: 4096) < 2048), engine::createVoicePrefillSession,
            canPrefill = {
                val thermal = if (android.os.Build.VERSION.SDK_INT >= 29)
                    context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus ?: 0 else 0
                val allowed = !directAudioTurn && selectedSpec.incrementalGemmaInput && models.workScheduler.admitPrefill(input.bufferedAudioMs, thermal)
                diagnosticRecorder.record("Voice input scheduler: allowed=$allowed reason=${models.workScheduler.reason} " +
                    "thermal=$thermal cutoff=5 backlogMs=${input.bufferedAudioMs}")
                allowed
            }, log = {
                diagnosticRecorder.recordSummary("Voice incremental turn=${request.asrTurnId} $it")
                if (it.startsWith("input_final"))
                    diagnosticRecorder.recordTurnEvidence(request.asrTurnId, it.substringBefore(' '), it)
            })
        lifetime.preparation = incremental
        diagnosticRecorder.recordSummary("Voice input: speaker_identity=disabled interruption_policy=recognized_non_echo_words")
        val correction = request.queuedTypedInput?.let { typed ->
            com.battlesbudz.jarvis.v2.voice.CapturedVoiceTurn(
                typed.text, byteArrayOf(), utteranceId = typed.id, capturedAtMs = typed.capturedAtMs,
                origin = com.battlesbudz.jarvis.v2.voice.TranscriptOrigin.TYPED
            )
        } ?: call.state.pendingVoiceCorrection.getAndSet(null)
        correction?.handoff?.let { sealed ->
            check(sealed.claim(expectedCallId, conversationHistory.current.value.id, correction)) {
                "capture_first_handoff_stale_or_already_claimed"
            }
        }
        if (callSessionReusable && correction?.origin == com.battlesbudz.jarvis.v2.voice.TranscriptOrigin.TYPED) {
            // A typed interjection is a text turn, not a spoken follow-up: it
            // takes the fresh path exactly as before rather than appending to
            // the resident call conversation. Nothing native has run yet at
            // this point in preparation, so the reset is safe here.
            callSessionReusable = false
            conversation.reset("voice_preparation_recovery")
            engine.setToolsEnabled(false)
            nativeState.characters = 0
        }
        if (correction?.origin == com.battlesbudz.jarvis.v2.voice.TranscriptOrigin.TYPED) directAudioTurn = false
        val earlyAdmission = {
            val thermal = if (android.os.Build.VERSION.SDK_INT >= 29)
                context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus ?: 0 else 0
            val allowed = selectedSpec.incrementalGemmaInput &&
                models.workScheduler.admitPrefill(input.bufferedAudioMs, thermal)
            diagnosticRecorder.record("Voice early prep scheduler: allowed=$allowed reason=${models.workScheduler.reason} " +
                "thermal=$thermal cutoff=5 backlogMs=${input.bufferedAudioMs}")
            allowed
        }
        val earlyPrepper = if (correction == null)
            earlyPrepFactory?.invoke(lifetime.scope, earlyAdmission, directAudioTurn).also { lifetime.earlyPrep = it }
        else null
        val previousUser = voiceHistory.lastOrNull { it.role == "You" }?.text
        observation.benchmark.configuration("call_session_reuse",
            if (callSessionReusable) "persistent_native_conversation" else "fresh_conversation")
        val earlyPreparationJob = lifetime.scope.coroutineContext[kotlinx.coroutines.Job]
        // KEEP persistent-call exclusion: fixed-preface preparation requires a
        // pristine tools-off conversation, while a reusable call holds resident
        // context. The capture's own encoder seal is unaffected.
        val earlyGemma = if (directAudioTurn && correction == null && selectedSpec.incrementalGemmaInput &&
            !callSessionReusable)
            com.battlesbudz.jarvis.v2.voice.EarlyGemmaPreparationGate {
                earlyPreparationJob?.isActive == true && lifetime.modelLease.owned &&
                    call.controller.currentCallId() == expectedCallId && call.state.armed
            }.also { gate -> earlyPreparationJob?.invokeOnCompletion { gate.cancel() } }
        else null
        val earlyGemmaPreparation = if (earlyGemma != null) lifetime.scope.async {
            val started = System.nanoTime()
            observation.benchmark.mark("early_gemma_session_prepare_started")
            observation.benchmark.configuration("early_gemma_preface_policy", com.battlesbudz.jarvis.v2.ai.GemmaVoicePreface.POLICY)
            observation.benchmark.configuration("early_gemma_preface_scope", "immutable_app_instructions_only_system_role_no_history_memory_or_audio")
            try {
                check(engine.prepareVoiceConversation {
                    earlyPreparationJob?.isActive == true && lifetime.modelLease.owned &&
                        call.controller.currentCallId() == expectedCallId && call.state.armed
                }) { "early_gemma_preparation_owner_changed" }
                val elapsed = (System.nanoTime() - started) / 1_000_000
                observation.benchmark.metric("early_gemma_session_with_fixed_prefill_ms", elapsed)
                observation.benchmark.mark("early_gemma_fixed_prefill_completed")
                diagnosticRecorder.recordSummary("Voice early Gemma turn=${request.asrTurnId} " +
                    "sessionAndFixedPrefillMs=$elapsed completed=true historyPrefilled=false audioPrefilled=false " +
                    "policy=${com.battlesbudz.jarvis.v2.ai.GemmaVoicePreface.POLICY}")
                earlyGemma.complete()
            } catch (error: Throwable) {
                earlyGemma.cancel()
                observation.benchmark.configuration("early_gemma_preparation_failure", error.javaClass.simpleName)
                throw error
            }
        } else null
        var nativePreviewForTurn: com.battlesbudz.jarvis.v2.voice.NativeVoicePromptPreview? = null
        // KEEP E2B-only: the only admitted streaming encoder artifact and
        // WeightlessEncoderRecipe are SHA-pinned to the E2B recipe.
        // KEEP correction/typed exclusion: these inputs have no fresh spoken
        // candidate from this capture for the frozen-pause mechanism to seal.
        if (directAudioTurn && selectedSpec == com.battlesbudz.jarvis.v2.ai.ModelCatalog.gemma4E2b &&
            correction == null) {
            val freshPreview = if (!callSessionReusable) conversation.previewNativeAudioPrompt() else null
            nativePreviewForTurn = freshPreview
            val thermalAtAdmission = if (android.os.Build.VERSION.SDK_INT >= 29)
                context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus ?: 0 else 0
            val feeder = if (freshPreview != null && thermalAtAdmission < 5) {
                com.battlesbudz.jarvis.v2.voice.ProvisionalAudioPrefill(
                    freshPreview.exactPrompt, engine::createVoicePrefillSession, freshPreview.isCurrent
                ).also {
                    lifetime.provisionalAudio = it
                    it.start()
                }
            } else null
            if (freshPreview == null) {
                lifetime.provisionalAudioAdmissionReason = if (callSessionReusable) "persistent_call" else "no_preview"
                observation.benchmark.configuration("provisional_audio_admission",
                    if (callSessionReusable) "disabled_persistent_call" else "disabled_no_preview")
            } else if (thermalAtAdmission >= 5) {
                lifetime.provisionalAudioAdmissionReason = "thermal_ge_5"
                observation.benchmark.configuration("provisional_audio_admission", "disabled_thermal")
            }
            val preparationContext = kotlin.coroutines.coroutineContext
            val exactModelLease = lifetime.modelLease
            val exactTurnJob = lifetime.scope.coroutineContext[kotlinx.coroutines.Job]
            observation.benchmark.mark("native_audio_artifact_prepare_started")
            val artifact = kotlinx.coroutines.withContext(Dispatchers.IO) {
                com.battlesbudz.jarvis.v2.ai.audio.GemmaStreamingArtifactStore.acquire(
                    modelStore.fileFor(selectedSpec), modelStore.compiledCacheDirectory(selectedSpec),
                    readAsset = context.assets::open,
                    exactSourceVerified = { modelStore.matchesVerifiedArtifact(selectedSpec,
                        com.battlesbudz.jarvis.v2.ai.audio.WeightlessEncoderRecipe.SOURCE_SHA256) },
                    modelLeaseHeld = { exactModelLease.owned },
                    cancelled = { preparationContext[kotlinx.coroutines.Job]?.isActive != true })
                    .also {
                        lifetime.nativeAudioArtifact = it
                        observation.benchmark.mark("native_audio_artifact_prepare_finished")
                    }
            }
            try {
                lifetime.nativeAudioCapture = com.battlesbudz.jarvis.v2.voice.GemmaStreamingAudioCapture(
                    artifact, request.asrTurnId,
                    turnIsCurrent = { exactTurnJob?.isActive == true &&
                        call.controller.currentCallId() == expectedCallId && call.state.armed },
                    beforeEncoderCreate = { earlyGemma?.awaitReady() },
                    onEncoderPreparationWait = { waitMs ->
                        observation.benchmark.metric("native_encoder_early_prefill_wait_ms", waitMs)
                    }, cancelEncoderPreparation = { earlyGemma?.cancel() },
                    onProvisionalRows = feeder?.let { value -> value::onRows } ?: {},
                    onEncoderWork = { work ->
                        observation.benchmark.configuration("native_encoder_work_scope", "append_and_seal_api_wall_all_candidates_not_llm_prefill_or_individual_graph_steps")
                        observation.benchmark.metric("native_encoder_busy", if (work.busy) 1 else 0)
                        observation.benchmark.metric("native_encoder_append_calls", work.appendCalls)
                        observation.benchmark.metric("native_encoder_append_cumulative_ms", work.appendWorkNs / 1_000_000)
                        observation.benchmark.metric("native_encoder_append_max_ms", work.maxAppendWorkNs / 1_000_000)
                        observation.benchmark.metric("native_encoder_seal_work_ms", work.sealWorkNs / 1_000_000)
                        observation.benchmark.metric("native_encoder_queued_pcm_ms", work.queuedBytes / 32)
                        observation.benchmark.metric("native_encoder_peak_queued_pcm_ms", work.peakQueuedBytes / 32)
                        if (!work.busy) diagnosticRecorder.recordSummary("Voice encoder work turn=${request.asrTurnId} " +
                            "phase=${work.phase} appendCalls=${work.appendCalls} cumulativeMs=${work.appendWorkNs / 1_000_000} " +
                            "lastMs=${work.lastWorkNs / 1_000_000} maxMs=${work.maxAppendWorkNs / 1_000_000} " +
                            "sealMs=${work.sealWorkNs / 1_000_000} queuedPcmMs=${work.queuedBytes / 32}")
                    })
            } catch (error: Throwable) { artifact.close(); lifetime.nativeAudioArtifact = null; throw error }
            observation.benchmark.configuration("native_audio_encoder", "gemma4_e2b_stateful_cpu_v1")
            observation.benchmark.configuration("native_audio_encoder_sha256",
                com.battlesbudz.jarvis.v2.ai.audio.WeightlessEncoderRecipe.OUTPUT_SHA256)
        }
        val nativePauseGeneration = nativePauseGenerations.incrementAndGet().also { check(it > 0) }
        val nativeCapture = lifetime.nativeAudioCapture
        // KEEP persistent-call exclusion: a speculative draft generates on and
        // rollback resets the native conversation, which holds resident call
        // persona, memory and prior turns on reusable sessions.
        val nativePreview = if (nativeCapture != null && !callSessionReusable) nativePreviewForTurn else null
        // These two consumers cannot share one encoder candidate: a live
        // guest prefill owns it, so the pause proposal observer stays absent.
        val provisionalAudioOwnsCapture = lifetime.provisionalAudio?.isAlive == true
        if (nativeCapture != null && nativePreview != null && !provisionalAudioOwnsCapture) {
            val exactTurnJob = lifetime.scope.coroutineContext[kotlinx.coroutines.Job]
            val speculationAdmissibility = {
                val thermal = context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus ?: 0
                val backlogMs = input.bufferedAudioMs
                val earlyReady = earlyGemma == null || earlyGemma.ready
                val allowed = speculationAdmissible(directAudioTurn, correction != null,
                    earlyReady, backlogMs, thermal)
                diagnosticRecorder.recordSummary("Voice speculation turn=${request.asrTurnId} " +
                    "native_speculation_eligibility eligible=$allowed backlogMs=$backlogMs " +
                    "backlogLimit=${com.battlesbudz.jarvis.v2.voice.VoiceWorkScheduler.PREFILL_BACKLOG_LIMIT_MS} " +
                    "thermal=$thermal earlyReady=$earlyReady correction=${correction != null} " +
                    "persistentCall=kept toolsPromotion=no_tools_only model=E2B_only typed=excluded")
                allowed
            }
            // Record the turn's initial decision even if no pause proposal arrives;
            // the same lambda re-samples dynamic backlog/thermal at proposal time.
            speculationAdmissibility()
            lifetime.nativeSpeculation = com.battlesbudz.jarvis.v2.voice.NativeVoiceSpeculation(
                lifetime.scope, expectedCallId, request.asrTurnId, nativePauseGeneration,
                com.battlesbudz.jarvis.v2.voice.NativeSpeculativeAudioDriver(engine, nativeCapture), nativePreview,
                admissible = speculationAdmissibility, ownerIsCurrent = {
                    exactTurnJob?.isActive == true && lifetime.modelLease.owned &&
                        call.controller.currentCallId() == expectedCallId && call.state.armed
                }, observe = { event ->
                    observation.benchmark.mark(event.substringBefore(' '))
                    diagnosticRecorder.recordSummary("Voice speculation turn=${request.asrTurnId} $event")
                })
            lifetime.provisionalAudio?.disable("disabled_speculation")
            if (lifetime.provisionalAudio?.deadReason == "disabled_speculation") {
                lifetime.provisionalAudioAdmissionReason = "disabled_speculation"
                observation.benchmark.configuration("provisional_audio_admission", "disabled_speculation")
            }
            observation.benchmark.configuration("native_speculation", "frozen_pause_exact_prompt_v1")
            observation.benchmark.configuration("native_speculation_eligibility",
                "backlog_limit_ms=${com.battlesbudz.jarvis.v2.voice.VoiceWorkScheduler.PREFILL_BACKLOG_LIMIT_MS},thermal_lt_5,persistent_call=excluded,tools_promotion=no_tools_only,model=gemma4_e2b_only,correction=excluded")
            observation.benchmark.configuration("native_speculation_budget", "attempts=1,draft_ms=1500,held_chars=4096,held_utf8_bytes=16384,estimated_tokens=1024,callbacks=64,tts_pcm_bytes=0")
        } else {
            val ineligibleReason = when {
                provisionalAudioOwnsCapture -> "ineligible_provisional_audio_prefill"
                callSessionReusable -> "ineligible_call_session_persistent"
                else -> "ineligible_no_native_capture_or_current_context"
            }
            observation.benchmark.configuration("native_speculation", ineligibleReason)
            val backlogMs = input.bufferedAudioMs
            val thermal = if (android.os.Build.VERSION.SDK_INT >= 29)
                context.getSystemService(android.os.PowerManager::class.java)?.currentThermalStatus ?: 0 else 0
            val eligibility = "eligible=false reason=$ineligibleReason backlogMs=$backlogMs " +
                "backlogLimit=${com.battlesbudz.jarvis.v2.voice.VoiceWorkScheduler.PREFILL_BACKLOG_LIMIT_MS} " +
                "thermal=$thermal persistentCall=${if (callSessionReusable) "kept" else "not_applicable"} " +
                "toolsPromotion=no_tools_only model=E2B_only correction=excluded typed=excluded"
            observation.benchmark.configuration("native_speculation_eligibility", eligibility)
            diagnosticRecorder.recordSummary("Voice speculation turn=${request.asrTurnId} " +
                "native_speculation_eligibility $eligibility")
        }
        val exactShadowTurnJob = lifetime.scope.coroutineContext[kotlinx.coroutines.Job]
        val shadowTelemetry = com.battlesbudz.jarvis.v2.diagnostics.SmartTurnBenchmarkTelemetry(observation.benchmark) { category, evidence ->
            diagnosticRecorder.recordTurnEvidence(request.asrTurnId, category, evidence)
        }
        observation.benchmark.configuration("smart_turn_capture_route", if (directAudioTurn) "gemma_direct_audio" else "whisper_text")
        val shadowObserver = try { resources.smartTurn.beginCapture(
            expectedCallId, request.asrTurnId, nativePauseGeneration,
            model = smartTurnModelFile,
            telemetry = shadowTelemetry,
            ownerIsCurrent = { exactShadowTurnJob?.isActive == true && call.state.armed &&
                call.controller.currentCallId() == expectedCallId },
            observeCapture = correction == null,
            endpointEnabled = true,
            // Fused endpoint captures begin Smart Turn at the first quiet frame.
            endpointPauseAdmissionMs = 0L,
            admissionBlocker = {
                when {
                    lifetime.nativeSpeculation?.consumedEncoder == true -> "gemma_speculation"
                    else -> null
                }
            }) } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            resources.smartTurn.closeCall(expectedCallId)
            runCatching { observation.benchmark.configuration("smart_turn_mode", "unavailable_optional_setup") }
            null
        }
        // Preparation may fail before capture owns the observer. Completion revokes
        // that exact observer without closing a newer call or waiting for native work.
        exactShadowTurnJob?.invokeOnCompletion { shadowObserver?.close() }
        val capturePlan = VoiceCapturePlan(
            request.asrTurnId, request.asrEngine, asrDirectory, directAudioTurn, request.captionAsrEnabled, followupBoundary != null)
        val activeCapture = VoiceTurnCaptureFactory(
            context, diagnosticRecorder
        ).create(lifetime.scope, input, models, capturePlan, call::status,
            retainedPcmObserver = lifetime.nativeAudioCapture,
            shadowObserver = shadowObserver,
            needsFollowupTranscript = resources.resources::needsFollowupTranscript,
            nativePauseObserver = lifetime.nativeSpeculation,
            nativePauseTurnId = request.asrTurnId,
            nativePauseGeneration = nativePauseGeneration,
            onMetrics = { metrics, text -> observation.telemetry.recordAsr(metrics, text, lifetime.capture) },
            onPartialTranscript = { text ->
                if (!directAudioTurn) incremental.submit(text)
                if (earlyPrepper != null && earlyAdmission()) earlyPrepper.submit(text, previousUser)
                call.events.post {
                    if (call.state.capture === lifetime.capture) call.events.transcript("You", text, false)
                }
            })
        lifetime.capture = activeCapture
        call.state.capture = activeCapture
        if (correction == null) {
            observation.turnTrace.mark(com.battlesbudz.jarvis.v2.voice.VoiceTurnTrace.Stage.CAPTURE_START_STARTED)
            activeCapture.start(com.battlesbudz.jarvis.v2.voice.CallLifetimePolicy.initialSilenceTimeoutMs())
            observation.turnTrace.mark(com.battlesbudz.jarvis.v2.voice.VoiceTurnTrace.Stage.MICROPHONE_READY)
            observation.benchmark.mark("microphone_ready")
        }
        // The capture is live before awaiting this independent native preface
        // setup, so its ASR warm-up overlaps setup rather than adding to dead air.
        earlyGemmaPreparation?.await()
        val callAudioManager = context.getSystemService(android.media.AudioManager::class.java)
        val callStream = com.battlesbudz.jarvis.v2.voice.CallAudioRouting.stream
        diagnosticRecorder.recordImportant("Voice call route: turn=${request.asrTurnId} mode=${callAudioManager.mode} " +
            "usage=${com.battlesbudz.jarvis.v2.voice.CallAudioRouting.usage} stream=$callStream " +
            "volume=${callAudioManager.getStreamVolume(callStream)}/${callAudioManager.getStreamMaxVolume(callStream)}")
        kotlin.coroutines.coroutineContext.ensureActive()
        if (!call.controller.setStateIfCurrent(expectedCallId, VoiceSessionState.ACTIVELY_LISTENING)) {
            throw kotlinx.coroutines.CancellationException("voice_call_ended_during_capture_start")
        }
        call.status("Voice Call is listening — speak now.")
        if (correction == null && (lifetime.wokeThisTurn || call.state.resumeCommandCue.getAndSet(false))) {
            com.battlesbudz.jarvis.v2.voice.VoiceCues.play(
                com.battlesbudz.jarvis.v2.voice.VoiceCues.Cue.COMMAND_READY,
                log = { diagnosticRecorder.recordImportant(it) })
            diagnosticRecorder.recordImportant("Wake acknowledged; command microphone ready.")
        }
        return PreparedVoiceTurn(engine, selectedSpec, asrDirectory, ttsDirectory, input, expectedCallId, models, voiceHistory, output, incremental, activeCapture, correction,
            com.battlesbudz.jarvis.v2.voice.speaker.SpeakerGate.get(context), java.util.concurrent.atomic.AtomicBoolean(true),
            directAudioTurn, replyAsrEnabled, callSessionReusable = callSessionReusable)
    }
}
