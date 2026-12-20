package com.battlesbudz.jarvis.v2.recipes

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class WebVerbsTest {
    private fun temp(): File = Files.createTempDirectory("web-verbs").toFile()

    @Test fun captureUrlValidationAndHostNormalization() {
        assertTrue(WebVerbs.validateCapture(mapOf("url" to "https://example.com/a")).isEmpty())
        val maxUrl = "https://example.com/" + "a".repeat(2048 - "https://example.com/".length)
        assertTrue(WebVerbs.validateCapture(mapOf("url" to maxUrl)).isEmpty())
        assertTrue(WebVerbs.validateCapture(mapOf("url" to "$maxUrl/a")).isNotEmpty())
        assertTrue(WebVerbs.validateCapture(mapOf("url" to "{page_url}")).isEmpty())
        assertTrue(WebVerbs.validateCapture(mapOf("url" to "file:///x")).isNotEmpty())
        assertEquals("example.com", WebVerbs.hostOf("https://EXAMPLE.COM/a"))
        assertNull(WebVerbs.hostOf("not a url"))
    }

    @Test fun evaluateAndSiteModeValidation() {
        assertTrue(WebVerbs.validateEvaluate(mapOf("url" to "https://example.com", "script" to "1+1")).isEmpty())
        assertTrue(WebVerbs.validateEvaluate(mapOf("url" to "https://example.com", "script" to "x".repeat(4000))).isEmpty())
        assertTrue(WebVerbs.validateEvaluate(mapOf("url" to "{url}", "script" to "{js}")).isEmpty())
        assertTrue(WebVerbs.validateEvaluate(mapOf("url" to "https://example.com", "script" to " ")).isNotEmpty())
        assertTrue(WebVerbs.validateEvaluate(mapOf("url" to "https://example.com", "script" to "x".repeat(4001))).isNotEmpty())
        assertTrue(WebVerbs.validateSiteMode(mapOf("host" to "EXAMPLE.COM", "action" to "get")).isEmpty())
        assertTrue(WebVerbs.validateSiteMode(mapOf("host" to "example.com", "action" to "set", "mode" to "chrome")).isEmpty())
        assertTrue(WebVerbs.validateSiteMode(mapOf("host" to "{host}", "action" to "{action}")).isEmpty())
        assertTrue(WebVerbs.validateSiteMode(mapOf("host" to "https://example.com", "action" to "get")).isNotEmpty())
        assertTrue(WebVerbs.validateSiteMode(mapOf("host" to "example.com", "action" to "set")).isNotEmpty())
        assertTrue(WebVerbs.validateSiteMode(mapOf("host" to "example.com", "action" to "set", "mode" to "other")).isNotEmpty())
    }

    @Test fun siteModeStoreDefaultsPreservesUnknownLinesAndVerifies() {
        val root = temp()
        try {
            assertEquals("hidden", WebVerbs.siteMode(root, "example.com"))
            assertEquals("Site mode for example.com: hidden. (default)", WebVerbs.getSiteMode(root, "example.com").message)
            File(root, "site-modes.txt").writeText("# keep me\nbadline\nother.example=weird\nexample.com=chrome\n")
            assertEquals("chrome", WebVerbs.siteMode(root, "example.com"))
            assertEquals("hidden", WebVerbs.siteMode(root, "other.example"))
            assertEquals("Site mode for example.com: chrome.", WebVerbs.getSiteMode(root, "example.com").message)
            val set = WebVerbs.setSiteMode(root, "EXAMPLE.COM", "blocked")
            assertTrue(set.ok)
            assertEquals("Site mode for example.com set to blocked (read back).", set.message)
            assertEquals("blocked", WebVerbs.siteMode(root, "example.com"))
            val content = File(root, "site-modes.txt").readText()
            assertTrue(content.contains("# keep me")); assertTrue(content.contains("badline")); assertTrue(content.contains("other.example=weird"))
            assertFalse(content.contains("example.com=chrome"))
            val before = content
            assertFalse(WebVerbs.setSiteMode(root, "bad host", "hidden").ok)
            assertFalse(WebVerbs.setSiteMode(root, "example.com", "unknown").ok)
            assertEquals(before, File(root, "site-modes.txt").readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun modeRefusalAndResultShapingAreCapped() {
        val root = temp()
        try {
            assertNull(WebVerbs.modeRefusal(root, "https://example.com"))
            WebVerbs.setSiteMode(root, "example.com", "blocked")
            assertEquals("Site mode for example.com is blocked; the hidden browser did not open it.", WebVerbs.modeRefusal(root, "https://example.com"))
            WebVerbs.setSiteMode(root, "example.com", "chrome")
            assertTrue(WebVerbs.modeRefusal(root, "https://example.com")!!.contains("use a Chrome recipe (open_url) instead"))
            assertTrue(WebVerbs.modeRefusal(root, "file:///x")!!.contains("URL is invalid"))

            val capture = WebVerbs.captureMessage(WebVerbs.PageResult(true, "T".repeat(250), "P".repeat(9000), "https://example.com", ""))
            assertTrue(capture.ok); assertTrue(capture.message.startsWith("Captured example.com: "))
            assertTrue(capture.message.contains("T".repeat(200))); assertFalse(capture.message.contains("T".repeat(201)))
            assertEquals(8000, capture.message.substringAfter('\n').length)
            assertEquals("Captured example.com: body", WebVerbs.captureMessage(WebVerbs.PageResult(true, "", "body", "https://example.com")).message)
            assertEquals(500, WebVerbs.captureMessage(WebVerbs.PageResult(false, error = "e".repeat(600))).message.substringAfter(": ").length)
            assertEquals(4000, WebVerbs.evaluateMessage(WebVerbs.PageResult(true, text = "x".repeat(4001), finalUrl = "https://example.com")).message.substringAfter(": ").length)
            assertEquals(500, WebVerbs.evaluateMessage(WebVerbs.PageResult(false, error = "e".repeat(600))).message.substringAfter(": ").length)
        } finally { root.deleteRecursively() }
    }
}
