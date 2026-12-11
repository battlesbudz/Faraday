package com.battlesbudz.jarvis.v2.conversation

/** Conservative equivalence check before a provisional voice result can affect a final turn. */
internal object EarlyPrepMatch {
    private val trailingPunctuation = Regex("[.!?,]+$")
    private val fillers = setOf(
        "please", "thanks", "thank", "you", "um", "uh", "ok", "okay", "so", "now",
        "then", "just", "really", "actually", "today", "for", "me", "to", "the", "a",
        "an", "and", "or", "of", "it", "that", "this"
    )

    fun normalize(text: String): String = text.lowercase()
        .replace(Regex("\\s+"), " ")
        .trim()
        .replace(trailingPunctuation, "")

    fun matches(partial: String, final: String): Boolean {
        val normalizedPartial = normalize(partial)
        val normalizedFinal = normalize(final)
        if (normalizedPartial == normalizedFinal) return true
        if (normalizedPartial.isEmpty() || !normalizedFinal.startsWith("$normalizedPartial ")) return false
        val tail = normalizedFinal.removePrefix("$normalizedPartial ").split(' ')
        return tail.size in 1..4 && tail.all { it in fillers }
    }
}
