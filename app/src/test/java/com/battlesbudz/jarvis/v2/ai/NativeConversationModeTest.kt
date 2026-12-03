package com.battlesbudz.jarvis.v2.ai

import org.junit.Assert.*
import org.junit.Test

class NativeConversationModeTest {
    @Test fun consecutiveToolsOffVoiceTurnsKeepCertifiedModeAndAllowDeltaShape() {
        val mode = NativeConversationMode.FIXED_PREFACE_VOICE
        assertTrue(nativeModeTransitionRequired(null, mode))
        assertFalse(nativeModeTransitionRequired(mode, mode))
        // The resident turn prompt is the bare audio instruction, not the preface-shaped seed.
        val bareInstruction = "Respond to the user's spoken request in the attached audio."
        assertNull(GemmaVoicePreface.userText(bareInstruction))
        assertFalse("same certified/live mode keeps the resident session", nativeModeTransitionRequired(mode, mode))
    }

    @Test fun everyTurnShapeHasOneTypedMode() {
        assertEquals(NativeConversationMode.DIRECT_AUDIO, certifiedModeForFixture(true, false))
        assertEquals(NativeConversationMode.DIRECT_AUDIO, certifiedModeForFixture(true, true))
        assertEquals(NativeConversationMode.ORDINARY_TEXT, certifiedModeForFixture(false, false))
        assertEquals(NativeConversationMode.TOOL_VOICE, certifiedModeForFixture(false, true))
    }

    @Test fun directAudioVerdictChangesNeverChangeNativeConversationMode() {
        val mode = certifiedModeForFixture(true, false)
        assertFalse(nativeModeTransitionRequired(mode, certifiedModeForFixture(true, true)))
        assertFalse(nativeModeTransitionRequired(mode, certifiedModeForFixture(true, false)))
    }

    @Test fun fiveTurnDirectAudioVerdictSequenceKeepsModeAndPromptAssemblyShapeStable() {
        val verdicts = listOf(false, false, true, false, true)
        var live: NativeConversationMode? = null
        verdicts.forEachIndexed { index, toolsAllowed ->
            val certified = certifiedModeForFixture(audio = true, tools = toolsAllowed)
            val transitioned = nativeModeTransitionRequired(live, certified)
            assertEquals(index == 0, transitioned)
            live = certified
            val request = com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST
            assertEquals("", GemmaVoicePreface.directAudioUserText(request))
            assertEquals(NativeConversationMode.DIRECT_AUDIO, live)
        }
    }

    private fun certifiedModeForFixture(audio: Boolean, tools: Boolean) =
        com.battlesbudz.jarvis.v2.conversation.certifiedModeForTurn(audio, tools)
}
