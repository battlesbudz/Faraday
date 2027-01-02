package com.battlesbudz.jarvis.v2.voice

import com.battlesbudz.jarvis.v2.pendant.PendantLinkOwner

/** Forwards spoken-reply PCM to the pendant while keeping the phone playback path. */
internal class PendantSpeechAudioTrackFactory(
    private val delegate: SpeechAudioTrackFactory,
    private val pendant: PendantLinkOwner,
) : SpeechAudioTrackFactory {
    override fun create(sampleRate: Int, firstPhraseFrames: Int): SpeechAudioTrack =
        PendantSpeechAudioTrack(delegate.create(sampleRate, firstPhraseFrames), pendant)

    override fun releaseAfterWriterStops(track: SpeechAudioTrack) {
        delegate.releaseAfterWriterStops(track)
    }
}

private class PendantSpeechAudioTrack(
    private val delegate: SpeechAudioTrack,
    private val pendant: PendantLinkOwner,
) : SpeechAudioTrack by delegate {
    override fun write(pcm: ShortArray, offset: Int, size: Int, mode: Int): Int {
        val written = delegate.write(pcm, offset, size, mode)
        if (written > 0) pendant.offerPlaybackPcm(pcm, offset, written, delegate.sampleRate)
        return written
    }
}
