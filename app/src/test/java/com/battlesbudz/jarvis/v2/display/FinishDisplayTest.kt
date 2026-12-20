package com.battlesbudz.jarvis.v2.display

import org.junit.Assert.*
import org.junit.Test

class FinishDisplayTest {
    @Test fun sortKeepsEligibleAppsClosesOthersAndIgnoresProtectedOrMissingApps() {
        val plan = FinishDisplayPolicy.sort(
            listOf("com.example.keep", "com.example.close", "com.faraday", "com.launcher", "com.example.keep"),
            linkedSetOf("com.example.keep", "com.faraday", "com.launcher", "com.missing"),
            "com.faraday", "com.launcher")
        assertEquals(listOf("com.example.keep"), plan.keepOpen)
        assertEquals(listOf("com.example.close", "com.faraday", "com.launcher"), plan.close)
        assertEquals(listOf("com.faraday", "com.launcher", "com.missing"), plan.ignoredKeepOpen)
    }

    @Test fun reportNamesAllFiveLists() {
        val line = FinishDisplayPolicy.report(FinishPlan(listOf("a"), listOf("b"), listOf("c")), listOf("a"), emptyList())
        listOf("keep_open=", "moved_to_main=", "move_failed=", "close=", "ignored_keep_open=").forEach { assertTrue(line.contains(it)) }
    }
}
