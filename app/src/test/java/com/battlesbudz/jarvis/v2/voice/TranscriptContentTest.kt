package com.battlesbudz.jarvis.v2.voice
import org.junit.Assert.*
import org.junit.Test
class TranscriptContentTest {
    @Test fun knownSoundCaptionsCannotBecomeRequests() {
        listOf("(crying)", "[dramatic music]", "(breathing) [noise]", "[NO_SPEECH]", "♪♫", "(crying).", "[SOUND]").forEach {
            assertTrue(it, TranscriptContent.isSoundOnly(it))
        }
        assertEquals("", TranscriptContent.speech("[SOUND]"))
        assertFalse(VoiceTranscriptResolver.hasTranscript("[SOUND]"))
        // Unverified machine output fixture: punctuation-only decoded caption has no words.
        assertFalse(VoiceTranscriptResolver.hasTranscript("[ [ [ [ ["))
    }
    @Test fun preserveActualWordsAndUnrecognizedBrackets() {
        assertEquals("Can you hear me?", TranscriptContent.speech("[music] Can you hear me?"))
        assertEquals("I am crying", TranscriptContent.speech("I am crying"))
        assertEquals("(open Facebook)", TranscriptContent.speech("(open Facebook)"))
        assertFalse(TranscriptContent.isSoundOnly("Stop the music"))
        assertFalse(TranscriptContent.isSoundOnly("(crying) Help me"))
    }
    @Test fun compoundSoundCaptionsAreRemovedButSpokenWordsRemain() {
        listOf("(clicking)", "(muffled speaking)", "(buzzer buzzing)", "[background noise]", "(door slamming)").forEach {
            assertEquals(it, "", TranscriptContent.speech(it))
            assertTrue(it, TranscriptContent.isSoundOnly(it))
        }
        assertEquals("Tell me about the pyramids.", TranscriptContent.speech("(muffled speaking) (buzzer buzzing) Tell me about the pyramids."))
        assertEquals("Help me", TranscriptContent.speech("(crying) Help me"))
        assertEquals("I am crying", TranscriptContent.speech("I am crying"))
        assertEquals("(open Facebook)", TranscriptContent.speech("(open Facebook)"))
        assertFalse(TranscriptContent.isSoundOnly("[background noise] Tell me about the pyramids."))
    }
}
