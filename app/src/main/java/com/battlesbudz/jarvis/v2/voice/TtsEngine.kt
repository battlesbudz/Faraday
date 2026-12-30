package com.battlesbudz.jarvis.v2.voice

/** Keep precision, voice and model identity visible in every comparison. */
enum class TtsEngine(
    val id: String, val label: String, val directory: String, val modelFile: String,
    val speaker: Int, val archiveBytes: Long, val archiveSha256: String, val previousArchiveSha256: String,
    val archiveUrl: String, val modelBytes: Long,
    val modelSha256: String, val lexiconFile: String, val lexiconAsset: String
) {
    PIPER_NORTHERN("piper_northern_english_male_medium", "Piper — Northern English Male",
        "vits-piper-en_GB-northern_english_male-medium", "en_GB-northern_english_male-medium.onnx", 0,
        59908526, "07c0ec29e533f55f25564e450a1fc26256649c93e815a8315016475ba28e2918",
        "2bb2c1e709f58c11f17c693b3b38f500e110e7f54f2651774ec48b8d41f12c55",
        "https://github.com/battlesbudz/Faraday/releases/download/piper-voices-no-espeak-v1/vits-piper-en_GB-northern_english_male-medium-no-espeak.tar.bz2",
        63201430L, "",
        "lexicon-en-gb.txt", "voice/lexicon-en-gb.txt"),
    PIPER_FRENCH("piper_french_siwis_medium", "Piper — French Siwis", "vits-piper-fr_FR-siwis-medium",
        "fr_FR-siwis-medium.onnx", 0, 59958938, "bd4604ecc126819233e831241dc4347542b90af37990f5aa69b050f471a051a0",
        "375909aa30842b3a4efa10b1beb1d761af792960ae6873b4d53889f96c66195b",
        "https://github.com/battlesbudz/Faraday/releases/download/piper-voices-no-espeak-v1/vits-piper-fr_FR-siwis-medium-no-espeak.tar.bz2",
        63149190L,
        "b015076c2bedcff22fbedd5da6ffb49b7d0abb2e3bdc51e1a7906e0000e411ed",
        "lexicon-fr.txt", "voice/lexicon-fr.txt");

    val french: Boolean get() = this == PIPER_FRENCH
    val version: String get() = "$directory / speaker=$speaker / sherpa-2.0.4"
    companion object {
        // Historical diagnostics retain retired IDs rather than being relabeled as the fallback.
        fun diagnosticLabel(id: String) = entries.firstOrNull { it.id == id }?.label
            ?: when (id) {
                "kokoro" -> "Kokoro original (retired)"
                "pocket_paul" -> "Pocket TTS — Paul (retired)"
                "piper_miro_high" -> "Piper Miro High (British) (retired)"
                "kokoro_int8" -> "Kokoro INT8 (retired)"
                "piper" -> "Piper Lessac (US) (retired)"
                "piper_alan" -> "Piper Alan (British) (retired)"
                "piper_ryan_high" -> "Piper Ryan High (US) (retired)"
                else -> id.ifBlank { "Unknown voice" }
            }
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: PIPER_NORTHERN
    }
}
