package com.battlesbudz.jarvis.v2.display

/** Pure decisions shared by the operated-display owner and its tests. */
object DisplayMechanicsPolicy {
    const val KEEP_AWAKE_INTERVAL_MS = 4_000L
    const val IME_POLICY_LOCAL = 0
    const val WINDOWING_MODE_FULLSCREEN = 1

    fun shouldKeepAwake(displayId: Int, ownedDisplayIds: Collection<Int>): Boolean =
        displayId != 0 && displayId in ownedDisplayIds

    fun orientationLabel(rotation: Int): String = when (rotation) {
        0 -> "portrait"
        1 -> "landscape"
        2 -> "reverse_portrait"
        3 -> "reverse_landscape"
        else -> "unknown"
    }

    fun frameRoute(appReaderActive: Boolean): String =
        if (appReaderActive) "app_imagereader" else "helper_binder"

    fun surfaceRouteAccepted(displayId: Int): Boolean = displayId > 0
}
