package com.battlesbudz.jarvis.v2.actions

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualLastResortTapTest {
    private val exhaustedRoutes = ExhaustedRoutes(RecoveryRoute.entries.map { RouteAttempt(it, failed = true) })
    private val observation = VisualObservation("frame-1")

    @Test fun refusesWhenRoutesHaveNotBeenRecordedAsExhausted() = runBlocking {
        var chooserCalls = 0
        var tapCalls = 0
        val tap = GuardedVisualLastResortTap(
            chooser = VisualCoordinateChooser { _, _ -> chooserCalls++; VisualPoint(12, 34) },
            actuator = actuator(onTap = { tapCalls++; true }),
        )

        val report = tap.tap(request(), ExhaustedRoutes(listOf(RouteAttempt(RecoveryRoute.ACCESSIBILITY_TREE, true))))

        assertTrue(report.available)
        assertFalse(report.tapped)
        assertTrue(report.message.contains("routes are not recorded"))
        assertEquals(0, chooserCalls)
        assertEquals(0, tapCalls)
    }

    @Test fun riskyAndUnknownTargetsNeedExplicitAgentApproval() = runBlocking {
        var chooserCalls = 0
        val tap = GuardedVisualLastResortTap(
            chooser = VisualCoordinateChooser { _, _ -> chooserCalls++; VisualPoint(12, 34) },
            actuator = actuator(),
        )

        listOf(VisualRisk.RISKY, VisualRisk.UNKNOWN).forEach { risk ->
            val report = tap.tap(request(risk = risk), exhaustedRoutes)
            assertTrue(report.available)
            assertFalse(report.tapped)
            assertTrue(report.message.contains("explicit agent approval"))
        }
        assertEquals(0, chooserCalls)
    }

    @Test fun unavailableStubReportsThatNoTapWasAttempted() = runBlocking {
        val report = UnavailableVisualLastResortTap.tap(request(), exhaustedRoutes)

        assertFalse(report.available)
        assertFalse(report.tapped)
        assertNull(report.verified)
        assertTrue(report.message.contains("unavailable in this build"))
        assertTrue(report.evidence.contains("tap=not_attempted"))
    }

    @Test fun verificationFailureIsReportedAndIdentityCanStillBeLearned() = runBlocking {
        val tap = GuardedVisualLastResortTap(
            chooser = VisualCoordinateChooser { _, _ -> VisualPoint(12, 34) },
            actuator = actuator(verified = false, learnedIdentity = "resource_id:send_button"),
        )

        val report = tap.tap(request(), exhaustedRoutes, expectedMarker = "Done")

        assertTrue(report.available)
        assertTrue(report.tapped)
        assertEquals(false, report.verified)
        assertEquals("resource_id:send_button", report.learnedIdentity)
        assertTrue(report.message.contains("verification failed"))
        assertTrue(report.evidence.contains("coordinate=12,34"))
        assertTrue(report.evidence.contains("verification=failed"))
        assertTrue(report.evidence.contains("learned_identity=resource_id:send_button"))
        assertFalse(report.evidence.any { "private account text" in it })
    }

    private fun request(risk: VisualRisk = VisualRisk.LOW) = VisualTapRequest(
        observation = observation,
        targetSummary = "private account text",
        risk = risk,
    )

    private fun actuator(
        onTap: () -> Boolean = { true },
        verified: Boolean = true,
        learnedIdentity: String? = null,
    ) = object : VisualTapActuator {
        override suspend fun tap(point: VisualPoint): Boolean = onTap()
        override suspend fun verifyAfterTap(before: VisualObservation, expectedMarker: String?): Boolean = verified
        override suspend fun learnIdentityAt(point: VisualPoint): String? = learnedIdentity
    }
}
