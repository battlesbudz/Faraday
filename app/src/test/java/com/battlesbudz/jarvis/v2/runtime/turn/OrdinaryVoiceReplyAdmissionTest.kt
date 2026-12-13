package com.battlesbudz.jarvis.v2.runtime.turn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OrdinaryVoiceReplyAdmissionTest {
    @Test fun dispatchedTurnWithRejectedAdmissionPublishesTypedFailureAndCompletesItsWaiter() = runBlocking {
        val completed = CompletableDeferred<String>()
        val failures = mutableListOf<String>()
        val speech = mutableListOf<String>()
        val persistedReply = mutableListOf<String>()
        val rejected = completeRejectedConversationAdmission(null, completed,
            onFailure = { failures += "admission_rejected" },
            onToken = { persistedReply += it }, publishSpeech = speech::add)

        assertTrue(rejected)
        assertEquals("admission_rejected", failures.single())
        val terminal = completed.await()
        assertEquals("I couldn't complete that request. Please try again.", terminal)
        assertEquals(terminal, persistedReply.single())
        assertEquals(persistedReply.single(), speech.single())
    }

    @Test fun acceptedAdmissionAndAlreadyCompletedTurnAreNotReclassifiedAsFailures() {
        val failures = mutableListOf<String>()
        assertFalse(completeRejectedConversationAdmission(CompletableDeferred<Unit>(), CompletableDeferred(),
            onFailure = { failures += "failure" }, onToken = {}, publishSpeech = {}))
        val done = CompletableDeferred<String>().apply { complete("finished") }
        assertFalse(completeRejectedConversationAdmission(null, done,
            onFailure = { failures += "failure" }, onToken = {}, publishSpeech = {}))
        assertTrue(failures.isEmpty())
    }
}
