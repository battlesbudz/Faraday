package com.battlesbudz.jarvis.v2.ui

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
    val locationStatus = remember(refresh) {
        recoveryLocationPermissionStatus(
            fineGranted = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED,
            coarseGranted = context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var adminLaunchFailed by remember { mutableStateOf(false) }
    val adminLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        adminLaunchFailed = false
        refresh++
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh++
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
                "the detector works best on frontal faces and may miss faces. Evidence is stored privately in the app on this phone. " +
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
                    adminLaunchFailed = false
                    try {
                        adminLauncher.launch(intent)
                    } catch (_: Exception) {
                        adminLaunchFailed = true
                    }
                }) { Text("Activate recovery device admin") }
        }
        if (adminLaunchFailed) {
            Text("Could not open device admin activation. Try again.", style = MaterialTheme.typography.bodySmall)
        }
        Text(
            if (cameraGranted) "Camera permission: granted" else "Camera permission: not granted; photos cannot be captured.",
            style = MaterialTheme.typography.bodySmall)
        if (!cameraGranted) {
            TextButton(
                enabled = enabled,
                onClick = { permissionLauncher.launch(arrayOf(android.Manifest.permission.CAMERA)) },
                modifier = Modifier.testTag("recovery-camera-permission-button"),
            ) { Text("Allow camera") }
        }
        Text(
            when (locationStatus) {
                RecoveryLocationPermissionStatus.PRECISE_GRANTED -> "Location permission: precise granted"
                RecoveryLocationPermissionStatus.APPROXIMATE_ONLY -> "Location permission: approximate only"
                RecoveryLocationPermissionStatus.NOT_GRANTED -> "Location permission: not granted"
            },
            style = MaterialTheme.typography.bodySmall)
        if (locationStatus != RecoveryLocationPermissionStatus.PRECISE_GRANTED) {
            TextButton(
                enabled = enabled,
                onClick = {
                    permissionLauncher.launch(arrayOf(
                        android.Manifest.permission.ACCESS_FINE_LOCATION,
                        android.Manifest.permission.ACCESS_COARSE_LOCATION,
                    ))
                },
                modifier = Modifier.testTag("recovery-location-permission-button"),
            ) { Text("Allow precise location") }
        }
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
        Text("This list is only stored and shown here; nothing is sent to these contacts.",
            style = MaterialTheme.typography.bodySmall)
    }
}
