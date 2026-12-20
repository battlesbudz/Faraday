package com.battlesbudz.jarvis.v2.actions

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerbCatalogTest {
    private val expectedNames = listOf(
        "Observe", "ListElements", "Query", "Collect", "PhoneRun", "PhoneFind", "PhoneExtract", "PhoneDialog", "PhoneEvent", "PhoneGesture", "PhoneCommand", "Screenshot", "ViewPastScreens", "ViewUserScreen", "Describe", "FindVisually", "Diagnose",
        "Tap", "TypeText", "ClearText", "Scroll", "Swipe", "Back", "PressKey",
        "ListApps", "LaunchApp", "OpenLink", "ShareText", "AppAfterTask", "SetAlarm", "SetTimer", "ShowAlarms", "AddCalendarEvent", "SetWheel",
        "Navigate", "ReadPage", "EvaluateJs", "SiteCommand", "Tabs", "Downloads", "Upload", "SiteMode", "Script", "Interact", "Capture", "WaitFor", "KeepOpen",
        "RunCommand", "RunBundledScript", "ReadFile", "WriteFile", "SearchFiles", "ShareFile",
        "Wait", "AskUser", "RequestConfirmation", "HandToUser", "HandleObstacle", "EndNotDone",
        "KnowledgeSearch", "KnowledgeRead", "SkillSearch", "SkillRead", "SkillSave", "MemorySearch", "MemorySave", "ProfileEdit", "HistoryRead",
        "ScheduleTask", "SpawnAgent", "SettingsList", "SettingsSet"
    )

    private val expectedMissing = listOf(
        "PhoneEvent", "ViewPastScreens", "ViewUserScreen", "Describe", "FindVisually", "SetWheel",
        "EvaluateJs", "SiteCommand", "Tabs", "Downloads", "Upload", "SiteMode", "Script", "Capture",
        "RunBundledScript", "ReadFile", "WriteFile", "SearchFiles", "ShareFile", "AskUser", "HandleObstacle", "EndNotDone",
        "ProfileEdit", "SpawnAgent", "SettingsList", "SettingsSet"
    )

    @Test fun hasEveryNamedVerbInSourceOrderAndCorrectCounts() {
        assertEquals(72, VerbCatalog.entries.size)
        assertEquals(expectedNames, VerbCatalog.entries.map { it.name })
        assertEquals(VerbCatalog.entries.size, VerbCatalog.entries.map { it.name }.toSet().size)
        assertEquals(46, VerbCatalog.entries.count { it.status == VerbStatus.BUILT })
        assertEquals(26, VerbCatalog.entries.count { it.status == VerbStatus.MISSING })
        assertEquals(0, VerbCatalog.entries.count { it.status == VerbStatus.CANNOT_WORK })
        assertEquals(8, VerbCatalog.categories().size)
        assertEquals(72, VerbCatalog.categories().sumOf { it.count })
        val summarizedNames = VerbCatalog.categories().flatMap { it.verbs }
        VerbCatalog.entries.forEach { entry ->
            assertEquals(1, summarizedNames.count { it == entry.name })
            assertTrue(VerbCatalog.categories().single { entry.name in it.verbs }.category == entry.category)
        }
        VerbCatalog.categories().forEach { summary ->
            assertEquals(summary.count, summary.verbs.size)
            assertEquals(summary.count, summary.verbs.sumOf { name -> VerbCatalog.entries.count { it.name == name } })
        }
        assertTrue(VerbCatalog.entries.all { it.provider.isNotBlank() && it.note.isNotBlank() })
        assertTrue(VerbCatalog.entries.filter { it.status != VerbStatus.BUILT }.all { it.note.isNotBlank() })
    }

    @Test fun supportsExactLookupAndProgressiveJsonDisclosure() {
        assertEquals("Tap", VerbCatalog.detail("tap")?.name)
        assertEquals("Tap", VerbCatalog.detail("Tap")?.name)
        assertNull(VerbCatalog.detail("nope"))
        assertEquals(VerbCategory.WEB, VerbCatalog.categoryNamed("web"))
        assertNull(VerbCatalog.categoryNamed("nope"))

        val summaryText = VerbCatalog.summaryJson()
        val summary = JSONObject(summaryText)
        assertEquals(72, summary.getInt("total"))
        assertEquals(46, summary.getInt("built"))
        assertEquals(26, summary.getInt("missing"))
        assertEquals(0, summary.getInt("cannot_work"))
        assertEquals(8, summary.getJSONArray("categories").length())
        assertFalse(summaryText.contains("branch feature/"))
        assertTrue(VerbCatalog.entries.none { summaryText.contains(it.provider) })

        val webText = VerbCatalog.categoryJson("web")!!
        val web = JSONObject(webText).getJSONArray("verbs")
        assertEquals(listOf("Navigate", "ReadPage", "EvaluateJs", "SiteCommand", "Tabs", "Downloads", "Upload", "SiteMode", "Script", "Interact", "Capture", "WaitFor", "KeepOpen"),
            (0 until web.length()).map { web.getJSONObject(it).getString("name") })
        assertEquals("write", web.getJSONObject(0).getString("access"))
        assertEquals("built", web.getJSONObject(0).getString("status"))
        assertFalse(webText.contains("provider"))
        assertNull(VerbCatalog.categoryJson("nope"))

        val detail = JSONObject(VerbCatalog.detailJson("PhoneCommand")!!).getJSONObject("verb")
        assertTrue(detail.getString("provider").contains("feature/shell-command"))
        assertEquals("built", detail.getString("status"))
        assertNull(VerbCatalog.detailJson("nope"))
    }

    @Test fun missingNamesAreExactAndOrdered() {
        assertEquals(expectedMissing, VerbCatalog.missing().map { it.name })
    }
}
