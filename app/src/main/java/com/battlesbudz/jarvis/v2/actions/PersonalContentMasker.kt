package com.battlesbudz.jarvis.v2.actions

/** Masks personal content in diagnostic and audit text while retaining useful structure. */
object PersonalContentMasker {
    private val personalKeys = setOf("usertext", "recipient", "query", "message", "message_body", "body", "thread_title", "title", "transcript", "caption", "prompt", "search_query", "subject")
    private val email = Regex("(?i)\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b")
    private val phone = Regex("(?<![\\w.])(?:\\+\\d{1,3}[ .()/-]*)?(?:\\(\\d{2,4}\\)[ .-]*\\d{3,4}[ .-]*\\d{3,4}|\\d{3}[ .-]\\d{3}[ .-]\\d{4}|\\d{3}[ .-]\\d{4}|\\d{10,11})(?![\\w.])")
    private val otp = Regex("(?i)(?:one[- ]time\\s+code|verification\\s+code|otp|code\\s+is)\\s*[:=]?\\s*(\\d{4,8})")
    private val keyed = Regex("(?i)(?<![\\w])([a-z_]+)(\\s*[=:]\\s*)([^\\r\\n]*)")
    private val fieldBoundary = Regex("\\s+(?=[A-Za-z_][A-Za-z0-9_]*\\s*[=:])")
    private val sent = Regex("(?i)(Message sent to )(.+?)(: \")(.*?)(\")")

    fun mask(text: String, knownValues: Collection<String> = emptyList()): String {
        var result = text
        result = sent.replace(result) { m ->
            val recipient = m.groupValues[2]
            val body = m.groupValues[4]
            "${m.groupValues[1]}${if (isMarker(recipient)) recipient else marker(recipient.length)}: \"${if (isMarker(body)) body else marker(body.length)}\""
        }
        result = keyed.replace(result) { m ->
            val key = m.groupValues[1]
            if (key.lowercase() !in personalKeys) m.value else {
                val raw = m.groupValues[3]
                val boundary = fieldBoundary.find(raw)?.range?.first ?: raw.length
                val value = raw.substring(0, boundary).trimEnd()
                val suffix = raw.substring(boundary)
                key + m.groupValues[2] + (if (startsWithMarker(value.trim())) value.trim() else marker(value.trim().length)) + suffix
            }
        }
        result = email.replace(result) { marker(it.value.length, "email") }
        result = otp.replace(result) { m -> m.value.removeSuffix(m.groupValues[1]) + marker(m.groupValues[1].length) }
        result = phone.replace(result) { m ->
            val digits = m.value.count(Char::isDigit)
            val prefix = result.substring(0, m.range.first).takeLast(32).lowercase()
            val structural = Regex("(?:build|score|timestamp|atms|package|version)\\s*[=:]\\s*[^\\n]*$").containsMatchIn(prefix)
            if (!structural && digits in 10..15 && (m.value.startsWith('+') || m.value.any { it in " ()/-" } || digits in 10..11)) marker(m.value.length, "phone") else m.value
        }
        knownValues.asSequence().filter { it.length >= 2 }.distinct().sortedByDescending(String::length)
            .forEach { value -> result = result.replace(value, marker(value.length)) }
        return result
    }

    private fun marker(length: Int, kind: String? = null) = if (kind == null) "[masked len=$length]" else "[masked $kind len=$length]"
    private fun isMarker(value: String) = value.matches(Regex("\\[masked(?: (?:email|phone))? len=\\d+\\]"))
    private fun startsWithMarker(value: String) = Regex("^\\[masked(?: (?:email|phone))? len=\\d+\\]").containsMatchIn(value)
}
