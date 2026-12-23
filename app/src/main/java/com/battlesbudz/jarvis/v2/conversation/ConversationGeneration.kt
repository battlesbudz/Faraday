package com.battlesbudz.jarvis.v2.conversation

import android.net.Uri
import com.battlesbudz.jarvis.v2.ChatEntry
import com.battlesbudz.jarvis.v2.actions.ActionRequest
import com.battlesbudz.jarvis.v2.actions.ActionControlPolicy
import com.battlesbudz.jarvis.v2.actions.ActionTurnPlan
import com.battlesbudz.jarvis.v2.actions.ToolFolder
import com.battlesbudz.jarvis.v2.actions.ToolFolders
import com.battlesbudz.jarvis.v2.actions.ActionTurnRunner
import com.battlesbudz.jarvis.v2.actions.ExecutionResult
import com.battlesbudz.jarvis.v2.actions.NativeActionDecoder
import com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder
import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.ai.ToolCall
import com.battlesbudz.jarvis.v2.ai.TurnKind
import com.battlesbudz.jarvis.v2.chat.AnswerQualityPolicy
import com.battlesbudz.jarvis.v2.chat.AssistantStreamFilter
import com.battlesbudz.jarvis.v2.chat.AssistantText
import com.battlesbudz.jarvis.v2.chat.ToolCallMarkup
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.harness.HarnessConfig
import com.battlesbudz.jarvis.v2.harness.ReplayTurnRecord
import com.battlesbudz.jarvis.v2.vision.NativeVision
import com.battlesbudz.jarvis.v2.vision.NativeVisionSnapshot
import com.battlesbudz.jarvis.v2.vision.PhoneVisionClient
import com.battlesbudz.jarvis.v2.vision.VisionContextFormatter
import com.battlesbudz.jarvis.v2.vision.VisionServerSettings
import com.battlesbudz.jarvis.v2.voice.AudioToolGuard
import com.battlesbudz.jarvis.v2.voice.CallVisualContext
import com.battlesbudz.jarvis.v2.voice.FinalVoiceToolGuard
import com.battlesbudz.jarvis.v2.voice.VoiceRepetitionGuard
import com.battlesbudz.jarvis.v2.work.TurnOwnership
import com.battlesbudz.jarvis.v2.work.TurnSupersededException
import java.io.InputStream
import org.json.JSONObject

internal fun certifiedModeForTurn(directAudio: Boolean, toolsAllowed: Boolean,
                                  folder: ToolFolder = ToolFolder.FAILOPEN_ALL):
    com.battlesbudz.jarvis.v2.ai.NativeConversationCertificate =
    com.battlesbudz.jarvis.v2.ai.NativeConversationCertificate(when {
        directAudio -> com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO
        toolsAllowed -> com.battlesbudz.jarvis.v2.ai.NativeConversationMode.TOOL_VOICE
        else -> com.battlesbudz.jarvis.v2.ai.NativeConversationMode.ORDINARY_TEXT
    }, folder)

