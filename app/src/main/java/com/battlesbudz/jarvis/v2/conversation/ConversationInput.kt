package com.battlesbudz.jarvis.v2.conversation

import android.net.Uri
import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.ai.GemmaVoicePreface
import com.battlesbudz.jarvis.v2.chat.AttachmentPolicy
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkCapture
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.voice.IncrementalVoiceInput
import java.io.InputStream

/**
 * A snapshot turn's image could not be delivered on any native route. The
 * generation owner substitutes the honest disclosure answer: a scene
 * description generated from the detector labels alone is never spoken for
 * an image the model did not receive.
 */
internal class SnapshotImageUndeliverableException(cause: Throwable) :
    Exception("Snapshot image undeliverable: ${cause.message}", cause)

/** Typed inference input selection, including the one permitted incremental-to-text fallback. */
internal class ConversationInput(
    private val voiceAudio: ByteArray?,
    val directAudio: Boolean,
    private val textInput: IncrementalVoiceInput?,
    val imageBytes: ByteArray?,
    val attachedAudio: ByteArray?,
    private val sealedVoiceAudio: com.google.ai.edge.litertlm.Content.SealedAudioEmbeddings? = null,
    private val nativeSpeculation: com.battlesbudz.jarvis.v2.voice.NativeVoiceSpeculation? = null,
    private val provisionalAudioSession: com.battlesbudz.jarvis.v2.voice.VoicePrefillSession? = null,
    private val provisionalAudioPrompt: String? = null,
    private val provisionalAudioRowsFed: Int = 0,
    private val provisionalAudioChunks: Int = 0,
    private val provisionalAudioReason: String? = null,
    private val provisionalAudioPreviewIsCurrent: () -> Boolean = { true },
    private val onProvisionalAudioOutcome: (String) -> Unit = {},
) {
    /** Certified by ConversationGeneration after the session owner has ensured the native mode. */
    var certificate = com.battlesbudz.jarvis.v2.ai.NativeConversationCertificate(
        com.battlesbudz.jarvis.v2.ai.NativeConversationMode.ORDINARY_TEXT)
    val certifiedMode get() = certificate.mode
    /** Folder is part of the turn certificate and remains fixed through every retry. */
    val certifiedToolFolder get() = certificate.toolFolder
    init {
        require(sealedVoiceAudio == null || directAudio && voiceAudio != null && textInput == null) {
            "Sealed native audio requires one complete direct-audio request"
        }
    }
    /** True when this turn carries audio the model is expected to hear:
     * direct voice audio (raw or sealed) or an attached audio file. */
    val carriesAudioInput: Boolean get() = directAudio || attachedAudio != null
    var incrementalFallbackUsed = false
        private set
    /**
     * Snapshot turns only: true when an image-bearing generation route
     * accepted this turn's image for the answer — the incremental session's
     * preprocessed submission, or the conversation-route regeneration. A
     * submission no completed generation used does not count: diagnostics
     * must prove the model actually received the image, not merely that an
     * append was attempted.
     */
    var snapshotImageSubmitted: Boolean = false
        private set
    /** Snapshot turns only: short reason the final image submission failed, when none succeeded. */
    var snapshotImageSubmitError: String? = null
        private set
    private var speculativeResultUsed = false
    private var provisionalAudioOutcomeRecorded = false
    val nativeConversationContainsTurn: Boolean get() = !speculativeResultUsed && (textInput == null || incrementalFallbackUsed)

    /**
     * Attempts the speculative promotion on its own, without any ordinary
     * generation. Promote drains the speculative owner (join + rollback) and
     * is the only promotion boundary, so callers that must apply a native
     * mutation afterwards (e.g. a tool-policy transition) run it first and
     * mutate only once it returns. Returns null when there is no promotable
     * speculation; the caller then runs [generateFallback] with the full
     * ordinary input. Never call [generate] after a null return here: promote
     * may be consumed only once.
     *
     * Speculative drafts are tool-free by construction (the coordinator
     * rejects any draft that proposes tool calls), so [ordinaryReplyAccepted]
     * must be true only when this turn will NOT run a tools-enabled
     * authoritative pass afterwards. A direct-audio action turn must never
     * promote: promotion would publish prose and skip the one pass that can
     * emit the tool calls the action needs. Image turns are also ineligible
     * because the authoritative pass is the only one carrying everything
     * the turn needs. When false, promote drains the speculative owner and
     * returns null so the caller runs that pass.
     */
    suspend fun tryPromote(prompt: String, onToken: (String) -> Unit,
                           ordinaryReplyAccepted: Boolean = true): GenerationResult? {
        if (!directAudio) return null
        val directAudioText = GemmaVoicePreface.directAudioUserText(prompt)
        if (imageBytes != null) {
            nativeSpeculation?.promote(directAudioText, ordinaryReplyAccepted = false, onToken = onToken)
            return null
        }
        val prepared = nativeSpeculation?.promote(directAudioText,
            ordinaryReplyAccepted = ordinaryReplyAccepted, onToken = onToken)
        if (prepared != null) speculativeResultUsed = true
        return prepared
    }

    suspend fun generate(engine: ConversationBackend, prompt: String, onToken: (String) -> Unit,
                         onIncrementalFallback: (Throwable) -> Unit,
                         ordinaryReplyAccepted: Boolean = true): GenerationResult =
        tryPromote(prompt, onToken, ordinaryReplyAccepted) ?: generateFallback(engine, prompt, onToken, onIncrementalFallback)

    /**
     * Ordinary generation without a promotion attempt. Use after [tryPromote]
     * returned null (speculation already drained) or when no speculation
     * exists. The direct-audio branch uses the full ordinary audio input,
     * never a spent prefill.
     */
    suspend fun generateFallback(engine: ConversationBackend, prompt: String, onToken: (String) -> Unit,
                         onIncrementalFallback: (Throwable) -> Unit): GenerationResult = when {
        directAudio -> {
            val directAudioText = GemmaVoicePreface.directAudioUserText(prompt)
            if (imageBytes != null) {
                provisionalAudioSession?.close()
                if (provisionalAudioSession != null) recordProvisionalAudio("discarded", "snapshot_image_turn")
                generateDirectAudioWithImage(engine, directAudioText, imageBytes, onToken)
            }
            else if (sealedVoiceAudio != null) generateDirectAudio(engine, directAudioText, onToken)
            else engine.generateAudio(certifiedMode, directAudioText, requireNotNull(voiceAudio), onToken)
        }
        textInput != null -> {
            engine.onPromptSubmitted(prompt, 0)
            val result = textInput.answerWithTextFallback(prompt, onToken, imageBytes) { error ->
                onIncrementalFallback(error)
                incrementalFallbackUsed = true
                engine.benchmarkPurpose = PipelineBenchmarkPurpose.RETRY
                // Snapshot synthesis: when this turn carries an image (a
                // chat photo, or a call turn's retained snapshot), the
                // fallback regenerates WITH it on the conversation route —
                // never a silent text-only downgrade of an image turn. If
                // that submission also fails, the image turn is
                // undeliverable and the generation owner substitutes the
                // honest disclosure instead of a labels-only answer.
                if (imageBytes != null) generateWithImage(engine, prompt, imageBytes, onToken)
                else engine.generate(certifiedMode, prompt, onToken)
            }
            if (imageBytes != null && textInput.imageSubmissionAccepted) snapshotImageSubmitted = true
            result
        }
        // Retained voice audio accompanies ASR text but must not override that mode.
        voiceAudio != null -> if (imageBytes != null) generateWithImage(engine, prompt, imageBytes, onToken)
            else engine.generate(certifiedMode, prompt, onToken)
        else -> retry(engine, prompt, onToken)
    }

    private suspend fun generateDirectAudio(engine: ConversationBackend, prompt: String,
                                            onToken: (String) -> Unit): GenerationResult {
        val native = provisionalAudioSession
        val previewCurrent = runCatching { provisionalAudioPreviewIsCurrent() }.getOrDefault(false)
        val eligible = native != null && previewCurrent && provisionalAudioPrompt == prompt &&
            nativeSpeculation?.consumedEncoder != true
        if (!eligible) {
            native?.close()
            if (native != null) recordProvisionalAudio("discarded", when {
                !previewCurrent -> "preview_context_stale"
                provisionalAudioPrompt != prompt -> "preview_prompt_mismatch"
                else -> provisionalAudioReason ?: "disabled_speculation"
            })
            return engine.generateSealedAudio(certifiedMode, prompt, requireNotNull(sealedVoiceAudio), onToken)
        }
        var tokenEmitted = false
        return try {
            native!!.decode { token ->
                if (token.isNotEmpty()) tokenEmitted = true
                onToken(token)
            }.also { recordProvisionalAudio("decoded_on_prefill", "none") }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            recordProvisionalAudio("discarded", "decode_cancelled")
            throw cancelled
        } catch (error: Throwable) {
            if (tokenEmitted) {
                recordProvisionalAudio("discarded", "decode_failed_after_tokens")
                throw error
            }
            recordProvisionalAudio("discarded", "decode_failed_before_tokens")
            engine.generateSealedAudio(certifiedMode, prompt, requireNotNull(sealedVoiceAudio), onToken)
        } finally {
            runCatching { native?.close() }
        }
    }

    private fun recordProvisionalAudio(outcome: String, reason: String) {
        if (provisionalAudioOutcomeRecorded) return
        provisionalAudioOutcomeRecorded = true
        runCatching { onProvisionalAudioOutcome("provisional_audio outcome=$outcome reason=$reason " +
            "rowsFed=$provisionalAudioRowsFed chunks=$provisionalAudioChunks") }
    }

    /**
     * One image-bearing generation attempt with submission bookkeeping: a
     * success proves the model received the image on this route. A failure
     * before any output is a delivery failure — the image reached no
     * route — and is recorded and rethrown as
     * [SnapshotImageUndeliverableException] so the generation owner can
     * keep the turn honest. A failure after output has streamed is an
     * inference failure instead: the model demonstrably received the
     * image and began answering, so the original error propagates to the
     * normal failure handling rather than dressing itself as an
     * image-delivery failure (which would substitute the "couldn't see"
     * disclosure over output the user already saw or heard).
     */
    private suspend fun generateWithImage(engine: ConversationBackend, prompt: String,
                                          image: ByteArray, onToken: (String) -> Unit): GenerationResult {
        var outputStarted = false
        try {
            return engine.generate(certifiedMode, prompt, image) { token ->
                if (token.isNotBlank()) outputStarted = true
                onToken(token)
            }.also { snapshotImageSubmitted = true }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Throwable) {
            if (outputStarted) throw error
            snapshotImageSubmitError = shortSubmitError(error)
            throw SnapshotImageUndeliverableException(error)
        }
    }

    /**
     * Submits the direct-audio payload and frame together, preserving raw or sealed audio ownership.
     * A nonblank token proves output began: failures before it mean the image was not delivered and
     * become the disclosure-triggering delivery error; failures after it remain inference failures.
     */
    private suspend fun generateDirectAudioWithImage(engine: ConversationBackend, prompt: String,
                                                      image: ByteArray, onToken: (String) -> Unit): GenerationResult {
        var outputStarted = false
        try {
            val result = if (sealedVoiceAudio != null) {
                engine.generateSealedAudioWithImage(certifiedMode, prompt, sealedVoiceAudio, image) { token ->
                    if (token.isNotBlank()) outputStarted = true
                    onToken(token)
                }
            } else {
                engine.generateAudioWithImage(certifiedMode, prompt, requireNotNull(voiceAudio), image) { token ->
                    if (token.isNotBlank()) outputStarted = true
                    onToken(token)
                }
            }
            snapshotImageSubmitted = true
            return result
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Throwable) {
            if (outputStarted) throw error
            snapshotImageSubmitError = shortSubmitError(error)
            throw SnapshotImageUndeliverableException(error)
        }
    }

    private fun shortSubmitError(error: Throwable): String =
        "${error.javaClass.simpleName}: ${error.message?.replace('\n', ' ')?.take(80) ?: "no message"}"

    /** Retry keeps the authoritative direct-audio/image/file attachment, never a spent prefill. */
    suspend fun retry(engine: ConversationBackend, prompt: String, onToken: (String) -> Unit): GenerationResult {
        speculativeResultUsed = false
        return when {
        directAudio -> {
            val directAudioText = GemmaVoicePreface.directAudioUserText(prompt)
            if (imageBytes != null) {
                if (sealedVoiceAudio != null) engine.generateSealedAudioWithImage(certifiedMode, directAudioText, sealedVoiceAudio, imageBytes, onToken)
                else engine.generateAudioWithImage(certifiedMode, directAudioText, requireNotNull(voiceAudio), imageBytes, onToken)
            } else if (sealedVoiceAudio != null) engine.generateSealedAudio(certifiedMode, directAudioText, sealedVoiceAudio, onToken)
            else engine.generateAudio(certifiedMode, directAudioText, requireNotNull(voiceAudio), onToken)
        }
        attachedAudio != null -> engine.generateAudio(certifiedMode, prompt, attachedAudio, onToken)
        imageBytes != null -> engine.generate(certifiedMode, prompt, imageBytes, onToken)
        else -> engine.generate(certifiedMode, prompt, onToken)
        }
    }
}

