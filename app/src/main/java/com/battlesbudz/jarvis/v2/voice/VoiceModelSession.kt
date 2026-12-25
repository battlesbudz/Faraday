package com.battlesbudz.jarvis.v2.voice

import com.battlesbudz.jarvis.v2.voice.whisper.WhisperDecoder
import com.k2fsa.sherpa.onnx.OfflineTts
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/** Queue call startup warming on the call-owned TTS worker without delaying capture admission. */
internal fun launchCallTtsWarmup(scope: CoroutineScope, dispatcher: CoroutineDispatcher,
                                 warmup: suspend () -> Unit): Job =
    scope.launch(dispatcher) { warmup() }

/** Call-owned weights; utterance streams and decoder session IDs still belong to individual turns. */
class VoiceModelSession(log: (String) -> Unit = {}) {
    internal val workScheduler = VoiceWorkScheduler()
    internal val tts = CallModelSlot<OfflineTts>({ it.release() }, { log("tts_$it") })
    internal val whisper = CallModelSlot<WhisperDecoder>({ it.close() }, { log("whisper_$it") })
    internal val phonon = CallModelSlot<Long>({ PhononNative.nativeFreeModel(it) }, { log("phonon_$it") })
    internal val ttsDispatcher = Executors.newSingleThreadExecutor { task ->
        Thread(task, "jarvis-call-tts").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    /** Invoke after the call's capture and output borrowers have joined. */
    fun close() {
        try { tts.close() } finally {
            try { whisper.close() } finally { try { phonon.close() } finally { ttsDispatcher.close() } }
        }
    }
}
