package com.battlesbudz.jarvis.v2.recipes

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserHandle

class RecoveryAdminReceiver : DeviceAdminReceiver() {
    override fun onPasswordFailed(context: Context, intent: Intent, user: UserHandle) {
        try { super.onPasswordFailed(context, intent, user) } catch (_: Throwable) { }
        runCatching {
            if (!RecoveryBurstPrefs.isEnabled(context)) return
            val now = System.currentTimeMillis()
            if (!shouldBurst(true, now, RecoveryBurstPrefs.lastBurstAtMs(context))) return
            RecoveryBurstPrefs.recordFailure(context, now)
            RecoveryBurstPrefs.recordBurst(context, now)
            startBurst(context, "wrong_credential", now)
        }
    }

    override fun onPasswordSucceeded(context: Context, intent: Intent, user: UserHandle) {
        try { super.onPasswordSucceeded(context, intent, user) } catch (_: Throwable) { }
        runCatching {
            if (!RecoveryBurstPrefs.isEnabled(context)) return
            val now = System.currentTimeMillis()
            val failure = RecoveryBurstPrefs.lastFailureAtMs(context) ?: return
            if (now < failure || now - failure > 10 * 60_000L) return
            if (!shouldBurst(true, now, RecoveryBurstPrefs.lastBurstAtMs(context))) return
            RecoveryBurstPrefs.recordBurst(context, now)
            startBurst(context, "unlock_after_failures", now)
        }
    }

    override fun onEnabled(context: Context, intent: Intent) {
        try { super.onEnabled(context, intent) } catch (_: Throwable) { }
    }

    override fun onDisabled(context: Context, intent: Intent) {
        try { super.onDisabled(context, intent) } catch (_: Throwable) { }
    }

    private fun startBurst(context: Context, trigger: String, epochMs: Long) {
        val serviceIntent = Intent(context, RecoveryBurstService::class.java)
            .putExtra(RecoveryBurstService.EXTRA_TRIGGER, trigger)
            .putExtra(RecoveryBurstService.EXTRA_EPOCH_MS, epochMs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(serviceIntent)
        else context.startService(serviceIntent)
    }
}
