package com.battlesbudz.jarvis.v2.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AudioRefusalStreamGateTest {
    @Test fun replacedRefusalOpeningNeverReachesDeliveryAndReplacementIsDeliveredWhole() {
        val delivered = mutableListOf<String>()
        val gate = AudioRefusalStreamGate(delivered::add)

        gate.accept("I cannot respond to the audio.")
        gate.accept(" Please provide the audio.")
        assertEquals(emptyList<String>(), delivered)

        gate.beginReplacement()
        val replacement = "Your name is not Justin Lee, as you have just stated. I apologize for the inaccuracy."
        gate.accept(replacement)
        gate.finish()

        val text = delivered.joinToString("")
        assertEquals(replacement, text)
        assertFalse(AudioAccessRefusal.isRefusal(text))
    }

    @Test fun ordinaryOpeningStreamsImmediately() {
        val delivered = mutableListOf<String>()
        val gate = AudioRefusalStreamGate(delivered::add)

        gate.accept("Your name is Justin.")

        assertEquals(listOf("Your name is Justin."), delivered)
    }
}
