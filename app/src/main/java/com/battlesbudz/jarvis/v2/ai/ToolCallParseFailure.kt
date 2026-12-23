package com.battlesbudz.jarvis.v2.ai

import org.json.JSONObject

/**
 * Classification of native function-call parse failures.
 *
 * LiteRT-LM parses the model's tool-call block inside the native engine. A
 * malformed block (for example a duplicated argument value) never reaches
 * app code as a [ToolCall]: the SDK aborts the generation and delivers a
 * LiteRtLmJniException through the message callback's onError, with a
 * message of the form "Failed to parse tool calls from code block:
 * call:<name>{...}". That exception is a generation failure, not a model
 * load failure, and callers must be able to tell the two apart from the
 * exception chain alone, without depending on native classes.
 */
object ToolCallParseFailure {
    private const val PARSE_MARKER = "Failed to parse tool calls"

    /** True when any exception in the cause chain is the SDK's tool-call parse rejection. */
    fun isFailure(error: Throwable?): Boolean {
        var current = error
        val seen = HashSet<Throwable>()
        while (current != null && seen.add(current)) {
            if (current.message?.contains(PARSE_MARKER) == true) return true
            current = current.cause
        }
        return false
    }

    /** The raw `call:...` block the SDK rejected, when its message carries one. */
    fun rawCallText(error: Throwable?): String? {
        var current = error
        val seen = HashSet<Throwable>()
        while (current != null && seen.add(current)) {
            val message = current.message
            if (message != null && message.contains(PARSE_MARKER)) {
                val start = message.indexOf("call:")
                if (start >= 0) {
                    val end = balancedCallEnd(message, start) ?: return null
                    val suffix = message.substring(end)
                    if (suffix.isNotEmpty() && !suffix.first().isWhitespace() && suffix.first() != '|') return null
                    if (suffix.trim().removePrefix("|").trimStart().startsWith("call:")) return null
                    return message.substring(start, end)
                }
            }
            current = current.cause
        }
        return null
    }

    private fun balancedCallEnd(text: String, start: Int): Int? {
        val delimiter = "<|\"|>"
        var inString = false
        var depth = 0
        var opened = false
        var index = start
        var stringStart = -1
        var lastStringEnd = -1
        var lastStringValue: String? = null
        while (index < text.length) {
            if (text.startsWith(delimiter, index)) {
                if (inString) {
                    lastStringValue = text.substring(stringStart, index)
                    lastStringEnd = index + delimiter.length
                    inString = false
                } else if (lastStringValue == null || lastStringEnd < 0 ||
                    text.substring(lastStringEnd, index) != lastStringValue ||
                    !delimiterIsFollowedByValueEnd(text, index + delimiter.length)) {
                    // After a duplicated value, its final delimiter follows that value and the closing brace.
                    inString = true
                    stringStart = index + delimiter.length
                } else {
                    lastStringValue = null
                }
                index += delimiter.length
                continue
            }
            if (!inString) {
                when (text[index]) {
                    '{' -> { depth++; opened = true }
                    '}' -> {
                        if (!opened || depth == 0) return null
                        depth--
                        if (depth == 0) return index + 1
                    }
                }
            }
            index++
        }
        return null
    }

    private fun delimiterIsFollowedByValueEnd(text: String, from: Int): Boolean {
        var index = from
        while (index < text.length && text[index].isWhitespace()) index++
        return index < text.length && (text[index] == ',' || text[index] == '}')
    }
}

/**
 * Tolerant salvage for the one malformation class observed on device: a
 * string argument value emitted twice in a row inside a single call, e.g.
 * `call:open_app{app:<|"|>Facebook<|"|>Facebook<|"|>}`.
 *
 * The parser accepts exactly the Gemma function-call shape
 * `call:<name>{<key>:<value>,...}` where string values are wrapped in the
 * `<|"|>` delimiter and other values are bare literals. The single tolerated
 * defect is one duplicated string segment: after a complete
 * `<|"|>value<|"|>`, an immediate repeat of the same value followed by the
 * closing delimiter is dropped. Anything else malformed — truncation,
 * unknown structure, a different duplication, extra trailing text — yields
 * null, and the caller falls back to regenerating without tools. A salvaged
 * call is only a candidate: the caller must still validate it against the
 * tool schema (strict decode plus the mode's tool guard) before it may run
 * through the normal approval/execution path.
 */
object MalformedToolCallSalvage {
    private const val DELIMITER = "<|\"|>"

    fun salvage(error: Throwable?): ToolCall? {
        val raw = ToolCallParseFailure.rawCallText(error) ?: return null
        return parse(raw)
    }

