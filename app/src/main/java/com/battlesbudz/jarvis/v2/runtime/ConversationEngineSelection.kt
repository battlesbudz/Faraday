package com.battlesbudz.jarvis.v2.runtime

import android.content.Context

/** Shared persisted engine selection for runtime composition and model setup. */
object ConversationEngineSelection {
    private const val PREFERENCES = "conversation_engine"
    private const val ENGINE_KEY = "engine"
    const val LITERT_ID = "litert"
    const val LLAMA_BRO_ID = "llama_bro"

    fun selectedId(context: Context): String = context.getSharedPreferences(
        PREFERENCES, Context.MODE_PRIVATE
    ).getString(ENGINE_KEY, LITERT_ID) ?: LITERT_ID

    fun select(context: Context, engineId: String) {
        require(engineId == LITERT_ID || engineId == LLAMA_BRO_ID)
        check(context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
            .putString(ENGINE_KEY, engineId).commit()) {
            "Could not save the selected conversation engine."
        }
    }

    fun isLlamaBroSelected(context: Context): Boolean = selectedId(context) == LLAMA_BRO_ID
}
