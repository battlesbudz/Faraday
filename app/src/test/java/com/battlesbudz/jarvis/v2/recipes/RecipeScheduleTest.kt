package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class RecipeScheduleTest {
    private val utc = ZoneId.of("UTC")

    private fun schedule(id: String, fireAtMs: Long, daily: Boolean = false) =
        RecipeSchedule(id, "flashlight", mapOf("state" to "on"), "main", fireAtMs, daily, 10L)

    @Test fun jsonRoundTripsSlotsAndDailyFlag() {
        val input = listOf(RecipeSchedule("a", "send-message",
            mapOf("recipient" to "A B ☃", "text" to "hello 🌍"), "operated", 123L, true, 9L))
        assertEquals(input, decodeRecipeSchedules(encodeRecipeSchedules(input)))
        assertTrue(decodeRecipeSchedules("").isEmpty())
        assertTrue(decodeRecipeSchedules("not json").isEmpty())
    }

    @Test fun storePersistsSortedSchedulesAndRemovesOnce() {
        val dir = Files.createTempDirectory("recipe-schedules").toFile()
        val file = dir.resolve("nested/schedules.json")
        val first = RecipeScheduleStore(file)
        first.add(schedule("later", 200L))
        first.add(schedule("sooner", 100L))
        assertEquals(listOf("sooner", "later"), RecipeScheduleStore(file).list().map { it.id })
        assertTrue(first.remove("sooner"))
        assertFalse(first.remove("sooner"))
        assertFalse(first.remove("unknown"))
    }

    @Test fun claimDueIsOnceOnlyAndAdvancesDailySchedules() {
        val file = Files.createTempDirectory("recipe-claims").resolve("schedules.json").toFile()
        val store = RecipeScheduleStore(file)
        store.add(schedule("future", 2_000L))
        assertNull(store.claimDue("future", 1_000L, utc))
        assertEquals(2_000L, store.list().single().fireAtMs)
        assertNull(store.claimDue("unknown", 5_000L, utc))
        store.add(schedule("once", 900L))
        assertEquals("once", store.claimDue("once", 1_000L, utc)?.id)
        assertNull(store.claimDue("once", 1_000L, utc))
        assertFalse(store.list().any { it.id == "once" })

        val dailyFire = LocalDateTime.of(2025, 1, 2, 9, 15).atZone(utc).toInstant().toEpochMilli()
        store.add(schedule("daily", dailyFire, true))
        val claimed = store.claimDue("daily", dailyFire + 1_000, utc)
        assertEquals("daily", claimed?.id)
        val next = store.list().single { it.id == "daily" }
        assertEquals(LocalDateTime.of(2025, 1, 3, 9, 15).atZone(utc).toInstant().toEpochMilli(), next.fireAtMs)
    }

    @Test fun nextDailyFireUsesStrictWallClockOccurrenceAndDstRules() {
        fun ms(value: String, zone: ZoneId = utc) = LocalDateTime.parse(value).atZone(zone).toInstant().toEpochMilli()
        assertEquals(ms("2025-01-02T10:00:00"), RecipeScheduleMath.nextDailyFireMs(
            ms("2025-01-01T10:00:00"), ms("2025-01-02T09:00:00"), utc))
        assertEquals(ms("2025-01-03T10:00:00"), RecipeScheduleMath.nextDailyFireMs(
            ms("2025-01-01T10:00:00"), ms("2025-01-02T10:01:00"), utc))
        assertEquals(ms("2025-01-03T10:00:00"), RecipeScheduleMath.nextDailyFireMs(
            ms("2025-01-01T10:00:00"), ms("2025-01-02T10:00:00"), utc))
        val ny = ZoneId.of("America/New_York")
        assertEquals(ms("2024-03-10T01:30:00", ny), RecipeScheduleMath.nextDailyFireMs(
            ms("2024-03-09T01:30:00", ny), ms("2024-03-10T00:00:00", ny), ny))
    }

    @Test fun fireTimeValidationAndStaleMissedPolicy() {
        val now = 1_000_000L
        assertEquals("fire time must be in the future", RecipeScheduleMath.validateFireTime(now - 1, now))
        assertNull(RecipeScheduleMath.validateFireTime(now + 60 * 60_000, now))
        assertTrue(RecipeScheduleMath.validateFireTime(now + 400L * 24 * 60 * 60_000, now) != null)

        val store = RecipeScheduleStore(Files.createTempDirectory("recipe-stale").resolve("schedules.json").toFile())
        store.add(schedule("old", now - 31 * 60_000L))
        store.add(schedule("recent", now - 10 * 60_000L))
        store.add(schedule("daily", now - 2 * 60 * 60_000L, true))
        assertEquals(listOf("old"), store.dropStaleMissed(now).map { it.id })
        assertEquals(setOf("recent", "daily"), store.list().map { it.id }.toSet())
    }
}
