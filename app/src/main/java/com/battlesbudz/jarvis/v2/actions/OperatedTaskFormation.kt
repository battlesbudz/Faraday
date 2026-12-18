package com.battlesbudz.jarvis.v2.actions

/** A narrowly parsed request that needs the operated-app path. */
data class OperatedTaskRequest(
    val kind: Kind,
    val appName: String,
    val recipient: String?,
    val body: String?,
    val sourceText: String,
    val query: String? = null,
) {
    enum class Kind { SEND_MESSAGE, APP_SEARCH }
}

sealed interface OperatedTaskOutcome {
    val message: String
    data class Completed(override val message: String) : OperatedTaskOutcome
    data class Blocked(override val message: String) : OperatedTaskOutcome
    data class Declined(override val message: String) : OperatedTaskOutcome
    data class Failed(override val message: String) : OperatedTaskOutcome
}

/** Deterministic, deliberately small grammar; it does not infer from general chat. */
object OperatedTaskFormation {
    private val negation = Regex("(?i)\\b(?:don't|do not|never)\\b")
    private val quotedBody = Regex("(?s)(\"[^\"]*\"|'[^']*')\\s*[.!?]*$")
    private val patterns = listOf(
        Regex("(?i)^send\\s+(?:a\\s+)?(?:message|sms|text)\\s+to\\s+(.+?)\\s*(?:saying|that\\s+says|with\\s+the\\s+message|:)\\s*(.+)$"),
        Regex("(?i)^send\\s+(.+?)\\s+(?:a\\s+)?(?:message|sms|text)\\s*(?:saying|that\\s+says|with\\s+the\\s+message|:)\\s*(.+)$"),
        Regex("(?i)^(?:text|message)\\s+(.+?)\\s*(?:saying|that\\s+says|with\\s+the\\s+message|:)\\s*(.+)$"),
    )

    private val searchPatterns = listOf(
        // "Open YouTube and search for lofi beats" — the multi-step app task
        // that must run the operated loop (launch -> observe -> tap search ->
        // type -> submit -> observe), never a single open_app tool call.
        // "Open YouTube and play low-fi beats" (build 2330 turn 1) routes to
        // the same operated search loop: it searches for the named thing in
        // the app and reports what it saw; it never claims playback it did
        // not verify.
        Regex("(?i)^(?:open|launch|start)\\s+(?:up\\s+)?(?:the\\s+)?(.+?)\\s*(?:,\\s*)?(?:and\\s+then\\s+|then\\s+|and\\s+)(?:(?:search|look\\s+up|find)(?:\\s+for)?|play(?:\\s+me)?)\\s+(.+)$"),
        Regex("(?i)^(?:search|look\\s+up|find)\\s+(?:for\\s+)?(.+?)\\s+(?:in|on|inside)\\s+(?:the\\s+)?(.+)$"),
        Regex("(?i)^play\\s+(?:me\\s+)?(.+?)\\s+(?:in|on|inside)\\s+(?:the\\s+)?(.+)$"),
    )

    fun form(text: String): OperatedTaskRequest? {
        if (negation.containsMatchIn(text)) return null
        val source = text.trim()
        // normalizedRequest intentionally removes quoted examples. Protect only a terminal
        // quoted message body while applying its request-prefix normalization.
        val quote = quotedBody.find(source)
        val marker = "OPERATED_BODY_QUOTE"
        val normalized = if (quote != null) {
            val masked = source.replaceRange(quote.range, marker)
            ActionRequestText.normalizedRequest(masked).replace(marker, quote.value)
        } else ActionRequestText.normalizedRequest(source)
        val candidate = normalized.trim().trimEnd('.', '!', '?').trim()
        if (candidate.endsWith('?') || Regex("(?i)^(?:should\\s+i|should\\s+we|would\\s+it\\s+be\\s+okay\\s+if)\\b").containsMatchIn(candidate)) return null
        searchPatterns.firstNotNullOfOrNull { it.matchEntire(candidate) }?.let { search ->
            val appFirst = candidate.startsWith("open", true) || candidate.startsWith("launch", true) ||
                candidate.startsWith("start", true)
            val app = (if (appFirst) search.groupValues[1] else search.groupValues[2])
                .trim().trimEnd('.', '!', '?').removeSuffix(" app").trim()
            var query = (if (appFirst) search.groupValues[2] else search.groupValues[1])
                .trim().trimEnd('.', '!', '?').trim()
            if ((query.firstOrNull() == '"' && query.lastOrNull() == '"') ||
                (query.firstOrNull() == '\'' && query.lastOrNull() == '\''))
                query = query.substring(1, query.length - 1).trim()
            val appWords = app.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (app.isBlank() || appWords.size > 4 || query.isBlank() || query.length > 200) return null
            if (app.lowercase() in setOf("it", "that", "this", "the app")) return null
            if (Regex("(?i)\\b(?:please|should|can you|could you)\\b").containsMatchIn(app)) return null
            return OperatedTaskRequest(OperatedTaskRequest.Kind.APP_SEARCH, app, null, null, text, query)
        }
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(candidate) } ?: return null
        val recipient = match.groupValues[1].trim().trim('"', '\'', '“', '”')
        var body = match.groupValues[2].trim().trimEnd('.', '!', '?').trim()
        if (recipient.isBlank() || recipient.length > 120 || body.isBlank()) return null
        if (recipient.contains(Regex("(?i)\\b(?:please|should|can you|could you)\\b"))) return null
        if ((body.firstOrNull() == '"' && body.lastOrNull() == '"') ||
            (body.firstOrNull() == '\'' && body.lastOrNull() == '\'')) body = body.substring(1, body.length - 1)
        if (body.isBlank()) return null
        return OperatedTaskRequest(OperatedTaskRequest.Kind.SEND_MESSAGE, "Messages", recipient, body, text)
    }
}
