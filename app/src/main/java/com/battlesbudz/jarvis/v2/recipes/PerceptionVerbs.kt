package com.battlesbudz.jarvis.v2.recipes

/** Read-only helpers for turning one accessibility observation into evidence. */
object PerceptionVerbs {
    fun sanitize(text: String): String = text.map { if (it.isISOControl()) ' ' else it }.joinToString("").take(120)

    fun displayText(node: RecipeNode): String =
        if ("password" in node.flags) "[password]" else sanitize(node.text.orEmpty())

    data class FindResult(val matches: List<RecipeNode>)

    fun findText(obs: RecipeObservation, query: String, exact: Boolean): FindResult {
        if (query.isBlank()) return FindResult(emptyList())
        return FindResult(obs.nodes.filter { node ->
            "password" !in node.flags && node.text?.let {
                if (exact) it == query else it.contains(query, ignoreCase = true)
            } == true
        })
    }

    fun listElements(obs: RecipeObservation, flagFilter: String?, contains: String?, limit: Int): List<RecipeNode> =
        obs.nodes.filter { node ->
            (flagFilter == null || flagFilter in node.flags) &&
                (contains == null || ("password" !in node.flags && node.text.orEmpty().contains(contains, true)))
        }.take(limit.coerceAtLeast(0))

    fun extractTexts(obs: RecipeObservation, contains: String?, viewIdContains: String?): List<String> =
        obs.nodes.asSequence().filter { node ->
            "password" !in node.flags && !node.text.isNullOrBlank() &&
                (contains == null || node.text.orEmpty().contains(contains, true)) &&
                (viewIdContains == null || node.viewId.orEmpty().contains(viewIdContains, true))
        }.take(100).map(::displayText).toList()

    data class DialogState(val present: Boolean, val title: String?, val buttons: List<String>, val reason: String)

    private val dialogButtons = setOf(
        "OK", "Cancel", "Allow", "Deny", "Yes", "No", "Dismiss", "Close", "Got it",
        "Not now", "Skip", "Continue", "Delete", "Remove", "Save", "Discard",
    )

    fun dialogState(obs: RecipeObservation): DialogState {
        val marker = obs.nodes.firstOrNull { node ->
            node.className.contains("Dialog", true) || node.className.contains("BottomSheet", true) ||
                node.viewId.orEmpty().contains("dialog", true) || node.viewId.orEmpty().contains("alert", true)
        }
        val buttonNodes = obs.nodes.filter { "clickable" in it.flags && "password" !in it.flags && it.text in dialogButtons }
        val buttons = buttonNodes
            .map { displayText(it) }.distinct()
        val buttonPair = buttonNodes.size >= 2
        val present = marker != null || buttonPair
        val reason = when {
            marker != null && marker.className.contains("Dialog", true) -> "dialog class marker"
            marker != null && marker.className.contains("BottomSheet", true) -> "bottom sheet class marker"
            marker != null -> "dialog or alert view id marker"
            buttonPair -> "known dialog buttons"
            else -> "no dialog markers"
        }
        return DialogState(present, safeTitle(obs), buttons, reason)
    }

    data class ScreenDiagnosis(
        val foregroundPackage: String, val nodeCount: Int, val clickable: Int, val editable: Int,
        val passwordFields: Int, val focusedText: String?, val title: String?, val fingerprint: String,
        val emptyTree: Boolean,
    )

    fun diagnose(obs: RecipeObservation): ScreenDiagnosis = ScreenDiagnosis(
        obs.foregroundPackage, obs.nodes.size,
        obs.nodes.count { "clickable" in it.flags }, obs.nodes.count { "editable" in it.flags },
        obs.nodes.count { "password" in it.flags },
        obs.nodes.firstOrNull { "focused" in it.flags }?.let(::displayText), safeTitle(obs),
        obs.fingerprint, obs.nodes.isEmpty(),
    )

    fun describeNode(node: RecipeNode): String {
        val cls = node.className.substringAfterLast('.')
        val bounds = node.bounds?.let { "${it.left},${it.top},${it.right},${it.bottom}" } ?: "-"
        return "text=${displayText(node)} id=${node.viewId ?: "-"} class=${cls.ifBlank { "-" }} flags=${node.flags.sorted().joinToString(",").ifBlank { "-" }} bounds=$bounds"
    }

    private fun safeTitle(obs: RecipeObservation): String? {
        val node = obs.nodes.firstOrNull { it.viewId.orEmpty().contains("title", true) }
            ?: obs.nodes.firstOrNull { it.className.contains("Toolbar", true) }
        return node?.let(::displayText)?.takeIf { it.isNotBlank() }
    }
}
