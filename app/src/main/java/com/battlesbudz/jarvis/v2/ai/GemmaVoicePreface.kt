package com.battlesbudz.jarvis.v2.ai

import com.battlesbudz.jarvis.v2.voice.VoiceResponsePolicy

/** Immutable app policy only. Never put transcripts, history, memory or tool results here. */
internal object GemmaVoicePreface {
    const val POLICY = "gemma4_fixed_voice_system_v1_experimental"
    val instructions: String get() = VoiceResponsePolicy.instructions
    fun systemInstruction(directAudio: Boolean): String = instructions + if (directAudio)
        "\n\n" + com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST else ""
    fun systemInstruction(directAudio: Boolean): String = instructions + if (directAudio)
        "\n\n" + com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST else ""
    fun userText(prompt: String): String? {
        val prefix = instructions + "\n\n"
        if (!prompt.startsWith(prefix)) return null
        return prompt.substring(prefix.length).takeIf { it.isNotBlank() }
    }

    /** A direct audio instruction is configured system-side and never remains in user text. */
    fun directAudioUserText(prompt: String): String {
        val body = userText(prompt) ?: prompt
        return body.replace(com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST, "").trim()
    }
}
