package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PiperVoiceInstallTest {
    // Existing clean installs keep the previous archive verification token.
    @Test fun archiveExtractionSkipsEspeakAndDemoAudio() {
        assertTrue(PiperVoiceInstall.skipArchivePath("espeak-ng-data"))
        assertTrue(PiperVoiceInstall.skipArchivePath("espeak-ng-data/en_dict"))
        assertTrue(PiperVoiceInstall.skipArchivePath("test_wavs/hello.wav"))
        assertFalse(PiperVoiceInstall.skipArchivePath("tokens.txt"))
        assertFalse(PiperVoiceInstall.skipArchivePath("en_GB-northern_english_male-medium.onnx"))
    }

    @Test fun leftoverEspeakInstallIsNotReadyAndCanBeCleared() {
        val root = Files.createTempDirectory("piper-upgrade").toFile()
        try {
            val directory = File(root, TtsEngine.PIPER_NORTHERN.directory).apply { mkdirs() }
            File(directory, "espeak-ng-data").mkdirs()
            File(directory, "espeak-ng-data/en_dict").writeText("old")
            File(directory, "tokens.txt").writeText("x")
            assertTrue(PiperVoiceInstall.hasEspeak(directory))
            assertFalse(PiperVoiceInstall.ready(directory, TtsEngine.PIPER_NORTHERN) { "unused" })
            PiperVoiceInstall.removeEspeak(directory)
            assertFalse(PiperVoiceInstall.hasEspeak(directory))
            assertFalse(directory.walkTopDown().any { it.path.contains("espeak-ng-data") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun existingCleanInstallKeepsWorkingAfterTheArchivePinChanges() {
        val root = Files.createTempDirectory("piper-clean-upgrade").toFile()
        try {
            val engine = TtsEngine.PIPER_NORTHERN
            val directory = File(root, engine.directory).apply { mkdirs() }
            PiperVoiceInstall.files(engine).forEach { (name, bytes) ->
                java.io.RandomAccessFile(File(directory, name), "rw").use { it.setLength(bytes) }
            }
            File(directory, ".verified").writeText("${engine.previousArchiveSha256}:${engine.lexiconFile}:v1")
            assertTrue(PiperVoiceInstall.ready(directory, engine) { "unused" })
            File(directory, ".verified").writeText(PiperVoiceInstall.verificationToken(engine))
            assertTrue(PiperVoiceInstall.ready(directory, engine) { "unused" })
            File(directory, "espeak-ng-data").mkdirs()
            assertFalse(PiperVoiceInstall.ready(directory, engine) { "unused" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun interruptedStagingDoesNotLookLikeAReadyVoice() {
        val root = Files.createTempDirectory("piper-staging").toFile()
        try {
            val staging = File(root, "${TtsEngine.PIPER_FRENCH.directory}.staging").apply { mkdirs() }
            File(staging, "tokens.txt").writeText("partial")
            File(staging, ".verified").writeText("partial")
            assertFalse(PiperVoiceInstall.ready(staging, TtsEngine.PIPER_FRENCH) { "unused" })
            assertNotEquals(
                TtsEngine.PIPER_FRENCH.archiveSha256,
                PiperVoiceInstall.verificationToken(TtsEngine.PIPER_FRENCH)
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
