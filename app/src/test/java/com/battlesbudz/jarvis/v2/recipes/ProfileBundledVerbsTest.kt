package com.battlesbudz.jarvis.v2.recipes

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileBundledVerbsTest {
    @Test fun profileStoreSetsReplacesAndRemovesWithReadback() {
        val root = Files.createTempDirectory("profile-store").toFile()
        try {
            assertTrue(ProfileStore.edit(root, "preferred_name", "Ada").ok)
            assertEquals("Ada", ProfileStore.parse(root.resolve("profile.txt").readText())["preferred_name"])
            assertTrue(ProfileStore.edit(root, "preferred_name", "Augusta").ok)
            assertEquals("Augusta", ProfileStore.parse(root.resolve("profile.txt").readText())["preferred_name"])
            val removed = ProfileStore.edit(root, "preferred_name", "")
            assertTrue(removed.ok)
            assertFalse(ProfileStore.parse(root.resolve("profile.txt").readText()).containsKey("preferred_name"))
            assertTrue(removed.message.contains("preferred_name"))
            assertFalse(removed.message.contains("Augusta"))
        } finally { root.deleteRecursively() }
    }

    @Test fun profileStoreRejectsInvalidValuesAndPreservesUnknownLines() {
        val root = Files.createTempDirectory("profile-store").toFile()
        try {
            assertFalse(ProfileStore.edit(root, "unknown", "x").ok)
            assertFalse(ProfileStore.edit(root, "notes", "line\nbreak").ok)
            assertFalse(ProfileStore.edit(root, "notes", "x".repeat(501)).ok)
            root.resolve("profile.txt").writeText("legacy_key=keep me\nmalformed line\npreferred_name=Old\n")
            assertTrue(ProfileStore.edit(root, "preferred_name", "New").ok)
            val actual = root.resolve("profile.txt").readText()
            assertTrue(actual.contains("legacy_key=keep me"))
            assertTrue(actual.contains("malformed line"))
            assertTrue(actual.contains("preferred_name=New"))
            assertFalse(actual.contains("preferred_name=Old"))
        } finally { root.deleteRecursively() }
    }

    @Test fun bundledScriptsRunOnlyRegisteredScriptsWithInputAndGuards() {
        assertTrue(BundledScripts.NAMES.containsAll(listOf("echo_input", "sum_to", "count_to")))
        val echoed = BundledScripts.run("echo_input", "hello")
        assertTrue(echoed.ok)
        assertEquals("hello", echoed.message)
        assertEquals("55", BundledScripts.run("sum_to", "10").message)
        assertTrue(BundledScripts.run("sum_to", "1001").message.contains("up to 1000"))
        assertTrue(BundledScripts.run("sum_to", "-1").message.contains("non-negative"))
        assertTrue(BundledScripts.run("count_to", "101").message.contains("up to 100"))
        assertTrue(BundledScripts.run("count_to", "-1").message.contains("non-negative"))
        val unknown = BundledScripts.run("arbitrary", "")
        assertFalse(unknown.ok)
        assertTrue(BundledScripts.NAMES.all { it in unknown.message })
        assertTrue(BundledScripts.validate("echo_input", "x".repeat(1001)).isNotEmpty())
    }
}
