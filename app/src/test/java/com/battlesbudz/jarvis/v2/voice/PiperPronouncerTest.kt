package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PiperPronouncerTest {
    private val englishTokens = loadTokens("tokens-en.txt")
    private val frenchTokens = loadTokens("tokens-fr.txt")
    private val english = PiperPronouncer(loadLexicon("lexicon-en-gb.txt"), englishTokens, french = false)
    private val french = PiperPronouncer(loadLexicon("lexicon-fr.txt"), frenchTokens, french = true)

    @Test fun englishNamesAndInventedWordsAreNeverDropped() {
        for (word in listOf("Faraday", "Andrea", "Battles", "Budz", "Nathaniel", "Sophia", "zorblax")) {
            val phones = english.pronounce(word)
            assertTrue("$word produced no phones", phones.isNotEmpty())
            assertTrue("$word used unknown tokens: $phones", phones.all { phone -> phone.all { it.toString() in englishTokens } })
        }
        assertEquals(listOf("ˈ", "f", "æ", "ɹ", "ə", "d", "e", "ɪ"), english.pronounce("Faraday"))
    }

    @Test fun frenchAccentedWordsAndNamesAreNeverDropped() {
        for (word in listOf("Faraday", "Andrea", "français", "être", "où", "garçon", "zorblax")) {
            val phones = french.pronounce(word)
            assertTrue("$word produced no phones", phones.isNotEmpty())
            assertTrue("$word used unknown tokens: $phones", phones.all { phone -> phone.all { it.toString() in frenchTokens } })
        }
        assertTrue(french.pronounce("français").contains("ʁ"))
    }

    @Test fun contractionsAndNormalizationStaySpeakable() {
        assertTrue(english.pronounce("don't").isNotEmpty())
        assertTrue(english.phonemeCodepoints("It's 3:15 on 2026-12-30 and costs £4.50.").isNotEmpty())
        assertTrue(french.phonemeCodepoints("C'est 15h30 le 30/12/2026 et cela coûte 4,50 €.").isNotEmpty())
        assertEquals("three pounds fifty pence", PiperTextNormalizer.normalize("£3.50", french = false).replace(" and ", " "))
        assertTrue(PiperTextNormalizer.normalize("21", french = false).contains("twenty"))
        assertTrue(PiperTextNormalizer.normalize("21", french = true).contains("vingt"))
        assertTrue(PiperTextNormalizer.normalize("Dr Smith", french = false).contains("doctor"))
    }

    @Test fun everyGeneratedPhoneExistsInThePinnedTokenTable() {
        val englishLexicon = loadLexicon("lexicon-en-gb.txt")
        val frenchLexicon = loadLexicon("lexicon-fr.txt")
        for ((word, phones) in englishLexicon) {
            assertTrue("$word has invalid phones $phones", phones.all { phone -> phone.all { it.toString() in englishTokens } })
        }
        for ((word, phones) in frenchLexicon) {
            assertTrue("$word has invalid phones $phones", phones.all { phone -> phone.all { it.toString() in frenchTokens } })
        }
        assertFalse(englishLexicon.keys.any { it.contains("espeak-ng") || it.contains("piper-phonemize") })
        assertFalse(frenchLexicon.keys.any { it.contains("espeak-ng") || it.contains("piper-phonemize") })
    }

    private fun loadLexicon(name: String) = PiperLexicon.load(asset(name))
    private fun loadTokens(name: String) = PiperLexicon.loadTokens(asset(name))
    private fun asset(name: String): File {
        val candidates = listOf(
            File("src/main/assets/voice/$name"),
            File("app/src/main/assets/voice/$name"),
            File("/workspace/app/src/main/assets/voice/$name"),
            File("src/test/resources/voice/$name"),
            File("app/src/test/resources/voice/$name"),
            File("/workspace/app/src/test/resources/voice/$name"),
        )
        return candidates.first { it.isFile }
    }
}
