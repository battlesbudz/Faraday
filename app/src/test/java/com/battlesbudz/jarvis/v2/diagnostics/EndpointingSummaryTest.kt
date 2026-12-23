package com.battlesbudz.jarvis.v2.diagnostics

import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointingSummaryTest {
    @Test fun completedTurnRendersBenchmarkLatencyAndEndpointDecisionSilence() {
        val rendered = EndpointingSummary(
            speechHeardMs = 900,
            silenceWaitedMs = 300,
            targetSilenceMs = 300,
            endedBy = "smart-turn verdict",
            smartTurnVerdict = "COMPLETE, probability 0.91",
            deferrals = emptyList(),
            speechEndToEndpointMs = 300,
            endpointToFirstTextMs = 80,
            firstTextToFirstAudioMs = 41,
            speechEndToFirstAudioMs = 421,
            asrFinalization = "80 ms",
            interruption = "no",
            metricsCompleteness = "complete",
            metricsFactor = "probability",
            metricsBound = "floor"
        ).render()

        assertTrue(rendered.contains("endpoint decision silence: 300 ms"))
        assertTrue(rendered.contains("speech_end_to_first_answer_playback_ms: 421"))
    }
}
