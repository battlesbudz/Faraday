package com.battlesbudz.jarvis.v2.voice.whisper

import com.k2fsa.sherpa.onnx.*
import java.io.File

internal class CpuWhisperDecoder(directory: File, private val french: Boolean = false) : WhisperDecoder {
    private val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
        modelConfig = OfflineModelConfig(whisper = whisperModelConfig(directory, french),
            tokens = File(directory, if (french) "base-tokens.txt" else "base.en-tokens.txt").path,
            modelType = "whisper", numThreads = 2)))
    override val backend = if (french) "sherpa_cpu_whisper_fr" else "sherpa_cpu_base_en"
    override fun decode(samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally { stream.release() }
    }
    override fun close() = recognizer.release()
}

internal fun whisperModelConfig(directory: File, french: Boolean): OfflineWhisperModelConfig {
    val encoder = File(directory, if (french) "base-encoder.int8.onnx" else "base.en-encoder.int8.onnx").path
    val decoder = File(directory, if (french) "base-decoder.int8.onnx" else "base.en-decoder.int8.onnx").path
    return if (french) OfflineWhisperModelConfig(encoder = encoder, decoder = decoder,
        language = "fr", task = "transcribe", tailPaddings = 300)
    else OfflineWhisperModelConfig(encoder = encoder, decoder = decoder)
}
