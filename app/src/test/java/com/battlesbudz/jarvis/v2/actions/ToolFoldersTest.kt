package com.battlesbudz.jarvis.v2.actions

import com.battlesbudz.jarvis.v2.conversation.certifiedModeForTurn
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class ToolFoldersTest {
    @Test fun phoneToolsAreDeclaredInLikelihoodOrder() {
        val expected = listOf("open_app", "run_recipe", "navigate", "open_website", "open_settings", "screen_tap",
            "screen_type", "screen_scroll", "create_reminder", "show_schedule", "post_notification", "read_battery")
        assertEquals(expected, ToolFolders.filter(ToolFolder.PHONE).map { it.name })
        assertEquals(expected, ToolFolders.declaredNames(ToolFolder.PHONE).toList())
        val nativeDeclarationNames = MobileActionToolDefinitions.filter(
            MobileActionToolDefinitions.all(), ToolFolders.names(ToolFolder.PHONE)
        ).map { JSONObject(it.getToolDescriptionJsonString()).getString("name") }
        assertEquals(expected, nativeDeclarationNames)
    }

    @Test fun visionDeclarationsAreStructurallyIsolatedFromMediaAndPhoneTools() {
        val folder = ToolFolders.pick(true, "READ", false, false, null, false, "What can you see?")
        val names = MobileActionToolDefinitions.filter(MobileActionToolDefinitions.all(),
            ToolFolders.names(folder)).map { JSONObject(it.getToolDescriptionJsonString()).getString("name") }.toSet()
        assertEquals(ToolFolder.VISION, folder)
        assertEquals(setOf("screen_observe"), names)
        assertFalse("media_control" in names)
        assertTrue(names.intersect(ToolFolders.names(ToolFolder.PHONE)).isEmpty())
    }

    @Test fun readyOpenAppPlanPicksPhoneFolder() {
        val folder = ToolFolders.pick(true, "ACT", true, true, "open_app", false,
            "Open YouTube and search for hiking")
        assertEquals(ToolFolder.PHONE, folder)
        assertTrue("open_app" in ToolFolders.declaredNames(folder))
    }

    @Test fun readVerdictPicksEmptyChatDeclarations() {
        assertEquals(ToolFolder.CHAT,
            ToolFolders.pick(true, "READ", false, false, null, false, "Tell me about Saturn"))
        assertTrue(ToolFolders.declaredNames(ToolFolder.CHAT).isEmpty())
    }

    @Test fun absentClassificationAndTranscriptPreservesFullGatedFailOpenList() {
        val gated = MobileToolCatalog.all()
        assertEquals(ToolFolder.FAILOPEN_ALL,
            ToolFolders.pick(false, null, false, false, null, false, null))
        assertEquals(gated.map { it.name }.toSet(), ToolFolders.declaredNames(ToolFolder.FAILOPEN_ALL, gated))
        assertEquals(gated.map { it.name }, ToolFolders.filter(ToolFolder.FAILOPEN_ALL, gated).map { it.name })
    }

    @Test fun coldClassificationWithoutTranscriptRetainsFailOpenAndWithTranscriptDoesNotInventAnAction() {
        assertEquals(ToolFolder.FAILOPEN_ALL,
            ToolFolders.pick(true, "cold", false, true, null, false, null, classificationCold = true))
        assertEquals(ToolFolder.CHAT,
            ToolFolders.pick(true, "cold", false, true, null, false, "Tell me about Saturn", classificationCold = true))
    }

    @Test fun playbackActionSelectsMediaFolder() {
        assertEquals(ToolFolder.MEDIA,
            ToolFolders.pick(true, "ACT", true, true, null, false, "Play the next track"))
    }

    @Test fun unavailableBrowsePlanFallsThroughInsteadOfSelectingAnEmptyBrowseFolder() {
        val oldBrowser = MobileToolCatalog.BrowserRuntimeGate.wired
        val oldWeb = MobileToolCatalog.WebReadRuntimeGate.wired
        try {
            MobileToolCatalog.BrowserRuntimeGate.wired = false
            MobileToolCatalog.WebReadRuntimeGate.wired = false
            val folder = ToolFolders.pick(true, "ACT", true, true, "browse_open", false,
                "Browse to example.com")
            assertEquals(ToolFolder.PHONE, folder)
            assertFalse(ToolFolders.declaredNames(folder).any { it in MobileToolCatalog.BROWSE_TOOL_NAMES })
        } finally {
            MobileToolCatalog.BrowserRuntimeGate.wired = oldBrowser
            MobileToolCatalog.WebReadRuntimeGate.wired = oldWeb
        }
    }

    @Test fun everyCatalogToolBelongsToExactlyOneFixedFolderAndGatesRemainApplied() {
        val oldBrowser = MobileToolCatalog.BrowserRuntimeGate.wired
        val oldWeb = MobileToolCatalog.WebReadRuntimeGate.wired
        try {
            MobileToolCatalog.BrowserRuntimeGate.wired = true
            MobileToolCatalog.WebReadRuntimeGate.wired = true
            val catalog = MobileToolCatalog.all().map { it.name }.toSet()
            val occurrences = ToolFolders.allFixedMembershipNames().groupingBy { it }.eachCount()
            assertEquals(catalog, occurrences.keys)
            assertTrue(occurrences.values.all { it == 1 })
            assertEquals(catalog.size, occurrences.size)
            MobileToolCatalog.BrowserRuntimeGate.wired = false
            MobileToolCatalog.WebReadRuntimeGate.wired = false
            assertTrue(ToolFolders.filter(ToolFolder.BROWSE).isEmpty())
        } finally {
            MobileToolCatalog.BrowserRuntimeGate.wired = oldBrowser
            MobileToolCatalog.WebReadRuntimeGate.wired = oldWeb
        }
    }

    @Test fun directAudioCertificateCarriesThePickedFolder() {
        val certificate = certifiedModeForTurn(true, true, ToolFolder.MEDIA)
        assertEquals(ToolFolder.MEDIA, certificate.toolFolder)
    }
}
