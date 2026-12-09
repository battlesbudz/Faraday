package com.battlesbudz.jarvis.v2.conversation

import org.junit.Assert.*
import org.junit.Test

class EarlyPrepMatchTest {
    @Test fun equalAfterNormalizationMatches() {
        assertTrue(EarlyPrepMatch.matches("  WHAT   time is it? ", "what time is it!"))
    }

    @Test fun punctuationAndCaseDifferencesMatch() {
        assertEquals("hello there", EarlyPrepMatch.normalize(" HELLO\nthere.,!? "))
        assertTrue(EarlyPrepMatch.matches("Hello there.", "HELLO THERE?"))
    }

    @Test fun oneToFourFillerWordsMayFollowPartial() {
        assertTrue(EarlyPrepMatch.matches("tell me something", "tell me something please thanks"))
        assertTrue(EarlyPrepMatch.matches("tell me something", "tell me something um uh ok now"))
    }

    @Test fun contentNegationDigitsLongTailAndNonPrefixDiverge() {
        assertFalse(EarlyPrepMatch.matches("tell me something", "tell me something tomorrow"))
        assertFalse(EarlyPrepMatch.matches("tell me something", "tell me something not"))
        assertFalse(EarlyPrepMatch.matches("tell me something", "tell me something 2"))
        assertFalse(EarlyPrepMatch.matches("tell me something", "tell me something please thanks okay now then"))
        assertFalse(EarlyPrepMatch.matches("tell me something", "tell me"))
        assertFalse(EarlyPrepMatch.matches("tell me something", "tell that something"))
    }
}
