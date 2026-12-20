package com.battlesbudz.jarvis.v2.recipes

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * A recipe saved with a chosen time, stored on the phone so it survives app
 * restarts and reboots. When it fires, it runs like a manual recipe run:
 * approvals still ask at fire time, and scheduling stores no approval.
 */
data class RecipeSchedule(
    val id: String,
    val recipe: String,
    val slots: Map<String, String>,
    val surface: String,
    val fireAtMs: Long,
    val repeatDaily: Boolean,
    val createdAtMs: Long,
)

object RecipeScheduleMath {
    const val STALE_MISSED_MS = 30 * 60_000L

    fun nextDailyFireMs(fireAtMs: Long, nowMs: Long, zone: ZoneId): Long {
        val target = Instant.ofEpochMilli(fireAtMs).atZone(zone).toLocalTime()
        var day: LocalDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        repeat(3) {
            val candidate = day.atTime(target).atZone(zone).toInstant().toEpochMilli()
            if (candidate > nowMs) return candidate
            day = day.plusDays(1)
        }
        return day.atTime(target).atZone(zone).toInstant().toEpochMilli()
    }

    fun isStaleMissed(fireAtMs: Long, nowMs: Long): Boolean =
        nowMs > fireAtMs && nowMs - fireAtMs > STALE_MISSED_MS

    fun validateFireTime(fireAtMs: Long, nowMs: Long): String? = when {
        fireAtMs <= nowMs -> "fire time must be in the future"
        fireAtMs - nowMs > 366L * 24 * 60 * 60_000 -> "fire time must be within 366 days"
        else -> null
    }
}

fun encodeRecipeSchedules(list: List<RecipeSchedule>): String = JSONArray().also { array ->
    list.forEach { schedule ->
        val slots = JSONObject()
        schedule.slots.forEach { (key, value) -> slots.put(key, value) }
        array.put(JSONObject().put("id", schedule.id).put("recipe", schedule.recipe)
            .put("slots", slots).put("surface", schedule.surface).put("fire_at_ms", schedule.fireAtMs)
            .put("repeat_daily", schedule.repeatDaily).put("created_at_ms", schedule.createdAtMs))
    }
}.toString()

fun decodeRecipeSchedules(text: String): List<RecipeSchedule> {
    if (text.isBlank()) return emptyList()
    return try {
        val array = JSONArray(text)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val slotsJson = item.optJSONObject("slots") ?: return@mapNotNull null
            val slots = mutableMapOf<String, String>()
            val keys = slotsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = slotsJson.opt(key)
                if (value !is String) return@mapNotNull null
                slots[key] = value
            }
            val id = item.optString("id")
            val recipe = item.optString("recipe")
            val surface = item.optString("surface")
            if (id.isBlank() || recipe.isBlank() || surface.isBlank() || !item.has("fire_at_ms"))
                return@mapNotNull null
            RecipeSchedule(id, recipe, slots, surface, item.getLong("fire_at_ms"),
                item.optBoolean("repeat_daily"), item.optLong("created_at_ms"))
        }
    } catch (_: Exception) { emptyList() }
}

class RecipeScheduleStore(private val file: File) {
    @Synchronized fun list(): List<RecipeSchedule> = read().sortedBy { it.fireAtMs }

    @Synchronized fun add(schedule: RecipeSchedule) {
        write((read().filterNot { it.id == schedule.id } + schedule).sortedBy { it.fireAtMs })
    }

    @Synchronized fun remove(id: String): Boolean {
        val schedules = read()
        if (schedules.none { it.id == id }) return false
        write(schedules.filterNot { it.id == id })
        return true
    }

    @Synchronized fun claimDue(id: String, nowMs: Long, zone: ZoneId): RecipeSchedule? {
        val schedules = read()
        val due = schedules.firstOrNull { it.id == id } ?: return null
        if (due.fireAtMs > nowMs) return null
        val remaining = if (due.repeatDaily) schedules.map {
            if (it.id == id) it.copy(fireAtMs = RecipeScheduleMath.nextDailyFireMs(it.fireAtMs, nowMs, zone)) else it
        } else schedules.filterNot { it.id == id }
        write(remaining)
        return due
    }

    @Synchronized fun dropStaleMissed(nowMs: Long): List<RecipeSchedule> {
        val schedules = read()
        val dropped = schedules.filter { !it.repeatDaily && RecipeScheduleMath.isStaleMissed(it.fireAtMs, nowMs) }
        if (dropped.isNotEmpty()) write(schedules - dropped.toSet())
        return dropped
    }

    private fun read(): List<RecipeSchedule> = if (!file.isFile) emptyList() else
        runCatching { decodeRecipeSchedules(file.readText(Charsets.UTF_8)) }.getOrDefault(emptyList())

    private fun write(schedules: List<RecipeSchedule>) {
        val target = file.absoluteFile
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(encodeRecipeSchedules(schedules), Charsets.UTF_8)
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

object RecipeScheduleAlarm {
    const val ACTION_RECIPE_SCHEDULE_DUE = "com.battlesbudz.jarvis.v2.recipes.RECIPE_SCHEDULE_DUE"
    const val EXTRA_SCHEDULE_ID = "recipe_schedule_id"
    private const val RECEIVER = "com.battlesbudz.jarvis.v2.actions.WorkflowScheduleReceiver"

    fun arm(context: Context, schedule: RecipeSchedule): Boolean {
        return try {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return false
            val pending = pendingIntent(context, schedule.id)
            val exact = Build.VERSION.SDK_INT < 31 || runCatching { alarm.canScheduleExactAlarms() }.getOrDefault(false)
            try {
                if (exact) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, schedule.fireAtMs, pending)
                else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, schedule.fireAtMs, pending)
            } catch (_: SecurityException) {
                try {
                    alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, schedule.fireAtMs, pending)
                } catch (_: Exception) { return false }
            }
            true
        } catch (_: Exception) { false }
    }

    fun cancel(context: Context, scheduleId: String) {
        try {
            val alarm = context.getSystemService(AlarmManager::class.java) ?: return
            val pending = pendingIntent(context, scheduleId)
            alarm.cancel(pending)
            pending.cancel()
        } catch (_: Exception) { }
    }

    private fun pendingIntent(context: Context, id: String): PendingIntent {
        // The existing receiver is the architecture-allowlisted runtime entry point; this file must not reference the runtime class.
        val intent = Intent(ACTION_RECIPE_SCHEDULE_DUE).setClassName(context, RECEIVER)
            .putExtra(EXTRA_SCHEDULE_ID, id)
        return PendingIntent.getBroadcast(context, id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
