package com.battlesbudz.jarvis.v2.recipes

/** The result types the deterministic YouTube tree selector can recognize. */
enum class YoutubeResultKind { VIDEO, CHANNEL, PLAYLIST, SHORTS, AD, OTHER }

data class YoutubeClassifiedResult(
    val kind: YoutubeResultKind,
    val node: RecipeNode,
    val title: String?,
    val evidence: String,
)

enum class YoutubeWatchVerdict { PLAYING, AD_PLAYING, NOT_VERIFIED }

/** Pure, document-order classification of the labels exposed by YouTube's UI tree. */
object YoutubeResultSelector {
    private val durationPattern = Regex("(?<!\\d)(?:\\d{1,2}:)?\\d{1,2}:\\d{2}(?!\\d)")
    private val videosCount = Regex("(?i)\\b\\d[\\d,.]*\\s+videos?\\b")

    fun classify(nodes: List<RecipeNode>): List<YoutubeClassifiedResult> =
        nodes.mapNotNull(::classifyNode)

    fun firstVideo(nodes: List<RecipeNode>): YoutubeClassifiedResult? =
        classify(nodes).firstOrNull { it.kind == YoutubeResultKind.VIDEO }

    fun verifyWatch(nodes: List<RecipeNode>, expectedTitle: String): YoutubeWatchVerdict {
        val labels = nodes.map { it.text.orEmpty() }
        if (labels.any { isAdLabel(it) || it.contains("skip ad", ignoreCase = true) })
            return YoutubeWatchVerdict.AD_PLAYING

        val title = expectedTitle.trim()
        val titlePresent = title.isNotEmpty() && labels.any { it.contains(title, ignoreCase = true) }
        val playerPresent = nodes.any { node ->
            node.text.orEmpty().contains("Pause video", ignoreCase = true) ||
                node.className.contains("SeekBar", ignoreCase = true)
        }
        return if (titlePresent && playerPresent) YoutubeWatchVerdict.PLAYING
        else YoutubeWatchVerdict.NOT_VERIFIED
    }

    private fun classifyNode(node: RecipeNode): YoutubeClassifiedResult? {
        val label = node.text.orEmpty().trim()
        if (label.isEmpty()) return null

        // Overflow controls are not result containers, even if their label is polluted.
        if (label.equals("Action menu", ignoreCase = true) ||
            label.startsWith("Action menu ", ignoreCase = true) ||
            label.startsWith("Action menu ·", ignoreCase = true)) return null

        val kindAndEvidence = when {
            isAdLabel(label) -> YoutubeResultKind.AD to "label contains Sponsored/ad marker"
            label.contains("Shorts", ignoreCase = true) -> YoutubeResultKind.SHORTS to "label contains Shorts header"
            label.contains("View full playlist", ignoreCase = true) ||
                label.contains("Playlist", ignoreCase = true) || videosCount.containsMatchIn(label) ->
                YoutubeResultKind.PLAYLIST to "label identifies a playlist or video count"
            label.contains("subscribers", ignoreCase = true) ||
                label.equals("Subscribe", ignoreCase = true) ||
                label.startsWith("Subscribe ", ignoreCase = true) ->
                YoutubeResultKind.CHANNEL to "label identifies subscribers or Subscribe"
            isVideoLabel(label) && "clickable" in node.flags ->
                YoutubeResultKind.VIDEO to "clickable label matches a video-row pattern"
            isVideoLabel(label) ->
                YoutubeResultKind.OTHER to "video-like label is not clickable"
            else -> YoutubeResultKind.OTHER to "no supported YouTube result pattern"
        }
        val title = if (kindAndEvidence.first == YoutubeResultKind.VIDEO) extractTitle(label) else null
        return YoutubeClassifiedResult(kindAndEvidence.first, node, title, kindAndEvidence.second)
    }

    private fun isVideoLabel(label: String): Boolean {
        val hasTitleText = label.any { it.isLetterOrDigit() }
        if (!hasTitleText) return false
        val viewsAndAge = label.contains("views", ignoreCase = true) &&
            Regex("\\bago\\b", RegexOption.IGNORE_CASE).containsMatchIn(label)
        val durationAndTitle = durationPattern.containsMatchIn(label) &&
            !label.matches(durationPattern) &&
            !label.startsWith("Action menu", ignoreCase = true)
        return viewsAndAge || durationAndTitle
    }

    private fun extractTitle(label: String): String {
        val viewsStart = Regex("(?i)\\s*[·•|,]?\\s*\\d[\\d,.]*\\s*[KMB]?\\s+views?\\b").find(label)?.range?.first
        if (viewsStart != null && label.contains("ago", ignoreCase = true))
            return label.substring(0, viewsStart).trim().trimEnd('·', '•', '|', ',', '-', ' ')
        val duration = durationPattern.find(label)
        return if (duration != null) label.removeRange(duration.range).trim().trimEnd('·', '•', '|', ',', '-', ' ')
        else label.trim()
    }

    private fun isAdLabel(label: String): Boolean =
        label.contains("Sponsored", ignoreCase = true) ||
            label.equals("Ad", ignoreCase = true) ||
            label.startsWith("Ad ·", ignoreCase = true) ||
            label.startsWith("Ad ", ignoreCase = true)
}
