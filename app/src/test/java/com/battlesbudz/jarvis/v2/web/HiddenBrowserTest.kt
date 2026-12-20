package com.battlesbudz.jarvis.v2.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HiddenBrowserTest {
    @Test fun validateUrlAcceptsHttpAndHttps() {
        assertNull(HiddenBrowser.validateUrl("https://example.com/"))
        assertNull(HiddenBrowser.validateUrl("http://example.com/path"))
    }

    @Test fun validateUrlRejectsUnsupportedOrMalformedUrls() {
        listOf(
            "",
            "   ",
            "file:///tmp/page.html",
            "intent://example.com/#Intent;scheme=https;end",
            "javascript:alert(1)",
            "https:///path",
            "garbage",
        ).forEach { url ->
            assertEquals("Expected rejection for '$url'", false, HiddenBrowser.validateUrl(url) == null)
        }
    }
}
