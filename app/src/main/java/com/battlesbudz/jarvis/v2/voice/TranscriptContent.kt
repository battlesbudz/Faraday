package com.battlesbudz.jarvis.v2.voice

/** Remove standalone acoustic captions while preserving bracketed words spoken by the user. */
internal object TranscriptContent {
    private val captions = Regex("""\([^()]*\)|\[[^\[\]]*\]|[♪♫]+""")
    private val soundWords = setOf(
        "cry", "crying", "sobbing", "laugh", "laughing", "laughter", "chuckling", "sigh", "sighing", "sighs", "breathing",
        "applause", "clapping", "music", "singing", "noise", "static", "buzzer", "buzz", "buzzing", "beep", "beeping",
        "ringing", "silence", "inaudible", "unintelligible", "speech", "speaking", "voice", "voices", "cough", "coughing", "coughs",
        "sneeze", "sneezing", "sneezes", "yelling", "screaming", "wind", "traffic", "engine", "sound", "click", "clicking",
        "knock", "knocking", "slam", "slamming", "bang", "banging", "alarm", "door", "footsteps", "water", "rain",
        "dog", "barking", "cat", "meowing", "car", "blank", "audio", "dramatic", "tense", "eerie", "instrumental", "muffled", "background", "distant", "loud", "soft", "heavy", "faint", "ambient", "no"
    )
    private val gerund = Regex(""".*ing(?:\s+(?:noise|sound))?$""")

    fun speech(text: String): String = captions.replace(text) { match ->
        val raw = match.value
        if (raw.all { it == '♪' || it == '♫' } || isSoundLabel(raw.trim('(', ')', '[', ']').lowercase().replace('_', ' ').trim())) " " else raw
    }.replace(Regex("\\s+"), " ").trim()

    fun isSoundOnly(text: String): Boolean = text.isNotBlank() && speech(text).none { it.isLetterOrDigit() } && captions.containsMatchIn(text)

    private fun isSoundLabel(label: String): Boolean {
        if (label.isBlank()) return false
        val words = label.split(Regex("[^a-z0-9']+")).filter(String::isNotBlank)
        if (words.isEmpty()) return false
        if (words.all { it in soundWords || it.matches(gerund) }) return true
        // ASR often adds a short descriptor before a sound noun (for example,
        // "dramatic music" or "car noise"). Keep this rule scoped to labels
        // ending in a recognized sound noun so ordinary bracketed speech survives.
        val soundNouns = setOf("music", "noise", "sound", "audio")
        if (words.last() in soundNouns && words.size <= 3) return true
        // Caption forms such as "muffled speaking" or "buzzer buzzing" combine
        // a sound descriptor/noun with a sound action.
        val hasSoundAction = words.any { it in soundWords && (it.endsWith("ing") || it in setOf("noise", "sound", "speech", "music")) }
        val hasOnlyCaptionTerms = words.all { it in soundWords || it.matches(gerund) }
        return hasSoundAction && hasOnlyCaptionTerms
    }
}
