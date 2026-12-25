package com.battlesbudz.jarvis.v2.diagnostics

import com.battlesbudz.jarvis.v2.actions.CredentialBoundary
import com.battlesbudz.jarvis.v2.actions.PersonalContentMasker

object TraceExport {
    data class RedactionResult(val text: String, val redactionCount: Int)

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
        val beforePersonalMarkers = PERSONAL_MARKERS.findAll(result).count()
        result = PersonalContentMasker.mask(result)
        count += (PERSONAL_MARKERS.findAll(result).count() - beforePersonalMarkers).coerceAtLeast(0)
        return RedactionResult(result, count)
    }

    fun traceExport(snapshotText: String, generatedAtMs: Long, maxChars: Int = 200_000): String {
        val redacted = redact(snapshotText)
        val body = if (redacted.text.length > maxChars) {
            redacted.text.take(maxChars) + "\n[trace truncated at $maxChars characters]"
        } else redacted.text
        return "Faraday redacted trace export\ngeneratedAtMs=$generatedAtMs\n" +
            "Secrets that looked like passwords, PINs, tokens or keys were masked before export (${redacted.redactionCount} masked).\n\n" + body
    }

    private val PERSONAL_MARKERS = Regex("\\[masked(?: (?:email|phone))? len=\\d+\\]")
}
