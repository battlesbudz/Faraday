package com.battlesbudz.jarvis.v2.recipes

import com.battlesbudz.jarvis.v2.actions.ScriptHost
import com.battlesbudz.jarvis.v2.actions.ScriptHostFunction
import com.battlesbudz.jarvis.v2.actions.ScriptLimits
import com.battlesbudz.jarvis.v2.actions.ScriptResult
import com.battlesbudz.jarvis.v2.actions.ScriptValue
import com.battlesbudz.jarvis.v2.actions.display
import com.battlesbudz.jarvis.v2.actions.runScript
import java.io.File

object ProfileStore {
    val FIELDS = setOf("display_name", "preferred_name", "timezone", "home_city", "notes")
    private val placeholder = Regex("\\{[a-z][a-z0-9_]*}")

    fun validate(field: String, value: String): List<String> {
        val errors = mutableListOf<String>()
        if (!placeholder.matches(field) && field !in FIELDS) errors += "field is not allowlisted"
        if (!placeholder.matches(value)) {
            if (value.length > 500) errors += "value exceeds 500 characters"
            if (value.any { it == '\n' || it == '\r' || it.isISOControl() }) errors += "value contains a newline or control character"
        }
        return errors
    }

    fun parse(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val at = line.indexOf('=')
        if (at <= 0) null else line.substring(0, at) to line.substring(at + 1)
    }.toMap()

    fun format(values: Map<String, String>): String = values.entries.joinToString("\n") { "${it.key}=${it.value}" }.let { if (it.isEmpty()) "" else "$it\n" }

    fun merge(text: String, field: String, value: String): String {
        val lines = text.split('\n').toMutableList()
        if (lines.lastOrNull() == "") lines.removeAt(lines.lastIndex)
        val result = mutableListOf<String>()
        var replaced = false
        for (line in lines) {
            val at = line.indexOf('=')
            if (at > 0 && line.substring(0, at) == field) {
                if (!replaced && value.isNotEmpty()) result += "$field=$value"
                replaced = true
            } else result += line
        }
        if (!replaced && value.isNotEmpty()) result += "$field=$value"
        return if (result.isEmpty()) "" else result.joinToString("\n", postfix = "\n")
    }

    fun edit(root: File, field: String, value: String): FileVerbResult {
        if (validate(field, value).isNotEmpty() || field !in FIELDS)
            return FileVerbResult(false, "Profile field is invalid.")
        val file = File(root, "profile.txt")
        return runCatching {
            val oldText = if (file.exists() && file.isFile) file.readText(Charsets.UTF_8) else ""
            if (file.exists() && !file.isFile) return FileVerbResult(false, "Profile file path is not a file.")
            val next = merge(oldText, field, value)
            if (!root.exists() && !root.mkdirs()) return FileVerbResult(false, "Profile workspace could not be created.")
            val tmp = File.createTempFile(".faraday-profile-", ".tmp", root)
            try {
                tmp.writeText(next, Charsets.UTF_8)
                if (!tmp.renameTo(file)) return FileVerbResult(false, "Profile could not be saved.")
            } finally { tmp.delete() }
            val actual = if (file.isFile) parse(file.readText(Charsets.UTF_8))[field] else null
            val verified = if (value.isEmpty()) actual == null else actual == value
            if (!verified) FileVerbResult(false, "Profile field $field could not be verified.")
            else FileVerbResult(true, "Profile field $field ${if (value.isEmpty()) "removed" else "set"} (read back).")
        }.getOrElse { FileVerbResult(false, "Profile could not be edited.") }
    }
}

object BundledScripts {
    data class Entry(val name: String, val description: String, val source: String)
    val entries: Map<String, Entry> = linkedMapOf(
        "echo_input" to Entry("echo_input", "Returns the provided input.", "return input();"),
        "sum_to" to Entry("sum_to", "Sums the integers from 1 through the input number.", "let n = input_number(); if (n > 1000) { return \"sum_to accepts numbers up to 1000\"; } if (n < 0) { return \"sum_to requires a non-negative number\"; } let i = 1; let total = 0; while (i <= n) { total = total + i; i = i + 1; } return total;"),
        "count_to" to Entry("count_to", "Logs integers from 1 through the input number.", "let n = input_number(); if (n > 100) { return \"count_to accepts numbers up to 100\"; } if (n < 0) { return \"count_to requires a non-negative number\"; } let i = 1; while (i <= n) { log(i); i = i + 1; } return i - 1;")
    )
    val NAMES: List<String> = entries.keys.toList()
    private val placeholder = Regex("\\{[a-z][a-z0-9_]*}")

    fun validate(script: String, input: String?): List<String> = buildList {
        if (!placeholder.matches(script) && script !in entries) add("script is not in the bundled registry")
        if (input != null && !placeholder.matches(input) && input.length > 1000) add("input exceeds 1000 characters")
    }

    fun run(name: String, input: String?): FileVerbResult {
        val entry = entries[name] ?: return FileVerbResult(false, "Unknown bundled script. Known scripts: ${NAMES.joinToString(", ")}.")
        val raw = input.orEmpty()
        if (raw.length > 1000) return FileVerbResult(false, "Bundled script input exceeds 1000 characters.")
        val host = ScriptHost(mapOf(
            "log" to ScriptHostFunction("log", 1..1) { args, emit -> emit(args[0].display() + "\n"); ScriptValue.Null },
            "input" to ScriptHostFunction("input", 0..0) { _, _ -> ScriptValue.Str(raw) },
            "input_number" to ScriptHostFunction("input_number", 0..0) { _, _ -> ScriptValue.Num(raw.toDoubleOrNull() ?: 0.0) }
        ))
        return when (val result = runScript(entry.source, host, ScriptLimits())) {
            is ScriptResult.Success -> {
                val output = buildString {
                    append(result.output.trimEnd('\n'))
                    val value = result.value.display()
                    if (value.isNotBlank()) { if (isNotEmpty()) append('\n'); append(value) }
                }.take(2000)
                FileVerbResult(true, output)
            }
            is ScriptResult.Denied -> FileVerbResult(false, "Script denied: ${result.reason}")
            is ScriptResult.Failed -> FileVerbResult(false, "Script failed: ${result.reason}")
            is ScriptResult.Killed -> FileVerbResult(false, "Script stopped: ${result.reason}")
            ScriptResult.Cancelled -> FileVerbResult(false, "Script was cancelled.")
        }
    }
}