/** Owns draft streaming, native input selection and strictly journaled compatibility tool calls. */
internal class ConversationGeneration(
    private val modelSession: ConversationModelSession,
    private val references: ConversationReferences,
    private val promptBuilder: ConversationPromptBuilder,
    private val openAttachment: (Uri) -> InputStream?,
    private val diagnostics: ConversationDiagnostics,
    /**
     * M1d: model-proposed screen mutations never auto-dispatch (D23); the
     * runtime parks them for the user's explicit approval instead.
     */
    private val onNeedsApproval: (suspend (ActionRequest) -> ExecutionResult)? = null,
    /**
     * App assets for the native on-device vision models. Null disables the
     * vision context injection (existing behavior, e.g. unit tests).
     */
    private val appAssets: android.content.res.AssetManager? = null,
    /**
     * Vision-server config snapshot for this turn. When it reports
     * enabled with a non-blank token, chat-photo vision goes to the
     * Phone Inference server instead of the in-process models. Read
     * fresh per turn so a Settings change applies without restart.
     */
    private val visionServerConfig: () -> VisionServerSettings.Config? = { null },
    /**
     * Video-call step 4: the live call camera's tracked scene as prompt
     * context, read fresh per turn (the [visionServerConfig] pattern).
     * [CallVisualContext.INACTIVE] unless a video call service is running,
     * so ordinary turns are untouched; consulted only for voice /
     * call-owned turns, and never for comparison trials. The argument is
     * the turn engine's image capability, which gates snapshot synthesis:
     * a vision-capable engine gets the retained frame attached (and the
     * full 15-second track block); any other engine gets step 4's summary.
     */
    private val callVisualContext: (Boolean) -> CallVisualContext.Decision = { CallVisualContext.INACTIVE },
    /** Best-effort structured replay capture; failures never affect a live turn. */
    private val replayCapture: (ReplayTurnRecord) -> Unit = {},
    private val harnessVersion: () -> Int = { HarnessConfig.DEFAULT.version },
) {
    suspend fun generate(invocation: ConversationInvocation, contextLimit: Int,
                         routed: RoutedConversation, prepared: PreparedConversation,
                         promptHistory: List<ChatEntry>, turnPrompt: ConversationPrompt,
                         engine: ConversationBackend, reply: ConversationReply,
                         phoneActions: ConversationActions,
                         telemetry: ConversationInferenceTelemetry,
                         turnOwnership: TurnOwnership? = null): ConversationDraft {
        // M7 turn guard: a turn superseded before generation starts must
        // not touch shared session state at all.
        turnOwnership?.checkCurrent()
        telemetry.attach(engine, prepared.history, prepared.captureReceipt)
        val directAudio = invocation.directVoiceAudio
        val frontDoorAllowsTools = if (directAudio) directAudioAllowsTools(routed.frontDoor)
            else routed.frontDoor?.toolsOffered == true
        val allowTools = modelSession.selectedModel().supportsTools &&
            (routed.actionPlan is ActionTurnPlan.Ready || frontDoorAllowsTools) && invocation.speakerActionEligible
        // Keep policy accounting aligned with the native configuration reset below.
        if (engine.toolsEnabled != allowTools) {
            turnOwnership?.checkCurrent()
            modelSession.clearContextAccounting()
        }
        val groundedVoice = invocation.voiceAudio != null && !prepared.referenceContext.isNullOrBlank()
        val guard = repetitionGuard(invocation, routed, prepared, reply, groundedVoice)
        val audioRefusalStreamGate = if (invocation.directVoiceAudio || invocation.voiceAudio != null)
            AudioRefusalStreamGate { safe -> if (guard != null) guard.accept(safe) else reply.postToken(safe) }
        else null
        if (invocation.voiceAudio != null) diagnostics.record("Voice sentence streaming: " +
            "suppliedReference=$groundedVoice actionGuard=$allowTools")
        val stream = AssistantStreamFilter { safe ->
            if ((routed.plan.kind == TurnKind.NORMAL_CHAT || groundedVoice) && routed.actionPlan !is ActionTurnPlan.Ready) {
                if (audioRefusalStreamGate != null) audioRefusalStreamGate.accept(safe)
                else if (guard != null) guard.accept(safe) else reply.postToken(safe)
            }
        }
        val attachments = readConversationAttachments(invocation.imageUri, invocation.audioUri, reply.benchmark, openAttachment)
        // Native on-device vision: when the turn carries an image, run all
        // four models in-process and fuse the structured detections into
        // Gemma's prompt as authoritative context (replaces the old Termux
        // HTTP path). One message combines detection + Gemma's understanding.
        val visionAssets = appAssets
        val visionImageBytes = attachments.image
        // Retain structured vision output alongside the formatted prompt block
        // so replay records can be rendered again by a later formatter.
        var visionSnapshot: NativeVisionSnapshot? = null
        var visionSource: String? = null
        val visionContext = if (visionImageBytes != null) {
            val serverConfig = visionServerConfig()
            if (serverConfig?.enabled == true) {
                // Phone Inference server: when enabled, the server is
                // authoritative for this turn. A failure surfaces as a
                // failure note instead of silently falling back to
                // in-process vision — otherwise a user testing the server
                // path could never tell whether the server was exercised.
                runCatching {
                    require(serverConfig.token.isNotBlank()) {
                        "Phone Inference server is enabled but no X-Vision-Token is saved. " +
                            "Paste the token from the Phone Inference app into Settings."
                    }
                    val snapshot = PhoneVisionClient().detect(visionImageBytes, serverConfig.token)
                    visionSnapshot = snapshot
                    visionSource = "server"
                    reply.benchmark.metric("phone_vision_server_ms", snapshot.totalMs.toLong())
                    VisionContextFormatter.formatServerDetections(snapshot.detections, snapshot.totalMs)
                }.getOrElse { error ->
                    diagnostics.summary("Phone Inference server vision failed: ${error.message?.take(200)}")
                    VisionContextFormatter.failureNote(error)
                }
            } else if (visionAssets != null) {
                runCatching {
                    val snapshot = NativeVision.analyze(visionImageBytes, visionAssets)
                    visionSnapshot = snapshot
                    visionSource = "native"
                    reply.benchmark.metric("native_vision_ms", snapshot.totalMs.toLong())
                    VisionContextFormatter.format(snapshot)
                }.getOrElse { error ->
                    diagnostics.summary("Native vision failed: ${error.message?.take(200)}")
                    // Surface the failure instead of swallowing it: the model (and
                    // user) should know the structured on-device analysis did not
                    // run. The raw image remains attached as fallback.
                    VisionContextFormatter.failureNote(error)
                }
            } else null
        } else null
        // Video-call step 4: on a voice or call-owned turn, read the live
        // call camera's tracked scene (steps 2-3) as prompt context. The
        // decision is INACTIVE unless VideoCallService is running a call,
        // so non-call turns assemble exactly as before; a comparison trial
        // is never a real call and never consults it.
        val visualDecision = if (
            (invocation.voiceAudio != null || invocation.incrementalVoice != null ||
                invocation.callOwned || invocation.callIdentity != null)
        ) callVisualContext(engine.imageInputCapable) else CallVisualContext.INACTIVE
        visualDecision.diagnosticsLine?.let { diagnostics.summary(it) }
        // Snapshot synthesis: the image now attaches on every turn shape,
        // via the combined submission on direct-audio turns.
        val snapshotAttachment = visualDecision.snapshot
        if (snapshotAttachment == null) {
            // No submission will be attempted on this turn, so the decision
            // line is complete as emitted: attached=false, submitted=false.
            visualDecision.snapshotLine?.let { diagnostics.summary("$it submitted=false") }
        }
        val transcript = if (directAudio) invocation.asrTranscript?.takeIf { it.isNotBlank() }
            else invocation.prompt.takeIf { it.isNotBlank() }
        val plannedTool = (routed.actionPlan as? ActionTurnPlan.Ready)?.steps?.firstOrNull()?.request?.name
        // The native tool folder is itself an authorization boundary. Derive
        // it from the same effective permission as allowTools: a speaker
        // downgrade (or unsupported model) must not re-enable tools through a
        // folder choice, while a missing direct-audio verdict remains the
        // established fail-open offer.
        // Direct-audio turns now always carry the ASR transcript, so the
        // no-verdict fail-open offer must not fall through pick()'s
        // transcript-present CHAT default: fail-open means the full gated
        // list, exactly as when no transcript existed.
        val folder = if (!allowTools) ToolFolder.CHAT
        else if (directAudio && routed.frontDoor == null) ToolFolder.FAILOPEN_ALL
        else ToolFolders.pick(
            routed.frontDoor != null, routed.frontDoor?.label,
            routed.frontDoor?.actIntended == true,
            frontDoorAllowsTools, plannedTool,
            invocation.imageUri != null || snapshotAttachment != null,
            transcript, classificationCold = routed.frontDoor?.cold == true)
        val nativeCertificate = certifiedModeForTurn(directAudio, allowTools, folder)
        val nativeMode = nativeCertificate.mode
        // A mode or folder transition mutates the native owner borrowed by pause
        // speculation. Same-folder turns leave the certified session untouched.
        val nativeModeWillChange = modelSession.modeWillChange(engine, nativeMode, folder)
        // Ordinary turns cannot promote, so settle before changing the native
        // owner. Direct audio decides promotion below; its rejection path must
        // drain before ensureMode is allowed to mutate native mode or tools.
        if (!directAudio && nativeModeWillChange)
            invocation.nativeSpeculation?.beforeNativeMutation()
        val previousFolder = engine.liveToolFolder
        if (directAudio && nativeModeWillChange) modelSession.clearContextAccounting()
        val modeChanged = if (directAudio && nativeModeWillChange) false
            else modelSession.ensureMode(engine, nativeMode, folder)
        if (directAudio && previousFolder != null && previousFolder != folder) {
            diagnostics.summary("Tool folder reconfigured from=${previousFolder.name.lowercase()} " +
                "to=${folder.name.lowercase()} before_first_submission=true")
        }
        diagnostics.summary("Native conversation mode certified=${nativeMode.name.lowercase()} " +
            "toolFolder=${folder.name.lowercase()} live=${engine.liveConversationModeTag?.name?.lowercase() ?: "uncreated"} " +
            "promptShape=${if (modeChanged) "seed" else if (modelSession.hasContext) "delta" else "seed"} " +
            "resetReason=${modelSession.lastResetReason ?: "none"}")
        // The decision's block and snapshot are one unit: inject the block
        // exactly when the snapshot bytes are in this turn's input. Every
        // generation route for such a turn submits those bytes (combined
        // audio+image on direct-audio turns, image routes elsewhere), so the
        // model is never told it has a picture it does not have. If a
        // combined submission fails before output, the undeliverable path
        // substitutes the disclosure; the block never survives into a
        // spoken scene description.
        val visualBlock = visualDecision.block
        val promptContext = listOfNotNull(visionContext, visualBlock)
            .joinToString("\n\n").takeIf { it.isNotBlank() }
        // Persistent voice-call conversation: a direct-audio turn whose
        // native conversation already holds this call's persona, call-start
        // memory packet and dialogue submits only the current request; the
        // resident context is not re-prefilled. The tool-policy accounting
        // above has already cleared hasContext when anything this turn reset
        // or flipped the conversation, so hasContext here means the resident
        // context is exactly this call's own.
        val reuseNativeContext = invocation.directVoiceAudio &&
            modelSession.hasContext
        // Every audio-authoritative submission has an empty user-text slot.
        // The audio instruction belongs to the DIRECT_AUDIO system mode; the
        // request boilerplate must not be submitted again as user content.
        val promptUserText = if (directAudio) "" else invocation.prompt
        // Guard and retry paths below reset before regenerating, so they
        // must re-seed from the full prompt; assemble it before switching
        // this turn's assembly to resident mode.
        val seedContextRequested = !modelSession.hasContext
        val fullPromptText = if (reuseNativeContext) {
            turnPrompt.nativeContextResident = false
            turnPrompt.assemble(promptUserText, promptContext, promptHistory, true,
                routed.plan.activeSubject, routed.plan.resolvedQuestion, prepared.referenceContext, contextLimit).text
        } else null
        turnPrompt.nativeContextResident = reuseNativeContext
        val submission = turnPrompt.assemble(promptUserText, promptContext, promptHistory, !modelSession.hasContext,
            routed.plan.activeSubject, routed.plan.resolvedQuestion, prepared.referenceContext, contextLimit)
        if (reuseNativeContext) diagnostics.summary("Voice session reuse: resident_native_context=true " +
            "promptChars=${submission.text.length} fullPromptChars=${fullPromptText?.length ?: submission.text.length} " +
            "policy=delta_only")
        validatePrompt(invocation, routed, prepared, promptHistory, turnPrompt, submission, contextLimit)
        check(invocation.sealedVoiceAudio == null || invocation.voiceAudioIsComplete) { "Incomplete native audio cannot be submitted" }
        // A call turn never carries a chat attachment, so the image slot
        // is free for the snapshot; an explicit chat image always wins.
        val input = ConversationInput(invocation.voiceAudio, directAudio, prepared.textInput,
            attachments.image ?: snapshotAttachment?.bytes, attachments.audio, invocation.sealedVoiceAudio, invocation.nativeSpeculation,
            invocation.provisionalAudioSession, invocation.provisionalAudioPrompt,
            invocation.provisionalAudioRowsFed, invocation.provisionalAudioChunks,
            invocation.provisionalAudioReason, invocation.provisionalAudioPreviewIsCurrent,
            invocation.provisionalAudioOutcomeSink)
        input.certificate = nativeCertificate
        var snapshotOutcomeRecorded = false
        fun recordSnapshotOutcome() {
            if (snapshotAttachment == null || snapshotOutcomeRecorded) return
            snapshotOutcomeRecorded = true
            val base = visualDecision.snapshotLine ?: return
            diagnostics.summary(if (input.snapshotImageSubmitted) "$base submitted=true"
                else "$base submitted=false submitError=${input.snapshotImageSubmitError ?: "not_attempted"}")
        }
        // Visual input for the no-vision honesty guard: an attached image
        // or an injected visual-context block. Checked against the general
        // turn inputs so the guard ports to the video-call branch's live
        // visual context unchanged.
        val hasVisualInput = input.imageBytes != null || promptContext != null
        if (invocation.sealedVoiceAudio != null) {
            reply.benchmark.configuration("native_audio_input_path", "incremental_encoder_sealed_conversation_v1")
            reply.benchmark.metric("native_audio_pcm_samples", invocation.sealedVoiceAudio.pcmSampleCount)
            reply.benchmark.metric("native_audio_token_rows", invocation.sealedVoiceAudio.audioTokenCount)
        }
        val sealedEncodeCost = invocation.nativeAudioTiming?.encodeCostMs()
        val encodeFields = when {
            invocation.sealedVoiceAudio != null && sealedEncodeCost != null ->
                "nativeAudioEncodeMs=${sealedEncodeCost.nativeAudioEncodeMs} " +
                    "audioEncodeStepsMs=${sealedEncodeCost.audioEncodeStepsMs} audioSealMs=${sealedEncodeCost.audioSealMs}"
            invocation.sealedVoiceAudio != null ->
                "nativeAudioEncodeMs=unavailable audioEncodeStepsMs=unavailable audioSealMs=unavailable " +
                    "nativeAudioEncodeReason=sealed_timing_unavailable"
            directAudio -> "nativeAudioEncodeMs=unavailable_in_engine audioEncodeStepsMs=unavailable_in_engine " +
                "audioSealMs=unavailable_in_engine"
            attachments.audio != null -> "nativeAudioEncodeMs=unavailable audioEncodeStepsMs=unavailable " +
                "audioSealMs=unavailable"
            else -> "nativeAudioEncodeMs=not_used audioEncodeStepsMs=not_used audioSealMs=not_used"
        }
        telemetry.begin(engine)
        diagnostics.summary("Inference input: mode=" +
            (if (directAudio) if (invocation.directVoiceAudio) "gemma_direct_audio" else "diagnostic_direct_audio"
                else if (prepared.textInput != null) "incremental_text" else if (invocation.voiceAudio != null) "voice_text"
                else if (input.imageBytes != null) "image_text" else if (attachments.audio != null) "audio_file_text" else "text") +
            " audioBytes=${if (directAudio) invocation.voiceAudio?.size ?: 0 else attachments.audio?.size ?: 0} retainedAudioBytes=${invocation.voiceAudio?.size ?: 0} promptChars=${submission.text.length}" +
            " toolFolder=${folder.name.lowercase()} toolsEnabled=${folder != ToolFolder.CHAT}" +
            " $encodeFields queueMs=unavailable")
        var stoppedLoop = false
        var generated = try {
            // Promote-first: promote drains the speculative owner (join +
            // rollback) without any native mutation, so the tool-policy
            // transition below can never reset the conversation under an
            // in-flight speculative draft. A non-direct-audio turn can never
            // promote, so settle its speculation explicitly first. Only once
            // the owner has drained is the native policy transition safe.
            // The fallback then runs with the full ordinary audio input and
            // the correct tool policy, never tool-disabled by a spent draft.
            // KEEP tools-enabled promotion exclusion: allowTools is derived
            // from a Ready action plan or the final FrontDoor verdict's
            // fail-open/toolsOffered policy. A tool-free draft cannot replace
            // that authoritative pass; accepting it would skip the only pass
            // that can emit required tool calls. The proposed NotAction plus
            // no-offer/no-act case is already a subset of !allowTools, so it
            // cannot safely widen this acceptance predicate. A rejected
            // promote still drains and rolls back before the fallback.
            val onToken: (String) -> Unit = { token -> telemetry.token(token); stream.accept(token) }
            val promoted = if (directAudio) input.tryPromote(submission.text, onToken,
                ordinaryReplyAccepted = !allowTools && !nativeModeWillChange) else null
            if (promoted == null && !directAudio) invocation.nativeSpeculation?.beforeNativeMutation()
            if (promoted == null && directAudio && nativeModeWillChange) {
                // A rejected promotion has completed its speculation drain.
                // Only now may mode setup reset the native owner or tool set.
                modelSession.ensureMode(engine, nativeMode, folder)
            }
            turnOwnership?.checkCurrent()
            diagnostics.record("Generation tool policy allowed=$allowTools source=current_action_intent")
            promoted ?: try {
                input.generateFallback(engine, submission.text, onToken) { error ->
                    diagnostics.summary("Voice incremental fallback: reason=${error.javaClass.simpleName} " +
                        "message=${error.message?.take(300)} policy=final_text_once audioBytes=0")
                }
            } catch (error: Throwable) {
                // A malformed native tool call aborts the SDK generation
                // before any app parsing runs. It must never kill the turn:
                // recover here, where the tool policy and the input routes
                // are owned, instead of surfacing a generation failure.
                if (!com.battlesbudz.jarvis.v2.ai.ToolCallParseFailure.isFailure(error)) throw error
                recoverFromToolCallParseFailure(engine, input, fullPromptText ?: submission.text, onToken, error,
                    recognizedText = if (invocation.voiceAudio != null) invocation.asrTranscript.orEmpty()
                        else invocation.prompt,
                    routedPlanSteps = (routed.actionPlan as? ActionTurnPlan.Ready)?.steps?.size ?: 0,
                    turnOwnership = turnOwnership)
            }
        } catch (loop: VoiceRepetitionGuard.RunawayLoop) {
            // Native cancellation/join completes before this boundary; retain only accepted opening.
            stoppedLoop = true
            reply.benchmark.configuration("generation_recovery_reason", "runaway_repetition")
            diagnostics.important("Runaway repetition cancelled before speech publication; preserving valid opening.")
            GenerationResult(guard?.text.orEmpty(), -1L, null)
        } catch (undeliverable: SnapshotImageUndeliverableException) {
            // Snapshot honesty: the image reached no native route, so this
            // turn must not describe the scene from the visual block's
            // detector labels. Substitute the honest disclosure, mirroring
            // the audio-access refusal fallback; the outcome line recorded
            // below carries submitted=false and the failure reason.
            if (snapshotAttachment == null) throw undeliverable
            diagnostics.summary("Call snapshot: image undeliverable on every route; disclosure substituted")
            GenerationResult(CallVisualContext.SNAPSHOT_DISCLOSURE, -1L, null)
        } catch (superseded: TurnSupersededException) {
            recordSnapshotOutcome()
            throw superseded
        } catch (error: Throwable) {
            recordSnapshotOutcome()
            // M7: a failure that lands after this turn was superseded is
            // dropped silently (as a supersession abort) instead of
            // surfacing over the replacement turn. Real failures of the
            // current turn propagate unchanged. Cancellation keeps its own
            // type so the coordinator can tell a user cancel from an error.
            if (error !is kotlinx.coroutines.CancellationException &&
                turnOwnership != null && !turnOwnership.isCurrent()) {
                throw TurnSupersededException(turnOwnership.sequence)
            }
            throw error
        }
        if (generated.completion == com.battlesbudz.jarvis.v2.ai.GenerationCompletion.EMPTY &&
            generated.toolCalls.isEmpty()) {
            diagnostics.summary("Generation outcome=EMPTY recovery=one_full_seed_resubmission")
            modelSession.resetForRetry(engine, nativeMode, "empty_generation_retry", folder)
            generated = try {
                input.retry(engine, fullPromptText ?: submission.text, { token -> telemetry.token(token); stream.accept(token) })
            } catch (error: Throwable) {
                if (!com.battlesbudz.jarvis.v2.ai.ToolCallParseFailure.isFailure(error)) throw error
                recoverFromToolCallParseFailure(engine, input, fullPromptText ?: submission.text,
                    { token -> telemetry.token(token); stream.accept(token) }, error,
                    recognizedText = if (invocation.voiceAudio != null) invocation.asrTranscript.orEmpty()
                        else invocation.prompt,
                    routedPlanSteps = (routed.actionPlan as? ActionTurnPlan.Ready)?.steps?.size ?: 0,
                    turnOwnership = turnOwnership)
            }
            if (generated.completion == com.battlesbudz.jarvis.v2.ai.GenerationCompletion.EMPTY &&
                generated.toolCalls.isEmpty()) {
                modelSession.resetForRetry(engine, nativeMode, "empty_generation_finalizer", folder)
                // Local-first turns can enter the reference recovery ladder,
                // but only after there is a usable draft to judge. A pair of
                // empty native completions is still an inference failure; give
                // that eligible turn one final full-seed submission before the
                // terminal fallback so the reference path is not dead-ended by
                // an empty slot.
                if (routed.plan.kind == com.battlesbudz.jarvis.v2.ai.TurnKind.FACTUAL_LOCAL_FIRST) {
                    diagnostics.summary("Generation outcome=EMPTY recovery=reference_eligible_final_resubmission")
                    modelSession.resetForRetry(engine, nativeMode, "empty_generation_reference_retry", folder)
                    generated = input.retry(engine, fullPromptText ?: submission.text,
                        { token -> telemetry.token(token); stream.accept(token) })
                }
            }
            if (generated.completion == com.battlesbudz.jarvis.v2.ai.GenerationCompletion.EMPTY &&
                generated.toolCalls.isEmpty()) {
                modelSession.resetForConfirmedHistory("empty_generation_finalizer")
                val fallback = com.battlesbudz.jarvis.v2.voice.VoiceSessionController.EMPTY_REPLY_FALLBACK
                fallback.forEach { stream.accept(it.toString()) }
                generated = GenerationResult(fallback, -1L, null)
            }
        }
        recordSnapshotOutcome()
        if (!stoppedLoop) telemetry.record("answer", generated, submission.text.length)
        telemetry.terminal(generated)
        val answer = ConversationAnswer(invocation, routed, prepared, promptHistory, turnPrompt,
            engine, reply, submission.text, attachments.image ?: snapshotAttachment?.bytes,
            directAudio, stream, guard, telemetry,
            visualContextInjected = promptContext != null, turnOwnership = turnOwnership)
        answer.certifiedNativeMode = nativeMode
        answer.certifiedToolFolder = folder
        answer.audioRefusalStreamGate = audioRefusalStreamGate
        answer.toolCallsAllowed = allowTools
        val draft = ConversationDraft(answer, generated, input.nativeConversationContainsTurn,
            runawayLoopStopped = stoppedLoop)
        // M7: a superseded turn dispatches no actions and runs no
        // reset-and-retry guard against its replacement's session.
        turnOwnership?.checkCurrent()
        var executedActions = executeNativeActions(draft, phoneActions)
        val retryPromptBase = fullPromptText ?: submission.text
        if (retryInvalidToolDraft(draft, input, retryPromptBase) &&
            draft.generated.toolCalls.isNotEmpty() && draft.actionResultMessage == null) {
            // The tools-enabled retry emitted a corrected call: run it
            // through the same validation/execution path as the first.
            executedActions = executeNativeActions(draft, phoneActions)
        }
        guardLegacyMarkupDraft(draft, input, retryPromptBase)
        guardAudioAccessRefusal(draft, input, retryPromptBase)
        guardVisionPerceptionClaim(draft, input, hasVisualInput, retryPromptBase)
        guardMemoryDisregard(draft, input, turnPrompt)
        guardMemoryCompleteness(draft, input, turnPrompt)
        guardActionCompletionClaim(draft, input, retryPromptBase, executedActions)
        captureReplayTurn(invocation, routed, prepared, promptHistory, turnPrompt, submission,
            seedContextRequested, promptContext, visionSnapshot, visionSource, directAudio, executedActions)
        return draft
    }

    /** The plan that ran and its receipts, retained for replay capture. */
    private data class ExecutedActions(
        val steps: List<ActionTurnPlan.Step>,
        val receipts: List<ActionTurnRunner.Receipt>
    )

    /** Capture the exact turn assembly inputs without allowing capture errors to affect generation. */
    private fun captureReplayTurn(
        invocation: ConversationInvocation,
        routed: RoutedConversation,
        prepared: PreparedConversation,
        promptHistory: List<ChatEntry>,
        turnPrompt: ConversationPrompt,
        submission: ConversationPrompt.Submission,
        seedContextRequested: Boolean,
        contextBlock: String?,
        visionSnapshot: NativeVisionSnapshot?,
        visionSource: String?,
        directAudio: Boolean,
        executed: ExecutedActions
    ) {
        runCatching {
            val kind = when {
                directAudio -> ReplayTurnRecord.Kind.DIRECT_AUDIO
                invocation.imageUri != null -> ReplayTurnRecord.Kind.IMAGE_TEXT
                invocation.voiceAudio != null -> ReplayTurnRecord.Kind.VOICE_TEXT
                else -> ReplayTurnRecord.Kind.TEXT
            }
            replayCapture(ReplayTurnRecord(
                id = java.util.UUID.randomUUID().toString(),
                capturedAtMs = System.currentTimeMillis(),
                harnessVersion = harnessVersion(),
                modelId = modelSession.selectedModel().id,
                kind = kind,
                replayable = !directAudio,
                userPrompt = invocation.userText.recordKey(),
                historyOffered = promptHistory.map { ReplayTurnRecord.HistoryEntry(it.role, it.text) },
                seedContextRequested = seedContextRequested,
                seeded = submission.seeded,
                memorySection = prepared.memoryContext?.takeIf { it.isCurrent() }?.promptSection(),
                continuitySection = turnPrompt.continuityContext,
                captureSection = turnPrompt.captureContext,
                contextBlock = contextBlock,
                vision = visionSnapshot?.let { snapshot ->
                    visionSource?.let { source -> visionCapture(snapshot, source) }
                },
                referenceSection = prepared.referenceContext,
                activeSubject = routed.plan.activeSubject,
                resolvedQuestion = routed.plan.resolvedQuestion,
                toolPlan = executed.steps.map { step ->
                    ReplayTurnRecord.ToolStep(step.request.name, JSONObject(step.request.arguments).toString(), step.sourceClause)
                },
                toolReceipts = executed.receipts.map { receipt ->
                    ReplayTurnRecord.ToolReceipt(receipt.request.name, receipt.result.message,
                        receipt.result.succeeded, receipt.result.outcome.name)
                },
                finalPrompt = submission.text
            ))
        }
    }

    private fun visionCapture(snapshot: NativeVisionSnapshot, source: String): ReplayTurnRecord.VisionCapture {
        fun box(box: com.battlesbudz.phoneinference.Box) =
            ReplayTurnRecord.BoxCapture(box.x1, box.y1, box.x2, box.y2)
        return ReplayTurnRecord.VisionCapture(
            source = source,
            totalMs = snapshot.totalMs,
            detections = snapshot.detections.map { detection ->
                ReplayTurnRecord.DetectionCapture(detection.label, detection.classId, detection.confidence, box(detection.box))
            },
            segments = snapshot.segments.map { segment ->
                ReplayTurnRecord.SegmentCapture(segment.label, segment.classId, segment.confidence, box(segment.box),
                    segment.points.map { point -> ReplayTurnRecord.PointCapture(point.x, point.y) })
            },
            poses = snapshot.poses.map { pose ->
                ReplayTurnRecord.PoseCapture(pose.confidence, box(pose.box), pose.keypoints.map { keypoint ->
                    ReplayTurnRecord.KeypointCapture(keypoint.name, keypoint.classId, keypoint.x, keypoint.y, keypoint.confidence)
                })
            },
            classifications = snapshot.classifications.map { classification ->
                ReplayTurnRecord.ClassificationCapture(classification.label, classification.classId, classification.confidence)
            }
        )
    }

    private fun repetitionGuard(invocation: ConversationInvocation, routed: RoutedConversation,
                                prepared: PreparedConversation, reply: ConversationReply,
                                groundedVoice: Boolean): VoiceRepetitionGuard? {
        if (routed.actionPlan !is ActionTurnPlan.NotAction || invocation.imageUri != null || invocation.audioUri != null) return null
        val previous = prepared.history.lastOrNull { it.role == "Jarvis" }?.text
        return VoiceRepetitionGuard(invocation.prompt, previous, emit = { safe ->
            if (invocation.voiceAudio != null && safe.isNotBlank()) reply.benchmark.mark("first_guard_release")
            reply.postToken(if (invocation.voiceAudio != null) VoiceRepetitionGuard.speechReady(safe) else safe)
        }).also { guard ->
            guard.preserveFormatting = invocation.voiceAudio == null
            guard.isPublishable = { candidate ->
                val reason = AnswerQualityPolicy.rejection(invocation.prompt, candidate, previous)
                if (reason != null) diagnostics.summary("Answer draft suppressed reason=$reason turn=${reply.id}")
                reason == null && (!groundedVoice || !references.isInsufficientAnswer(candidate))
            }
        }
    }

    private fun validatePrompt(invocation: ConversationInvocation, routed: RoutedConversation,
                               prepared: PreparedConversation, history: List<ChatEntry>, prompt: ConversationPrompt,
                               submission: ConversationPrompt.Submission, limit: Int) {
        val text = submission.text
        if (text.length + ConversationPolicy.GENERATION_HEADROOM > limit) {
            check(modelSession.selectedModel().contextTokens == null) {
                "This request exceeds ${modelSession.selectedModel().id}'s small context budget. Please send a shorter request."
            }
            diagnostics.record("Turn context remains near budget\\n" +
                "userLength=${invocation.prompt.length}\\nsubmittedPromptLength=${text.length}\\naction=continue with concise response")
        }
        if (invocation.voiceAudio == null) return
        val base = prompt.build(if (invocation.directVoiceAudio) "" else invocation.prompt, null, emptyList(), false)
        val subjectChars = routed.plan.activeSubject?.let { ("\n\nResolved subject for this turn: $it").length } ?: 0
        val referenceChars = prepared.referenceContext?.let { it.length + 2 } ?: 0
        val contextChars = (text.length - base.length - subjectChars - referenceChars).coerceAtLeast(0)
        diagnostics.summary("Voice prompt parts totalChars=${text.length} baseChars=${base.length} " +
            "contextAndDialogueChars=$contextChars subjectChars=$subjectChars referenceChars=$referenceChars " +
            "audioComplete=${invocation.voiceAudioIsComplete} scope=assembled_answer_prompt prepared=false")
        val latestReply = history.lastOrNull { it.role == "Jarvis" }?.text?.trim()?.take(450)
        val latestUser = history.lastOrNull { it.role == "You" }?.text?.trim()?.take(300)
        diagnostics.summary("Voice context evidence policy=newest_first_v1 seeded=${submission.seeded} historyEntries=${history.size} " +
            "latestUserIncluded=${latestUser?.takeIf { it.isNotBlank() }?.let(text::contains)} " +
            "latestReplyIncluded=${latestReply?.takeIf { it.isNotBlank() }?.let(text::contains)} " +
            "latestReplyChars=${latestReply?.length ?: 0} scope=assembled_prompt nativeContext=${modelSession.hasContext}")
    }

    /**
     * Builds a plan from model-emitted native calls on direct-audio turns.
     * Each call must strict-decode and pass the spoken-intent gate before it
     * can become a step. Calls that fail are diagnosed and dropped; a turn
     * with no surviving steps has no audio plan.
     */
    private fun audioPlanFromCalls(draft: ConversationDraft): ActionTurnPlan.Ready? {
        val invocation = draft.answer.invocation
        if (!invocation.directVoiceAudio || draft.generated.toolCalls.isEmpty()) return null
        if (!draft.answer.toolCallsAllowed) {
            draft.generated.toolCalls.forEach { call -> recordToolRejection(draft, call.name, call.arguments,
                "the direct-audio verdict did not offer tools") }
            return null
        }
        val steps = draft.generated.toolCalls.mapNotNull { call ->
            val request = NativeActionDecoder.decodeStrict(call)
                ?: NativeActionDecoder.decodeOpenAppDroppingPackage(call) ?: run {
                recordToolRejection(draft, call.name, call.arguments, "the tool call could not be read")
                return@mapNotNull null
            }
            if (!AudioToolGuard.allows(request)) {
                recordToolRejection(draft, call.name, call.arguments,
                    "the voice action policy did not admit this call")
                return@mapNotNull null
            }
            if (!nativeToolIntentAllows(invocation, request)) {
                val recognized = invocation.asrTranscript?.takeIf { it.isNotBlank() }
                if (recognized != null && request.name != "run_in_sandbox") {
                    when (val decision = FinalVoiceToolGuard.evaluate(recognized, request.name, request.arguments)) {
                        is FinalVoiceToolGuard.Decision.Rejected -> {
                            val target = request.arguments["app"].orEmpty()
                            diagnostics.summary("Audio-native tool plan rejected step=${request.name} " +
                                "reason=does_not_match_current_intent basis=${decision.basis} target=$target transcript=$recognized")
                            recordToolRejection(draft, call.name, call.arguments, decision.basis)
                        }
                        is FinalVoiceToolGuard.Decision.Allowed -> Unit
                    }
                } else {
                    recordToolRejection(draft, call.name, call.arguments,
                        "the tool call did not match the recognized request")
                }
                return@mapNotNull null
            }
            // Intent already admitted above (current transcript, retained
            // recent turn, or audio fragment). Only package sanitization
            // remains: an unspoken package argument is dropped, never a
            // reason to reject a call the spoken request supports.
            val recognized = invocation.asrTranscript?.takeIf { it.isNotBlank() }
            val decision = recognized?.takeIf { request.name != "run_in_sandbox" }
                ?.let { FinalVoiceToolGuard.evaluate(it, request.name, request.arguments) }
            val sanitized = if (decision is FinalVoiceToolGuard.Decision.Allowed && decision.dropPackageArgument)
                request.copy(arguments = request.arguments - "package")
            else if (request.arguments.containsKey("package") &&
                recognized?.lowercase()?.contains(request.arguments["package"].orEmpty().lowercase()) != true)
                request.copy(arguments = request.arguments - "package")
            else request
            ActionTurnPlan.Step(sanitized, "[audio input]")
        }.take(3)
        if (steps.isEmpty()) return null
        diagnostics.summary("Audio-native tool plan steps=${steps.map { it.request.name }}")
        return ActionTurnPlan.Ready(steps)
    }

    /**
     * On a no-plan turn, the model may propose approval-gated actions for the user's decision,
     * but it may never execute an approval-free tool as a substitute for the user's task; an
     * approval-required intent is never satisfiable by an approval-free tool.
     */
    private fun frontDoorPlanFromCalls(draft: ConversationDraft): ActionTurnPlan.Ready? {
        val verdict = draft.answer.routed.frontDoor
        if (verdict == null || !verdict.toolsOffered || draft.generated.toolCalls.isEmpty()) return null
        val steps = draft.generated.toolCalls.mapNotNull { call ->
            val request = NativeActionDecoder.decodeStrict(call) ?: return@mapNotNull null
            if (verdict.vetoConfident && ActionControlPolicy.requiresExactApproval(request)) {
                diagnostics.summary("Front-door veto step=${request.name} reason=discussion_signal")
                return@mapNotNull null
            }
            if (!ActionControlPolicy.requiresExactApproval(request) ||
                ActionControlPolicy.admissionBlockReason(request) != null) {
                diagnostics.summary("Front-door guard step=${request.name} reason=no_deterministic_plan")
                return@mapNotNull null
            }
            ActionTurnPlan.Step(request, if (draft.answer.invocation.voiceAudio != null) draft.answer.invocation.asrTranscript.orEmpty() else draft.answer.invocation.prompt)
        }.take(3)
        if (steps.isEmpty()) return null
        diagnostics.summary("Front-door tool plan steps=${steps.map { it.request.name }}")
        return ActionTurnPlan.Ready(steps)
    }

    /**
     * The intent half of the voice native gate — the tool-intent hard
     * block. An allowlist-only check compares a model's call only against
     * its own arguments, never against what the turn actually
     * asked for: on build 1771 (call 83164c01) a media_control play plan
     * passed it and executed on a turn whose recognized request was "What
     * is the capital of Idaho?", and the playback then stole the call's
     * audio focus. [FinalVoiceToolGuard] — the same spoken-request check
     * routed and frozen voice plans already pass — admits native calls.
     * Routed sandbox commands use the separate literal extraction path and
     * are unaffected.
     */
    private fun nativeToolIntentAllows(invocation: ConversationInvocation, request: ActionRequest): Boolean {
        val recognized = invocation.asrTranscript?.takeIf { it.isNotBlank() }
            ?: return invocation.voiceAudio == null
        if (FinalVoiceToolGuard.allows(recognized, request.name, request.arguments)) return true
        if (!invocation.directVoiceAudio) return false
        // Whisper truncation must not veto the direct-audio model that
        // heard the whole request. Build 2328: transcript was only "Open",
        // Gemma correctly planned open_app YouTube, and the guard rejected
        // it because "YouTube" was absent from the fragment. Two grounded
        // witnesses can admit the call instead:
        // 1. the retained full transcript of a just-dropped turn in this
        //    call, when this turn is a fragment/repeat of it; or
        // 2. a bare open/launch verb fragment, where the app name can only
        //    have come from the audio the model heard (tools were offered
        //    only on an ACT verdict and the speaker gate already passed).
        val recent = invocation.recentTurnText?.takeIf { it.isNotBlank() }
        if (recent != null && isFragmentOfRecent(recognized, recent) &&
            FinalVoiceToolGuard.allows(recent, request.name, request.arguments)) {
            diagnostics.summary("Audio-native tool plan admitted basis=recent_dropped_turn step=${request.name} transcript=$recognized")
            return true
        }
        if (request.name == "open_app") {
            val words = recognized.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
            val app = request.arguments["app"].orEmpty().lowercase()
                .replace(Regex("[^a-z0-9]"), "")
            val bareVerb = words.isNotEmpty() && words.size <= 3 &&
                words.first() in setOf("open", "launch", "start") &&
                words.drop(1).all { it in setOf("it", "that", "this", "up", "please") }
            val truncatedApp = words.size >= 2 && words.first() in setOf("open", "launch", "start") &&
                app.startsWith(words.last()) && words.last().length >= 2
            if ((bareVerb || truncatedApp) && app.isNotBlank()) {
                diagnostics.summary("Audio-native tool plan admitted basis=audio_intent_fragment step=open_app target=${request.arguments["app"]} transcript=$recognized")
                return true
            }
        }
        return false
    }

    private fun recordToolRejection(draft: ConversationDraft, name: String, arguments: String, basis: String) {
        val rejection = ToolCallRejection(name, arguments.take(180), basis)
        draft.toolRejections = draft.toolRejections + rejection
        draft.answer.telemetry.rejectedTool(name, basis)
    }

    /**
     * Converts a legacy text-form tool call in a text turn's draft into
     * the draft's native call, so [executeNativeActions] runs it through
     * the normal validation and approval machinery instead of the markup
     * becoming the turn's answer. On build 1771 (session 903e25c2) a
     * typed sandbox read-back with tools disabled ended as exactly this
     * emission. Conversion is deliberately narrow: the block must
     * strict-parse (the salvage parser's exact `call:` shape), decode
     * against the strict tool schema, and name run_in_sandbox. The recognized
     * request must exist; other calls must pass [FinalVoiceToolGuard]. A proposed
     * sandbox call never dispatches from a plan — it parks for Battles's
     * exact approval of the command text, which is its verification. Any
     * other markup stays text and is [guardLegacyMarkupDraft]'s problem.
     */
    private fun recoverLegacyMarkupCall(draft: ConversationDraft) {
        val invocation = draft.answer.invocation
        if (draft.generated.toolCalls.isNotEmpty()) return
        val block = ToolCallMarkup.callBlock(draft.generated.text) ?: return
        val call = com.battlesbudz.jarvis.v2.ai.MalformedToolCallSalvage.parse(block) ?: return
        val request = NativeActionDecoder.decodeStrict(call) ?: return
        val recognized = if (invocation.voiceAudio != null) invocation.asrTranscript.orEmpty() else invocation.prompt
        if (recognized.isBlank()) return
        if (request.name != "run_in_sandbox") {
            if (!FinalVoiceToolGuard.allows(recognized, request.name, request.arguments)) return
            return
        }
        draft.generated = GenerationResult("", -1L, null, toolCalls = listOf(call))
        diagnostics.summary("Legacy tool markup recovered call=run_in_sandbox " +
            "policy=converted_to_native_call_for_validation_and_approval")
    }

    /**
     * The plan for a call [recoverLegacyMarkupCall] converted on a text
     * turn whose routed plan armed nothing: the same empty-command intent
     * marker [com.battlesbudz.jarvis.v2.conversation.ConversationRouting]
     * builds for an explicit sandbox request, with the user's own prompt
     * as the source clause. The marker can never dispatch; the converted
     * call validates as a proposal against it and parks for exact
     * approval, exactly as a native proposal on an armed turn does. Only
     * reachable when the draft's sole call is a converted run_in_sandbox
     * call and neither a routed nor an audio plan exists.
     */
    private fun legacyMarkupPlan(draft: ConversationDraft): ActionTurnPlan.Ready? {
        val invocation = draft.answer.invocation
        val call = draft.generated.toolCalls.singleOrNull() ?: return null
        val request = NativeActionDecoder.decodeStrict(call) ?: return null
        if (request.name != "run_in_sandbox") return null
        val recognized = if (invocation.voiceAudio != null) invocation.asrTranscript.orEmpty() else invocation.prompt
        if (recognized.isBlank()) return null
        if (invocation.directVoiceAudio &&
            !FinalVoiceToolGuard.allows(recognized, request.name, request.arguments)) return null
        return ActionTurnPlan.Ready(listOf(ActionTurnPlan.Step(
            ActionRequest("run_in_sandbox", mapOf("command" to "")), recognized)))
    }

    private suspend fun executeNativeActions(draft: ConversationDraft, phoneActions: ConversationActions): ExecutedActions {
        val answer = draft.answer
        val invocation = answer.invocation
        // Settle outstanding speculation before the tool phase can mutate
        // native state: a still-running speculative draft invalidates and
        // drains first. Harmless after a successful promote (already drained).
        // A speaker downgrade cannot turn stray model calls into an action.
        // Keep this before recovery and every plan path so ineligible calls
        // are discarded without execution or a phone-action handback.
        if (!invocation.speakerActionEligible) {
            draft.generated = draft.generated.copy(toolCalls = emptyList())
            return ExecutedActions(emptyList(), emptyList())
        }
        invocation.nativeSpeculation?.beforeNativeMutation()
        recoverLegacyMarkupCall(draft)
        val routedPlan = answer.routed.actionPlan as? ActionTurnPlan.Ready
        val audioPlan = if (routedPlan == null) audioPlanFromCalls(draft) else null
        // A direct-audio front-door verdict only offers tools to the
        // authoritative pass; native calls must stay on audio-plan admission.
        val frontDoorPlan = if (!invocation.directVoiceAudio && routedPlan == null && audioPlan == null)
            frontDoorPlanFromCalls(draft) else null
        val legacyPlan = legacyMarkupPlan(draft)
        var plan = routedPlan ?: audioPlan ?: frontDoorPlan ?: legacyPlan
        // Parse-failure recovery can salvage one strict call after the router
        // has classified ordinary text as NotAction. Admit that call only when
        // the final user text independently produces the exact same one-step
        // deterministic plan. This is intentionally unavailable to sandbox
        // commands and to multi-call drafts.
        if (plan == null && draft.generated.toolCalls.size == 1) {
            val recognizedText = if (invocation.voiceAudio != null)
                invocation.asrTranscript.orEmpty() else invocation.prompt
            val deterministic = ActionTurnPlan.parse(recognizedText) as? ActionTurnPlan.Ready
            val step = deterministic?.steps?.singleOrNull()
            val decoded = NativeActionDecoder.decodeStrict(draft.generated.toolCalls.single())
            if (step != null && decoded != null && decoded.name != "run_in_sandbox" &&
                sameDeterministicRequest(decoded, step.request) &&
                FinalVoiceToolGuard.allows(step.sourceClause, decoded.name, decoded.arguments)) {
                plan = deterministic
            }
        }
        if (plan == null) {
            // A well-formed call rejected by intent admission is dropped
            // without manufacturing an action result; the text retry below
            // can still answer safely. Battery keeps its explicit no-ASR
            // handback even when the model also produced answer text.
            val unverifiedBatteryCall = invocation.directVoiceAudio && invocation.asrTranscript.isNullOrBlank() &&
                draft.generated.toolCalls.any { NativeActionDecoder.decodeStrict(it)?.name == "read_battery" }
            if (unverifiedBatteryCall) {
                draft.actionResultMessage = "I couldn't verify the requested phone actions."
            }
            return ExecutedActions(emptyList(), emptyList())
        }
        if (draft.generated.toolCalls.isEmpty()) {
            draft.actionResultMessage = "I couldn't verify the requested phone actions."
            return ExecutedActions(plan.steps, emptyList())
        }
        val allowed = if (frontDoorPlan != null) {
            // These proposals are admitted only for tools that require exact
            // approval (see frontDoorPlanFromCalls). The user's final choice
            // is the authorization boundary, so a deterministic literal
            // intent match is not required to park the proposal.
            true
        } else plan.steps.all { step ->
            if (invocation.directVoiceAudio) {
                AudioToolGuard.allows(step.request) && nativeToolIntentAllows(invocation, step.request)
            } else if (invocation.voiceAudio != null) nativeToolIntentAllows(invocation, step.request)
            else FinalVoiceToolGuard.allows(step.sourceClause, step.request.name, step.request.arguments)
        }
        if (!allowed) {
            draft.actionResultMessage = "I couldn't verify the requested phone actions."
            return ExecutedActions(plan.steps, emptyList())
        }
        val vetoFrontDoorCalls = frontDoorPlan != null && answer.routed.frontDoor?.vetoConfident == true
        fun callsAfterFrontDoorVeto(calls: List<ToolCall>) = if (!vetoFrontDoorCalls) calls else calls.filterNot { call ->
            NativeActionDecoder.decodeStrict(call)?.let(ActionControlPolicy::requiresExactApproval) == true
        }
        val outcome = phoneActions.runNative(plan, callsAfterFrontDoorVeto(draft.generated.toolCalls), nextCalls = { batch ->
            val results = batch.map { receipt ->
                ToolCall(receipt.request.name, JSONObject(receipt.request.arguments).toString()) to
                    promptBuilder.buildToolResultContext(invocation.prompt, receipt.request.name, receipt.result.message,
                        receipt.result.outcome, voice = invocation.voiceAudio != null || invocation.callOwned)
            }
            draft.generated = answer.engine.sendToolResults(results, answer.streamFilter::accept)
            answer.telemetry.record("tool response", draft.generated, answer.submittedPrompt.length)
            callsAfterFrontDoorVeto(draft.generated.toolCalls)
        }, onNeedsApproval = onNeedsApproval)
        draft.actionName = plan.steps.joinToString(",") { it.request.name }
        draft.actionResultMessage = outcome.message
        diagnostics.important("Action turn\nuser=${(invocation.asrTranscript ?: invocation.prompt).take(500)}\nsteps=${plan.steps.map { it.request }}\n" +
            "receipts=${outcome.receipts}\ncompleted=${outcome.completed} result=${outcome.message}")
        return ExecutedActions(plan.steps, outcome.receipts)
    }

    private fun sameDeterministicRequest(left: ActionRequest, right: ActionRequest): Boolean {
        if (left.name != right.name) return false
        if (left.name != "run_recipe") return left.arguments == right.arguments
        if (left.arguments.keys != right.arguments.keys) return false
        fun slots(request: ActionRequest): Map<String, String>? = runCatching {
            val json = JSONObject(request.arguments["slots"] ?: "{}")
            buildMap {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = json.opt(key) as? String ?: return null
                    put(key, value)
                }
            }
        }.getOrNull()
        return left.arguments.filterKeys { it != "slots" } == right.arguments.filterKeys { it != "slots" } &&
            slots(left) != null && slots(left) == slots(right)
    }

    /**
     * Salvage ladder for a native tool-call parse failure, in order:
     * 1. A tolerant salvage of the specific observed malformation (a string
     *    argument value duplicated inside the call) that still validates
     *    against the strict tool schema and the direct-audio tool guard
     *    stands as this turn's tool calls, so [executeNativeActions] runs it
     *    through the normal approval/execution path — but only when the
     *    salvaged call completes the turn's plan by itself. The failed
     *    generation disposed the native conversation, so the session is
     *    reset first; a plan with further steps would then continue by
     *    submitting tool results into that rebuilt conversation, where
     *    neither the user turn nor the assistant tool-call message exists
     *    for the result to answer (the manual tool-calling flow sends a
     *    tool result only after a message that produced the call), so a
     *    validated salvage on a multi-step plan falls through to step 2
     *    instead of executing.
     * 2. A salvaged call on a multi-step plan is discarded and the turn
     *    regenerates once with an explicit no-call correction, so it
     *    completes as a normal text answer. The turn's certified tool
     *    folder remains fixed across the retry.
     *    If no call can be salvaged, the plain text retry keeps the native
     *    tools policy governed by the turn's existing authorization.
     * A failure of regeneration itself propagates; a salvaged multi-step
     * retry does not execute the discarded call or submit its result.
     */
    private suspend fun recoverFromToolCallParseFailure(engine: ConversationBackend, input: ConversationInput,
                                                        prompt: String, onToken: (String) -> Unit,
                                                        error: Throwable, recognizedText: String, routedPlanSteps: Int,
                                                        turnOwnership: TurnOwnership? = null): GenerationResult {
        // M7: recovery resets the shared native conversation; a superseded
        // turn must never run it against its replacement's session.
        turnOwnership?.checkCurrent()
        val harnessResult = com.battlesbudz.jarvis.v2.ai.ToolCallHarness.repair(error)
        val salvaged = (harnessResult as? com.battlesbudz.jarvis.v2.ai.ToolCallHarness.Result.Repaired)?.call
        val request = salvaged?.let { NativeActionDecoder.decodeStrict(it) }
        val voiceGuardPassed = request != null && recognizedText.isNotBlank() &&
            (request.name == "run_in_sandbox" || FinalVoiceToolGuard.allows(recognizedText, request.name, request.arguments))
        if (salvaged?.name == "open_app") {
            val app = request?.arguments?.get("app") ?: "unknown"
            diagnostics.summary("Tool call parse failure salvage validation app=$app strictSchema=${request != null} voiceGuard=$voiceGuardPassed")
        }
        if (salvaged != null && request != null && voiceGuardPassed) {
            runCatching {
                com.battlesbudz.jarvis.v2.recipes.KnownTaskRecipeRouter.fromToolCall(
                    salvaged.name, request.arguments)
            }.getOrNull()?.let { recipePick ->
                runCatching {
                    diagnostics.summary("Known task recipe pick=${recipePick.recipe} slotKeys=${recipePick.slots.keys.sorted()}")
                }
            }
            if (routedPlanSteps >= 2) {
                diagnostics.summary("Tool call parse failure salvaged call=${salvaged.name} " +
                    "policy=regenerate_with_no_call_correction reason=multi_step_plan_tool_results_need_call_context")
            } else {
                // The failed generation's turn was not accepted: the lifecycle
                // disposed its conversation and marked the history for rebuild,
                // so no native submission can run until the conversation is
                // rebuilt from confirmed history. Reset first, exactly as the
                // discard branch below does before regenerating. The salvaged
                // call completes the plan alone, so no tool-results submission
                // follows its execution and the rebuilt conversation needs no
                // turn context replayed into it.
                modelSession.resetForRetry(engine, input.certifiedMode, "tool_parse_salvaged_single_step", input.certifiedToolFolder)
                diagnostics.summary("Tool call parse failure salvaged call=${salvaged.name} " +
                    "policy=strict_schema_and_voice_guard_validated nativeConversation=rebuilt")
                return GenerationResult("", -1L, null, toolCalls = listOf(salvaged))
            }
        }
        val rejection = (harnessResult as? com.battlesbudz.jarvis.v2.ai.ToolCallHarness.Result.Rejected)?.reason
            ?: if (salvaged != null && request == null) "The tool call for ${salvaged.name} had unsupported arguments, so nothing ran."
            else if (salvaged != null && !voiceGuardPassed) "The tool call for ${salvaged.name} did not match the spoken request, so nothing ran."
            else "The tool call could not be read, so nothing ran."
        diagnostics.summary("Tool call parse failure discarded reason=$rejection policy=regenerate_with_no_call_correction")
        modelSession.resetForRetry(engine, input.certifiedMode, "tool_parse_failure_retry", input.certifiedToolFolder)
        // The salvaged multi-step call is evidence of malformed output only;
        // it is never executed or passed back to the model. The no-call
        // correction constrains the retry without changing the turn's fixed
        // native tool folder.
        engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
        val retryPrompt = prompt + "\nThe previous output contained a tool call that could not be read. " +
            "Answer the user's current message directly as normal text. Do not call a tool."
        return try {
            input.retry(engine, retryPrompt, onToken)
        } catch (retryFailure: Throwable) {
            if (retryFailure is kotlinx.coroutines.CancellationException) throw retryFailure
            throw IllegalStateException(
                "The malformed tool call could not be read, and the no-tool retry failed: ${retryFailure.message ?: retryFailure.javaClass.simpleName}",
                retryFailure)
        }
    }

    /** Returns true when a tools-enabled retry ran. */
    private suspend fun retryInvalidToolDraft(draft: ConversationDraft, input: ConversationInput,
                                              fullPrompt: String): Boolean {
        draft.answer.turnOwnership?.checkCurrent()
        val invocation = draft.answer.invocation
        val recognizedVoiceCall = invocation.voiceAudio != null &&
            invocation.asrTranscript?.isNotBlank() == true &&
            draft.actionName == null && draft.generated.toolCalls.isNotEmpty()
        val speakerEligible = invocation.speakerActionEligible
        val rejectedRecognizedVoiceCall = speakerEligible && recognizedVoiceCall &&
            draft.generated.toolCalls.all { NativeActionDecoder.decodeStrict(it) != null } &&
            draft.answer.toolCallsAllowed
        // Native speculation cannot stand in for the tools-enabled
        // authoritative pass. Preserve its pre-gate retry behavior even when
        // the speculative draft's rejected calls or verdict do not satisfy
        // the ordinary recognized-ASR retry gates.
        val rejectedSpeculativeVoiceCall = speakerEligible && recognizedVoiceCall &&
            invocation.nativeSpeculation != null
        val recognizedVoiceRetryEligible = rejectedRecognizedVoiceCall || rejectedSpeculativeVoiceCall
        val rejectedVoiceCallWithoutAnswer =
            recognizedVoiceRetryEligible &&
                AssistantText.forDisplay(draft.generated.text).isBlank()
        if (draft.generated.toolCalls.isEmpty() ||
            (draft.actionResultMessage != null && !rejectedVoiceCallWithoutAnswer) ||
            (invocation.voiceAudio != null && invocation.asrTranscript?.isNotBlank() == true &&
                !recognizedVoiceRetryEligible) ||
            AssistantText.forDisplay(draft.generated.text).isNotBlank()) return false
        val answer = draft.answer
        // Retry WITH tools enabled: disabling them left the model only
        // prose, and on build 2328 it filled that prose with a false
        // "I have initiated the process of opening..." claim. A corrected
        // call executes through executeNativeActions; honest text that no
        // action ran is the only other acceptable outcome.
        // Tools stay enabled exactly when this turn certified them: direct
        // audio keeps its folder declarations, and a TOOL_VOICE turn no
        // longer downgrades to ordinary text for this retry (see
        // retryWithContinuation). A turn that never offered tools retries
        // as text, and the correction below forbids claiming otherwise.
        diagnostics.summary("Rejected tool response reason=does_not_match_current_intent " +
            "retryToolsEnabled=${answer.toolCallsAllowed}")
        val rejectionRecord = toolRejectionPromptBlock(draft.toolRejections)
        val prompt = fullPrompt + "\nThe previous output contained an invalid tool call. " +
            "It was rejected and was not executed. " +
            "If the user asked for a phone action, call the correct tool now with arguments that match what the user actually asked for. " +
            "If no tool matches the request, answer honestly that you did not perform any action. " +
            "Never claim an action happened unless a tool result in this turn proves it." + rejectionRecord
        answer.engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
        draft.generated = retryWithContinuation(answer, input, fullPrompt, prompt, "rejected_tool",
            keepToolsEnabled = true)
        answer.telemetry.record("invalid tool retry", draft.generated, fullPrompt.length)
        return true
    }

    /**
     * Rejected drafts are not SDK tool-call turns: the app never executed the
     * proposed call, so there is no valid tool response to send. A plain user
     * correction is the SDK-supported next message shape. Retain the current
     * conversation when it is healthy; otherwise rebuild confirmed history,
     * restore the turn's certified mode, and submit the original full input.
     */
    private suspend fun retryWithContinuation(
        answer: ConversationAnswer,
        input: ConversationInput,
        fullPrompt: String,
        retryPrompt: String,
        guardName: String,
        keepToolsEnabled: Boolean = false
    ): GenerationResult {
        val backend = answer.engine
        var correction = retryPrompt.removePrefix(fullPrompt)
        val retryPromptWithPolicy = fullPrompt + correction
        // Most guards regenerate as read-only text. A TOOL_VOICE session
        // cannot retain that contract because its native declaration set is
        // immutable for a live Conversation. Direct audio is the certified
        // exception: declarations stay enabled for the call and the user
        // correction enforces the per-turn no-tool decision. The
        // rejected-tool retry is the other exception: it must keep the
        // turn's tools enabled so a corrected call can actually run
        // instead of the model narrating a success that never happened
        // (build 2328), so it retains the certified mode as-is.
        val retryMode = if (!keepToolsEnabled && !answer.directAudio &&
            answer.certifiedNativeMode == com.battlesbudz.jarvis.v2.ai.NativeConversationMode.TOOL_VOICE)
            com.battlesbudz.jarvis.v2.ai.NativeConversationMode.ORDINARY_TEXT
        else answer.certifiedNativeMode
        var resetReason = when {
            retryMode != answer.certifiedNativeMode -> "guard_requires_tools_disabled"
            backend.canContinueCurrentConversation -> null
            else -> backend.continuationBlockReason
        }
        if (resetReason == null) {
            diagnostics.summary(if (guardName == "rejected_tool")
                "Rejected tool retry path=continuation"
            else "Guard retry name=$guardName path=continuation")
            var outputStarted = false
            try {
                val continued = backend.continueWithUserMessage(answer.certifiedNativeMode, correction) { token ->
                    if (token.isNotBlank()) outputStarted = true
                    answer.streamFilter.accept(token)
                }
                if (continued.completion != com.battlesbudz.jarvis.v2.ai.GenerationCompletion.EMPTY)
                    return continued
                resetReason = "continuation_returned_empty"
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (outputStarted) throw error
                resetReason = "continuation_failed_before_output:${error.javaClass.simpleName}"
            }
        }
        val reason = requireNotNull(resetReason)
        diagnostics.summary(if (guardName == "rejected_tool")
            "Rejected tool retry path=reset_reseed reason=$reason"
        else "Guard retry name=$guardName path=reset_reseed reason=$reason")
        answer.certifiedNativeMode = retryMode
        input.certificate = input.certificate.copy(mode = retryMode)
        modelSession.resetForRetry(backend, retryMode, "${guardName}_retry:$reason", input.certifiedToolFolder)
        return input.retry(backend, retryPromptWithPolicy, answer.streamFilter::accept)
    }

    /**
     * Final generation-stage check for legacy tool markup on a text turn.
     * A draft that carries a tool call as ordinary text — the wrapped
     * `<|tool_call>` form, or a bare `call:<name>{...}` block — has not
     * answered the user, and markup must never be the turn's outcome:
     * [recoverLegacyMarkupCall] already converted the one shape that may
     * become a plan, so anything still carrying markup here named a tool
     * that forms no plan from text, or did not parse at all. Regenerate
     * once with tools disabled, mirroring [retryInvalidToolDraft]; if the
     * regeneration emits markup again, substitute an empty result so the
     * finalizer's blank-answer fallback — never the markup — ends the
     * turn. Voice turns of both input modes use this same guard.
     */
    private suspend fun guardLegacyMarkupDraft(draft: ConversationDraft, input: ConversationInput,
                                               fullPrompt: String) {
        draft.answer.turnOwnership?.checkCurrent()
        val answer = draft.answer
        if (draft.actionResultMessage != null ||
            draft.generated.toolCalls.isNotEmpty()) return
        if (!ToolCallMarkup.contains(draft.generated.text)) return
        answer.engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
        diagnostics.summary("Legacy tool markup in text draft policy=regenerate_without_tools")
        val prompt = fullPrompt + "\nThe previous output contained tool-call markup instead of an answer. " +
            "Answer the user's current message directly as normal text. Do not call a tool."
        val regenerated = retryWithContinuation(answer, input, fullPrompt, prompt, "legacy_markup")
        answer.telemetry.record("legacy markup retry", regenerated, fullPrompt.length)
        draft.generated = if (ToolCallMarkup.contains(regenerated.text) || regenerated.toolCalls.isNotEmpty()) {
            diagnostics.summary("Legacy tool markup guard outcome=fallback stage=generation " +
                "reason=regeneration_emitted_markup_again")
            GenerationResult("", -1L, null)
        } else {
            diagnostics.summary("Legacy tool markup guard outcome=regenerated stage=generation")
            regenerated
        }
    }

    /**
     * Final generation-stage check on an audio turn. The draft — whether it
     * came from the first generation or from a tool-failure regeneration
     * above — may claim the audio is inaccessible ("I cannot respond to the
     * audio as I do not have access to the audio content"). That claim is
     * always false here: [ConversationInput.retry] and the first generation
     * alike hand the engine the audio itself, so this is the model refusing
     * despite attached audio, and no downstream stage recognises the text as
     * a failure. Regenerate once, mirroring [retryInvalidToolDraft]'s reset
     * and tool policy, with a correction that names the false claim; the
     * regeneration goes through [ConversationInput.retry], so it carries the
     * same authoritative audio. If the model refuses again, substitute the
     * honest fallback rather than let the turn be answered with the claim.
     */
    private suspend fun guardAudioAccessRefusal(draft: ConversationDraft, input: ConversationInput,
                                                fullPrompt: String) {
        draft.answer.turnOwnership?.checkCurrent()
        if (!input.carriesAudioInput || draft.actionResultMessage != null) return
        if (!AudioAccessRefusal.isRefusal(AssistantText.forDisplay(draft.generated.text))) return
        val answer = draft.answer
        answer.engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
        val prompt = fullPrompt + AudioAccessRefusal.CORRECTION
        answer.audioRefusalStreamGate?.beginReplacement()
        val regenerated = retryWithContinuation(answer, input, fullPrompt, prompt, "audio_access_refusal")
        answer.telemetry.record("audio refusal retry", regenerated, fullPrompt.length)
        draft.generated = if (AudioAccessRefusal.isRefusal(AssistantText.forDisplay(regenerated.text))) {
            diagnostics.summary("Audio access refusal guard outcome=fallback stage=generation " +
                "reason=regeneration_refused_again")
            GenerationResult(AudioAccessRefusal.FALLBACK, -1L, null)
        } else {
            diagnostics.summary("Audio access refusal guard outcome=regenerated stage=generation")
            regenerated
        }
    }

    /**
     * A proposal is not an action receipt: the build 1972 model claimed it sent Andrea a message
     * even though the NotAction route never offered tools. Regenerate such claims when this turn
     * carried action intent and no executor receipt proves a phone action ran.
     */
    private suspend fun guardActionCompletionClaim(
        draft: ConversationDraft,
        input: ConversationInput,
        fullPrompt: String,
        executedActions: ExecutedActions,
    ) {
        draft.answer.turnOwnership?.checkCurrent()
        val hasRejections = draft.toolRejections.isNotEmpty()
        if (!hasRejections && (draft.actionResultMessage != null || executedActions.receipts.isNotEmpty())) return
        val routed = draft.answer.routed
        val actionIntended = routed.frontDoor?.actIntended == true ||
            routed.actionPlan is ActionTurnPlan.Ready || draft.answer.invocation.directVoiceAudio
        if ((!hasRejections && !actionIntended) || !ActionCompletionClaim.isClaim(AssistantText.forDisplay(draft.generated.text))) return
        val answer = draft.answer
        answer.engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
        val prompt = fullPrompt + ActionCompletionClaim.CORRECTION + toolRejectionPromptBlock(draft.toolRejections)
        val regenerated = retryWithContinuation(answer, input, fullPrompt, prompt, "action_completion_claim")
        answer.telemetry.record("action completion claim retry", regenerated, fullPrompt.length)
        draft.generated = if (ActionCompletionClaim.isClaim(AssistantText.forDisplay(regenerated.text))) {
            diagnostics.summary("Action completion claim guard outcome=fallback stage=generation")
            GenerationResult(ActionCompletionClaim.FALLBACK, -1L, null)
        } else {
            diagnostics.summary("Action completion claim guard outcome=regenerated stage=generation")
            regenerated
        }
    }

    private fun toolRejectionPromptBlock(rejections: List<ToolCallRejection>): String {
        if (rejections.isEmpty()) return ""
        val records = rejections.joinToString("\n") { rejection ->
            "- ${rejection.name} (${rejection.argumentsSummary}): ${rejection.basis}"
        }
        return "\nRejected tool call record (these actions were not executed):\n$records\n" +
            "Answer in line with this record: state what happened factually and do not claim a rejected action happened."
    }

    /**
     * No-vision honesty guard, mirroring [guardAudioAccessRefusal]. A
     * vision-directed question on a turn with no visual input must never be
     * answered with an invented perception claim: on 31 October 2026 a
     * device build with no vision input at all answered "Can you tell me
     * what you see?" with "I see a room with a window and a desk. This is
     * the primary visual data I am currently processing." Regenerate once,
     * mirroring the refusal guard's reset and tool policy, with a
     * correction that names the false claim; the regeneration goes through
     * [ConversationInput.retry], so it carries the same authoritative
     * inputs. If the model claims perception again, substitute the honest
     * fallback rather than let the turn be answered with the claim. A turn
     * with an image or an injected visual-context block is never guarded —
     * bad recognition is a different problem — and an answer that is
     * honest about not seeing passes untouched. Admission is
     * [VisionPerceptionClaim.triggerFor]: on a direct-audio turn the
     * spoken question is not text the guard can read, so a concrete
     * visual claim in the draft admits the guard on its own (the
     * build-1697 failure mode); this stage runs after
     * [retryInvalidToolDraft], so a claim produced by the tool-failure
     * regeneration is checked here exactly like a first-generation one.
     */
    private suspend fun guardVisionPerceptionClaim(
        draft: ConversationDraft,
        input: ConversationInput,
        hasVisualInput: Boolean,
        fullPrompt: String
    ) {
        draft.answer.turnOwnership?.checkCurrent()
        if (hasVisualInput || draft.actionResultMessage != null) return
        val answer = draft.answer
        val displayText = AssistantText.forDisplay(draft.generated.text)
        // Admission is the detector's shared test: a vision-directed
        // question whose draft asserts perception, or — on a direct-audio
        // turn, where the invocation prompt is the audio boilerplate and
        // the spoken question can never be read as text — a draft that
        // asserts a concrete visual perception. The build-1697 call
        // 443f75e8 slipped both specimen claims past the old question-only
        // gate on exactly that boilerplate. A claim this stage declines
        // to act on is still recorded, so a diagnostics export shows the
        // evaluation instead of the old silence.
        val trigger = VisionPerceptionClaim.triggerFor(
            answer.invocation.prompt, answer.directAudio, displayText)
        if (trigger == null) {
            if (VisionPerceptionClaim.assertsPerception(displayText)) {
                diagnostics.summary("Vision perception claim guard outcome=not_fired stage=generation " +
                    "reason=${if (answer.directAudio) "claim_not_concrete" else "question_not_vision_directed"}")
            }
            return
        }
        val triggerName = VisionPerceptionClaim.triggerName(trigger)
        answer.engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
        val prompt = fullPrompt + VisionPerceptionClaim.CORRECTION
        val regenerated = retryWithContinuation(answer, input, fullPrompt, prompt, "vision_perception_claim")
        answer.telemetry.record("vision claim retry", regenerated, fullPrompt.length)
        draft.generated = if (VisionPerceptionClaim.assertsPerception(
                AssistantText.forDisplay(regenerated.text))) {
            diagnostics.summary("Vision perception claim guard outcome=fallback stage=generation " +
                "trigger=$triggerName reason=regeneration_claimed_again")
            GenerationResult(VisionPerceptionClaim.FALLBACK, -1L, null)
        } else {
            diagnostics.summary("Vision perception claim guard outcome=regenerated stage=generation " +
                "trigger=$triggerName")
            regenerated
        }
    }
    /**
     * Final generation-stage check on a turn whose prompt carried memory
     * records. The draft may still disregard them — claiming no access to
     * the user's history, or deflecting a question about the user with a
     * model-identity statement — even though the records were included with
     * the submission (see [MemoryDisregard]). That claim is always false on
     * such a turn, so regenerate once, mirroring [guardAudioAccessRefusal]'s
     * reset and tool policy, with a correction that names the disregard; the
     * regeneration resubmits the same prompt, records included. If the model
     * disregards again, substitute the honest fallback rendered from the
     * injected records rather than let the turn be answered with the claim.
     * A turn that injected no records never reaches the check: claiming no
     * access is honest there.
     */
    private suspend fun guardMemoryDisregard(draft: ConversationDraft, input: ConversationInput,
                                             turnPrompt: ConversationPrompt) {
        if (draft.actionResultMessage != null) return
        val contents = turnPrompt.injectedMemoryContents()
        if (contents.isEmpty()) return
        val userPrompt = draft.answer.invocation.prompt
        if (!MemoryDisregard.isDisregard(AssistantText.forDisplay(draft.generated.text), userPrompt)) return
        val answer = draft.answer
        answer.engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
        val prompt = answer.submittedPrompt + MemoryDisregard.CORRECTION
        val regenerated = retryWithContinuation(answer, input, answer.submittedPrompt, prompt, "memory_disregard")
        answer.telemetry.record("memory disregard retry", regenerated, answer.submittedPrompt.length)
        draft.generated = if (MemoryDisregard.isDisregard(AssistantText.forDisplay(regenerated.text), userPrompt)) {
            diagnostics.summary("Memory disregard guard outcome=fallback stage=generation " +
                "reason=regeneration_disregarded_again")
            GenerationResult(MemoryDisregard.fallback(contents), -1L, null)
        } else {
            diagnostics.summary("Memory disregard guard outcome=regenerated stage=generation")
            regenerated
        }
    }

    /**
     * Final generation-stage check on a turn whose prompt carried memory
     * records, after the disregard guard. The draft may answer honestly but
     * partially — two facts of five records, then a stop (see
     * [MemoryCompleteness]) — so regenerate once, mirroring
     * [guardMemoryDisregard]'s reset and tool policy, with a correction
     * that names what was left out. The two memory guards together
     * regenerate at most twice per turn: disregard keeps priority, and this
     * guard evaluates whatever draft the disregard guard left, including
     * its regeneration. Unlike disregard there is no replacement fallback:
     * a regeneration that is still partial is published as-is, because a
     * partial but honest answer beats a stitched one. The one exception is
     * a regeneration that disregards the records — there the disregard
     * fallback governs, exactly as if the disregard guard had caught it.
     */
    private suspend fun guardMemoryCompleteness(draft: ConversationDraft, input: ConversationInput,
                                                turnPrompt: ConversationPrompt) {
        if (draft.actionResultMessage != null) return
        val contents = turnPrompt.injectedMemoryContents()
        if (contents.isEmpty()) return
        val userPrompt = draft.answer.invocation.prompt
        val assessment = MemoryCompleteness.assess(userPrompt, contents,
            AssistantText.forDisplay(draft.generated.text))
        val uncovered = assessment.uncovered
        if (uncovered.isEmpty()) return
        val answer = draft.answer
        answer.engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
        // A large packet on a broad question corrects toward the most
        // important facts (at most ten, woven in), not toward a recital of
        // every record; every other turn corrects toward full coverage.
        val correctionText = if (assessment.largePacket) {
            MemoryCompleteness.topFactsCorrection(uncovered, assessment.topFactsCovered)
        } else {
            MemoryCompleteness.correction(uncovered)
        }
        val prompt = answer.submittedPrompt + correctionText
        val regenerated = retryWithContinuation(answer, input, answer.submittedPrompt, prompt, "memory_completeness")
        answer.telemetry.record("memory completeness retry", regenerated, answer.submittedPrompt.length)
        val regeneratedText = AssistantText.forDisplay(regenerated.text)
        draft.generated = when {
            MemoryDisregard.isDisregard(regeneratedText, userPrompt) -> {
                diagnostics.summary("Memory completeness guard outcome=fallback stage=generation " +
                    "reason=regeneration_disregarded uncovered=${uncovered.size}")
                GenerationResult(MemoryDisregard.fallback(contents), -1L, null)
            }
            else -> {
                val remaining = MemoryCompleteness.uncoveredRecords(userPrompt, contents, regeneratedText)
                if (remaining.isEmpty()) {
                    diagnostics.summary("Memory completeness guard outcome=regenerated stage=generation " +
                        "uncovered=${uncovered.size}")
                } else {
                    diagnostics.summary("Memory completeness guard outcome=still_partial stage=generation " +
                        "reason=regeneration_still_partial uncovered=${uncovered.size} " +
                        "remaining=${remaining.size}")
                }
                regenerated
            }
        }
    }
}
