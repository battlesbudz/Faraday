package com.battlesbudz.jarvis.v2.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.battlesbudz.jarvis.v2.capsule.CapsuleMode
import com.battlesbudz.jarvis.v2.capsule.CapsuleOverlayController
import com.battlesbudz.jarvis.v2.capsule.CapsuleSettings
import kotlinx.coroutines.delay

@Composable
internal fun CapsuleSettingsSection() {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            revision++
            CapsuleOverlayController.refresh()
        }
    }
    val mode = remember(revision) { CapsuleSettings.mode(context) }
    val allowed = remember(revision) { CapsuleSettings.overlayAllowed(context) }
    Column(Modifier.testTag("capsule-settings")) {
        Text("Floating capsule", style = MaterialTheme.typography.titleMedium)
        Text("A small shortcut that shows Faraday’s progress while you use other apps.",
            style = MaterialTheme.typography.bodySmall)
        listOf(
            CapsuleMode.Off to ("Off" to "Keep progress in notifications."),
            CapsuleMode.DuringTasks to ("During tasks" to "Show it while Faraday is working or needs your attention."),
            CapsuleMode.Always to ("Always" to "Keep a shortcut available, including when Faraday is ready."),
        ).forEach { (choice, copy) ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                RadioButton(selected = mode == choice, onClick = {
                    CapsuleSettings.setMode(context, choice)
                    CapsuleOverlayController.refresh()
                    revision++
                }, modifier = Modifier.testTag("capsule-mode-${choice.name.lowercase()}"))
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(copy.first, style = MaterialTheme.typography.bodyMedium)
                    Text(copy.second, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text(if (allowed) "Display over other apps is allowed." else "Allow display over other apps to show the capsule.",
            style = MaterialTheme.typography.bodySmall)
        if (!allowed) TextButton(onClick = {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                .setData(Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        }, modifier = Modifier.testTag("capsule-overlay-permission")) { Text("Open display permission") }
    }
}
