package com.battlesbudz.jarvis.v2.voice

/** Installed files listed from the pinned French Piper archive; espeak-ng-data and demo WAVs are excluded. */
internal object FrenchPiperSpec {
    const val lexiconAsset = "voice/lexicon-fr.txt"
    const val lexiconFile = "lexicon-fr.txt"
    val files = mapOf(
        "fr_FR-siwis-medium.onnx.json" to 4875L,
        "fr_FR-siwis-medium.onnx" to 63149190L,
        "MODEL_CARD" to 284L,
        "tokens.txt" to 921L,
        lexiconFile to 2557806L,
    )
    val requiredNames = setOf(
        "fr_FR-siwis-medium.onnx.json",
        "fr_FR-siwis-medium.onnx",
        "MODEL_CARD",
        "tokens.txt",
        lexiconFile,
    )
}
