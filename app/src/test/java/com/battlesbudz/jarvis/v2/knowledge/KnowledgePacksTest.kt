package com.battlesbudz.jarvis.v2.knowledge

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgePacksTest {
    private val fullText = """---
id: spotify
kind: app
title: Spotify
description: Music streaming app.
package: com.spotify.music
site: open.spotify.com
aliases: music, songs
pace: careful
deep_links: search=spotify:search; home=https://open.spotify.com/
---
Distinctive verified fact about the app.
""".trimEnd()

    private val minimalText = """---
id: help-center
kind: website
title: Help Center
description: Product help pages.
---
Pages contain support information."""

    @Test
    fun parsesFullAndMinimalPacksAndRoundTrips() {
        val full = KnowledgePackParser.parse(fullText)
        assertEquals("spotify", full.id)
        assertEquals(KnowledgePackKind.APP, full.kind)
        assertEquals("com.spotify.music", full.packageName)
        assertEquals("open.spotify.com", full.site)
        assertEquals(listOf("music", "songs"), full.aliases)
        assertTrue(full.paceCareful)
        assertEquals(listOf(KnowledgePackDeepLink("search", "spotify:search"), KnowledgePackDeepLink("home", "https://open.spotify.com/")), full.deepLinks)
        assertEquals(full, KnowledgePackParser.parse(full.toText()))

        val minimal = KnowledgePackParser.parse(minimalText)
        assertFalse(minimal.paceCareful)
        assertTrue(minimal.aliases.isEmpty())
        assertTrue(minimal.deepLinks.isEmpty())
        assertEquals(minimal, KnowledgePackParser.parse(minimal.toText()))
    }

    @Test
    fun rejectsMalformedPacksWithUsefulMessages() {
        val cases = listOf(
            "id: nope\n---\nBody" to "opening fence",
            "---\nid: x\nkind: app\ntitle: X\ndescription: Y" to "closing fence",
            fullText.replace("title: Spotify", "mystery: yes\ntitle: Spotify") to "unknown header key 'mystery'",
            fullText.replace("title: Spotify", "title: Spotify\ntitle: Again") to "duplicate header key 'title'",
            "---\nkind: app\ntitle: X\ndescription: Y\n---\nBody" to "missing required key 'id'",
            fullText.replace("kind: app", "kind: game") to "invalid kind 'game'",
            fullText.replace("id: spotify", "id: Spotify") to "invalid id 'Spotify'",
            fullText.replace("id: spotify", "id: bad/id") to "invalid id 'bad/id'",
            fullText.replace("id: spotify", "id: -bad") to "invalid id '-bad'",
            fullText.replace("package: com.spotify.music\n", "package: bad-package\n") to "invalid package 'bad-package'",
            fullText.replace("site: open.spotify.com", "site: https://open.spotify.com") to "invalid site",
            fullText.replace("pace: careful", "pace: slowly") to "invalid pace 'slowly'",
            fullText.replace("search=spotify:search", "search=search") to "invalid deep link uri 'search'",
            fullText.replace("home=https://open.spotify.com/", "search=https://open.spotify.com/") to "duplicate deep link name 'search'",
            fullText.replace("Distinctive verified fact about the app.", "   ") to "body must not be empty",
            fullText.replace("Distinctive verified fact about the app.", "x".repeat(2501)) to "body must be at most 2500 characters",
        )
        cases.forEach { (text, message) -> assertRejected(text, message) }
    }

    @Test
    fun validatesDirectlyConstructedPacks() {
        val invalid = KnowledgePack("ok", KnowledgePackKind.APP, "Title", "Description", body = " ")
        try {
            KnowledgePackParser.validate(invalid)
            throw AssertionError("expected IllegalArgumentException")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("body must not be empty"))
        }
    }

    @Test
    fun storeReadsIndexesAndDeletesPacks() {
        val root = Files.createTempDirectory("knowledge-packs").toFile()
        val store = KnowledgePackStore(root)
        val spotify = KnowledgePackParser.parse(fullText)
        val help = KnowledgePackParser.parse(minimalText)
        assertEquals(spotify, KnowledgePackParser.parse(store.save(spotify).readText()))
        store.save(help)

        val index = store.index()
        assertEquals(listOf("spotify", "help-center"), index.packs.map { it.id })
        assertTrue(index.errors.isEmpty())
        assertFalse(index.toString().contains("Distinctive verified fact"))
        assertEquals(spotify.summary(), store.findByPackage("com.spotify.music"))
        assertNull(store.findByPackage("com.missing.app"))

        root.resolve("broken.pack").writeText("not a pack")
        val partial = store.index()
        assertEquals(2, partial.packs.size)
        assertEquals("broken.pack", partial.errors.single().fileName)

        root.resolve("other.pack").writeText(minimalText)
        val mismatched = store.index().errors.single { it.fileName == "other.pack" }
        assertTrue(mismatched.error.contains("does not match file name"))

        assertNull(store.read("absent"))
        assertTrue(store.delete("spotify"))
        assertFalse(store.delete("spotify"))
        assertIllegalId { store.read("../x") }
        assertIllegalId { store.delete("a/b") }
    }

    @Test
    fun missingRootIsEmptyAndSaveOverwrites() {
        val root = Files.createTempDirectory("knowledge-packs-parent").resolve("missing").toFile()
        val store = KnowledgePackStore(root)
        assertTrue(store.index().packs.isEmpty())
        val original = KnowledgePack("same", KnowledgePackKind.SKILL, "Old", "Old description", body = "Old fact")
        val updated = original.copy(title = "New", body = "New fact")
        store.save(original)
        store.save(updated)
        assertEquals(updated, store.read("same"))
    }

    @Test
    fun disclosureKeepsCatalogShortAndCanReturnFullPack() {
        val root = Files.createTempDirectory("knowledge-disclosure").toFile()
        val store = KnowledgePackStore(root)
        val pack = KnowledgePackParser.parse(fullText)
        store.save(pack)
        val catalog = KnowledgePackDisclosure.catalogText(listOf(pack.summary()))
        assertTrue(catalog.contains("spotify"))
        assertTrue(catalog.contains("Spotify"))
        assertTrue(catalog.contains("Music streaming app."))
        assertFalse(catalog.contains("Distinctive verified fact"))
        assertEquals("", KnowledgePackDisclosure.catalogText(emptyList()))
        val truncated = KnowledgePackDisclosure.catalogText(listOf(pack.summary(), pack.copy(id = "spotify-two").summary()), maxEntries = 1)
        assertTrue(truncated.contains("1 more knowledge packs exist."))

        val read = KnowledgePackDisclosure.readText(store, "spotify")
        assertTrue(read.ok)
        assertTrue(read.text.contains("Distinctive verified fact about the app."))
        assertTrue(read.text.contains("search -> spotify:search"))
        val unknown = KnowledgePackDisclosure.readText(store, "unknown")
        assertFalse(unknown.ok)
        assertTrue(unknown.error.contains("unknown"))
        val invalid = KnowledgePackDisclosure.readText(store, "../bad")
        assertFalse(invalid.ok)
        assertTrue(invalid.error.contains("../bad"))
    }

    private fun assertRejected(text: String, expectedMessage: String) {
        try {
            KnowledgePackParser.parse(text)
            throw AssertionError("expected rejection containing: $expectedMessage")
        } catch (error: IllegalArgumentException) {
            assertTrue("${error.message} should contain $expectedMessage", error.message.orEmpty().contains(expectedMessage))
        }
    }

    private fun assertIllegalId(block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected invalid id rejection")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("invalid id"))
        }
    }
}
