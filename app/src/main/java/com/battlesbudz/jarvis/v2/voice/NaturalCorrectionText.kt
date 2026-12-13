package com.battlesbudz.jarvis.v2.voice

import java.util.Locale

/** Remove only leading echo. Preserve later corrections, negation and original punctuation. */
object NaturalCorrectionText {
    fun isFloorOnly(text: String): Boolean {
        if (VoiceCallPolicy.isGoodbye(text)) return false
        val words = Regex("[\\p{L}\\p{N}']+").findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()
        return words.isNotEmpty() && (words.size == 1 || words.all { it in setOf("no", "yes", "yeah", "yep", "i", "wait", "stop", "mm", "hmm") })
    }

    fun resolve(finalText: String, reference: String): String? {
        val tokenRegex = Regex("[\\p{L}\\p{N}']+")
        val tokens = tokenRegex.findAll(finalText).toList()
        val playback = RecognizedInterruptionWords.words(reference)
        if (tokens.isEmpty()) return null
        val words = tokens.map { it.value.lowercase(Locale.ROOT) }
        val echoed = BooleanArray(words.size)
        for (i in words.indices) for (j in playback.indices) {
            var length = 0
            while (i + length < words.size && j + length < playback.size && words[i + length] == playback[j + length]) length++
            if (length >= 3) for (k in i until i + length) echoed[k] = true
        }
        val firstNovel = words.indices.firstOrNull { !echoed[it] && words[it] !in playback } ?: return null
        val tail = finalText.substring(tokens[firstNovel].range.first).trim()
        return Regex("[^.!?;\\n]+[.!?;\\n]*").findAll(tail).map { it.value.trim() }
            .filter { clause ->
                val normalized = RecognizedInterruptionWords.words(clause).joinToString(" ")
                val playbackPhrase = " ${playback.joinToString(" ")} "
                normalized.isNotBlank() && !PlaybackEchoText.resemblesPlayback(RecognizedInterruptionWords.words(normalized), playback) &&
                    !playbackPhrase.contains(" $normalized ")
            }.joinToString(" ").ifBlank { null }
    }
}
