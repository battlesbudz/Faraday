package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy
import org.junit.Assert.*
import org.junit.Test

class ConversationUserTextTest {
    @Test fun directAudioInvocationCarriesAudioOnlyIdentityInsteadOfBoilerplateAsUserText() {
        val invocation = ConversationInvocation(GemmaAudioInputPolicy.REQUEST, emptyList(),
            directVoiceAudio = true, replyIdentity = "capture-42")
        assertEquals(ConversationUserText.AudioOnly("capture-42"), invocation.userText)
        assertFalse(invocation.userText.recordKey().contains(com.battlesbudz.jarvis.v2.voice.GemmaAudioInputPolicy.REQUEST))
        assertNotEquals(GemmaAudioInputPolicy.REQUEST, invocation.userText.recordKey())
        assertFalse(invocation.userText.recordKey().contains("Respond to the user's spoken request"))
    }

    @Test fun typedTextInvocationRetainsLiteralText() {
        val invocation = ConversationInvocation("literal text", emptyList())
        assertEquals(ConversationUserText.Text("literal text"), invocation.userText)
    }
}
