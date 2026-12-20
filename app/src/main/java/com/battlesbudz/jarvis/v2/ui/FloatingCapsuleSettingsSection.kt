package com.battlesbudz.jarvis.v2.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.delay

@Composable
internal fun FloatingCapsuleSettingsSection(enabled: Boolean) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        FloatingCapsuleController.refresh(context)
        while (true) {
            delay(2_000)
            refresh++
            if (FloatingCapsuleSettings.isEnabled(context) && FloatingCapsuleSettings.canDrawOverlays(context)) {
                FloatingCapsuleController.refresh(context)
            }
        }
    }

    val capsuleEnabled = remember(refresh) { FloatingCapsuleSettings.isEnabled(context) }
    val canDrawOverlays = remember(refresh) { FloatingCapsuleSettings.canDrawOverlays(context) }
    val showing = remember(refresh) { FloatingCapsuleController.isShowing() }

    Column {
        Text("Floating capsule", style = MaterialTheme.typography.titleMedium)
        Text(
            "A small pill that floats over other apps showing Faraday status; tap it to open Faraday, " +
                "tap Stop to stop the current screen task, and drag to move it. Off unless you turn it on.",
            style = MaterialTheme.typography.bodySmall)
        Row {
            Text("Floating capsule on", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = capsuleEnabled,
                enabled = enabled,
                onCheckedChange = { checked ->
                    FloatingCapsuleSettings.setEnabled(context, checked)
                    FloatingCapsuleController.refresh(context)
                    refresh++
                },
                modifier = androidx.compose.ui.Modifier.testTag("floating-capsule-toggle"))
        }
        if (capsuleEnabled && !canDrawOverlays) {
            Text("Android still needs the display over other apps permission.", style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = enabled, onClick = {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                } catch (_: Exception) {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            }) { Text("Allow display over other apps") }
        } else if (capsuleEnabled && canDrawOverlays) {
            Text(
                if (showing) "Capsule is showing over other apps."
                else "Capsule will appear over other apps.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
