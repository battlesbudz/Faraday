package com.battlesbudz.jarvis.v2.voice

import com.battlesbudz.jarvis.v2.voice.whisper.whisperModelConfig
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class FrenchVoiceSpecTest {
    @Test fun frenchWhisperArchiveAndInstalledInt8FilesMatchVerifiedPins() {
        assertEquals(207557382L, FrenchWhisperSpec.archiveBytes)
        assertEquals("911b2083efd7c0dca2ac3b358b75222660dc09fb716d64fbfc417ba6c99ff3de", FrenchWhisperSpec.archiveSha256)
        assertEquals(listOf("base-encoder.int8.onnx", "base-decoder.int8.onnx", "base-tokens.txt"), FrenchWhisperSpec.files.map { it.name })
        assertEquals(listOf(29120534L, 130672026L, 816730L), FrenchWhisperSpec.files.map { it.bytes })
        assertEquals(listOf("0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
            "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
            "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"), FrenchWhisperSpec.files.map { it.sha256 })
        val frenchHashes = FrenchWhisperSpec.files.map { it.sha256 } + FrenchWhisperSpec.archiveSha256 +
            TtsEngine.PIPER_FRENCH.archiveSha256 + TtsEngine.PIPER_FRENCH.modelSha256
        assertTrue(frenchHashes.all { it.matches(Regex("[0-9a-f]{64}")) })
        assertFalse(FrenchWhisperSpec.files.any { it.name.contains("fp32") })
    }

    @Test fun frenchWhisperUsesFrenchTranscriptionAnd300TailPaddingWhileEnglishKeepsDefaults() {
        val french = whisperModelConfig(File("/fr"), true)
        assertEquals("/fr/base-encoder.int8.onnx", french.encoder)
        assertEquals("/fr/base-decoder.int8.onnx", french.decoder)
        assertEquals("fr", french.language)
        assertEquals("transcribe", french.task)
        assertEquals(300, french.tailPaddings)
        val english = whisperModelConfig(File("/en"), false)
        assertEquals("/en/base.en-encoder.int8.onnx", english.encoder)
        assertEquals("/en/base.en-decoder.int8.onnx", english.decoder)
    }

    @Test fun frenchPromptInstructionIsOnlySelectedForFrench() {
        assertTrue(VoiceTranscriptResolver.instructionsFor(VoiceLanguage.FRENCH).contains("Transcris uniquement"))
        assertEquals(VoiceTranscriptResolver.instructions, VoiceTranscriptResolver.instructionsFor(VoiceLanguage.ENGLISH))
    }

    @Test fun pinnedFileVerificationRejectsWrongSizeAndWrongHash() {
        val directory = Files.createTempDirectory("french-model-pin").toFile()
        try {
            val file = File(directory, "model").apply { writeText("correct") }
            val hash = MessageDigest.getInstance("SHA-256").digest("correct".toByteArray())
                .joinToString("") { "%02x".format(it) }
            assertTrue(pinnedFileMatches(file, file.length(), hash))
            assertFalse(pinnedFileMatches(file, file.length() + 1, hash))
            assertFalse(pinnedFileMatches(file, file.length(), "0".repeat(64)))
        } finally { directory.deleteRecursively() }
    }
}
