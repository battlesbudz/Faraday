package com.battlesbudz.jarvis.v2.voice

/** Lexical evidence from ASR, excluding its explicit non-speech annotations. */
internal object RecognizedInterruptionWords {
    private val noiseLabels = setOf("rustle", "rustling", "cloth rustle", "handling noise", "microphone noise")

    fun text(transcript: String): String = TranscriptContent.speech(transcript)
        .replace(Regex("[\\[(](?:${noiseLabels.joinToString("|") { Regex.escape(it) }})[\\])]", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\s+"), " ").trim()

    fun words(transcript: String): List<String> = Regex("[\\p{L}\\p{N}']+")
        .findAll(text(transcript).lowercase(java.util.Locale.ROOT))
        .map { it.value.trim('\'') }.filter { it.any(Char::isLetterOrDigit) }.toList()

}
