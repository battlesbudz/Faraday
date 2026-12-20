package com.battlesbudz.jarvis.v2.recipes

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class WebScriptsTest {
    private fun root() = Files.createTempDirectory("web-scripts-test-").toFile()

    @Test fun validatorsArePlaceholderAwareAndRejectUnsafeNamesAndTargets() {
        for (bad in listOf("", "../x", "a/b", "Upper", "a".repeat(65))) {
            assertTrue(bad, WebScripts.validateScript(mapOf("action" to "save", "name" to bad, "script" to "x")).isNotEmpty())
            assertTrue(bad, WebScripts.validateSiteCommand(mapOf("action" to "remove", "host" to "example.com", "name" to bad)).isNotEmpty())
        }
        assertTrue(WebScripts.validateScript(mapOf("action" to "run", "name" to "ok", "url" to "file:///bad")).isNotEmpty())
        assertTrue(WebScripts.validateSiteCommand(mapOf("action" to "add", "host" to "example.com", "name" to "go", "kind" to "url", "target" to "https://other.com/")).isNotEmpty())
        assertTrue(WebScripts.validateSiteCommand(mapOf("action" to "add", "host" to "example.com", "name" to "go", "kind" to "other", "target" to "x")).isNotEmpty())
        assertTrue(WebScripts.validateSiteCommand(mapOf("action" to "add", "host" to "example.com", "name" to "go", "kind" to "script", "target" to "../x")).isNotEmpty())
        assertTrue(WebScripts.validateScript(mapOf("action" to "{action}")).isEmpty())
        assertTrue(WebScripts.validateSiteCommand(mapOf("action" to "{action}")).isEmpty())
        assertTrue(WebScripts.validateScript(mapOf("action" to "save", "name" to "{name}", "script" to "{body}")).isEmpty())
        assertTrue(WebScripts.validateSiteCommand(mapOf("action" to "add", "host" to "{host}", "name" to "{name}", "kind" to "{kind}", "target" to "{target}")).isEmpty())
        assertTrue(WebScripts.validateScript(mapOf("action" to "list")).isEmpty())
        assertTrue(WebScripts.validateSiteCommand(mapOf("action" to "list", "host" to "bad host")).isNotEmpty())
    }

    @Test fun scriptsRoundTripOverwriteListRedactsBodiesDeleteAndRejectTampering() {
        val root = root(); val body = "secret-script-body"
        assertTrue(WebScripts.saveScript(root, "alpha", body).ok)
        assertEquals(body, WebScripts.loadScript(root, "alpha"))
        assertTrue(WebScripts.listScripts(root).message.contains("alpha (18 chars)"))
        assertFalse(WebScripts.listScripts(root).message.contains(body))
        assertTrue(WebScripts.saveScript(root, "alpha", "new").ok)
        assertEquals("new", WebScripts.loadScript(root, "alpha"))
        assertTrue(WebScripts.deleteScript(root, "alpha").ok)
        assertNull(WebScripts.loadScript(root, "alpha"))
        assertFalse(WebScripts.deleteScript(root, "alpha").ok)
        val tampered = java.io.File(root, "web-scripts/oversize.js")
        tampered.parentFile.mkdirs(); tampered.writeText("x".repeat(WebVerbs.MAX_SCRIPT + 1))
        assertNull(WebScripts.loadScript(root, "oversize"))
        assertFalse(WebScripts.listScripts(root).message.contains("x".repeat(40)))
    }

    @Test fun scriptStoreEnforcesTheHundredScriptCap() {
        val root = root()
        repeat(100) { index -> assertTrue(WebScripts.saveScript(root, "script_$index", "x").ok) }
        assertFalse(WebScripts.saveScript(root, "script_100", "x").ok)
        assertTrue(WebScripts.saveScript(root, "script_0", "replacement").ok)
    }

    @Test fun siteCommandRegistryReplacesFiltersPreservesMalformedAndRemoves() {
        val root = root(); val file = java.io.File(root, "site-commands.txt")
        file.writeText("malformed line\nother.com\told\tscript\tvalid_name\n")
        assertTrue(WebScripts.addSiteCommand(root, "example.com", "home", "url", "https://example.com/").ok)
        assertEquals(WebScripts.SiteCommand("example.com", "home", "url", "https://example.com/"), WebScripts.lookupSiteCommand(root, "example.com", "home"))
        assertTrue(WebScripts.addSiteCommand(root, "example.com", "home", "script", "saved_page").ok)
        assertEquals("saved_page", WebScripts.lookupSiteCommand(root, "example.com", "home")?.target)
        val all = WebScripts.listSiteCommands(root, null).message
        assertTrue(all.contains("example.com home script saved_page")); assertTrue(all.contains("other.com old script valid_name"))
        assertFalse(WebScripts.listSiteCommands(root, "example.com").message.contains("other.com"))
        assertTrue(file.readText().contains("malformed line"))
        assertTrue(WebScripts.removeSiteCommand(root, "example.com", "home").ok)
        assertNull(WebScripts.lookupSiteCommand(root, "example.com", "home"))
        assertFalse(WebScripts.removeSiteCommand(root, "example.com", "home").ok)
        assertTrue(WebScripts.addSiteCommand(root, "EXAMPLE.COM", "upper_host", "url", "https://example.com/").ok)
        assertEquals("example.com", WebScripts.lookupSiteCommand(root, "example.com", "upper_host")?.host)
    }
}
