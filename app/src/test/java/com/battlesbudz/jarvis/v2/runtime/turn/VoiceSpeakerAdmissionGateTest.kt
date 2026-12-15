package com.battlesbudz.jarvis.v2.runtime.turn

import com.battlesbudz.jarvis.v2.voice.speaker.SpeakerDecision
import com.battlesbudz.jarvis.v2.voice.speaker.SpeakerState
import org.junit.Assert.*
import org.junit.Test

class VoiceSpeakerAdmissionGateTest {
    private fun decision(state: SpeakerState, score: Float, admitted: Boolean, actionEligible: Boolean) =
        SpeakerDecision(state, score, admitted = admitted, actionEligible = actionEligible)

    private fun spoken(
        trust: SpeakerSessionTrust,
        callId: String?,
        decision: SpeakerDecision,
    ) = VoiceSpeakerAdmissionGate.evaluate(true, byteArrayOf(1), callId, trust) { decision }

    @Test fun noMatchStopsBeforeEitherReplyStageCanBeEntered() {
        var evaluations = 0
        val admission = VoiceSpeakerAdmissionGate.evaluate(true, byteArrayOf(1)) {
            evaluations++
            SpeakerDecision(SpeakerState.NO_MATCH, .2f, admitted = false, actionEligible = false)
        }
        assertEquals(1, evaluations)
        assertFalse(admission.proceed)
        assertFalse(admission.sessionAdmitted)
        assertEquals(SpeakerState.NO_MATCH, admission.decision?.state)
    }

    @Test fun typedTurnDoesNotEvaluateSpeakerGate() {
        var evaluations = 0
        val admission = VoiceSpeakerAdmissionGate.evaluate(false, byteArrayOf()) {
            evaluations++
            error("typed turns must bypass speaker evaluation")
        }
        assertEquals(0, evaluations)
        assertTrue(admission.proceed)
        assertNull(admission.decision)
    }

    @Test fun firstTurnOfCallIsStillGated() {
        val trust = SpeakerSessionTrust()
        val admission = spoken(trust, "call-1",
            decision(SpeakerState.NO_MATCH, .413f, admitted = false, actionEligible = false))
        assertFalse(admission.proceed)
        assertFalse(admission.sessionAdmitted)
    }

    @Test fun afterOneMatchLaterNoMatchTurnsAreSessionAdmittedWithActionEligibility() {
        val trust = SpeakerSessionTrust()
        // Build 2317 sequence: MATCH 0.570, then NO_MATCH 0.445 / 0.413.
        val match = spoken(trust, "call-1",
            decision(SpeakerState.MATCH, .570f, admitted = true, actionEligible = false))
        assertTrue(match.proceed)
        assertFalse(match.sessionAdmitted)
        // A MATCH is the verified owner: session admission carries action
        // eligibility instead of the old per-turn 0.60 block.
        assertTrue(match.decision!!.actionEligible)

        for (score in listOf(.445f, .413f, .327f)) {
            val admission = spoken(trust, "call-1",
                decision(SpeakerState.NO_MATCH, score, admitted = false, actionEligible = false))
            assertTrue("score=$score", admission.proceed)
            assertTrue("score=$score", admission.sessionAdmitted)
            assertTrue(admission.decision!!.admitted)
            assertTrue(admission.decision!!.actionEligible)
            assertEquals(score, admission.decision!!.score)
        }
    }

    @Test fun sessionTrustDoesNotCarryIntoANewCall() {
        val trust = SpeakerSessionTrust()
        spoken(trust, "call-1", decision(SpeakerState.MATCH, .570f, admitted = true, actionEligible = false))
        val nextCall = spoken(trust, "call-2",
            decision(SpeakerState.NO_MATCH, .413f, admitted = false, actionEligible = false))
        assertFalse(nextCall.proceed)
        assertFalse(nextCall.sessionAdmitted)
    }

    @Test fun clearingTrustRegatesTheSameCall() {
        val trust = SpeakerSessionTrust()
        spoken(trust, "call-1", decision(SpeakerState.MATCH, .570f, admitted = true, actionEligible = false))
        trust.clear()
        val admission = spoken(trust, "call-1",
            decision(SpeakerState.NO_MATCH, .413f, admitted = false, actionEligible = false))
        assertFalse(admission.proceed)
    }

    @Test fun sessionAdmissionCarriesActionEligibilityDownToTheFloor() {
        val trust = SpeakerSessionTrust()
        val strong = spoken(trust, "call-1",
            decision(SpeakerState.MATCH, .65f, admitted = true, actionEligible = true))
        assertTrue(strong.decision!!.actionEligible)
        // Build 2328: MATCH 0.541 then session turns at 0.41/0.37 were all
        // action-blocked. In-range session turns now keep eligibility.
        val weak = spoken(trust, "call-1",
            decision(SpeakerState.NO_MATCH, .413f, admitted = false, actionEligible = false))
        assertTrue(weak.sessionAdmitted)
        assertTrue(weak.decision!!.actionEligible)
        val match = spoken(trust, "call-1",
            decision(SpeakerState.MATCH, .541f, admitted = true, actionEligible = false))
        assertTrue(match.proceed)
        assertTrue(match.decision!!.actionEligible)
        // Far-below scores stay chat-only; downstream refuses actions out loud.
        val garble = spoken(trust, "call-1",
            decision(SpeakerState.NO_MATCH, .044f, admitted = false, actionEligible = false))
        assertTrue(garble.sessionAdmitted)
        assertFalse(garble.decision!!.actionEligible)
    }

    @Test fun droppedTranscriptIsRetainedForTheSameCallOnly() {
        val trust = SpeakerSessionTrust()
        trust.recordDropped("call-1", "Open YouTube and search for low-fi beats.", 1_000L)
        assertEquals("Open YouTube and search for low-fi beats.", trust.recentDropped("call-1", 2_000L))
        assertNull(trust.recentDropped("call-2", 2_000L))
        assertNull(trust.recentDropped("call-1", 200_000L))
        trust.clear()
        assertNull(trust.recentDropped("call-1", 2_000L))
    }

    @Test fun typedTurnNeitherGrantsNorNeedsSessionTrust() {
        val trust = SpeakerSessionTrust()
        val typed = VoiceSpeakerAdmissionGate.evaluate(false, byteArrayOf(), "call-1", trust) {
            error("typed turns must bypass speaker evaluation")
        }
        assertTrue(typed.proceed)
        assertFalse(trust.isTrusted("call-1"))
    }
}
