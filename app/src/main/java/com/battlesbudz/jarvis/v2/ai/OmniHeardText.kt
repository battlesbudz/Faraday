package com.battlesbudz.jarvis.v2.ai

/**
 * The heard portion of one Omni generation sequence. The generator's token
 * sequence interleaves text tokens with one AUDIO_OUT marker per speech
 * frame, and a text token is only audible once the frames generated after
 * it have actually played: a text token counts as heard iff the number of
 * AUDIO_OUT markers before it is less than [playedFrames]. Text from a
 * block whose audio never played — including a trailing block generated
 * but never reached by playback — is not heard and must not enter the
 * transcript as if spoken. The played count is clamped to the sequence's
 * AUDIO_OUT total because playback cannot pass audio never generated, and
 * the codec's finish tail can round the sample count up.
 */
internal object OmniHeardText {
    fun heardTokenIds(sequence: List<Int>, playedFrames: Long): List<Int> {
        if (playedFrames <= 0) return emptyList()
        val effectivePlayed = minOf(playedFrames, sequence.count { it == OmniSpeechTokens.AUDIO_OUT }.toLong())
        if (effectivePlayed <= 0) return emptyList()
        val heard = ArrayList<Int>()
        var framesBefore = 0L
        for (token in sequence) {
            if (token == OmniSpeechTokens.AUDIO_OUT) {
                framesBefore++
                continue
            }
            if (framesBefore < effectivePlayed) heard += token
        }
        return heard
    }
}
