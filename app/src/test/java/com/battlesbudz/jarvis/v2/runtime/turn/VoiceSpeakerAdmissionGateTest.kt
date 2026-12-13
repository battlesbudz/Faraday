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

    @Test fun afterOneMatchLaterNoMatchTurnsAreSessionAdmittedForChatOnly() {
        val trust = SpeakerSessionTrust()
        // Build 2317 sequence: MATCH 0.570, then NO_MATCH 0.445 / 0.413.
        val match = spoken(trust, "call-1",
            decision(SpeakerState.MATCH, .570f, admitted = true, actionEligible = false))
        assertTrue(match.proceed)
        assertFalse(match.sessionAdmitted)
        assertFalse(match.decision!!.actionEligible)

        for (score in listOf(.445f, .413f, .327f)) {
            val admission = spoken(trust, "call-1",
                decision(SpeakerState.NO_MATCH, score, admitted = false, actionEligible = false))
            assertTrue("score=$score", admission.proceed)
            assertTrue("score=$score", admission.sessionAdmitted)
            assertTrue(admission.decision!!.admitted)
            // Session trust never grants actions; that stays per-turn at 0.60.
            assertFalse(admission.decision!!.actionEligible)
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

    @Test fun actionEligibilityStillRequiresPerTurnActionThreshold() {
        val trust = SpeakerSessionTrust()
        val strong = spoken(trust, "call-1",
            decision(SpeakerState.MATCH, .65f, admitted = true, actionEligible = true))
        assertTrue(strong.decision!!.actionEligible)
        // Even with session trust established, a weak turn gets no actions,
        // and a chat-level match below 0.60 gets none either.
        val weak = spoken(trust, "call-1",
            decision(SpeakerState.NO_MATCH, .413f, admitted = false, actionEligible = true))
        assertTrue(weak.sessionAdmitted)
        assertFalse(weak.decision!!.actionEligible)
        val chatOnly = spoken(trust, "call-1",
            decision(SpeakerState.MATCH, .472f, admitted = true, actionEligible = false))
        assertTrue(chatOnly.proceed)
        assertFalse(chatOnly.decision!!.actionEligible)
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
