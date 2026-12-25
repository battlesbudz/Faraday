package com.battlesbudz.jarvis.v2.voice

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PhononTranscriberTest {
    private class Fake : PhononBackend {
        var events = emptyArray<String>()
        var finalText = ""
        var decoded = ""
        var failLoad = false
        var closes = 0
        var freedStreams = 0
        var freedModels = 0
        var feeds = 0
        override fun load(directory: String): Long { check(!failLoad) { "load failed" }; return 1 }
        override fun describe(model: Long) = """{"kernel":"neon","threads":4,"frontend":"p2cpu","model_dir":"/private/path"}"""
        override fun freeModel(model: Long) { freedModels++ }
        override fun open(model: Long) = 2L
        override fun feed(stream: Long, pcm: ShortArray): Array<String> { feeds++; return events }
        override fun closeStream(stream: Long): String { closes++; return finalText }
        override fun freeStream(stream: Long) { freedStreams++ }
        override fun transcribe(model: Long, pcm: ShortArray): String { decoded = "samples=${pcm.size}"; return "whole clip" }
    }
    private fun pcm(ms: Int = 500) = ByteArray(ms * 32)

    @Test fun partialHypothesisReplacesAndFinalizedSegmentsAreRetained() {
        val fake = Fake()
        val transcriber = PhononTranscriber(File("/model"), backend = fake)
        fake.events = arrayOf("Phello", "Phello there")
        assertEquals("hello there", transcriber.accept(pcm(), allowPartial = false))
        fake.events = arrayOf("Fhello there", "Pnext phrase")
        assertEquals("hello there next phrase", transcriber.accept(pcm()))
        fake.finalText = "hello there next phrase"
        assertEquals("hello there next phrase", transcriber.finish())
        transcriber.close(); transcriber.close()
        assertEquals(1, fake.closes); assertEquals(1, fake.freedStreams); assertEquals(1, fake.freedModels)
    }

    @Test fun diagnosticBuffersAndDecodesWholeClipAndEmptyInputStaysEmpty() {
        val fake = Fake()
        val transcriber = PhononTranscriber(File("/model"), live = false, backend = fake)
        assertEquals("", transcriber.finish())
        transcriber.accept(pcm(35_000))
        assertEquals("whole clip", transcriber.finish())
        assertEquals("samples=560000", fake.decoded)
        assertEquals("whole clip", transcriber.recover(pcm(40)))
        transcriber.close()
    }

    @Test fun liveSilenceWithNoEventsFinishesAsEmptyText() {
        val fake = Fake().apply { finalText = "" }
        val transcriber = PhononTranscriber(File("/model"), backend = fake)
        assertEquals("", transcriber.accept(pcm(2_000)))
        assertEquals("", transcriber.finish())
        transcriber.close()
    }

    @Test fun loadFailureIsHonestAndDiagnosticFieldsExcludeTranscriptAndModelPath() {
        val failed = Fake().apply { failLoad = true }
        assertThrows(IllegalStateException::class.java) { PhononTranscriber(File("/model"), backend = failed) }
        val fake = Fake()
        val logs = mutableListOf<String>()
        val transcriber = PhononTranscriber(File("/private/model"), log = logs::add, backend = fake)
        fake.events = arrayOf("Pprivate spoken words")
        transcriber.accept(pcm())
        transcriber.close()
        assertTrue(logs.single().contains("kernel=neon"))
        assertFalse(logs.single().contains("private spoken words"))
        assertFalse(logs.single().contains("/private/model"))
    }
}