internal data class ConversationAttachments(val image: ByteArray?, val audio: ByteArray?)

internal fun readConversationAttachments(imageUri: Uri?, audioUri: Uri?,
                                        benchmark: PipelineBenchmarkCapture,
                                        open: (Uri) -> InputStream?): ConversationAttachments {
    val started = System.nanoTime()
    if (imageUri != null || audioUri != null) benchmark.mark("attachment_preparation_started")
    val image = readAttachment(imageUri, "image", validateAudio = false, open)
    val audio = readAttachment(audioUri, "audio", validateAudio = true, open)
    if (imageUri != null || audioUri != null) {
        benchmark.mark("attachment_preparation_finished")
        benchmark.metric("attachment_preparation_ms", (System.nanoTime() - started) / 1_000_000)
        benchmark.metric("submitted_image_bytes", image?.size)
        benchmark.metric("submitted_audio_file_bytes", audio?.size)
        benchmark.configuration("native_multimodal_encoder_timing", "unavailable_in_sdk")
    }
    return ConversationAttachments(image, audio)
}

/** Reads and bounds one attachment, validating audio bytes; null when no URI was given. */
private fun readAttachment(uri: Uri?, label: String, validateAudio: Boolean, open: (Uri) -> InputStream?): ByteArray? = uri?.let {
    open(it)?.use(AttachmentPolicy::readBounded)
        ?.also { bytes -> if (validateAudio) AttachmentPolicy.validateAudio(bytes) }
        ?: error("The selected $label could not be read.")
}

/** Content providers may offer only an asset descriptor; preserve both original resolver paths. */
internal fun openConversationAttachment(primary: () -> InputStream?, fallback: () -> InputStream?): InputStream? =
    runCatching { primary() }.getOrNull() ?: runCatching { fallback() }.getOrNull()
