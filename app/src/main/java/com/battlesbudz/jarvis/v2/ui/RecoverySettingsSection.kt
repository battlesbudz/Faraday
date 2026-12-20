package com.battlesbudz.jarvis.v2.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.battlesbudz.jarvis.v2.recipes.RecoveryAdminReceiver
import com.battlesbudz.jarvis.v2.recipes.RecoveryBurstPrefs
import com.battlesbudz.jarvis.v2.recipes.parseTrustedContacts
import kotlinx.coroutines.delay

@Composable
internal fun RecoverySettingsSection(enabled: Boolean) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val adminComponent = remember(context) { ComponentName(context, RecoveryAdminReceiver::class.java) }
    val policy = remember(context) { context.getSystemService(DevicePolicyManager::class.java) }
    val adminActive = remember(refresh) { policy?.isAdminActive(adminComponent) == true }
    val burstEnabled = remember(refresh) { RecoveryBurstPrefs.isEnabled(context) }
    val savedContacts = remember(refresh) { RecoveryBurstPrefs.trustedContacts(context) }
    var contactsText by remember(context) { mutableStateOf(RecoveryBurstPrefs.trustedContacts(context).joinToString("\n")) }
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
                "After the burst, Faraday checks the saved photos for faces on this phone. It counts faces but does not identify anyone; " +
                "the detector works best on frontal faces and may miss faces. Evidence is stored on this phone; " +
                "only Scout can fetch it through the token-guarded recipe door. " +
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
        Text("Recovery profile", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = contactsText,
            onValueChange = { contactsText = it },
            enabled = enabled,
            label = { Text("Trusted contacts (one per line: name + how to reach them)") },
            minLines = 3,
            modifier = Modifier.testTag("recovery-trusted-contacts"))
        Button(
            enabled = enabled,
            onClick = {
                val contacts = parseTrustedContacts(contactsText)
                RecoveryBurstPrefs.setTrustedContacts(context, contacts)
                contactsText = contacts.joinToString("\n")
                refresh++
            },
            modifier = Modifier.testTag("recovery-trusted-contacts-save")) { Text("Save trusted contacts") }
        Text("Currently saved:\n${savedContacts.joinToString("\n").ifEmpty { "None" }}", style = MaterialTheme.typography.bodySmall)
        Text("This list is only stored and shown here; nothing is sent to these contacts by this build.",
            style = MaterialTheme.typography.bodySmall)
    }
}
