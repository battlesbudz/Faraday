package com.battlesbudz.jarvis.v2.conversation

import android.content.Context
import com.battlesbudz.jarvis.v2.runtime.ConversationEngineSelection

/** Selects the inference runtime independently from the model selected within it. */
enum class ConversationEngine(val id: String, val label: String) {
    LITERT("litert", "LiteRT-LM (Gemma)"),
    LLAMA_BRO("llama_bro", "Llama Bro");

    companion object {
        fun fromId(id: String?): ConversationEngine = entries.firstOrNull { it.id == id } ?: LITERT

        fun selected(context: Context): ConversationEngine = fromId(ConversationEngineSelection.selectedId(context))

        fun select(context: Context, engine: ConversationEngine) {
            ConversationEngineSelection.select(context, engine.id)
        }
    }
}
