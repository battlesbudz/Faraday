package com.battlesbudz.jarvis.v2.actions

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.delay

/**
 * Muse-authored (Battles's explicit exception, 2026-12-20): draws the owner's
 * stored pattern on the lock screen, once, only after SystemUI's own pattern
 * view is confirmed in the accessibility tree. Points go nowhere else: if the
 * pattern view cannot be confirmed, nothing is drawn. PIN/password kinds are
 * refused here — this mechanism is pattern-only.
 */
class AndroidPatternUnlockEntry(private val context: Context) : UnlockEntryMechanism {
    override fun isAvailable(): Boolean = ScreenControlService.patternEntryAvailable()

    override suspend fun enter(credential: DeviceCredential): UnlockEntryResult {
        if (credential.kind != UnlockCredentialKind.PATTERN) return UnlockEntryResult.REFUSED
        val chars = credential.copyChars()
        try {
            val points = PatternGeometry.decode(chars) ?: return UnlockEntryResult.REFUSED
            wakeScreen()
            // The pattern pad may need a swipe up from the lock screen first;
            // try confirming the view, swipe once, then confirm again.
            var bounds = awaitPatternBounds()
            if (bounds == null) {
                ScreenControlService.swipeUpOnLockScreen()
                delay(700)
                bounds = awaitPatternBounds()
            }
            val rect = bounds ?: return UnlockEntryResult.REFUSED
            val centers = PatternGeometry.cellCenters(rect.left, rect.top, rect.right, rect.bottom, points)
            if (!ScreenControlService.drawPatternPath(centers)) return UnlockEntryResult.REFUSED
            delay(900)
            val locked = context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
            return if (locked) UnlockEntryResult.WRONG_CREDENTIAL else UnlockEntryResult.ENTERED
        } finally {
            chars.fill('\u0000')
        }
    }

    private suspend fun awaitPatternBounds(): android.graphics.Rect? {
        repeat(6) {
            ScreenControlService.lockPatternBounds()?.let { return it }
            delay(350)
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        runCatching {
            val power = context.getSystemService(PowerManager::class.java) ?: return
            if (power.isInteractive) return
            val lock = power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "faraday:pattern-unlock",
            )
            lock.acquire(10_000)
            lock.release()
        }
    }
}
