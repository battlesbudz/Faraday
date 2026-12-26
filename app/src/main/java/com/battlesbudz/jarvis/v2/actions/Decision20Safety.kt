package com.battlesbudz.jarvis.v2.actions

/** Shared safety net for text that is about to be written down. This is the net under structural rules, not a license to write secrets down. */
object SecretRedactor {
    const val MARKER = "••••••••"
    private val secrets = linkedSetOf<String>()
    private val secretLock = Any()
    private val assignment = Regex("(?i)(?<![A-Za-z0-9_])(\\\"?(?:access_token|refresh_token|verification_code|one_time_code|private_key|authorization|password|passwd|api_key|apikey|api-key|credential|secret|token|pin|otp)\\\"?\\s*[:=]\\s*)(\\\"[^\\\"]*\\\"|(?:Bearer|Basic)\\s+[^\\s,;&}]+|[^\\s,;&}]+)")

    /** Register on set, unregister on delete; never log the value. */
    fun registerSecret(value: String) { if (value.length >= 4) synchronized(secretLock) { secrets.add(value) } }
    /** Remove a registered value when its credential is deleted. */
    fun unregisterSecret(value: String) { synchronized(secretLock) { secrets.remove(value) } }

    fun scrub(text: String): String {
        var result = text
        val registered = synchronized(secretLock) { secrets.sortedByDescending { it.length } }
        registered.forEach { result = result.replace(it, MARKER) }
        result = assignment.replace(result) { m ->
            val value = m.groupValues[2]
            if (value in setOf("[REDACTED]", "<redacted>", "\"[REDACTED]\"", "\"<redacted>\"")) m.value
            else m.groupValues[1] + if (value.startsWith('"')) "\"$MARKER\"" else MARKER
        }
        result = Regex("(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+").replace(result) { "${it.groupValues[1]} $MARKER" }
        result = Regex("(?i)([a-z][a-z0-9+.-]*://[^/@:\\s]+:)[^/@\\s]+(@)").replace(result) { "${it.groupValues[1]}$MARKER${it.groupValues[2]}" }
        val patterns = listOf(
            Regex("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b") to MARKER,
            Regex("\\bsk-[A-Za-z0-9_-]{16,}\\b") to MARKER,
            Regex("\\bghp_[A-Za-z0-9]{20,}\\b") to MARKER,
            Regex("\\bgithub_pat_[A-Za-z0-9_]{20,}\\b") to MARKER,
            Regex("\\bAKIA[0-9A-Z]{16}\\b") to MARKER,
            Regex("\\bxox[baprs]-[A-Za-z0-9-]{10,}\\b") to MARKER,
            Regex("\\b\\d{4}(?:[ -]\\d{4}){3}\\b") to MARKER,
        )
        patterns.forEach { (regex, replacement) -> result = regex.replace(result, replacement) }
        return result
    }
}

object OutwardWrites {
    private val types = setOf("send_message", "share_text", "compose_email", "dial", "create_note", "calendar_event", "reminder", "clipboard_write", "type_text", "paste_clipboard", "notification")
    fun isOutwardWriteStep(stepType: String): Boolean = stepType in types
    fun recipeHasOutwardWrite(name: String, stepTypes: List<String>): Boolean = name == "send-message" || stepTypes.any(::isOutwardWriteStep)
}

/** SEAM FOR ITEM 6 (unlock credential, UNLOCK-CREDENTIAL-PLAN.md); not implemented here. Production passes null today. Returning true is never trusted alone: the gate re-checks lock state and fails closed if still locked. */
fun interface UnlockExceptionSeam { suspend fun requestUnlock(reason: String): Boolean }

class LockScreenWriteGate(private val isLocked: () -> Boolean, private val unlockSeam: UnlockExceptionSeam? = null) {
    suspend fun refusalFor(recipeName: String, stepTypes: List<String>): String? {
        if (!OutwardWrites.recipeHasOutwardWrite(recipeName, stepTypes) || !isLocked()) return null
        val seam = unlockSeam ?: return "Your phone is locked, so I won't send/post/change anything until it's unlocked. Nothing ran."
        if (!seam.requestUnlock("Recipe $recipeName includes an outward write.") || isLocked())
            return "Your phone is locked, so I won't send/post/change anything until it's unlocked. Nothing ran."
        return null
    }
    fun isLockedNow(): Boolean = isLocked()
}

object IrreversibleActionDetector {
    private val risky = listOf("remove permanently", "place order", "factory reset", "close account", "delete", "remove", "erase", "wipe", "pay", "buy", "purchase", "confirm order", "send", "post", "publish", "transfer", "withdraw", "uninstall", "deactivate")
    fun irreversibleReason(stepType: String, fields: Map<String, String>): String? {
        if (stepType == "send_message") return "sending a message"
        val action = fields["action"]?.lowercase()
        val clickLike = stepType in setOf("click_text", "ui_click", "ui_click_identity", "long_press_text", "double_tap") ||
            (stepType == "node_action" && action in setOf("click", "long_click"))
        if (!clickLike) return null
        val target = listOf("text", "content_description", "value", "target_text").mapNotNull(fields::get).joinToString(" ")
        val match = risky.firstOrNull { Regex("(?i)(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])").containsMatchIn(target) }
        return match?.let { "$it may be irreversible" }
    }
}

/** Use one shared instance in production to space back-to-back outward writes; a refused claim records nothing. */
class OutwardPacer(private val minIntervalMs: Long = 10_000, private val clock: () -> Long = System::currentTimeMillis) {
    private var lastClaim: Long? = null
    @Synchronized fun tryClaim(): Long {
        val now = clock()
        val previous = lastClaim
        if (previous != null && now - previous < minIntervalMs) return (minIntervalMs - (now - previous)).coerceAtLeast(1)
        lastClaim = now
        return 0
    }
    @Synchronized fun resetForTest() { lastClaim = null }
    companion object { val shared = OutwardPacer() }
}
