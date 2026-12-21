package com.battlesbudz.jarvis.v2.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperatedDisplayCheckTest {
    @Test fun absentHelperReportsAndStopsBeforePairingOrCreate() {
        val port = FakePort().apply { helperValue = OperatedDisplayCheck.Helper(false, false, "ABSENT") }

        val outcome = OperatedDisplayCheck(port).run()

        assertFalse(outcome.passed)
        assertEquals("helper", outcome.failedStep)
        assertTrue(outcome.lines.contains("Piece0 helper present=false binderAlive=false state=\"ABSENT\""))
        assertEquals("Piece0 done pass=false failedStep=helper", outcome.lines.last())
        assertEquals(listOf("start", "helper"), port.calls)
    }

    @Test fun createFailureDoesNotReadFrameOrRelease() {
        val port = FakePort().apply { createResult = -1 }

        val outcome = OperatedDisplayCheck(port).run()

        assertFalse(outcome.passed)
        assertEquals("create", outcome.failedStep)
        assertTrue(outcome.lines.any { it.startsWith("Piece0 create requested name=Faraday-piece0-check ") })
        assertEquals("Piece0 create result displayId=-1 ok=false error=none", outcome.lines.single { it.startsWith("Piece0 create result") })
        assertEquals("Piece0 done pass=false failedStep=create", outcome.lines.last())
        assertEquals(listOf("start", "helper", "pairing", "main", "create"), port.calls)
    }

    @Test fun happyPathRecordsGrantedFlagsAndNullFrameThenReleases() {
        val port = FakePort().apply { frame = null }

        val outcome = OperatedDisplayCheck(port).run()

        assertTrue(outcome.passed)
        assertEquals(null, outcome.failedStep)
        assertTrue(outcome.lines.contains("Piece0 pairing connected=true batteryWhitelist=false"))
        assertTrue(outcome.lines.contains("Piece0 main displayId=0 width=480 height=800 densityDpi=420 rotation=0"))
        assertTrue(outcome.lines.contains(
            "Piece0 create requested name=Faraday-piece0-check width=480 height=800 densityDpi=420 " +
                "flagsRequested=${com.battlesbudz.jarvis.v2.privilege.OperatedDisplayFlags.forSdk(34)} " +
                "flagsRequestedNames=PUBLIC,PRESENTATION,OWN_CONTENT_ONLY,SUPPORTS_TOUCH,ROTATES_WITH_CONTENT," +
                "DESTROY_CONTENT_ON_REMOVAL,SHOULD_SHOW_SYSTEM_DECORATIONS,TRUSTED,OWN_DISPLAY_GROUP," +
                "ALWAYS_UNLOCKED,TOUCH_FEEDBACK_DISABLED,OWN_FOCUS,DEVICE_DISPLAY_GROUP",
        ))
        assertTrue(outcome.lines.any { it.startsWith("Piece0 granted displayId=7 name=Faraday-piece0-check ") && it.contains("trustedBit=true ownFocusBit=true") })
        assertEquals("Piece0 frame displayId=7 result=null width=0 height=0 bytes=0 capturedAtMs=0", outcome.lines.single { it.startsWith("Piece0 frame") })
        assertEquals("Piece0 release displayId=7 released=true stillListed=false", outcome.lines.single { it.startsWith("Piece0 release") })
        assertEquals("Piece0 done pass=true failedStep=none", outcome.lines.last())
        assertEquals(listOf("start", "helper", "pairing", "main", "create", "granted", "frame", "release", "listed"), port.calls)
        assertEquals(outcome.lines, port.recorded)
    }

    @Test fun releaseStillListedFailsAfterAttemptedRelease() {
        val port = FakePort().apply { listed = true }

        val outcome = OperatedDisplayCheck(port).run()

        assertFalse(outcome.passed)
        assertEquals("release", outcome.failedStep)
        assertEquals("Piece0 release displayId=7 released=true stillListed=true", outcome.lines.single { it.startsWith("Piece0 release") })
        assertEquals("Piece0 done pass=false failedStep=release", outcome.lines.last())
        assertTrue(port.calls.indexOf("release") < port.calls.indexOf("listed"))
    }

    private class FakePort : OperatedDisplayCheck.Port {
        val calls = mutableListOf<String>()
        val recorded = mutableListOf<String>()
        var helperValue = OperatedDisplayCheck.Helper(true, true, "helper_uid=2000;helper_pid=123;present=true")
        var createResult = 7
        var frame: OperatedDisplayCheck.Frame? = OperatedDisplayCheck.Frame(480, 800, 1_536_000, 42)
        var listed = false

        override fun start() = OperatedDisplayCheck.Start("1.2/234", 34, "Model X").also { calls += "start" }
        override fun helper() = helperValue.also { calls += "helper" }
        override fun pairingConnected() = true.also { calls += "pairing" }
        override fun batteryWhitelist() = false
        override fun mainDisplay() = OperatedDisplayCheck.MainDisplay(480, 800, 420, 0).also { calls += "main" }
        override fun create(width: Int, height: Int, densityDpi: Int) = createResult.also { calls += "create" }
        override fun granted(displayId: Int) = OperatedDisplayCheck.Granted(
            "Faraday-piece0-check", 2, 0, 480, 800, 60f,
            (1 shl 10) or (1 shl 14),
        ).also { calls += "granted" }
        override fun readFrame(displayId: Int) = frame.also { calls += "frame" }
        override fun release(displayId: Int) { calls += "release" }
        override fun isListed(displayId: Int) = listed.also { calls += "listed" }
        override fun recordImportant(line: String) { recorded += line }
    }
}
