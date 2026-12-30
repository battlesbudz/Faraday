package com.battlesbudz.jarvis.v2.voice

import android.content.Context

enum class VoiceLanguage(val id: String, val label: String) {
    ENGLISH("en", "English"), FRENCH("fr", "French");

    companion object {
        fun selected(context: Context): VoiceLanguage = entries.firstOrNull {
            it.id == context.getSharedPreferences("voice_input", Context.MODE_PRIVATE).getString("language", ENGLISH.id)
        } ?: ENGLISH
        fun select(context: Context, language: VoiceLanguage) {
            context.getSharedPreferences("voice_input", Context.MODE_PRIVATE).edit().putString("language", language.id).apply()
        }
    }
}

internal suspend fun prepareThenSelectVoiceLanguage(language: VoiceLanguage, prepare: suspend () -> Unit, persist: () -> Unit) {
    if (language == VoiceLanguage.FRENCH) prepare()
    persist()
}
