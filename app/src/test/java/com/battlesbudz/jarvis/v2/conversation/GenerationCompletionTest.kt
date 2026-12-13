package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ai.GenerationCompletion
import com.battlesbudz.jarvis.v2.ai.GenerationResult
import com.battlesbudz.jarvis.v2.ai.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Test

class GenerationCompletionTest {
    @Test fun noTextAndNoToolCallsIsTypedEmptyButToolOnlyCompletionIsComplete() {
        assertEquals(GenerationCompletion.EMPTY, GenerationResult("", 0, null).completion)
        assertEquals(GenerationCompletion.EMPTY, GenerationResult(" \n", 0, null).completion)
        assertEquals(GenerationCompletion.COMPLETE,
            GenerationResult("", 0, null, toolCalls = listOf(ToolCall("open_app", "{}"))).completion)
    }
}
