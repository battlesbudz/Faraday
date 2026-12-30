package com.battlesbudz.jarvis.v2.voice

/** Expands numbers, dates, times, currency and common abbreviations before lookup. */
internal object PiperTextNormalizer {
    fun normalize(text: String, french: Boolean): String {
        var value = text.replace('\u00a0', ' ').replace('’', '\'')
        value = expandCurrency(value, french)
        value = expandTimes(value, french)
        value = expandDates(value, french)
        value = expandOrdinals(value, french)
        value = expandNumbers(value, french)
        value = expandAbbreviations(value, french)
        return value.replace(Regex("\\s+"), " ").trim()
    }

    private fun expandCurrency(text: String, french: Boolean): String {
        val pattern = Regex("""([£$€])\s*([0-9]+(?:[.,][0-9]{1,2})?)|([0-9]+(?:[.,][0-9]{1,2})?)\s*([£$€])""")
        return pattern.replace(text) { match ->
            val symbol = match.groupValues[1].ifBlank { match.groupValues[4] }
            val amount = match.groupValues[2].ifBlank { match.groupValues[3] }.replace(',', '.')
            val parts = amount.split('.')
            val major = parts[0].toLong()
            val minor = parts.getOrNull(1)?.padEnd(2, '0')?.take(2)?.toInt() ?: 0
            currencyWords(symbol, major, minor, french)
        }
    }

    private fun currencyWords(symbol: String, major: Long, minor: Int, french: Boolean): String {
        val unit = when (symbol) {
            "£" -> if (french) "livres" else if (major == 1L) "pound" else "pounds"
            "$" -> if (french) "dollars" else if (major == 1L) "dollar" else "dollars"
            else -> if (french) "euros" else if (major == 1L) "euro" else "euros"
        }
        val fraction = when (symbol) {
            "£" -> if (french) "pence" else if (minor == 1) "penny" else "pence"
            else -> if (french) "centimes" else if (minor == 1) "cent" else "cents"
        }
        val spokenMajor = numberWords(major, french)
        return if (minor == 0) "$spokenMajor $unit" else "$spokenMajor $unit ${numberWords(minor.toLong(), french)} $fraction"
    }

