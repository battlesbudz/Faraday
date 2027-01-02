package com.battlesbudz.jarvis.v2.pendant

/** Composition hook so voice capture and playback can reach the process pendant owner. */
internal object PendantRuntime {
    @Volatile var owner: PendantLinkOwner? = null
}
