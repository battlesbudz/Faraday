package com.battlesbudz.jarvis.v2.recipes

import com.battlesbudz.jarvis.v2.agents.IntentGate
import com.battlesbudz.jarvis.v2.agents.SpawnOutcome
import com.battlesbudz.jarvis.v2.agents.SpawnRequest
import com.battlesbudz.jarvis.v2.agents.SubAgentRegistry
import com.battlesbudz.jarvis.v2.agents.SubAgentState

object SpawnAgentVerb {
    data class Parsed(
        val title: String,
        val task: String,
        val toolGroups: Set<String>,
        val maxToolCalls: Int,
        val maxWallMs: Long,
    )

    private val placeholder = Regex("^\\{[a-z][a-z0-9_]*}$")
    private val groupToken = Regex("^[a-z][a-z0-9_-]{0,31}$")

    fun validate(fields: Map<String, String>): List<String> {
        val errors = mutableListOf<String>()
        val title = fields["title"]
        val task = fields["task"]
        if (title.isNullOrBlank()) errors += "title is required"
        else if (!placeholder.matches(title) && title.length > 120) errors += "title must be at most 120 characters"
        if (task.isNullOrBlank()) errors += "task is required"
        else if (!placeholder.matches(task) && task.length > 4000) errors += "task must be at most 4000 characters"
        fields["max_tool_calls"]?.let { raw ->
            if (!placeholder.matches(raw) && raw.toIntOrNull()?.let { it in 1..100 } != true)
                errors += "max_tool_calls must be an integer from 1 to 100"
        }
        fields["max_wall_minutes"]?.let { raw ->
            if (!placeholder.matches(raw) && raw.toIntOrNull()?.let { it in 1..30 } != true)
                errors += "max_wall_minutes must be an integer from 1 to 30"
        }
        fields["tool_groups"]?.let { raw ->
            if (!placeholder.matches(raw) && raw.isNotBlank()) {
                val tokens = raw.split(',').map(String::trim)
                if (tokens.distinct().size > 8) errors += "tool_groups must contain at most 8 groups"
                if (tokens.any { !groupToken.matches(it) }) errors += "tool_groups contains an invalid group"
            }
        }
        return errors
    }

    fun parse(fields: Map<String, String>): Parsed? {
        if (validate(fields).isNotEmpty()) return null
        val rawTitle = fields["title"] ?: return null
        val rawTask = fields["task"] ?: return null
        if (placeholder.matches(rawTitle) || placeholder.matches(rawTask)) return null
        val title = rawTitle.trim().takeIf { it.isNotEmpty() } ?: return null
        val task = rawTask.takeIf { it.isNotBlank() } ?: return null
        if (title.length !in 1..120 || task.length !in 1..4000) return null
        val maxToolCalls = if ("max_tool_calls" in fields) fields["max_tool_calls"]?.toIntOrNull() ?: return null else 20
        if (maxToolCalls !in 1..100) return null
        val maxWallMinutes = if ("max_wall_minutes" in fields) fields["max_wall_minutes"]?.toIntOrNull() ?: return null else 10
        if (maxWallMinutes !in 1..30) return null
        val rawGroups = fields["tool_groups"].orEmpty()
        val groups = if (rawGroups.isBlank()) emptySet() else {
            val tokens = rawGroups.split(',').map(String::trim)
            if (tokens.distinct().size > 8 || tokens.any { !groupToken.matches(it) }) return null
            tokens.toCollection(linkedSetOf())
        }
        return Parsed(title, task, groups, maxToolCalls, maxWallMinutes * 60_000L)
    }

    fun spawn(registry: SubAgentRegistry?, fields: Map<String, String>): FileVerbResult {
        if (registry == null) return FileVerbResult(false, "Sub-agent spawning is not available on this device route.")
        val parsed = parse(fields) ?: return FileVerbResult(false, "Sub-agent fields are invalid.")
        // Class-C exact approval is the act intent Battles just gave.
        return when (val result = registry.spawn(
            SpawnRequest(title = parsed.title, task = parsed.task, toolGroups = parsed.toolGroups,
                maxToolCalls = parsed.maxToolCalls, maxWallMs = parsed.maxWallMs),
            IntentGate.decide("ACT", toolsOffered = true, actIntended = true),
        )) {
            is SpawnOutcome.Refused -> FileVerbResult(false, "Sub-agent was not spawned: ${result.reason}")
            is SpawnOutcome.Started -> {
                val snapshot = registry.snapshot(result.agent.id)
                if (snapshot == null || snapshot.state != SubAgentState.QUEUED)
                    FileVerbResult(false, "Sub-agent ${result.agent.id} could not be verified.")
                else FileVerbResult(true,
                    "Sub-agent ${snapshot.id} queued (depth ${snapshot.depth}, tool-call budget ${snapshot.maxToolCalls}, time budget ${snapshot.maxWallMs / 60_000L} minutes). No model runner is wired yet, so it will not start on its own.")
            }
        }
    }
}
