package com.battlesbudz.jarvis.v2.ui

import android.Manifest
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

internal enum class PermissionKind { RUNTIME, SPECIAL, NORMAL, ACCESSIBILITY }
internal enum class PermissionAction { NONE, RUNTIME, ACCESSIBILITY, OVERLAY, BATTERY, ALARMS, INSTALL, WRITE_SETTINGS }
internal data class PermissionStep(
    val id: String,
    val title: String,
    val what: String,
    val why: String,
    val denied: String,
    val kind: PermissionKind,
    val permissions: List<String> = emptyList(),
    val action: PermissionAction = PermissionAction.NONE,
)

internal object PermissionsWizardCatalog {
    val steps = listOf(
        PermissionStep("microphone", "Microphone", "Lets Faraday hear speech during a voice call.", "Voice calls need microphone audio.", "Voice calls cannot hear speech.", PermissionKind.RUNTIME, listOf(Manifest.permission.RECORD_AUDIO), PermissionAction.RUNTIME),
        PermissionStep("camera", "Camera", "Lets Faraday show camera video when you turn it on.", "Video calls and camera based tasks need camera access.", "Video and camera based tasks will not work.", PermissionKind.RUNTIME, listOf(Manifest.permission.CAMERA), PermissionAction.RUNTIME),
        PermissionStep("notifications", "Notifications", "Shows updates while calls and tasks run.", "Android uses notifications for visible ongoing work.", "Some updates may be hidden; calls and tasks can still be used.", PermissionKind.RUNTIME, listOf(Manifest.permission.POST_NOTIFICATIONS), PermissionAction.RUNTIME),
        PermissionStep("bluetooth_scan", "Nearby pendant scan", "Lets Faraday find the Orbital pendant over Bluetooth.", "The pendant microphone and controls need a Bluetooth scan.", "Faraday cannot find the pendant.", PermissionKind.RUNTIME, listOf(Manifest.permission.BLUETOOTH_SCAN), PermissionAction.RUNTIME),
        PermissionStep("bluetooth_connect", "Pendant connection", "Lets Faraday connect to the Orbital pendant.", "Audio, battery and gestures travel over that connection.", "The pendant cannot connect.", PermissionKind.RUNTIME, listOf(Manifest.permission.BLUETOOTH_CONNECT), PermissionAction.RUNTIME),
        PermissionStep("accessibility", "Accessibility features", "Opens Android Accessibility settings, where you can enable Faraday services for screen controls or keyboard handoff.", "Selected features use the matching Faraday service you enable there.", "The related screen controls or keyboard handoff will not work.", PermissionKind.ACCESSIBILITY, action = PermissionAction.ACCESSIBILITY),
        PermissionStep("overlay", "Display over other apps", "Allows a small Faraday control to appear over another app.", "This can keep task controls available while another app is open.", "Floating task controls will not appear.", PermissionKind.SPECIAL, listOf(SettingsPermission.SYSTEM_ALERT_WINDOW), PermissionAction.OVERLAY),
        PermissionStep("battery", "Battery use", "Lets you ask Android to exempt Faraday from battery optimization.", "Long-running work may otherwise be paused sooner.", "Long-running work may stop when Android limits background activity.", PermissionKind.SPECIAL, listOf(Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS), PermissionAction.BATTERY),
        PermissionStep("alarms", "Exact alarms", "Allows scheduled workflow alarms to run at their requested time.", "Some workflows need a precise start time.", "Scheduled workflows may run later than requested.", PermissionKind.SPECIAL, listOf(Manifest.permission.SCHEDULE_EXACT_ALARM), PermissionAction.ALARMS),
        PermissionStep("install", "Install apps", "Allows Faraday to ask Android to install an app you choose.", "Used for app packages created in Faraday.", "You cannot install those packages from Faraday.", PermissionKind.SPECIAL, listOf(Manifest.permission.REQUEST_INSTALL_PACKAGES), PermissionAction.INSTALL),
        PermissionStep("system_settings", "Change system settings", "Allows a brightness workflow to change system brightness.", "The brightness workflow needs this Android setting.", "Brightness workflows cannot change system brightness.", PermissionKind.SPECIAL, listOf(SettingsPermission.WRITE_SETTINGS), PermissionAction.WRITE_SETTINGS),
        PermissionStep("connectivity_audio", "Connectivity and audio", "Allows network connections and audio routing changes.", "Faraday connects to services and adjusts call audio.", "Network features and call audio adjustments may not work.", PermissionKind.NORMAL, listOf(Manifest.permission.INTERNET, Manifest.permission.MODIFY_AUDIO_SETTINGS, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.WRITE_SECURE_SETTINGS, Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)),
        PermissionStep("background_work", "Background work", "Supports visible background tasks, wakefulness, restart recovery, and app stopping.", "These features keep requested work running and let Faraday perform actions you choose.", "Background tasks may stop, resume after restart may be unavailable, and requested app stopping will not work.", PermissionKind.NORMAL, listOf(Manifest.permission.KILL_BACKGROUND_PROCESSES, Manifest.permission.FOREGROUND_SERVICE, Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC, Manifest.permission.FOREGROUND_SERVICE_MICROPHONE, Manifest.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK, Manifest.permission.FOREGROUND_SERVICE_CAMERA, Manifest.permission.FOREGROUND_SERVICE_SPECIAL_USE, Manifest.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE, Manifest.permission.WAKE_LOCK, Manifest.permission.RECEIVE_BOOT_COMPLETED)),
    )

