package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamingTranscriberMetricsTest {
    @Test fun measuredWorkIsExposedByTheTranscriberAndUninstrumentedWorkStaysUnknown() {
        var work: AsrRecognitionWorkMetrics? = null
        val transcriber = object : StreamingTranscriber {
            override val recognitionWorkMetrics get() = work
            override fun accept(pcm: ByteArray): String {
                work = AsrRecognitionWorkMetrics("fixture_measured_api_wall",
                    feedWorkNs = 5_000_000, invocations = 1,
                    submittedAudioSamples = pcm.size.toLong() / 2)
                return "original words"
            }
            override fun finish() = "original words"
            override fun close() {}
        }

        assertNull(transcriber.recognitionWorkMetrics)
        assertEquals("original words", transcriber.accept(ByteArray(3200)))
        assertEquals(5L, transcriber.recognitionWorkMetrics?.workMs)
        assertEquals(100L, transcriber.recognitionWorkMetrics?.submittedAudioMs)
        assertEquals("original words", transcriber.finish())
        assertEquals(1, transcriber.recognitionWorkMetrics?.invocations)
        transcriber.close()

        val uninstrumented = object : StreamingTranscriber {
            override fun accept(pcm: ByteArray) = "words"
            override fun finish() = "words"
            override fun close() {}
        }
        assertNull(uninstrumented.recognitionWorkMetrics)
    }
}
