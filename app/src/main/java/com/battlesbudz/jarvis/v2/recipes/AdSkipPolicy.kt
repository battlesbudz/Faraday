package com.battlesbudz.jarvis.v2.recipes

/** Strict allowlist for YouTube's ad skip controls. */
object AdSkipPolicy {
    const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    private val labels = setOf("skip", "skip ad", "skip ads")

    fun target(foregroundPackage: String?, nodes: List<RecipeNode>): String? {
        if (foregroundPackage != YOUTUBE_PACKAGE) return null
        return nodes.asSequence().mapNotNull { it.text }
            .firstOrNull { it.lowercase() in labels }
    }
}