    fun permissionNames(): Set<String> = steps.flatMap { it.permissions }.toSet()
    fun readyCount(steps: List<PermissionStep>, ready: Map<String, Boolean>): Int = steps.count { ready[it.id] == true }
}

/** Whether the current step still needs an Android permission action. */
internal fun shouldShowPermissionAction(step: PermissionStep, ready: Boolean, runtimePermissionRequired: Boolean = true): Boolean =
    !ready && when (step.action) {
        PermissionAction.RUNTIME -> runtimePermissionRequired
        PermissionAction.ACCESSIBILITY, PermissionAction.OVERLAY, PermissionAction.BATTERY,
        PermissionAction.ALARMS, PermissionAction.INSTALL, PermissionAction.WRITE_SETTINGS -> true
        PermissionAction.NONE -> false
    }

private object SettingsPermission {
    const val SYSTEM_ALERT_WINDOW = "android.permission.SYSTEM_ALERT_WINDOW"
    const val WRITE_SETTINGS = "android.permission.WRITE_SETTINGS"
}

private fun isStepReady(context: Context, step: PermissionStep): Boolean = when (step.action) {
    PermissionAction.RUNTIME -> when {
        step.id == "notifications" && Build.VERSION.SDK_INT < 33 -> true
        (step.id == "bluetooth_scan" || step.id == "bluetooth_connect") && Build.VERSION.SDK_INT < 31 -> true
        else -> context.checkSelfPermission(step.permissions.single()) == PackageManager.PERMISSION_GRANTED
    }
    PermissionAction.ACCESSIBILITY -> {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val packageServices = context.packageManager.queryIntentServices(
            Intent("android.accessibilityservice.AccessibilityService"), PackageManager.GET_META_DATA)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name).flattenToString() }.toSet()
        val matches = enabled.split(':').map { it.trim() }.filter { it.isNotEmpty() }.toSet().intersect(packageServices)
        "${context.packageName}/" in matches || matches.any { it.startsWith("${context.packageName}/") }
    }
    PermissionAction.OVERLAY -> Settings.canDrawOverlays(context)
    PermissionAction.BATTERY -> if (Build.VERSION.SDK_INT >= 23) context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) else true
    PermissionAction.ALARMS -> if (Build.VERSION.SDK_INT >= 31) context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() else true
    PermissionAction.INSTALL -> if (Build.VERSION.SDK_INT >= 26) context.packageManager.canRequestPackageInstalls() else true
    PermissionAction.WRITE_SETTINGS -> Settings.System.canWrite(context)
    PermissionAction.NONE -> true
}

private fun permissionIntent(context: Context, step: PermissionStep): Intent = when (step.action) {
    PermissionAction.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    PermissionAction.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
    PermissionAction.BATTERY -> if (Build.VERSION.SDK_INT >= 23) Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")) else Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    PermissionAction.ALARMS -> if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")) else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    PermissionAction.INSTALL -> Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
    PermissionAction.WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
    else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
}

