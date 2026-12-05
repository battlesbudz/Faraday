package com.battlesbudz.jarvis.v2.privilege

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class PairingScreenTest {
    @Test fun readNormalizesCodesAndRejectsAmbiguousValues() {
        assertEquals("123456", PairingScreen.read(listOf("123456")).code)
        assertEquals("123456", PairingScreen.read(listOf("123 456")).code)
        assertNull(PairingScreen.read(listOf("pairing dialog")).code)
        assertNull(PairingScreen.read(listOf("123456", "654321")).code)
    }

    @Test fun readFindsAnUnambiguousPortInTheSameWindow() {
        assertEquals(37123, PairingScreen.read(listOf("192.168.1.5:37123")).port)
        assertNull(PairingScreen.read(listOf("192.168.1.5:37123", "192.168.1.5:37124")).port)
        assertNull(PairingScreen.read(listOf("256.1.1.1:37123")).port)
        val reading = PairingScreen.read(listOf("123456", "192.168.0.12:37123"))
        assertEquals("192.168.0.12", reading.host)
        assertEquals(37123, reading.port)
        assertNull(PairingScreen.read(listOf("192.168.0.12:37123", "192.168.0.13:37123")).host)
        assertNull(PairingScreen.read(listOf("123456")).host)
        assertNull(PairingScreen.read(listOf("123456")).port)
        assertEquals(PairingScreenReading("123456", 37123, "192.168.1.5"), PairingScreen.read(listOf("123456", "192.168.1.5:37123")))
    }

    @Test fun attemptRequiresAnUnusedCodePortAndWaitingState() {
        val reading = PairingScreenReading("123456", 37123, "192.168.1.5")
        assertNull(PairingScreen.attempt(reading, true, true, setOf("123456")))
        assertNull(PairingScreen.attempt(reading, true, false, emptySet()))
        assertNull(PairingScreen.attempt(PairingScreenReading("123456", null, null), false, true, emptySet()))
        assertNotNull(PairingScreen.attempt(reading, false, true, emptySet()))
        assertEquals(PairingAttempt("123456", 37123, "192.168.1.5"), PairingScreen.attempt(reading, false, true, emptySet()))
    }

    @Test fun samsungPairingDialogWindowYieldsCodeHostAndPort() {
        val reading = PairingScreen.read(listOf(
            "Pair with device",
            "Wi-Fi pairing code",
            "454453",
            "IP address & Port",
            "192.168.1.90:46303",
            "Cancel",
        ))
        assertEquals(PairingScreenReading("454453", 46303, "192.168.1.90"), reading)
        assertEquals(
            PairingAttempt("454453", 46303, "192.168.1.90"),
            PairingScreen.attempt(reading, pairingPortKnown = false, waitingToPair = true, tried = emptySet()),
        )
    }

    @Test fun wirelessDebuggingPageWindowAloneYieldsNoAttempt() {
        val reading = PairingScreen.read(listOf(
            "Wireless debugging",
            "On",
            "Device name",
            "Justin's Z Fold6",
            "IP address & Port",
            "192.168.1.90:33831",
            "Pair device with pairing code",
        ))
        assertNull(reading.code)
        assertNull(PairingScreen.attempt(reading, pairingPortKnown = false, waitingToPair = true, tried = emptySet()))
    }
}
