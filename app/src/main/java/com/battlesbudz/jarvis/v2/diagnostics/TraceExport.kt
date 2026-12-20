package com.battlesbudz.jarvis.v2.diagnostics

import com.battlesbudz.jarvis.v2.actions.CredentialBoundary

object TraceExport {
    data class RedactionResult(val text: String, val redactionCount: Int)
    data class PermissionItem(val name: String, val kind: String, val why: String)

    private val secretParts = setOf(
        "password", "passwd", "pin", "token", "secret", "apikey",
        "authorization", "credential", "cookie", "sessionkey", "privatekey"
    )

    fun redact(text: String): RedactionResult {
        if (text.isEmpty()) return RedactionResult(text, 0)
        var count = 0
        var result = text

        // Mask bearer credentials first so an Authorization pair cannot leave the token after it.
        val bearer = Regex("(?i)(\\bBearer\\s+)([^\\s,;]+)")
        result = bearer.replace(result) { match ->
            count++
            match.groupValues[1] + CredentialBoundary.REDACTED
        }

        // Keep the key, separator, and quote marks so the surrounding trace stays readable.
        val pair = Regex("(^|[^A-Za-z0-9_-])([A-Za-z0-9_-]+)(\\s*[:=]\\s*)([\\\"']?)([^\\s,;]+)")
        result = pair.replace(result) { match ->
            val key = match.groupValues[2]
            val parts = key.split('_', '-')
            val sensitive = parts.any { it.equals("api", true) } && parts.any { it.equals("key", true) } ||
                parts.any { it.equals("session", true) } && parts.any { it.equals("key", true) } ||
                parts.any { it.equals("private", true) } && parts.any { it.equals("key", true) } ||
                parts.any { it.lowercase() in secretParts }
            if (!sensitive) match.value
            else {
                count++
                match.groupValues[1] + key + match.groupValues[3] + match.groupValues[4] + CredentialBoundary.REDACTED +
                    (if (match.groupValues[5].endsWith("\"") || match.groupValues[5].endsWith("'")) match.groupValues[5].takeLast(1) else "")
            }
        }

        val userInfo = Regex("(?i)([a-z][a-z0-9+.-]*://)[^/@\\s:]+:[^/@\\s]+@")
        result = userInfo.replace(result) { match ->
            count++
            match.groupValues[1] + CredentialBoundary.REDACTED + "@"
        }
        return RedactionResult(result, count)
    }

    val PERMISSIONS: List<PermissionItem> = listOf(
        PermissionItem("android.permission.MODIFY_AUDIO_SETTINGS", "normal", "route and tune audio for calls and playback"),
        PermissionItem("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "special", "stay awake for long tasks instead of being put to sleep"),
        PermissionItem("android.permission.WRITE_SETTINGS", "special", "brightness recipe changes system brightness"),
        PermissionItem("android.permission.RECORD_AUDIO", "runtime", "hear you talk to Faraday"),
        PermissionItem("android.permission.CAMERA", "runtime", "use the camera when a recipe needs it"),
        PermissionItem("android.permission.POST_NOTIFICATIONS", "runtime", "show task, call, and background-work updates"),
        PermissionItem("android.permission.INTERNET", "normal", "connect to services and local device endpoints"),
        PermissionItem("android.permission.KILL_BACKGROUND_PROCESSES", "normal", "stop apps when you ask Faraday to manage them"),
        PermissionItem("android.permission.REQUEST_INSTALL_PACKAGES", "special", "install APKs Faraday built for you"),
        PermissionItem("android.permission.FOREGROUND_SERVICE", "normal", "keep user-started work running in the foreground"),
        PermissionItem("android.permission.FOREGROUND_SERVICE_DATA_SYNC", "normal", "run foreground data-sync tasks"),
        PermissionItem("android.permission.FOREGROUND_SERVICE_MICROPHONE", "normal", "run microphone work during a foreground call"),
        PermissionItem("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK", "normal", "run foreground audio playback"),
        PermissionItem("android.permission.FOREGROUND_SERVICE_CAMERA", "normal", "run camera work during an active foreground task"),
        PermissionItem("android.permission.FOREGROUND_SERVICE_SPECIAL_USE", "normal", "run other declared foreground tasks"),
        PermissionItem("android.permission.WAKE_LOCK", "normal", "keep the device awake while active work needs it"),
        PermissionItem("android.permission.SYSTEM_ALERT_WINDOW", "special", "show a floating status/stop overlay over other apps"),
        PermissionItem("android.permission.SCHEDULE_EXACT_ALARM", "special", "timers, alarms and scheduled tasks fire on time"),
        PermissionItem("android.permission.RECEIVE_BOOT_COMPLETED", "normal", "resume the configured background service after restart")
    )

    val BACKUP_POSTURE: List<String> = listOf(
        "Cloud backup is off (android:allowBackup=false).",
        "Device-transfer and cloud rules also exclude downloaded models and the chat session file.",
        "Cleartext network traffic is allowed only to 127.0.0.1 (this phone itself); everything else must be encrypted in transit.",
        "No extra at-rest encryption layer is claimed beyond Android's own storage protection."
    )

    fun permissionAndBackupSection(): String = buildString {
        append("Permissions Faraday asks for (19):")
        PERMISSIONS.forEach { append("\n- ${it.name} [${it.kind}] — ${it.why}") }
        append("\nBackup and encryption posture:")
        BACKUP_POSTURE.forEach { append("\n- $it") }
    }

    fun traceExport(snapshotText: String, generatedAtMs: Long, maxChars: Int = 200_000): String {
        val redacted = redact(snapshotText)
        val body = if (redacted.text.length > maxChars) {
            redacted.text.take(maxChars) + "\n[trace truncated at $maxChars characters]"
        } else redacted.text
        return "Faraday redacted trace export\ngeneratedAtMs=$generatedAtMs\n" +
            "Secrets that looked like passwords, PINs, tokens or keys were masked before export (${redacted.redactionCount} masked).\n\n" + body
    }
}
