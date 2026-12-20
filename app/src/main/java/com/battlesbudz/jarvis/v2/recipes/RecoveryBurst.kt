package com.battlesbudz.jarvis.v2.recipes

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object RecoveryBurstPrefs {
    private const val PREFS = "recovery_burst"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_BURST = "last_burst_at_ms"
    private const val KEY_LAST_FAILURE = "last_failure_at_ms"
    private const val KEY_TRUSTED_CONTACTS = "trusted_contacts"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)
    fun setEnabled(context: Context, enabled: Boolean) { prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply() }
    fun lastBurstAtMs(context: Context): Long? = prefs(context).getLong(KEY_LAST_BURST, 0L).takeIf { it > 0L }
    fun recordBurst(context: Context, atMs: Long) { prefs(context).edit().putLong(KEY_LAST_BURST, atMs).apply() }
    fun lastFailureAtMs(context: Context): Long? = prefs(context).getLong(KEY_LAST_FAILURE, 0L).takeIf { it > 0L }
    fun recordFailure(context: Context, atMs: Long) { prefs(context).edit().putLong(KEY_LAST_FAILURE, atMs).apply() }
    fun trustedContacts(context: Context): List<String> = parseTrustedContacts(prefs(context).getString(KEY_TRUSTED_CONTACTS, "").orEmpty())
    // Display and storage only: this slice never sends this list anywhere.
    fun setTrustedContacts(context: Context, contacts: List<String>) {
        prefs(context).edit().putString(KEY_TRUSTED_CONTACTS, contacts.joinToString("\n")).apply()
    }
}

fun parseTrustedContacts(raw: String): List<String> = raw
    .split(Regex("[\\n,]"))
    .asSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .map { it.take(80) }
    .distinct()
    .take(10)
    .toList()

fun shouldBurst(enabled: Boolean, nowMs: Long, lastBurstMs: Long?, cooldownMs: Long = 60_000): Boolean =
    enabled && (lastBurstMs == null || (nowMs >= lastBurstMs && nowMs - lastBurstMs >= cooldownMs))

fun burstDirName(epochMs: Long): String = "burst-$epochMs"

fun isValidPhotoName(name: String): Boolean = Regex("^burst-[0-9]+-[1-3]\\.jpg$").matches(name)

fun metadataJson(
    trigger: String,
    epochMs: Long,
    photoNames: List<String>,
    lat: Double? = null,
    lon: Double? = null,
    accuracyM: Float? = null,
    batteryPercent: Int? = null,
    screenOn: Boolean? = null,
    locked: Boolean? = null,
    error: String? = null,
    faceCheck: FaceCheckSummary? = null,
): String = JSONObject()
    .put("trigger", trigger)
    .put("epoch_ms", epochMs)
    .put("photos", JSONArray(photoNames))
    .put("lat", lat ?: JSONObject.NULL)
    .put("lon", lon ?: JSONObject.NULL)
    .put("accuracy_m", accuracyM ?: JSONObject.NULL)
    .put("battery_percent", batteryPercent ?: JSONObject.NULL)
    .put("screen_on", screenOn ?: JSONObject.NULL)
    .put("locked", locked ?: JSONObject.NULL)
    .apply {
        if (error != null) put("error", error)
        if (faceCheck != null) put("face_check", faceCheck.toJson())
    }
    .toString()

fun recoveryRoot(context: Context) = java.io.File(context.filesDir, "recovery")
