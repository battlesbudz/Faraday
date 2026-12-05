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
        assertEquals(NativeConversationMode.DIRECT_AUDIO, certifiedModeForFixture(true, false).mode)
        assertEquals(NativeConversationMode.DIRECT_AUDIO, certifiedModeForFixture(true, true).mode)
        assertEquals(NativeConversationMode.ORDINARY_TEXT, certifiedModeForFixture(false, false).mode)
        assertEquals(NativeConversationMode.TOOL_VOICE, certifiedModeForFixture(false, true).mode)
    }

    @Test fun directAudioVerdictChangesNeverChangeNativeConversationMode() {
        val mode = certifiedModeForFixture(true, false).mode
        assertFalse(nativeModeTransitionRequired(mode, certifiedModeForFixture(true, true).mode))
        assertFalse(nativeModeTransitionRequired(mode, certifiedModeForFixture(true, false).mode))
    }

    @Test fun fiveTurnDirectAudioVerdictSequenceKeepsModeAndPromptAssemblyShapeStable() {
        val verdicts = listOf(false, false, true, false, true)
        var live: NativeConversationMode? = null
        verdicts.forEachIndexed { index, toolsAllowed ->
            val certified = certifiedModeForFixture(audio = true, tools = toolsAllowed)
            val transitioned = nativeModeTransitionRequired(live, certified.mode)
            assertEquals(index == 0, transitioned)
            live = certified.mode
            val request = com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST
            assertEquals("", GemmaVoicePreface.directAudioUserText(request))
            assertEquals(NativeConversationMode.DIRECT_AUDIO, live)
        }
    }

    @Test fun certifiedModeCarriesTurnFolderAndFolderChangesAreDistinctCertificates() {
        val chat = certifiedModeForFixture(true, false,
            com.battlesbudz.jarvis.v2.actions.ToolFolder.CHAT)
        val phone = certifiedModeForFixture(true, true,
            com.battlesbudz.jarvis.v2.actions.ToolFolder.PHONE)
        assertEquals(NativeConversationMode.DIRECT_AUDIO, chat.mode)
        assertEquals(com.battlesbudz.jarvis.v2.actions.ToolFolder.CHAT, chat.toolFolder)
        assertNotEquals(chat, phone)
    }

    private fun certifiedModeForFixture(audio: Boolean, tools: Boolean,
        folder: com.battlesbudz.jarvis.v2.actions.ToolFolder = com.battlesbudz.jarvis.v2.actions.ToolFolder.FAILOPEN_ALL) =
        com.battlesbudz.jarvis.v2.conversation.certifiedModeForTurn(audio, tools, folder)
}
