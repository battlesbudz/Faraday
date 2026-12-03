package com.battlesbudz.jarvis.v2.voice

import android.content.Context
import android.media.AudioManager
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select

/** Ordinary transcript-of-record capture alongside reply playback. */
class ReplyVoiceCapture(private val context: Context, private val log: (String) -> Unit) {
    suspend fun listen(output: PiperVoiceOutput, asrDirectory: File?,
                       onConfirmed: () -> Unit, asrEngine: AsrEngine = AsrEngine.WHISPER,
                       onPartialTranscript: (String) -> Unit = {}, trace: VoiceTurnTrace? = null,
                       inputFactory: (suspend () -> AudioInput)? = null, modelSession: VoiceModelSession? = null,
                       asrOnly: Boolean = false, recognitionEnabled: Boolean = true,
                       endpointObserver: CaptureShadowObserver? = null,
                       outputProvider: () -> PiperVoiceOutput = { output }, onReady: () -> Unit = {},
                       onCandidateRetained: (Long?, Int) -> Unit = { _, _ -> },
                       onCandidateCleared: () -> Unit = {},
                       onMetrics: (AsrCaptureMetrics, String, Long?) -> Unit = { _, _, _ -> }): CapturedVoiceTurn = recoverReplyListener(log) {
        supervisorScope {
            MicrophoneInterruptionMonitor.awaitAvailable()
            val profile = SpeechCaptureProfile.selected(context)
            val input = inputFactory?.invoke() ?: AndroidAudioInput(this,
                audioManager = context.getSystemService(AudioManager::class.java), echoCancellation = true,
                communicationInput = profile.communicationInput, noiseSuppression = profile.noiseSuppression, log = log)
            val confirmed = CompletableDeferred<Unit>()
            var paused = false
            var keywordPause = false
            var pauseWindow: Job? = null
            var naturalReference: String? = null
            var stopOnly = false
            var endConversation = false
            lateinit var capture: AudioTurnCapture
            lateinit var gated: PauseGateAudioInput
            fun currentOutput(): PiperVoiceOutput = outputProvider()
            fun audibleWords(text: String): List<String> {
                val novel = NaturalCorrectionText.resolve(text, currentOutput().recentSpokenText()).orEmpty()
                return RecognizedInterruptionWords.words(novel)
            }
            fun resume(outcome: String) {
                if (!paused) return
                paused = false
                pauseWindow?.cancel()
                currentOutput().setBargePaused(false, outcome)
                capture.discardCandidate()
                gated.resumeAfterPause()
                onCandidateCleared()
            }
            fun confirm(text: String) {
                if (confirmed.isCompleted || !currentOutput().hasAudiblePlayback) return
                val words = audibleWords(text)
                if (words.isEmpty()) return
                val normalized = RecognizedInterruptionWords.text(text)
                val stopRequest = VoiceStopRequest.matches(normalized)
                val goodbye = VoiceCallPolicy.isGoodbye(normalized)
                if (keywordPause && !stopRequest && !goodbye) return
                naturalReference = currentOutput().recentSpokenText()
                stopOnly = stopRequest
                endConversation = goodbye
                trace?.mark(VoiceTurnTrace.Stage.INTERRUPTION_CONFIRMED)
                trace?.mark(VoiceTurnTrace.Stage.PLAYBACK_STOP_REQUESTED)
                paused = false
                pauseWindow?.cancel()
                currentOutput().setBargePaused(false, "confirmed")
                gated.stopPauseDetection()
                onCandidateCleared()
                currentOutput().stopSpeaking()
                confirmed.complete(Unit)
                onConfirmed()
            }
            gated = PauseGateAudioInput(input,
                createKeyword = { MicroInterruptionKeywords(context.assets) },
                createVad = { SileroSpeechDetector.create(context.assets) },
                hasAudiblePlayback = { currentOutput().hasAudiblePlayback },
                onPause = { at, bytes, fromKeyword ->
                    if (currentOutput().hasAudiblePlayback && !paused) {
                        paused = true
                        keywordPause = fromKeyword
                        onCandidateRetained(input.lastChunkSequence, bytes)
                        currentOutput().setBargePaused(true)
                        pauseWindow?.cancel()
                        pauseWindow = launch {
                            delay(2_000)
                            if (paused && !confirmed.isCompleted) resume("window_expired")
                        }
                        log("barge_pause_gate atMs=$at retainedBytes=$bytes windowMs=2000")
                    }
                }, log = log)
            capture = AudioTurnCapture(gated, this,
                createDetector = { SileroSpeechDetector.create(context.assets) },
                createTranscriber = if (recognitionEnabled) {{ LazyStreamingTranscriber {
                    asrEngine.create(requireNotNull(asrDirectory), log = log, modelSession = modelSession)
                } }} else null,
                log = log, trailingSilenceMs = if (recognitionEnabled) null else 650L,
                maxAudioDurationMs = if (recognitionEnabled) 25000 else GemmaAudioInputPolicy.MAX_CAPTURE_MS,
                rejectAtAudioLimit = !recognitionEnabled, captionOnly = !recognitionEnabled,
                shadowObserver = endpointObserver, turnStopPolicy = TurnStopPolicy.DEADLINE,
                allowAudioOnlyTurns = true, guardFollowupSpeech = true,
                onMetrics = { metrics, originalText -> onMetrics(metrics, originalText, capture.lastSpeechAtMs) },
                onPartialTranscript = { text ->
                    onPartialTranscript(text)
                    if (paused) confirm(text)
                })
            try {
                capture.start(initialSilenceTimeoutMs = null)
                onReady()
                log("barge_capture_ready mode=ordinary_transcript_of_record")
                val completion = async { capture.awaitTurnCompletion() }
                var completedBeforeAudiblePlayback: CapturedVoiceTurn? = null
                select<Unit> {
                    confirmed.onAwait { }
                    completion.onAwait {
                        val text = capture.finalTranscript
                        if (paused && text.isNotBlank()) confirm(text)
                        if (!confirmed.isCompleted) {
                            val rejectedKeyword = keywordPause && !VoiceStopRequest.matches(text) && !VoiceCallPolicy.isGoodbye(text)
                            if (paused) resume("no_words")
                            val wav = capture.stop()
                            completedBeforeAudiblePlayback = if (rejectedKeyword) CapturedVoiceTurn("", byteArrayOf())
                                else CapturedVoiceTurn(text, wav, capture.audioIsComplete, capture.recognitionIssue,
                                    speechEndedAtMs = capture.lastSpeechAtMs)
                        }
                    }
                }
                if (!confirmed.isCompleted) return@supervisorScope requireNotNull(completedBeforeAudiblePlayback)
                if (stopOnly || endConversation) {
                    completion.cancel()
                    return@supervisorScope CapturedVoiceTurn(if (endConversation) "stop listening" else "", byteArrayOf())
                }
                withTimeout(130_000) { completion.await() }
                val wav = capture.stop()
                val finalText = capture.finalTranscript
                if (capture.recognitionIssue != null)
                    return@supervisorScope CapturedVoiceTurn(finalText, wav, capture.audioIsComplete,
                        capture.recognitionIssue, speechEndedAtMs = capture.lastSpeechAtMs)
                val reference = naturalReference
                if (reference != null) {
                    val checked = NaturalCorrectionText.resolve(finalText, reference)
                    if (checked == null) return@supervisorScope CapturedVoiceTurn("", byteArrayOf())
                    if (NaturalCorrectionText.isFloorOnly(checked) && VoiceActionControl.parse(checked, true) == VoiceActionControl.None)
                        return@supervisorScope CapturedVoiceTurn("", byteArrayOf())
                    return@supervisorScope CapturedVoiceTurn(checked, wav, capture.audioIsComplete,
                        speechEndedAtMs = capture.lastSpeechAtMs)
                }
                CapturedVoiceTurn(finalText, wav, capture.audioIsComplete, speechEndedAtMs = capture.lastSpeechAtMs)
            } catch (busy: MicrophoneBusyException) {
                log("barge_listener_yielded external_microphone=true"); throw busy
            } catch (timeout: TimeoutCancellationException) {
                log("barge_correction_timeout"); CapturedVoiceTurn("", byteArrayOf())
            } catch (cancelled: CancellationException) {
                if (VoiceSessionUi.paused.value) {
                    log("barge_capture_paused destination=action_pump_resume")
                    CapturedVoiceTurn("", byteArrayOf(), recognitionIssue = "microphone_paused")
                } else throw cancelled
            } catch (error: Exception) {
                if (confirmed.isCompleted) CapturedVoiceTurn("", byteArrayOf()) else throw error
            } finally {
                if (paused) runCatching { currentOutput().setBargePaused(false, "no_words") }
                capture.stop()
            }
        }
    }
}
