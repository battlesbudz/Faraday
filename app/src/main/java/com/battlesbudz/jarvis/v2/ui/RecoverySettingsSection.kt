package com.battlesbudz.jarvis.v2.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.battlesbudz.jarvis.v2.recipes.RecoveryAdminReceiver
import com.battlesbudz.jarvis.v2.recipes.RecoveryBurstPrefs
import kotlinx.coroutines.delay

@Composable
internal fun RecoverySettingsSection(enabled: Boolean) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val adminComponent = remember(context) { ComponentName(context, RecoveryAdminReceiver::class.java) }
    val policy = remember(context) { context.getSystemService(DevicePolicyManager::class.java) }
    val adminActive = remember(refresh) { policy?.isAdminActive(adminComponent) == true }
    val burstEnabled = remember(refresh) { RecoveryBurstPrefs.isEnabled(context) }
    val cameraGranted = remember(refresh) {
        context.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            refresh++
        }
    }

    Column {
        Text("Lost phone recovery", style = MaterialTheme.typography.titleMedium)
        Text(
            "After a wrong PIN, password, or pattern, Faraday takes up to 3 front-camera photos and checks location. " +
                "Evidence is stored on this phone; only Scout can fetch it through the token-guarded recipe door. " +
                "The green camera dot may show for a few seconds.",
            style = MaterialTheme.typography.bodySmall)
        Row {
            Text("Recovery burst on", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = burstEnabled,
                enabled = enabled,
                onCheckedChange = { checked ->
                    RecoveryBurstPrefs.setEnabled(context, checked)
                    refresh++
                },
                modifier = Modifier.testTag("recovery-burst-toggle"))
        }
        Text(
            if (adminActive) "Device admin: active" else "Device admin: not active",
            style = MaterialTheme.typography.bodySmall)
        if (!adminActive) {
            TextButton(
                enabled = enabled,
                onClick = {
                    val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                            "Faraday needs device admin access to detect failed lock-screen attempts for the recovery burst.")
                    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text("Activate recovery device admin") }
        }
        Text(
            if (cameraGranted) "Camera permission: granted" else "Camera permission: not granted; photos cannot be captured.",
            style = MaterialTheme.typography.bodySmall)
    }
}
