package com.battlesbudz.jarvis.v2.voice

/** Installed files from the checksum-pinned Faraday Piper archive, which omits espeak-ng-data. */
internal object NorthernPiperSpec {
    const val lexiconAsset = "voice/lexicon-en-gb.txt"
    const val lexiconFile = "lexicon-en-gb.txt"
    val files = mapOf(
        "en_GB-northern_english_male-medium.onnx" to 63201430L,
        "MODEL_CARD" to 305L,
        "en_GB-northern_english_male-medium.onnx.json" to 4847L,
        "tokens.txt" to 907L,
        lexiconFile to 5582767L,
    )
    val requiredNames = setOf(
        "en_GB-northern_english_male-medium.onnx",
        "MODEL_CARD",
        "en_GB-northern_english_male-medium.onnx.json",
        "tokens.txt",
        lexiconFile,
    )
}
