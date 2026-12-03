package com.battlesbudz.jarvis.v2.conversation

import org.junit.Assert.*
import org.junit.Test

class ConversationFailureMessageTest {
    /** The exact SDK rejection from Battles's build-1563 diagnostics dump. */
    private val dumpParseError = RuntimeException(
        "Failed to parse tool calls from code block: call:open_app{app:<|\"|>Facebook<|\"|>Facebook<|\"|>}")

    @Test fun toolCallParseFailureNeverSurfacesAsModelLoadFailure() {
        val message = conversationFailureMessage(classifyConversationFailure(false, dumpParseError))
        assertEquals("I couldn't complete that action. Please try again.", message)
        assertFalse(message.contains("load"))
        assertFalse(message.contains("Status Code"))
    }

    @Test fun quarantineKeepsItsRestartMessageEvenForParseFailures() {
        val message = conversationFailureMessage(classifyConversationFailure(true, dumpParseError))
        assertEquals("The local model did not stop safely. Restart Jarvis before starting another request.", message)
    }

    @Test fun failureMessagesNeverContainThrowableContent() {
        val errors = listOf(
            IllegalStateException("mode change must not be user text"),
            java.io.IOException("disk path/private message"),
            dumpParseError
        )
        val allowed = setOf(
            "I couldn't complete that request. Please try again.",
            "I couldn't use the local model for that request. Please try again.",
            "I couldn't complete that action. Please try again."
        )
        errors.forEach { error ->
            val message = conversationFailureMessage(classifyConversationFailure(false, error))
            assertTrue(message in allowed)
            assertFalse(message.contains(error.message.orEmpty()))
        }
        val quarantined = conversationFailureMessage(UserFacingFailure.NATIVE_QUARANTINED)
        assertTrue(quarantined.isNotBlank())
    }

    @Test fun modeChangeFailurePublishesOnlyClosedGenericLineAndKeepsStackInDiagnostics() {
        val error = IllegalStateException("live preface mode differs from delta; native mode-change stack")
        val diagnostics = mutableListOf<String>()
        val speech = mutableListOf<String>()
        val persisted = mutableListOf<String>()
        val reply = ConversationReply("mode-change",
            com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkCapture("mode-change", "text", 0,
                com.battlesbudz.jarvis.v2.diagnostics.PipelineBenchmarkProvenance("test", 1)),
            true, com.battlesbudz.jarvis.v2.memory.MemoryDeliveryFence(), { it() }, {}, speech::add,
            {}, persisted::add, { _, _, _ -> })

        diagnostics += "Turn failed\nerror=${error.stackTraceToString()}"
        val line = conversationFailureMessage(classifyConversationFailure(false, error))
        reply.postFinish(line)

        assertEquals(listOf("I couldn't complete that request. Please try again."), speech)
        assertEquals(speech, persisted)
        assertTrue(diagnostics.single().contains("IllegalStateException"))
        assertTrue(diagnostics.single().contains(error.message!!))
        assertFalse(speech.single().contains(error.message!!))
        assertFalse(persisted.single().contains(error.message!!))
    }
}
