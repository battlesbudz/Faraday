// Adapted from Mika capsule placement preferences (Wang Zan, Apache-2.0).
// Faraday uses its own SharedPreferences file and names.
package com.battlesbudz.jarvis.v2.capsule

import android.content.Context
import android.provider.Settings

/** Faraday preference storage for the floating capsule. */
object CapsuleSettings {
    private const val PREFS = "faraday_capsule"
    private const val MODE = "mode"
    private const val SIDE = "side"
    private const val HEIGHT = "height_fraction"
    private const val CARD = "card_top_fraction"

    fun mode(context: Context): CapsuleMode = CapsuleMode.parse(prefs(context).getString(MODE, null))
    fun setMode(context: Context, mode: CapsuleMode) { prefs(context).edit().putString(MODE, mode.name).apply() }
    fun side(context: Context): CapsuleDockSide = runCatching {
        CapsuleDockSide.valueOf(prefs(context).getString(SIDE, null) ?: "Left")
    }.getOrDefault(CapsuleDockSide.Left)
    fun setDock(context: Context, side: CapsuleDockSide, heightFraction: Float) {
        prefs(context).edit().putString(SIDE, side.name).putFloat(HEIGHT, heightFraction.coerceIn(0f, 1f)).apply()
    }
    fun dockHeight(context: Context): Float = prefs(context).getFloat(HEIGHT, 0.5f).coerceIn(0f, 1f)
    fun cardTop(context: Context): Float = prefs(context).getFloat(CARD, 0.5f).coerceIn(0f, 1f)
    fun setCardTop(context: Context, fraction: Float) { prefs(context).edit().putFloat(CARD, fraction.coerceIn(0f, 1f)).apply() }
    fun overlayAllowed(context: Context): Boolean = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
