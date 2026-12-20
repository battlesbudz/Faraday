package com.battlesbudz.jarvis.v2

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * Android and Samsung battery limits can kill Faraday background work and
 * turn accessibility off. Default-on means Faraday asks once by itself on
 * first run instead of waiting for the user to find a settings button.
 * Android still shows its own allow or deny dialog; Faraday cannot grant this
 * to itself.
 */
object BatteryWhitelist {
    private const val PREFERENCES = "battery_whitelist"
    private const val SETUP_PROMPT_SHOWN = "setup_prompt_shown"

    fun shouldPrompt(
        isIgnoringBatteryOptimizations: Boolean,
        setupPromptAlreadyShown: Boolean,
    ): Boolean = !isIgnoringBatteryOptimizations && !setupPromptAlreadyShown

    fun isExempt(context: Context): Boolean = try {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    } catch (_: Exception) {
        false
    }

    fun maybePromptOnSetup(context: Context): Boolean {
        return try {
            val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            val alreadyShown = preferences.getBoolean(SETUP_PROMPT_SHOWN, false)
            if (!shouldPrompt(isExempt(context), alreadyShown)) {
                false
            } else {
                preferences.edit().putBoolean(SETUP_PROMPT_SHOWN, true).apply()
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:" + context.packageName))
                    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    true
                } catch (_: Exception) {
                    try {
                        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        true
                    } catch (_: Exception) {
                        false
                    }
                }
            }
        } catch (_: Exception) {
            false
        }
    }
}
