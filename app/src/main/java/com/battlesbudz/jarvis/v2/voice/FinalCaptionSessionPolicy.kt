package com.battlesbudz.jarvis.v2.voice

/**
 * The optional post-answer caption uses an isolated conversation so its
 * transcription output cannot join later answer context. The caption is only
 * submitted when recognition did not already commit transcript words.
 */
internal object FinalCaptionSessionPolicy {
    enum class Session { ISOLATED }

    fun choose(residentConversationClean: Boolean): Session = Session.ISOLATED

    fun shouldRun(asrTranscript: String): Boolean = !VoiceTranscriptResolver.hasTranscript(asrTranscript)
}
