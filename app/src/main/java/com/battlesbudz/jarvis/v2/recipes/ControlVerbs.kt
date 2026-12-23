package com.battlesbudz.jarvis.v2.recipes

/** Shared validation and outcome text for terminal recipe control steps. */
object ControlVerbs {
    const val MAX_LENGTH = 500
    val STRATEGIES = setOf("ask_user", "hand_to_user", "end_not_done")
    private val placeholder = Regex("\\{[a-z][a-z0-9_]*}")

    fun isPlaceholder(value: String): Boolean = placeholder.matches(value)

    fun validateAskUser(question: String?, options: String?): List<String> = buildList {
        if (question == null || (!isPlaceholder(question) && !validText(question)))
            add("ask_user question must be non-blank and at most $MAX_LENGTH characters")
        if (options != null && !isPlaceholder(options) && !validText(options))
            add("ask_user options must be non-blank and at most $MAX_LENGTH characters")
    }

    fun validateHandleObstacle(obstacle: String?, strategy: String?): List<String> = buildList {
        if (obstacle == null || (!isPlaceholder(obstacle) && !validText(obstacle)))
            add("handle_obstacle obstacle must be non-blank and at most $MAX_LENGTH characters")
        if (strategy == null || (!isPlaceholder(strategy) && strategy !in STRATEGIES))
            add("handle_obstacle strategy must be one of ${STRATEGIES.sorted().joinToString(", ")}")
    }

    fun validateEndNotDone(reason: String?): List<String> = buildList {
        if (reason == null || (!isPlaceholder(reason) && !validText(reason)))
            add("end_not_done reason must be non-blank and at most $MAX_LENGTH characters")
    }

    fun validText(value: String): Boolean = value.isNotBlank() && value.length <= MAX_LENGTH
    fun validStrategy(value: String): Boolean = value in STRATEGIES

    /** Button labels are exact answer values; cap keeps a malformed import from flooding the card. */
    fun optionButtons(value: String?, limit: Int = 8): List<String> = value.orEmpty()
        .split(Regex("[\\n;,]"))
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .take(limit.coerceAtLeast(0))

    fun askUserMessage(question: String, options: String?): String =
        "Needs your decision: $question" + if (!options.isNullOrBlank()) "\nOptions: $options" else ""

    fun handleObstacleMessage(obstacle: String, strategy: String): String = when (strategy) {
        "ask_user" -> "Obstacle: $obstacle. Needs your decision on how to handle it."
        "hand_to_user" -> "Obstacle: $obstacle. Handed to you."
        else -> "Obstacle: $obstacle. Ended not done."
    }

    fun endNotDoneMessage(reason: String): String = "Ended not done: $reason"
}
