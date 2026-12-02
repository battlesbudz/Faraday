package com.battlesbudz.jarvis.v2.conversation

import java.util.Locale

/**
 * Keeps a refusal-shaped opening out of live voice delivery while the
 * generation guard decides whether to replace that draft. Ordinary openings
 * pass through as soon as they can no longer become one of the known access
 * denial openings.
 */
internal class AudioRefusalStreamGate(private val emit: (String) -> Unit) {
    private val pending = StringBuilder()
    private var suppressed = false

    fun accept(chunk: String) {
        if (chunk.isEmpty() || suppressed) return
        pending.append(chunk)
        val text = pending.toString().trimStart().lowercase(Locale.ROOT)
        val opening = text.removePrefix("sir,").trimStart()
        val complete = refusalOpenings.firstOrNull { opening.startsWith(it) }
        if (complete != null) {
            val suffix = opening.removePrefix(complete)
            val settingsLike = Regex("(?i)^\\s+(settings|volume|output|device|file|track)\\b")
                .containsMatchIn(suffix)
            if (settingsLike) {
                emit(pending.toString())
                pending.clear()
            } else if (suffix.firstOrNull() in listOf('.', '!', '?') || suffix.length > 12) {
                suppressed = true
                pending.clear()
            }
            return
        }
        if (refusalOpenings.none { it.startsWith(opening) }) {
            emit(pending.toString())
            pending.clear()
        }
    }

    /** Starts the corrective generation as a fresh stream epoch. */
    fun beginReplacement() {
        pending.clear()
        suppressed = false
    }

    fun finish() {
        val opening = pending.toString().trimStart().lowercase(Locale.ROOT).removePrefix("sir,").trimStart()
        val refusalComplete = refusalOpenings.any { opening.startsWith(it) }
        if (!suppressed && pending.isNotEmpty() && !refusalComplete) emit(pending.toString())
        if (refusalComplete) suppressed = true
        pending.clear()
    }

    private companion object {
        val refusalOpenings = listOf(
            "i cannot respond to the audio", "i can't respond to the audio",
            "i can not respond to the audio", "i am unable to respond to the audio",
            "i'm unable to respond to the audio", "i cannot answer the audio",
            "i can't answer the audio", "i cannot process the audio",
            "i can't process the audio", "i cannot access the audio",
            "i can't access the audio", "i am unable to hear the audio",
            "i'm unable to hear the audio", "unable to hear the audio"
        )
    }
}
