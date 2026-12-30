package com.battlesbudz.jarvis.v2.voice

import java.io.File
import java.security.MessageDigest

internal data class FrenchWhisperFileSpec(val name: String, val bytes: Long, val sha256: String)

/** Verified multilingual Whisper base archive and the int8 files installed from it. */
internal object FrenchWhisperSpec {
    const val directory = "sherpa-onnx-whisper-base"
    const val archiveBytes = 207557382L
    const val archiveSha256 = "911b2083efd7c0dca2ac3b358b75222660dc09fb716d64fbfc417ba6c99ff3de"
    const val archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2"
    val files = listOf(
        FrenchWhisperFileSpec("base-encoder.int8.onnx", 29120534, "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11"),
        FrenchWhisperFileSpec("base-decoder.int8.onnx", 130672026, "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d"),
        FrenchWhisperFileSpec("base-tokens.txt", 816730, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126")
    )
}

internal fun pinnedFileMatches(file: File, bytes: Long, sha256: String): Boolean {
    if (!file.isFile || file.length() != bytes) return false
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) } }
    return md.digest().joinToString("") { "%02x".format(it) } == sha256
}
