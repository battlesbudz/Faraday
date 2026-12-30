package com.battlesbudz.jarvis.v2.voice

import java.io.File

/**
 * On-device Piper frontend. sherpa-onnx 2.x skips lexicon misses, so every
 * speakable token is resolved here before synthesis.
 */
internal class PiperPronouncer(
    private val lexicon: Map<String, List<String>>,
    private val tokens: Set<String>,
    private val french: Boolean
) {
    fun phonemeCodepoints(text: String): IntArray {
        val normalized = PiperTextNormalizer.normalize(text, french)
        val phones = mutableListOf<String>()
        val word = StringBuilder()
        fun flush() {
            if (word.isEmpty()) return
            phones += pronounce(word.toString())
            word.clear()
        }
        for (ch in normalized) {
            if (ch.isLetter() || ch == '\'' || ch == '-') word.append(ch)
            else {
                flush()
                val mark = ch.toString()
                if (mark in tokens) phones += mark
                else if (ch.isWhitespace() && " " in tokens) phones += " "
            }
        }
        flush()
        val codepoints = phones.flatMap { phone -> phone.map { it.code } }
            .filter { code -> code.toChar().toString() in tokens }
            .toIntArray()
        return if (codepoints.isEmpty()) fallbackSilence() else codepoints
    }

    internal fun pronounce(raw: String): List<String> {
        val word = raw.lowercase().trim('\'', '-')
        if (word.isEmpty()) return emptyList()
        lexicon[word]?.let { return valid(it) }
        contractions(word)?.let { return it }
        if (word.contains('-')) {
            return word.split('-').filter { it.isNotEmpty() }.flatMap { pronounce(it) + listOfNotNull(space()) }
                .dropLastWhile { it == " " }
        }
        return valid(if (french) frenchG2p(word) else englishG2p(word)).ifEmpty { spell(word) }
    }

    private fun contractions(word: String): List<String>? {
        val expansions = if (french) FRENCH_CONTRACTIONS else ENGLISH_CONTRACTIONS
        val expanded = expansions[word] ?: return null
        return expanded.split(' ').flatMap { pronounce(it) + listOfNotNull(space()) }.dropLast(1)
    }

    private fun englishG2p(word: String): List<String> {
        val phones = mutableListOf("ˈ")
        var i = 0
        val w = word.lowercase()
        while (i < w.length) {
            val rest = w.substring(i)
            val digraph = ENGLISH_DIGRAPHS.firstOrNull { rest.startsWith(it.first) }
            if (digraph != null) {
                phones += digraph.second
                i += digraph.first.length
            } else {
                phones += ENGLISH_LETTERS[w[i]] ?: emptyList()
                i++
            }
        }
        return phones
    }

    private fun frenchG2p(word: String): List<String> {
        val phones = mutableListOf<String>()
        var i = 0
        val w = word.lowercase()
        while (i < w.length) {
            val rest = w.substring(i)
            val digraph = FRENCH_DIGRAPHS.firstOrNull { rest.startsWith(it.first) }
            if (digraph != null) {
                phones += digraph.second
                i += digraph.first.length
            } else {
                phones += FRENCH_LETTERS[w[i]] ?: emptyList()
                i++
            }
        }
        return phones
    }

    private fun spell(word: String): List<String> {
        val phones = mutableListOf<String>()
        for (ch in word) {
            val name = if (french) FRENCH_LETTER_NAMES[ch] else ENGLISH_LETTER_NAMES[ch]
            if (name != null) {
                phones += pronounce(name)
                space()?.let { phones += it }
            }
        }
        return phones.dropLastWhile { it == " " }
    }

    private fun valid(phones: List<String>) = phones.filter { phone -> phone.all { it.toString() in tokens } }
    private fun space() = " ".takeIf { it in tokens }
    private fun fallbackSilence() = if (" " in tokens) intArrayOf(' '.code) else intArrayOf()

    companion object {
        fun fromDirectory(directory: File, french: Boolean): PiperPronouncer {
            val lexiconName = if (french) "lexicon-fr.txt" else "lexicon-en-gb.txt"
            return PiperPronouncer(
                PiperLexicon.load(File(directory, lexiconName)),
                PiperLexicon.loadTokens(File(directory, "tokens.txt")),
                french
            )
        }

        private val ENGLISH_CONTRACTIONS = mapOf(
            "i'm" to "i am", "you're" to "you are", "he's" to "he is", "she's" to "she is",
            "it's" to "it is", "we're" to "we are", "they're" to "they are", "that's" to "that is",
            "there's" to "there is", "don't" to "do not", "doesn't" to "does not", "didn't" to "did not",
            "can't" to "cannot", "won't" to "will not", "isn't" to "is not", "aren't" to "are not",
            "wasn't" to "was not", "weren't" to "were not", "haven't" to "have not", "hasn't" to "has not",
            "hadn't" to "had not", "couldn't" to "could not", "shouldn't" to "should not",
            "wouldn't" to "would not", "let's" to "let us", "I've" to "i have", "i've" to "i have",
            "you've" to "you have", "we've" to "we have", "they've" to "they have", "I'll" to "i will",
            "i'll" to "i will", "you'll" to "you will", "we'll" to "we will"
        )
        private val FRENCH_CONTRACTIONS = mapOf(
            "j'ai" to "je ai", "c'est" to "ce est", "n'est" to "ne est", "qu'il" to "que il",
            "d'un" to "de un", "l'on" to "le on", "s'il" to "si il"
        )
        private val ENGLISH_DIGRAPHS = listOf(
            "tion" to listOf("ʃ", "ə", "n"), "ough" to listOf("ə", "ʊ"), "augh" to listOf("ɔ", "ː"),
            "igh" to listOf("a", "ɪ"), "ch" to listOf("t", "ʃ"), "sh" to listOf("ʃ"), "th" to listOf("θ"),
            "ph" to listOf("f"), "wh" to listOf("w"), "ck" to listOf("k"), "ng" to listOf("ŋ"),
            "qu" to listOf("k", "w"), "ee" to listOf("i", "ː"), "oo" to listOf("u", "ː"),
            "ea" to listOf("i", "ː"), "ai" to listOf("e", "ɪ"), "ay" to listOf("e", "ɪ"),
            "oa" to listOf("ə", "ʊ"), "ow" to listOf("a", "ʊ"), "oy" to listOf("ɔ", "ɪ"),
            "oi" to listOf("ɔ", "ɪ"), "ou" to listOf("a", "ʊ")
        )
        private val ENGLISH_LETTERS = mapOf(
            'a' to listOf("æ"), 'b' to listOf("b"), 'c' to listOf("k"), 'd' to listOf("d"),
            'e' to listOf("ɛ"), 'f' to listOf("f"), 'g' to listOf("ɡ"), 'h' to listOf("h"),
            'i' to listOf("ɪ"), 'j' to listOf("d", "ʒ"), 'k' to listOf("k"), 'l' to listOf("l"),
            'm' to listOf("m"), 'n' to listOf("n"), 'o' to listOf("ɒ"), 'p' to listOf("p"),
            'q' to listOf("k"), 'r' to listOf("ɹ"), 's' to listOf("s"), 't' to listOf("t"),
            'u' to listOf("ʌ"), 'v' to listOf("v"), 'w' to listOf("w"), 'x' to listOf("k", "s"),
            'y' to listOf("i"), 'z' to listOf("z")
        )
        private val FRENCH_DIGRAPHS = listOf(
            "eau" to listOf("o"), "ain" to listOf("ɛ", "̃"), "ein" to listOf("ɛ", "̃"),
            "oin" to listOf("w", "ɛ", "̃"), "tion" to listOf("s", "j", "ɔ", "̃"),
            "ch" to listOf("ʃ"), "ph" to listOf("f"), "gn" to listOf("ɲ"), "qu" to listOf("k"),
            "ou" to listOf("u"), "oi" to listOf("w", "a"), "ai" to listOf("ɛ"), "ei" to listOf("ɛ"),
            "au" to listOf("o"), "eu" to listOf("ø"), "an" to listOf("ɑ", "̃"), "en" to listOf("ɑ", "̃"),
            "on" to listOf("ɔ", "̃"), "un" to listOf("œ", "̃"), "in" to listOf("ɛ", "̃")
        )
        private val FRENCH_LETTERS = mapOf(
            'a' to listOf("a"), 'b' to listOf("b"), 'c' to listOf("k"), 'd' to listOf("d"),
            'e' to listOf("ə"), 'f' to listOf("f"), 'g' to listOf("ɡ"), 'h' to emptyList(),
            'i' to listOf("i"), 'j' to listOf("ʒ"), 'k' to listOf("k"), 'l' to listOf("l"),
            'm' to listOf("m"), 'n' to listOf("n"), 'o' to listOf("ɔ"), 'p' to listOf("p"),
            'q' to listOf("k"), 'r' to listOf("ʁ"), 's' to listOf("s"), 't' to listOf("t"),
            'u' to listOf("y"), 'v' to listOf("v"), 'w' to listOf("w"), 'x' to listOf("k", "s"),
            'y' to listOf("i"), 'z' to listOf("z"),
            'à' to listOf("a"), 'â' to listOf("ɑ"), 'ä' to listOf("a"),
            'é' to listOf("e"), 'è' to listOf("ɛ"), 'ê' to listOf("ɛ"), 'ë' to listOf("ɛ"),
            'î' to listOf("i"), 'ï' to listOf("i"), 'ô' to listOf("o"), 'ö' to listOf("ɔ"),
            'ù' to listOf("y"), 'û' to listOf("y"), 'ü' to listOf("y"),
            'ç' to listOf("s"), 'œ' to listOf("œ"), 'æ' to listOf("e")
        )
        private val ENGLISH_LETTER_NAMES = mapOf(
            'a' to "ay", 'b' to "bee", 'c' to "see", 'd' to "dee", 'e' to "ee", 'f' to "ef",
            'g' to "gee", 'h' to "aitch", 'i' to "eye", 'j' to "jay", 'k' to "kay", 'l' to "el",
            'm' to "em", 'n' to "en", 'o' to "oh", 'p' to "pee", 'q' to "cue", 'r' to "ar",
            's' to "ess", 't' to "tee", 'u' to "you", 'v' to "vee", 'w' to "doubleyou",
            'x' to "ex", 'y' to "why", 'z' to "zed"
        )
        private val FRENCH_LETTER_NAMES = mapOf(
            'a' to "a", 'b' to "bé", 'c' to "cé", 'd' to "dé", 'e' to "e", 'f' to "effe",
            'g' to "gé", 'h' to "ache", 'i' to "i", 'j' to "ji", 'k' to "ka", 'l' to "elle",
            'm' to "emme", 'n' to "enne", 'o' to "o", 'p' to "pé", 'q' to "ku", 'r' to "erre",
            's' to "esse", 't' to "té", 'u' to "u", 'v' to "vé", 'w' to "doublevé",
            'x' to "ixe", 'y' to "i grec", 'z' to "zède"
        )
    }
}
