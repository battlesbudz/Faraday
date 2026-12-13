package com.battlesbudz.jarvis.v2.voice

/** Retained acoustic episode bound for reversible barge pauses. */
object InterruptionTiming {
    const val CANDIDATE_RETAIN_MS = 7100L
    /** Silence that ends a speech episode for retention purposes. Matches the
     *  existing dead-candidate scale (~800 ms) with margin for brief pauses. */
    const val EPISODE_GAP_MS = 1000L
}
