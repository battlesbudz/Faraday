package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeResultSelectorTest {
    @Test
    fun firstVideoSkipsNonVideoResultsAndActionMenu() {
        val rows = listOf(
            node("Sponsored · Example result", clickable = true),
            node("Example Channel · 120K subscribers"),
            node("Playlist · 12 videos"),
            node("Shorts"),
            node("Action menu"),
            node("A useful video · 1.2M views · 2 years ago", clickable = true),
        )

        val selected = YoutubeResultSelector.firstVideo(rows)

        assertEquals("A useful video", selected?.title)
        assertEquals(rows.last(), selected?.node)
    }

    @Test
    fun playlistOnlyResultsHaveNoFirstVideo() {
        val rows = listOf(node("Playlist · 12 videos"), node("View full playlist"))

        assertNull(YoutubeResultSelector.firstVideo(rows))
    }

    @Test
    fun actionMenuIsNeverSelectedEvenWithVideoLikeText() {
        val actionMenu = node("Action menu · 1,200 views · 2 days ago", clickable = true)

        assertNull(YoutubeResultSelector.firstVideo(listOf(actionMenu)))
    }

    @Test
    fun durationBadgeClassifiesClickableVideo() {
        val video = node("A useful video 12:34", clickable = true)

        val result = YoutubeResultSelector.classify(listOf(video)).single()

        assertEquals(YoutubeResultKind.VIDEO, result.kind)
        assertEquals("A useful video", result.title)
    }

    @Test
    fun verifiesPlayingOnlyWithMatchingTitleAndPlayer() {
        val nodes = listOf(node("A useful video"), node("Pause video"))

        assertEquals(YoutubeWatchVerdict.PLAYING, YoutubeResultSelector.verifyWatch(nodes, "A useful video"))
        assertEquals(YoutubeWatchVerdict.NOT_VERIFIED, YoutubeResultSelector.verifyWatch(nodes, "Another video"))
        assertEquals(YoutubeWatchVerdict.NOT_VERIFIED, YoutubeResultSelector.verifyWatch(listOf(node("A useful video")), "A useful video"))
    }

    @Test
    fun adPlaybackIsReportedHonestly() {
        val nodes = listOf(node("A useful video"), node("Sponsored"), node("Pause video"))

        assertEquals(YoutubeWatchVerdict.AD_PLAYING, YoutubeResultSelector.verifyWatch(nodes, "A useful video"))
    }

    @Test
    fun emptyInputProducesNoResults() {
        assertTrue(YoutubeResultSelector.classify(emptyList()).isEmpty())
        assertNull(YoutubeResultSelector.firstVideo(emptyList()))
    }

    private fun node(text: String, clickable: Boolean = false): RecipeNode = RecipeNode(
        text = text,
        viewId = null,
        className = "android.view.View",
        flags = if (clickable) setOf("clickable") else emptySet(),
    )
}
