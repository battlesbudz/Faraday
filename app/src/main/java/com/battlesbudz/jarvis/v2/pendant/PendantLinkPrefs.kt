package com.battlesbudz.jarvis.v2.pendant

import android.content.Context

/** BLE stays the default. Loopback is only for the Orbital Emulator on this phone. */
object PendantLinkPrefs {
    private const val PREFS = "orbital_pendant"
    private const val KEY_LOOPBACK = "use_emulator_loopback"
    const val LOOPBACK_PORT = 17820

    fun useLoopback(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_LOOPBACK, false)

    fun setUseLoopback(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_LOOPBACK, enabled).apply()
    }
}
