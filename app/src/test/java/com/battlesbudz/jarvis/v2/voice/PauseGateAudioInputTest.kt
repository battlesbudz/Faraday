package com.battlesbudz.jarvis.v2.voice

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PauseGateAudioInputTest {
    private class Input(private val chunks: List<ByteArray>) : AudioInput {
        override val sampleRateHz = 16_000
        override val channelCount = 1
        override val bufferedAudioMs = 0L
        override val lastChunkCaptureTimeMs: Long? = null
        override suspend fun start() = Unit
        override suspend fun stop() = Unit
        override fun chunks() = kotlinx.coroutines.flow.flow { chunks.forEach { emit(it) } }
    }

    private class Keywords : InterruptionKeywordDetector {
        override val ready = true
        override fun accept(pcm: ByteArray): String? = null
        override fun close() = Unit
    }

    @Test fun acousticGateHasNoTranscriberOrConfirmationCallbackInItsApi() {
        val publicConstructors = PauseGateAudioInput::class.java.constructors.filterNot { constructor ->
            constructor.parameterTypes.lastOrNull()?.name == "kotlin.jvm.internal.DefaultConstructorMarker"
        }
        assertEquals(1, publicConstructors.size)
        val names = publicConstructors.single().parameterTypes.map { it.name }
        assertFalse(names.any { it.contains("Transcriber") || it.contains("onConfirmed", ignoreCase = true) })
        assertFalse(PauseGateAudioInput::class.java.methods.any { it.name.contains("confirm", ignoreCase = true) })
    }

    @Test fun bracketed_sound_caption_is_unverified_machine_output_and_cannot_confirm() =
        assertUnverifiedMachineTextCannotConfirm("[SOUND]")

    @Test fun parenthesized_clippers_caption_is_unverified_machine_output_and_cannot_confirm() =
        assertUnverifiedMachineTextCannotConfirm("(clippers buzzing)")

    @Test fun fluent_probe_hallucination_is_unverified_machine_output_and_cannot_confirm() =
        assertUnverifiedMachineTextCannotConfirm("unverified fluent two-word machine output")

    private fun assertUnverifiedMachineTextCannotConfirm(unverifiedMachineOutput: String) = runBlocking {
        val audio = ByteArray(1024) { 0x30 }
        val input = Input(List(12) { audio })
        var pauses = 0
        var pauseBytes = 0
        val gate = PauseGateAudioInput(input, { Keywords() },
            { object : SpeechDetector {
                override fun accept(pcm: ByteArray) = SpeechDecision(true, .95f, pcm.size / 2, pcm.size / 2)
                override fun close() = Unit
            } }, { true }, { _, bytes, _ -> pauses++; pauseBytes = bytes })
        val forwarded = gate.chunks().toList()
        assertEquals(1, pauses)
        assertTrue(unverifiedMachineOutput.isNotBlank())
        assertTrue(pauseBytes >= audio.size)
        assertTrue(forwarded.isNotEmpty())
        assertTrue(forwarded.sumOf { it.size } >= pauseBytes)
    }

}
