package com.battlesbudz.jarvis.v2.voice

import org.junit.Assert.*
import org.junit.Test

class SherpaTtsConfigTest {
    @Test fun northernPiperUsesVitsAndPersistsItsOwnIdentity() {
        val engine = TtsEngine.PIPER_NORTHERN
        val config = sherpaTtsConfig(engine, "/models/northern", 2)
        assertEquals(engine, TtsEngine.fromId(engine.id))
        assertEquals("/models/northern/en_GB-northern_english_male-medium.onnx", config.model.vits.model)
        assertEquals("/models/northern/tokens.txt", config.model.vits.tokens)
        assertEquals("/models/northern/lexicon-en-gb.txt", config.model.vits.lexicon)
        assertEquals("", config.model.vits.dataDir)
        assertTrue(config.model.kokoro.model.isEmpty())
        assertTrue(config.model.pocket.lmMain.isEmpty())
        assertEquals(engine.modelBytes, NorthernPiperSpec.files[engine.modelFile])
        assertTrue(NorthernPiperSpec.files.containsKey("MODEL_CARD"))
        assertTrue(NorthernPiperSpec.files.containsKey("lexicon-en-gb.txt"))
        assertFalse(NorthernPiperSpec.files.keys.any { it.startsWith("espeak-ng-data/") })
    }

    @Test fun piperPassagesDisableNativeSentenceSplittingAndKeepNaturalPauses() {
        val passage = sherpaTtsConfig(TtsEngine.PIPER_NORTHERN, "/models/northern", 4, piperWholePassage = true)
        assertEquals(0, passage.maxNumSentences)
        assertEquals(1f, passage.silenceScale, 0f)
        val legacy = sherpaTtsConfig(TtsEngine.PIPER_NORTHERN, "/models/northern", 4)
        assertEquals(1, legacy.maxNumSentences)
        assertEquals(1f, legacy.silenceScale, 0f)
    }

    @Test fun frenchPiperUsesItsOwnModelAndExtractedManifest() {
        val engine = TtsEngine.PIPER_FRENCH
        val config = sherpaTtsConfig(engine, "/models/french", 2)
        assertEquals("/models/french/fr_FR-siwis-medium.onnx", config.model.vits.model)
        assertEquals("/models/french/lexicon-fr.txt", config.model.vits.lexicon)
        assertEquals(63149190L, engine.modelBytes)
        assertEquals(59958938L, engine.archiveBytes)
        assertEquals("bd4604ecc126819233e831241dc4347542b90af37990f5aa69b050f471a051a0", engine.archiveSha256)
        assertEquals(
            "https://github.com/battlesbudz/Faraday/releases/download/piper-voices-no-espeak-v1/vits-piper-fr_FR-siwis-medium-no-espeak.tar.bz2",
            engine.archiveUrl
        )
        assertFalse(engine.archiveUrl.contains("k2-fsa/sherpa-onnx"))
        assertEquals(59908526L, TtsEngine.PIPER_NORTHERN.archiveBytes)
        assertEquals("07c0ec29e533f55f25564e450a1fc26256649c93e815a8315016475ba28e2918", TtsEngine.PIPER_NORTHERN.archiveSha256)
        assertEquals(
            "https://github.com/battlesbudz/Faraday/releases/download/piper-voices-no-espeak-v1/vits-piper-en_GB-northern_english_male-medium-no-espeak.tar.bz2",
            TtsEngine.PIPER_NORTHERN.archiveUrl
        )
        assertFalse(TtsEngine.PIPER_NORTHERN.archiveUrl.contains("k2-fsa/sherpa-onnx"))
        assertEquals(63149190L, FrenchPiperSpec.files[engine.modelFile])
        assertTrue(FrenchPiperSpec.files.containsKey("MODEL_CARD"))
        assertTrue(FrenchPiperSpec.files.containsKey("lexicon-fr.txt"))
        assertFalse(FrenchPiperSpec.files.keys.any { it.startsWith("espeak-ng-data/") })
        assertFalse(FrenchPiperSpec.files.keys.any { it.startsWith("test_wavs/") })
    }
}