    /** Parses one raw `call:...` block, or null when it is not salvageable. */
    fun parse(raw: String): ToolCall? {
        val text = raw.trim()
        if (!text.startsWith("call:")) return null
        var index = "call:".length
        val nameStart = index
        while (index < text.length && (text[index].isLetterOrDigit() || text[index] == '_')) index++
        if (index == nameStart) return null
        val name = text.substring(nameStart, index)
        index = skipWhitespace(text, index)
        if (index >= text.length || text[index] != '{') return null
        index++
        val arguments = JSONObject()
        index = skipWhitespace(text, index)
        if (index < text.length && text[index] == '}') {
            index++
            return if (skipWhitespace(text, index) == text.length) ToolCall(name, arguments.toString()) else null
        }
        while (true) {
            index = skipWhitespace(text, index)
            val keyStart = index
            while (index < text.length && (text[index].isLetterOrDigit() || text[index] == '_')) index++
            if (index == keyStart) return null
            val key = text.substring(keyStart, index)
            if (arguments.has(key)) return null
            index = skipWhitespace(text, index)
            if (index >= text.length || text[index] != ':') return null
            index++
            index = skipWhitespace(text, index)
            if (text.startsWith(DELIMITER, index)) {
                index += DELIMITER.length
                val valueEnd = text.indexOf(DELIMITER, index)
                if (valueEnd < 0) return null
                val value = text.substring(index, valueEnd)
                index = valueEnd + DELIMITER.length
                // The tolerated defect: the same value repeated once as its
                // own segment immediately after the complete value. Drop the
                // repeat; a second repeat or a different segment is not
                // salvageable and fails at the separator check below.
                if (value.isNotEmpty() && text.startsWith(value, index) &&
                    text.startsWith(DELIMITER, index + value.length)) {
                    index += value.length + DELIMITER.length
                }
                arguments.put(key, value)
            } else {
                val valueStart = index
                while (index < text.length && text[index] != ',' && text[index] != '}') index++
                val literal = text.substring(valueStart, index).trim()
                if (literal.isEmpty() || literal.any { it == '{' || it == '"' }) return null
                arguments.put(key, literal)
            }
            index = skipWhitespace(text, index)
            if (index >= text.length) return null
            when (text[index]) {
                ',' -> index++
                '}' -> {
                    index++
                    return if (skipWhitespace(text, index) == text.length) {
                        ToolCall(name, arguments.toString())
                    } else null
                }
                else -> return null
            }
        }
    }

    private fun skipWhitespace(text: String, from: Int): Int {
        var index = from
        while (index < text.length && text[index].isWhitespace()) index++
        return index
    }
}

/** Bounded repair for a single SDK tool-call block. Schema checks remain the caller's job. */
object ToolCallHarness {
    sealed class Result {
        data class Repaired(val call: ToolCall, val repairs: List<String>) : Result()
        data class Rejected(val reason: String) : Result()
    }

    fun repair(error: Throwable?): Result {
        val raw = ToolCallParseFailure.rawCallText(error)
        if (raw == null) return Result.Rejected("The tool call could not be read as one complete call, so nothing ran.")
        val result = repair(raw)
        val hadSdkSuffix = generateSequence(error) { it.cause }.any { it.message?.contains(" | full response:") == true }
        return if (hadSdkSuffix && result is Result.Repaired) result.copy(repairs = (result.repairs + "ignored SDK trailing text").distinct()) else result
    }

    fun repair(raw: String): Result {
        val text = raw.trim()
        val nameMatch = Regex("^call:\\s*([A-Za-z0-9_]+)").find(text)
        val name = nameMatch?.groupValues?.getOrNull(1)
        fun rejected(problem: String) = Result.Rejected("The tool call${name?.let { " for $it" } ?: ""} $problem, so nothing ran.")
        if (text.count { it == '{' } == 0 || text.count { it == '}' } == 0 || text.count { it == '{' } != text.count { it == '}' })
            return rejected("was cut off before it finished")
        if (name.isNullOrBlank()) return rejected("has no tool name")
        if (Regex("\\bcall:").findAll(text).count() > 1) return rejected("contains a second tool call")
        val start = text.indexOf('{')
        if (start < 0 || !text.endsWith("}")) return rejected("contains extra structure")
        val body = text.substring(start + 1, text.length - 1)
        val args = JSONObject()
        val repairs = mutableListOf<String>()
        var i = 0
        fun ws() { while (i < body.length && body[i].isWhitespace()) i++ }
        ws()
        while (i < body.length) {
            val keyStart = i
            while (i < body.length && (body[i].isLetterOrDigit() || body[i] == '_')) i++
            if (keyStart == i) return rejected("has unknown argument structure")
            val key = body.substring(keyStart, i)
            if (args.has(key)) return rejected("contains duplicate key $key")
            ws(); if (i >= body.length || body[i] != ':') return rejected("has unknown argument structure")
            i++; ws()
            val value: String
            if (body.startsWith("<|\"|>", i)) {
                i += 5
                val close = body.indexOf("<|\"|>", i)
                if (close < 0) return rejected("has an unterminated string")
                value = body.substring(i, close); i = close + 5
                if (value.contains('{') || value.contains('}')) repairs += "kept braces inside a delimited value"
                if (value.isNotEmpty() && body.startsWith(value, i) && body.startsWith("<|\"|>", i + value.length)) {
                    i += value.length + 5; repairs += "removed duplicated string value"
                }
            } else if (i < body.length && body[i] == '"') {
                i++; val out = StringBuilder(); var closed = false
                while (i < body.length) {
                    val c = body[i++]
                    if (c == '"') { closed = true; break }
                    if (c == '\\' && i < body.length) out.append(body[i++]) else out.append(c)
                }
                if (!closed) return rejected("has an unterminated string")
                value = out.toString(); repairs += "accepted a double-quoted string"
            } else {
                val v = i
                while (i < body.length && body[i] != ',' && body[i] != '}') i++
                value = body.substring(v, i).trim()
                if (value.isEmpty() || value.contains('{')) return rejected("has unknown argument structure")
            }
            args.put(key, value); ws()
            if (i == body.length) break
            if (body[i] == ',') {
                i++; ws()
                if (i == body.length) { repairs += "removed trailing comma"; break }
                continue
            }
            return rejected("has unknown argument structure")
        }
        if (Regex("call:\\s").containsMatchIn(text) || Regex("\\s+[:{},]|[:{},]\\s+").containsMatchIn(text)) repairs += "normalized whitespace"
        return Result.Repaired(ToolCall(name, args.toString()), repairs.distinct())
    }

    fun validate(call: ToolCall, decode: (ToolCall) -> Boolean): Result =
        if (decode(call)) Result.Repaired(call, emptyList())
        else Result.Rejected("The tool call for ${call.name} had unsupported arguments, so nothing ran.")
}