@Composable
internal fun PermissionsSettingsSection() {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var wizardOpen by remember { mutableStateOf(false) }
    val prefs = remember(context) { context.getSharedPreferences("permissions_wizard", Context.MODE_PRIVATE) }
    LaunchedEffect(Unit) {
        if (!prefs.getBoolean("first_settings_prompt_shown", false)) {
            prefs.edit().putBoolean("first_settings_prompt_shown", true).apply()
            if (prefs.getLong("completed_at_ms", 0L) == 0L) wizardOpen = true
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val ready = remember(refresh) { PermissionsWizardCatalog.steps.associate { it.id to isStepReady(context, it) } }
    val count = PermissionsWizardCatalog.readyCount(PermissionsWizardCatalog.steps, ready)
    val reviewed = remember(refresh) { prefs.getLong("completed_at_ms", 0L) > 0L }
    Column {
        Text("Permissions", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
        Text("$count of ${PermissionsWizardCatalog.steps.size} ready", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        if (reviewed) Text("Setup reviewed", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        TextButton(onClick = { wizardOpen = true }) { Text("Review permissions") }
    }
    if (wizardOpen) PermissionsWizardDialog(onClose = { wizardOpen = false; refresh++ })
}

@Composable
private fun PermissionsWizardDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    var stepIndex by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    val prefs = remember(context) { context.getSharedPreferences("permissions_wizard", Context.MODE_PRIVATE) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val steps = PermissionsWizardCatalog.steps
    val step = steps[stepIndex]
    val state = remember(refresh, step.id) { isStepReady(context, step) }
    val wasSkipped = remember(step.id) { prefs.getStringSet("skipped_step_ids", emptySet()).orEmpty().contains(step.id) }
    val runtimeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    fun next(skipped: Boolean) {
        val skippedIds = prefs.getStringSet("skipped_step_ids", emptySet()).orEmpty().toMutableSet()
        if (skipped) skippedIds.add(step.id) else skippedIds.remove(step.id)
        prefs.edit().putStringSet("skipped_step_ids", skippedIds).apply()
        if (stepIndex == steps.lastIndex) {
            prefs.edit().putLong("completed_at_ms", System.currentTimeMillis()).apply()
            onClose()
        } else stepIndex++
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("${stepIndex + 1} of ${steps.size}: ${step.title}") },
        text = {
            Column {
                Text("What it does: ${step.what}")
                Spacer(Modifier.height(8.dp)); Text("Why Faraday needs it: ${step.why}")
                Spacer(Modifier.height(8.dp)); Text("If skipped or denied: ${step.denied}")
                Spacer(Modifier.height(8.dp))
                Text(when {
                    step.id == "notifications" && Build.VERSION.SDK_INT < 33 -> "Current state: not needed on this Android version."
                    step.kind == PermissionKind.NORMAL -> "Current state: included by Android when Faraday is installed; there is no separate switch here."
                    state -> if (step.kind == PermissionKind.ACCESSIBILITY) "Current state: at least one Faraday accessibility service is enabled. Other Faraday services may still need enabling." else "Current state: ready."
                    else -> "Current state: not enabled."
                })
                if (wasSkipped) Text("Previously skipped; this status reflects the current state.")
                if (step.kind == PermissionKind.NORMAL) {
                    Spacer(Modifier.height(6.dp)); Text("Android includes these permissions when Faraday is installed; they cannot be changed one by one here.")
                }
            }
        },
        confirmButton = {
            val canGrant = step.action in setOf(PermissionAction.ACCESSIBILITY, PermissionAction.OVERLAY, PermissionAction.BATTERY, PermissionAction.ALARMS, PermissionAction.INSTALL, PermissionAction.WRITE_SETTINGS)
            if (step.action == PermissionAction.RUNTIME && shouldShowPermissionAction(step, state, !(step.id == "notifications" && Build.VERSION.SDK_INT < 33))) {
                Button(onClick = { runtimeLauncher.launch(step.permissions.single()) }) { Text("Grant") }
            } else if (canGrant && shouldShowPermissionAction(step, state)) {
                Button(onClick = { runCatching { context.startActivity(permissionIntent(context, step)) }; refresh++ }) { Text("Open settings") }
            } else Button(onClick = { next(false) }) { Text(if (stepIndex == steps.lastIndex) "Finish" else "Next") }
        },
        dismissButton = {
            Row {
                if (stepIndex > 0) TextButton(onClick = { stepIndex-- }) { Text("Back") }
                TextButton(onClick = { next(true) }) { Text("Skip") }
            }
        },
    )
}
