package com.battlesbudz.jarvis.v2.conversation

import org.junit.Assert.*
import org.junit.Test

class DirectAudioCaptionGateTest {
    private fun verdict(tools: Boolean = true, cold: Boolean = false) = FrontDoorVerdict(
        FrontDoorDecision("CHAT", .1, .1, .8, tools, false, true, false, false), cold, "classifier")

    @Test fun unverifiedMachineOutputNonwordFixturesNeverReachClassifier() = kotlinx.coroutines.runBlocking {
        val inputs = listOf("[ [ [ [ [ [ [ [ [ [", "[SOUND]", "")
        inputs.forEach { unverifiedMachineOutput ->
            var calls = 0
            val result = directAudioCaptionVerdict(unverifiedMachineOutput) { calls++; verdict() }
            assertEquals("unverified machine output: $unverifiedMachineOutput", 0, calls)
            assertEquals("caption_gate", result?.source)
            assertFalse(result?.toolsOffered ?: true)
            assertFalse(result?.actIntended ?: true)
        }
    }

    @Test fun absentCaptionRemainsNullButWordCaptionsPassVerbatim() = kotlinx.coroutines.runBlocking {
        var calls = 0
        assertNull(directAudioCaptionVerdict(null) { calls++; verdict() })
        assertEquals(0, calls)
        listOf("What's the capital of France?", "Yes").forEach { unverifiedMachineOutput ->
            val result = directAudioCaptionVerdict(unverifiedMachineOutput) { text ->
                calls++
                assertEquals(unverifiedMachineOutput, text)
                verdict(tools = false)
            }
            assertEquals("classifier", result?.source)
            assertFalse(result?.toolsOffered ?: true)
        }
        assertEquals(2, calls)
    }

    @Test fun coldDirectAudioVerdictDoesNotOfferTools() = kotlinx.coroutines.runBlocking {
        val result = directAudioCaptionVerdict("unverified machine words") { verdict(tools = true, cold = true) }
        assertFalse(result?.toolsOffered ?: true)
        assertTrue(result?.cold ?: false)
    }

    @Test fun generationKeepsCaptionGateVsAbsentVerdictAsymmetry() {
        val gated = kotlinx.coroutines.runBlocking {
            directAudioCaptionVerdict("[ [ [ [ [") { verdict() }
        }
        assertFalse(directAudioAllowsTools(gated))
        assertTrue(directAudioAllowsTools(null))
        assertFalse(directAudioAllowsTools(verdict(tools = true, cold = true)))
        assertEquals(com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO,
            certifiedModeForTurn(directAudio = true, toolsAllowed = directAudioAllowsTools(gated)))
        assertEquals(com.battlesbudz.jarvis.v2.ai.NativeConversationMode.DIRECT_AUDIO,
            certifiedModeForTurn(directAudio = true, toolsAllowed = directAudioAllowsTools(null)))
    }
}
