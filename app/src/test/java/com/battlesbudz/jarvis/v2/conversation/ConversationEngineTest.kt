package com.battlesbudz.jarvis.v2.conversation

import com.battlesbudz.jarvis.v2.ai.ModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ConversationEngineTest {
    @Test fun unknownAndMissingIdsKeepLiteRtDefault() {
        assertEquals(ConversationEngine.LITERT, ConversationEngine.fromId(null))
        assertEquals(ConversationEngine.LITERT, ConversationEngine.fromId("removed_engine"))
    }

    @Test fun knownEngineIdRoundTrips() {
        assertEquals(ConversationEngine.LLAMA_BRO, ConversationEngine.fromId("llama_bro"))
    }

    @Test fun llamaModelCatalogPinsTheCharteredArtifactAndInputLimits() {
        val spec = ModelCatalog.qwen25_3bGguf
        assertEquals("Qwen2.5-3B-Instruct-GGUF-Q4_K_M", spec.id)
        assertEquals("Qwen2.5-3B-Instruct-Q4_K_M.gguf", spec.fileName)
        assertEquals(1_929_903_264L, spec.downloadBytes)
        assertEquals(false, spec.supportsAudio)
        assertEquals(false, spec.supportsVision)
        assertFalse(spec.supportsTools)
    }
}
