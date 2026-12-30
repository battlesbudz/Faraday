package com.battlesbudz.jarvis.v2.voice

import java.io.File

/** Loads a sherpa-onnx v2 lexicon (`word || phones`) and the Piper token table. */
internal object PiperLexicon {
    fun load(file: File): Map<String, List<String>> {
        val entries = linkedMapOf<String, List<String>>()
        file.forEachLine { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || "||" !in trimmed) return@forEachLine
            val word = trimmed.substringBefore("||").trim().lowercase()
            val phones = trimmed.substringAfter("||").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (word.isNotEmpty() && phones.isNotEmpty()) entries.putIfAbsent(word, phones)
        }
        return entries
    }

    fun loadTokens(file: File): Set<String> {
        val tokens = mutableSetOf<String>()
        file.forEachLine { line ->
            if (line.isEmpty()) return@forEachLine
            if (line[0] == ' ' && line.drop(1).trim().all { it.isDigit() }) {
                tokens += " "
                return@forEachLine
            }
            tokens += line.substringBeforeLast(" ")
        }
        return tokens
    }
}