    private fun expandTimes(text: String, french: Boolean): String =
        Regex("""\b([01]?\d|2[0-3])[:hH]([0-5]\d)\b""").replace(text) { match ->
            val hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].toInt()
            if (french) {
                if (minute == 0) "${numberWords(hour.toLong(), true)} heures"
                else "${numberWords(hour.toLong(), true)} heures ${numberWords(minute.toLong(), true)}"
            } else {
                val hour12 = when (hour) { 0 -> 12; in 13..23 -> hour - 12; else -> hour }
                val suffix = if (hour < 12) "AM" else "PM"
                if (minute == 0) "${numberWords(hour12.toLong(), false)} $suffix"
                else "${numberWords(hour12.toLong(), false)} ${numberWords(minute.toLong(), false)} $suffix"
            }
        }

    private fun expandDates(text: String, french: Boolean): String {
        val iso = Regex("""\b(\d{4})-(\d{2})-(\d{2})\b""")
        val dmy = Regex("""\b(\d{1,2})[/.](\d{1,2})[/.](\d{2,4})\b""")
        var value = iso.replace(text) { match ->
            dateWords(match.groupValues[3].toInt(), match.groupValues[2].toInt(), match.groupValues[1].toInt(), french)
        }
        value = dmy.replace(value) { match ->
            val first = match.groupValues[1].toInt()
            val second = match.groupValues[2].toInt()
            val year = match.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }
            if (french) dateWords(first, second, year, true) else dateWords(second, first, year, false)
        }
        return value
    }

    private fun dateWords(day: Int, month: Int, year: Int, french: Boolean): String {
        val monthName = months(french).getOrElse(month - 1) { month.toString() }
        return if (french) "${numberWords(day.toLong(), true)} $monthName ${numberWords(year.toLong(), true)}"
        else "${ordinalWords(day, false)} of $monthName ${numberWords(year.toLong(), false)}"
    }

    private fun expandOrdinals(text: String, french: Boolean): String =
        Regex("""\b(\d+)(st|nd|rd|th|er|e|ème)\b""", RegexOption.IGNORE_CASE).replace(text) { match ->
            ordinalWords(match.groupValues[1].toInt(), french)
        }

    private fun expandNumbers(text: String, french: Boolean): String =
        Regex("""\b\d+\b""").replace(text) { numberWords(it.value.toLong(), french) }

    private fun expandAbbreviations(text: String, french: Boolean): String {
        val replacements = if (french) FRENCH_ABBREV else ENGLISH_ABBREV
        var value = text
        for ((from, to) in replacements) {
            value = value.replace(Regex("""\b${Regex.escape(from)}\b""", RegexOption.IGNORE_CASE), to)
        }
        return value
    }

    internal fun numberWords(value: Long, french: Boolean): String =
        if (french) frenchNumber(value) else englishNumber(value)

    private fun ordinalWords(value: Int, french: Boolean): String {
        if (french) return if (value == 1) "premier" else "${frenchNumber(value.toLong())}ième"
        val special = mapOf(1 to "first", 2 to "second", 3 to "third", 5 to "fifth", 8 to "eighth", 9 to "ninth", 12 to "twelfth")
        special[value]?.let { return it }
        val base = englishNumber(value.toLong())
        return when {
            base.endsWith("y") -> base.dropLast(1) + "ieth"
            else -> base + "th"
        }
    }

    private fun englishNumber(value: Long): String {
        if (value < 0) return "minus ${englishNumber(-value)}"
        if (value < 20) return ENGLISH_SMALL[value.toInt()]
        if (value < 100) {
            val tens = ENGLISH_TENS[(value / 10).toInt()]
            val rest = (value % 10).toInt()
            return if (rest == 0) tens else "$tens ${ENGLISH_SMALL[rest]}"
        }
        if (value < 1000) {
            val rest = value % 100
            return if (rest == 0L) "${ENGLISH_SMALL[(value / 100).toInt()]} hundred"
            else "${ENGLISH_SMALL[(value / 100).toInt()]} hundred ${englishNumber(rest)}"
        }
        for ((scale, name) in listOf(1_000_000_000L to "billion", 1_000_000L to "million", 1_000L to "thousand")) {
            if (value >= scale) {
                val rest = value % scale
                val head = "${englishNumber(value / scale)} $name"
                return if (rest == 0L) head else "$head ${englishNumber(rest)}"
            }
        }
        return value.toString()
    }

    private fun frenchNumber(value: Long): String {
        if (value < 0) return "moins ${frenchNumber(-value)}"
        if (value < 17) return FRENCH_SMALL[value.toInt()]
        if (value < 20) return "dix ${FRENCH_SMALL[(value - 10).toInt()]}"
        if (value < 70) {
            val tens = FRENCH_TENS[(value / 10).toInt()]
            val rest = (value % 10).toInt()
            return when {
                rest == 0 -> tens
                rest == 1 -> "$tens et un"
                else -> "$tens ${FRENCH_SMALL[rest]}"
            }
        }
        if (value < 80) return if (value == 71L) "soixante et onze" else "soixante ${frenchNumber(value - 60)}"
        if (value < 100) return if (value == 80L) "quatre vingts" else "quatre vingt ${frenchNumber(value - 80)}"
        if (value < 1000) {
            val hundreds = (value / 100).toInt()
            val rest = value % 100
            val head = if (hundreds == 1) "cent" else "${FRENCH_SMALL[hundreds]} cent"
            return if (rest == 0L) if (hundreds > 1) "$head s" else head else "$head ${frenchNumber(rest)}"
        }
        if (value < 1_000_000) {
            val thousands = value / 1000
            val rest = value % 1000
            val head = if (thousands == 1L) "mille" else "${frenchNumber(thousands)} mille"
            return if (rest == 0L) head else "$head ${frenchNumber(rest)}"
        }
        val millions = value / 1_000_000
        val rest = value % 1_000_000
        val head = if (millions == 1L) "un million" else "${frenchNumber(millions)} millions"
        return if (rest == 0L) head else "$head ${frenchNumber(rest)}"
    }

    private fun months(french: Boolean) = if (french)
        listOf("janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre")
    else
        listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

    private val ENGLISH_SMALL = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
    )
    private val ENGLISH_TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val FRENCH_SMALL = listOf(
        "zéro", "un", "deux", "trois", "quatre", "cinq", "six", "sept", "huit", "neuf",
        "dix", "onze", "douze", "treize", "quatorze", "quinze", "seize"
    )
    private val FRENCH_TENS = listOf("", "", "vingt", "trente", "quarante", "cinquante", "soixante")
    private val ENGLISH_ABBREV = listOf(
        "mr" to "mister", "mrs" to "missus", "ms" to "miss", "dr" to "doctor", "st" to "saint",
        "jr" to "junior", "sr" to "senior", "vs" to "versus", "etc" to "et cetera",
        "am" to "AM", "pm" to "PM"
    )
    private val FRENCH_ABBREV = listOf(
        "m" to "monsieur", "mme" to "madame", "mlle" to "mademoiselle", "dr" to "docteur",
        "etc" to "et cetera"
    )
}
