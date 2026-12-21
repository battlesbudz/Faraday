package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyPlaylistLinkTest {
    private val id = "0123456789ABCDEFGHIJKL"

    @Test fun parsesPlaylistUriAndSharedLinks() {
        assertEquals(id, SpotifyPlaylistLink.parsePlaylistId("spotify:playlist:$id"))
        assertEquals(id, SpotifyPlaylistLink.parsePlaylistId("https://open.spotify.com/playlist/$id"))
        assertEquals(id, SpotifyPlaylistLink.parsePlaylistId("https://open.spotify.com/playlist/$id?si=abc"))
        assertEquals(id, SpotifyPlaylistLink.parsePlaylistId("https://open.spotify.com/intl-en/playlist/$id"))
        assertEquals(id, SpotifyPlaylistLink.parsePlaylistId("https://open.spotify.com/embed/playlist/$id"))
        assertNull(SpotifyPlaylistLink.parsePlaylistId("https://example.com/playlist/$id"))
        assertNull(SpotifyPlaylistLink.parsePlaylistId("spotify:album:$id"))
        assertNull(SpotifyPlaylistLink.parsePlaylistId("spotify:playlist:short"))
        assertNull(SpotifyPlaylistLink.parsePlaylistId("https://open.spotify.com/playlist/$id-extra"))
    }

    @Test fun extractsPlaylistIdsInOrderAndDeduplicates() {
        val fixture = """
            <a href="https://open.spotify.com/playlist/$id?si=abc">one</a>
            <a href="https://open.spotify.com/album/AAAAAAAAAAAAAAAAAAAAAA">album</a>
            spotify:playlist:BBBBBBBBBBBBBBBBBBBBBB
            https://open.spotify.com/intl-fr/playlist/$id
        """.trimIndent()
        assertEquals(listOf(id, "BBBBBBBBBBBBBBBBBBBBBB"), SpotifyPlaylistLink.extractPlaylistIds(fixture))
        assertEquals("spotify:playlist:$id", SpotifyPlaylistLink.playlistUri(id))
        assertEquals("https://open.spotify.com/search/lofi%20beats/playlists", SpotifyPlaylistLink.searchPlaylistsUrl("lofi beats"))
    }
}
