package com.battlesbudz.jarvis.v2.conversation

import android.content.Context

/** Selects the inference runtime independently from the model selected within it. */
enum class ConversationEngine(val id: String, val label: String) {
    LITERT("litert", "LiteRT-LM (Gemma)"),
    LLAMA_BRO("llama_bro", "Llama Bro");

    companion object {
        private const val PREFS = "conversation_engine"
        private const val KEY_ENGINE = "engine"

        fun fromId(id: String?): ConversationEngine = entries.firstOrNull { it.id == id } ?: LITERT

        fun selected(context: Context): ConversationEngine = fromId(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ENGINE, LITERT.id))

        fun select(context: Context, engine: ConversationEngine) {
            check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_ENGINE, engine.id).commit()) { "Could not save the selected conversation engine." }
        }
    }
}
