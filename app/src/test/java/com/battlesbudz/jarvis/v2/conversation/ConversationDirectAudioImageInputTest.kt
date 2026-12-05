package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.ai.InferenceProgress
import com.battlesbudz.jarvis.v2.ai.NativeConversationMode
import com.battlesbudz.jarvis.v2.ai.ToolCall
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkPurpose
import com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkSubmission
import com.google.ai.edge.litertlm.Content
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Direct-audio snapshot routing through a recording backend, without native inference. */
class ConversationDirectAudioImageInputTest {
    private open class Backend : ConversationBackend {
        data class Request(val route: String, val mode: NativeConversationMode, val prompt: String,
                           val rawAudio: ByteArray? = null, val sealedAudio: Content.SealedAudioEmbeddings? = null,
                           val image: ByteArray)
        override val modelId = "fake-backend"
        override var onPromptSubmitted: (String, Int) -> Unit = { _, _ -> }
        override var onInferenceProgress: (InferenceProgress) -> Unit = {}
        override var onBenchmarkSubmission: (PipelineBenchmarkSubmission) -> Unit = {}
        override var benchmarkPurpose = PipelineBenchmarkPurpose.ANSWER
        val combined = mutableListOf<Request>()
        val rawAudioOnly = mutableListOf<ByteArray>()
        val sealedAudioOnly = mutableListOf<Content.SealedAudioEmbeddings>()
        val imagesOnly = mutableListOf<ByteArray>()
        override fun inputContextDescription() = "fake-backend"
        override val toolsEnabled = false
        override suspend fun setToolsEnabled(enabled: Boolean) = false
        private fun result(prompt: String, emit: (String) -> Unit): GenerationResult {
            emit("reply")
            return GenerationResult("reply", 0, null)
        }
        override suspend fun generate(prompt: String, onToken: (String) -> Unit) = result(prompt, onToken)
        override suspend fun generate(prompt: String, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            imagesOnly += imageBytes
            return result(prompt, onToken)
        }
        override suspend fun generateAudio(prompt: String, audioBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            rawAudioOnly += audioBytes
            return result(prompt, onToken)
        }
        override suspend fun generateSealedAudio(prompt: String, audio: Content.SealedAudioEmbeddings,
                                                  onToken: (String) -> Unit): GenerationResult {
            sealedAudioOnly += audio
            return result(prompt, onToken)
        }
        override suspend fun generateAudioWithImage(mode: NativeConversationMode, prompt: String, audioBytes: ByteArray,
                                                     imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            combined += Request("audio-image", mode, prompt, rawAudio = audioBytes, image = imageBytes)
            return result(prompt, onToken)
        }
        override suspend fun generateSealedAudioWithImage(mode: NativeConversationMode, prompt: String,
            audio: Content.SealedAudioEmbeddings, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult {
            combined += Request("sealed-audio-image", mode, prompt, sealedAudio = audio, image = imageBytes)
            return result(prompt, onToken)
        }
        override suspend fun sendToolResults(results: List<Pair<ToolCall, String>>, onToken: (String) -> Unit): GenerationResult =
            error("Input selection must not dispatch tools")
    }

    private fun sealed() = Content.SealedAudioEmbeddings.fromSealedAudio(
        FloatArray(1536) { it / 1536f }, 160, 1536,
        "synthetic-routing-test", "d5c50b140ace235717e6713d287e73ccfa4f32d0090e1cceb9d00714da850a1b")

    @Test fun directRawAudioWithImageUsesTheCombinedRouteForGenerateAndRetry() = runBlocking<Unit> {
        val retained = byteArrayOf(1, 0, 2, 0)
        val image = byteArrayOf(9, 8, 7)
        val backend = Backend()
        val input = ConversationInput(retained, directAudio = true, textInput = null,
            imageBytes = image, attachedAudio = null)
        input.certificate = com.battlesbudz.jarvis.v2.ai.NativeConversationCertificate(NativeConversationMode.DIRECT_AUDIO)

        input.generate(backend, "first prompt", {}, onIncrementalFallback = { fail("no text fallback") })
        input.retry(backend, "retry prompt", {})

        assertEquals(listOf("audio-image", "audio-image"), backend.combined.map { it.route })
        backend.combined.forEach {
            assertSame(image, it.image)
            assertSame(retained, it.rawAudio)
            assertEquals(NativeConversationMode.DIRECT_AUDIO, it.mode)
        }
        assertTrue(backend.rawAudioOnly.isEmpty())
        assertTrue(backend.imagesOnly.isEmpty())
        assertTrue(input.snapshotImageSubmitted)
    }

    @Test fun directSealedAudioWithImageUsesTheCombinedSealedRouteForGenerateAndRetry() = runBlocking<Unit> {
        val retained = byteArrayOf(1, 0, 2, 0)
        val artifact = sealed()
        val image = byteArrayOf(9, 8, 7)
        val backend = Backend()
        val input = ConversationInput(retained, directAudio = true, textInput = null,
            imageBytes = image, attachedAudio = null, sealedVoiceAudio = artifact)
        input.certificate = com.battlesbudz.jarvis.v2.ai.NativeConversationCertificate(NativeConversationMode.DIRECT_AUDIO)

        input.generate(backend, "first prompt", {}, onIncrementalFallback = { fail("no text fallback") })
        input.retry(backend, "retry prompt", {})

        assertEquals(listOf("sealed-audio-image", "sealed-audio-image"), backend.combined.map { it.route })
        backend.combined.forEach {
            assertSame(image, it.image)
            assertSame(artifact, it.sealedAudio)
            assertEquals(NativeConversationMode.DIRECT_AUDIO, it.mode)
        }
        assertTrue(backend.sealedAudioOnly.isEmpty())
        assertTrue(backend.imagesOnly.isEmpty())
        assertTrue(input.snapshotImageSubmitted)
    }

    @Test fun combinedSubmissionFailureBeforeOutputIsUndeliverable() = runBlocking<Unit> {
        val image = byteArrayOf(9, 8, 7)
        val backend = object : Backend() {
            override suspend fun generateAudioWithImage(mode: NativeConversationMode, prompt: String,
                audioBytes: ByteArray, imageBytes: ByteArray, onToken: (String) -> Unit): GenerationResult =
                throw IllegalStateException("native combined reject")
        }
        val input = ConversationInput(byteArrayOf(1, 0, 2, 0), directAudio = true, textInput = null,
            imageBytes = image, attachedAudio = null)
        input.certificate = com.battlesbudz.jarvis.v2.ai.NativeConversationCertificate(NativeConversationMode.DIRECT_AUDIO)

        val error = try {
            input.generate(backend, "first prompt", {}, onIncrementalFallback = { fail("no text fallback") })
            null
        } catch (failure: SnapshotImageUndeliverableException) { failure }

        assertNotNull(error)
        assertFalse(input.snapshotImageSubmitted)
        assertEquals("IllegalStateException: native combined reject", input.snapshotImageSubmitError)
    }
}
