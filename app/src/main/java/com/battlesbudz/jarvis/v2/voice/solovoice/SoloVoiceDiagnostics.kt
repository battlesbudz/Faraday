package com.battlesbudz.jarvis.v2.voice.solovoice

/** Text diagnostics for exports; this package intentionally does not depend on diagnostics. */
object SoloVoiceDiagnostics {
    fun snapshot(): String {
        return runCatching {
            val d = SoloVoiceEngine.diagnostics()
            buildString {
                appendLine("SoloVoice phone probe:")
                appendLine("enrolled=${d.enrolled} enrolledAt=${d.enrolledAt ?: "unknown"}")
                appendLine("EQ alpha=${d.alpha} lowShelfDb=${d.lowDb} high500Db=${d.high500Db} high1800Db=${d.high1800Db} renormGain=${d.renormGain}")
                appendLine("enrollmentSpectrum ${SoloVoiceEq.statsText(d.enrollmentStats)}")
                appendLine("rawMicSpectrum ${SoloVoiceEq.statsText(d.rawMicStats)}")
                appendLine("enabled=${d.enabled} steps=${d.steps} resets=${d.resets} continuousSinceMs=${d.continuousSinceMs}")
                appendLine("totalInferenceMs=${d.totalInferenceMs} meanMsPerStep=${d.meanMsPerStep} maxMsPerStep=${d.maxMsPerStep} RTF=${d.rtf}")
                appendLine("lastError=${d.error} modelAssets=${d.assetSizes} ortVersion=${d.ortVersion}")
            }
        }.getOrElse { error ->
            "SoloVoice phone probe: diagnostics error=${error.javaClass.simpleName}: ${error.message ?: "no message"}"
        }
    }
}
