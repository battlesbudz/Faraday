package com.battlesbudz.jarvis.v2.voice

import java.io.File

/** Shared install checks for Piper voices after espeak-ng-data was removed. */
internal object PiperVoiceInstall {
    const val ESPEAK_DIR = "espeak-ng-data"

    fun files(engine: TtsEngine) = when (engine) {
        TtsEngine.PIPER_NORTHERN -> NorthernPiperSpec.files
        TtsEngine.PIPER_FRENCH -> FrenchPiperSpec.files
    }

    fun verificationToken(engine: TtsEngine) = "${engine.archiveSha256}:${engine.lexiconFile}:v1"

    fun acceptedVerificationTokens(engine: TtsEngine) = setOf(
        verificationToken(engine),
        "${engine.previousArchiveSha256}:${engine.lexiconFile}:v1"
    )

    fun skipArchivePath(relative: String): Boolean =
        relative == "test_wavs" || relative.startsWith("test_wavs/") ||
            relative == ESPEAK_DIR || relative.startsWith("$ESPEAK_DIR/")

    fun hasEspeak(directory: File): Boolean {
        val espeak = File(directory, ESPEAK_DIR)
        return espeak.exists()
    }

    fun removeEspeak(directory: File) {
        val espeak = File(directory, ESPEAK_DIR)
        if (espeak.exists()) check(espeak.deleteRecursively()) { "Could not remove leftover pronunciation data." }
    }

    fun ready(directory: File, engine: TtsEngine, digest: (File) -> String): Boolean {
        if (!directory.isDirectory || hasEspeak(directory)) return false
        val filesOk = files(engine).all { (name, bytes) ->
            val file = File(directory, name)
            file.isFile && file.length() == bytes
        }
        val modelOk = engine.modelSha256.isBlank() || digest(File(directory, engine.modelFile)) == engine.modelSha256
        val verified = File(directory, ".verified").takeIf { it.isFile }?.readText()
        return filesOk && modelOk && verified in acceptedVerificationTokens(engine)
    }
}
