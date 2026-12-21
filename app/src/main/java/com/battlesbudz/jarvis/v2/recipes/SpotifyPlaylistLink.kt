package com.battlesbudz.jarvis.v2.recipes

import java.net.URLEncoder

/** Pure parsing and formatting for Spotify playlist links. Spotify playlist IDs are 22 base62 characters. */
object SpotifyPlaylistLink {
    private const val ID = "[A-Za-z0-9]{22}"
    private val idPattern = Regex("^$ID$")
    private val linkPattern = Regex(
        "(?i)(?:(?:https?:)?//)?open\\.spotify\\.com/(?:[^\\s?#]*/)?playlist/($ID)(?:[?#][^\\s]*)?|spotify:playlist:($ID)(?![A-Za-z0-9])")

    fun parsePlaylistId(input: String): String? {
        val value = input.trim()
        val uri = Regex("(?i)^spotify:playlist:($ID)$").matchEntire(value)
        if (uri != null) return uri.groupValues[1]
        val web = Regex("(?i)^https://open\\.spotify\\.com/(?:intl-[^/]+/)?(?:embed/)?playlist/($ID)(?:[?#].*)?$")
            .matchEntire(value)
        return web?.groupValues?.get(1)
    }

    fun extractPlaylistIds(htmlOrText: String): List<String> {
        val found = linkedSetOf<String>()
        linkPattern.findAll(htmlOrText).forEach { match ->
            val id = match.groupValues[1].ifEmpty { match.groupValues[2] }
            if (idPattern.matches(id)) found += id
        }
        return found.toList()
    }

    fun playlistUri(id: String): String = requireValid(id).let { "spotify:playlist:$it" }

    fun searchPlaylistsUrl(query: String): String =
        "https://open.spotify.com/search/${URLEncoder.encode(query, "UTF-8").replace("+", "%20")}/playlists"

    private fun requireValid(id: String): String = id.takeIf(idPattern::matches)
        ?: throw IllegalArgumentException("Invalid Spotify playlist ID")
}
