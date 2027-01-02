package com.battlesbudz.faraday.pendant

import com.battlesbudz.faraday.pendant.codec.OpusCodec
import com.battlesbudz.faraday.pendant.gesture.PendantAction
import com.battlesbudz.faraday.pendant.gesture.PendantGesturePolicy
import com.battlesbudz.faraday.pendant.meter.ThroughputGapMeter
import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import com.battlesbudz.faraday.pendant.protocol.PendantGesture
import com.battlesbudz.faraday.pendant.session.PendantSession
import com.battlesbudz.faraday.pendant.transport.FakePendantTransport
import com.battlesbudz.faraday.pendant.transport.TcpPendantTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sin

class OrbitalProtocolTest {
    @Test fun audioRoundTripKeepsSequenceAndPayload() {
        val opus = byteArrayOf(1, 2, 3, 4)
        val packet = OrbitalProtocol.audioPacket(9, 40, opus)
        val parsed = OrbitalProtocol.parseAudio(packet)
        assertEquals(9, parsed.seq)
        assertEquals(40, parsed.timestampMs)
        assertTrue(parsed.opus.contentEquals(opus))
    }

    @Test fun nineGesturesAreNamed() {
        assertEquals(10, PendantGesture.entries.size)
        assertEquals(PendantGesture.LIFT_TO_WAKE, PendantGesture.fromCode(0x01))
        assertEquals(PendantGesture.COVER_TO_SILENCE, PendantGesture.fromCode(0x0A))
    }

    @Test fun approveTouchMapsToApprove() {
        val action = PendantGesturePolicy.actionFor(
            com.battlesbudz.faraday.pendant.protocol.PendantEvent(OrbitalProtocol.EVENT_TOUCH, OrbitalProtocol.TOUCH_APPROVE, 0),
        )
        assertEquals(PendantAction.APPROVE, action)
    }
}

class ThroughputGapMeterTest {
    @Test fun gapOver100MsIsRecorded() {
        var now = 0L
        val meter = ThroughputGapMeter { now }
        meter.reset()
        meter.onPacket(70)
        now = 20
        meter.onPacket(70)
        now = 150
        meter.onPacket(70)
        assertEquals(130, meter.longestGapMs)
        assertTrue(meter.snapshot().kbps > 0)
    }
}

class FakePendantSessionTest {
    @Test fun helloStartMicAndDecodeTone() = runBlocking {
        val fake = FakePendantTransport()
        val session = PendantSession(fake)
        session.connect()
        delay(20)
        assertEquals(2, session.hello?.protocolVersion)
        session.startMic()
        val codec = OpusCodec()
        val pcm = ShortArray(OrbitalProtocol.FRAME_SAMPLES) { i -> (sin(i / 8.0) * 4000).toInt().toShort() }
        val opus = codec.encode(pcm)
        fake.emitMic(OrbitalProtocol.audioPacket(1, 20, opus))
        delay(20)
        assertTrue(session.meter.packets >= 1)
        session.disconnect()
    }

    @Test fun uiOpcodesAndApprovalPromptStaySeparate() = runBlocking {
        val fake = FakePendantTransport()
        val session = PendantSession(fake)
        session.connect()
        session.showApproval(1, "Send the message?")
        session.sendUserCaption("what time is it")
        session.sendReplyCaption("It is noon.")
        session.clearCard()
        session.syncTime(1_700_000_000, -300)
        val approval = fake.writtenControl.map { OrbitalProtocol.parseControl(it) }
            .first { it.first == OrbitalProtocol.OP_SHOW_APPROVAL }
        assertEquals("Send the message?", approval.second.copyOfRange(2, approval.second.size).toString(Charsets.UTF_8))
        val display = fake.writtenDisplay.map { OrbitalProtocol.parseDisplay(it) }
            .first { it.first == OrbitalProtocol.SCREEN_APPROVAL }
        assertEquals("Send the message?", display.second)
        assertTrue(fake.writtenControl.any { OrbitalProtocol.parseControl(it).first == OrbitalProtocol.OP_CLEAR_CARD })
        assertTrue(fake.writtenControl.any { OrbitalProtocol.parseControl(it).first == OrbitalProtocol.OP_REPLY_CAPTION })
        session.disconnect()
    }

    @Test fun reconnectAfterDrop() = runBlocking {
        val fake = FakePendantTransport()
        val session = PendantSession(fake)
        session.connect()
        fake.drop()
        assertTrue(session.reconnect())
        session.disconnect()
    }
}

class FirmwareLoopbackTest {
    @Test fun firmwareControlHandlerAnswersHelloOverLoopback() = runBlocking {
        val root = File("../firmware").canonicalFile
        val binary = File("/tmp/orbital-firmware-loopback")
        val build = ProcessBuilder(
            "gcc", "-I", File(root, "main").path,
            File(root, "host/loopback_main.c").path,
            File(root, "main/orbital_control.c").path,
            "-o", binary.path,
        ).redirectErrorStream(true).start()
        val log = build.inputStream.bufferedReader().readText()
        assertEquals(log, 0, build.waitFor())
        val process = ProcessBuilder(binary.path, "17821").start()
        try {
            delay(200)
            val session = PendantSession(TcpPendantTransport("127.0.0.1", 17821))
            session.connect()
            delay(200)
            assertEquals(2, session.hello?.protocolVersion)
            session.disconnect()
        } finally {
            process.destroy()
        }
    }
}

class SimulatorProtocolTest {
    @Test fun simulatorStreamsMicPacketsToTcpTransport() = runBlocking {
        val python = listOf("python3", "python").first { cmd ->
            runCatching { ProcessBuilder(cmd, "--version").start().waitFor() == 0 }.getOrDefault(false)
        }
        val sim = File("../simulator/orbital_pendant_sim.py").canonicalFile
        val port = 17811
        val process = ProcessBuilder(python, sim.path, "--port", port.toString())
            .directory(sim.parentFile)
            .redirectErrorStream(true)
            .start()
        try {
            delay(400)
            val transport = TcpPendantTransport("127.0.0.1", port)
            val session = PendantSession(transport)
            session.connect()
            session.startMic()
            val deadline = System.currentTimeMillis() + 3_000
            while (session.meter.packets < 5 && System.currentTimeMillis() < deadline) delay(50)
            assertTrue("simulator sent ${session.meter.packets} packets", session.meter.packets >= 5)
            session.disconnect()
        } finally {
            process.destroy()
        }
    }
}
