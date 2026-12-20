package com.battlesbudz.jarvis.v2.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.battlesbudz.jarvis.v2.privilege.PairingNotifier
import com.battlesbudz.jarvis.v2.privilege.PairingSetupController
import com.battlesbudz.jarvis.v2.privilege.PairingSetupState
import com.battlesbudz.jarvis.v2.privilege.PairingWizardFlow
import com.battlesbudz.jarvis.v2.privilege.PairingWizardSystemState
import com.battlesbudz.jarvis.v2.JarvisRuntime
import com.battlesbudz.jarvis.v2.display.AndroidOperatedDisplayCheckPort
import com.battlesbudz.jarvis.v2.display.OperatedDisplayCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-facing pairing and revocation controls for the A1 helper. */
@Composable
internal fun AppControlPairingSection(enabled: Boolean, controller: PairingSetupController? = null) {
    val context = LocalContext.current
    val pairing = controller ?: remember { PairingSetupController.get(context) }
    val state by pairing.state.collectAsState()
    var status by remember(pairing) { mutableStateOf(pairing.status()) }
    var system by remember(context) { mutableStateOf(PairingWizardSystemState.read(context)) }
    var code by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var manualExpanded by remember { mutableStateOf(false) }
    var repairMode by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(emptySet<PairingWizardFlow.Step>()) }
    var revisit by remember { mutableStateOf<PairingWizardFlow.Step?>(null) }
    var fallbackStep by remember { mutableStateOf<PairingWizardFlow.Step?>(null) }
    var fallbackConfirmation by remember { mutableStateOf("I've turned it on, next") }
    var piece0Running by remember { mutableStateOf(false) }
    var piece0Lines by remember { mutableStateOf(emptyList<String>()) }
    val piece0Scope = rememberCoroutineScope()
    var permissionGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionGranted = granted
    }

    LaunchedEffect(context, pairing, state) {
        while (true) {
            status = pairing.status()
            system = PairingWizardSystemState.read(context)
            permissionGranted = if (Build.VERSION.SDK_INT >= 33) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else true
            delay(1_000)
        }
    }
    LaunchedEffect(state.lastMessage) {
        if (repairMode && state.lastMessage?.startsWith("Paired.") == true) repairMode = false
    }
    LaunchedEffect(revisit, confirmed, system, state.dialogFound, status.present) {
        val step = revisit ?: return@LaunchedEffect
        val readingIsOn = when (step) {
            PairingWizardFlow.Step.Accessibility -> system.accessibilityRunning
            PairingWizardFlow.Step.DeveloperOptions -> system.developerOptions != false
            PairingWizardFlow.Step.UsbDebugging -> system.usbDebugging != false
            PairingWizardFlow.Step.WirelessDebugging -> system.wirelessDebugging != false
            PairingWizardFlow.Step.PairingCode -> state.dialogFound
            PairingWizardFlow.Step.Connect -> status.present
        }
        if (step in confirmed || readingIsOn) revisit = null
    }

    val helperConnected = status.present
    val runPiece0 = {
        if (!piece0Running) {
            piece0Running = true
            piece0Lines = listOf("Operated display check running…")
            val runtime = JarvisRuntime.get(context)
            piece0Scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    OperatedDisplayCheck(AndroidOperatedDisplayCheckPort(
                        context = context.applicationContext,
                        pairingConnectedValue = status.present,
                        record = runtime.diagnosticRecorder::recordImportant,
                    )).run()
                }
                piece0Lines = outcome.lines
                piece0Running = false
            }
        }
    }
    if (helperConnected && !repairMode) {
        Text("Phone control is set up", style = MaterialTheme.typography.titleMedium)
        Text("Helper status: connected.", style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("app_control_pairing_status"))
        OperatedDisplayCheckControls(enabled, piece0Running, piece0Lines, runPiece0)
        TextButton(enabled = enabled, onClick = {
            repairMode = true
            manualExpanded = false
            confirmed = emptySet()
        }) { Text("Pair again") }
        TextButton(enabled = enabled, modifier = Modifier.testTag("app_control_pairing_revoke"), onClick = pairing::revoke) {
            Text("Revoke pairing")
        }
        return
    }

    val paired = !repairMode && (helperConnected ||
        status.reason?.contains("consented wireless-debugging recovery did not establish") == true ||
        state.lastMessage?.startsWith("Paired.") == true)
    val lastFailure = state.lastMessage?.takeIf {
        !state.attemptInFlight && !it.startsWith("Paired.") &&
            !it.startsWith("Pairing revoked.")
    }
    val input = PairingWizardFlow.Input(
        developerOptions = system.developerOptions,
        usbDebugging = system.usbDebugging,
        wirelessDebugging = system.wirelessDebugging,
        wifiConnected = system.wifiConnected,
        accessibilityRunning = system.accessibilityRunning,
        notificationsAllowed = system.notificationsAllowed,
        pairingChannelBlocked = system.pairingChannelBlocked,
        helperPresent = false,
        paired = paired,
        armed = state.armed,
        attemptInFlight = state.attemptInFlight,
        dialogFound = state.dialogFound,
        lastFailure = if (revisit == null) lastFailure else null,
        confirmed = confirmed,
    )
    var view = PairingWizardFlow.evaluate(input)
    if (revisit != null) {
        val step = revisit!!
        view = view.copy(
            phase = if (state.armed || state.attemptInFlight) PairingWizardFlow.Phase.Working else PairingWizardFlow.Phase.Guide,
            currentStep = step,
            marks = view.marks + (step to PairingWizardFlow.Mark.Current),
            suspect = null,
        )
    }
    fun openSettings(
        intent: Intent,
        pairBeforeOpen: Boolean = false,
        fallbackText: String = "I've turned it on, next",
        stepOverride: PairingWizardFlow.Step? = null,
    ) {
        // Todo rows can open their destination before the wizard marks them current.
        val step = stepOverride ?: view.currentStep
        if (pairBeforeOpen) pairing.arm()
        val resolvable = runCatching { context.packageManager.resolveActivity(intent, 0) != null }.getOrDefault(false)
        if (!resolvable) {
            fallbackStep = step
            fallbackConfirmation = fallbackText
            return
        }
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure {
                if (pairBeforeOpen) pairing.disarm()
                fallbackStep = step
                fallbackConfirmation = fallbackText
            }
    }

    fun notificationAction(stepOverride: PairingWizardFlow.Step? = null) {
        when {
            Build.VERSION.SDK_INT >= 33 && !permissionGranted -> permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            system.pairingChannelBlocked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                openSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    putExtra(Settings.EXTRA_CHANNEL_ID, PairingNotifier.CHANNEL_ID)
                }, fallbackText = "I've turned on notifications, next", stepOverride = stepOverride)
            }
            else -> openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }, fallbackText = "I've turned on notifications, next", stepOverride = stepOverride)
        }
    }

    Column {
        Text("App control pairing", style = MaterialTheme.typography.titleMedium)
        Text(
            helperStatusText(status.present, status.reason),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("app_control_pairing_status"),
        )
        OperatedDisplayCheckControls(enabled, piece0Running, piece0Lines, runPiece0)
        if (view.phase == PairingWizardFlow.Phase.Failed && revisit == null) {
            Text(pairingFailureText(lastFailure.orEmpty()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        PairingWizardFlow.steps.forEachIndexed { index, step ->
            val mark = view.marks[step] ?: PairingWizardFlow.Mark.Todo
            val title = stepTitle(step)
            when (mark) {
                PairingWizardFlow.Mark.Done -> Text("${index + 1}. $title · ${if (step in switchSteps || step == PairingWizardFlow.Step.Accessibility) "On" else "Done"}", style = MaterialTheme.typography.bodyMedium)
                PairingWizardFlow.Mark.Skipped -> Text("${index + 1}. $title", style = MaterialTheme.typography.bodyMedium)
                PairingWizardFlow.Mark.Failed -> Text("${index + 1}. $title · Needs a check", style = MaterialTheme.typography.bodyMedium)
                PairingWizardFlow.Mark.Current -> {
                    Text("${index + 1}. $title", style = MaterialTheme.typography.titleSmall)
                    PairingStepBody(
                        step = step,
                        view = view,
                        enabled = enabled,
                        fallbackStep = fallbackStep,
                        fallbackConfirmation = fallbackConfirmation,
                        state = state,
                        pairing = pairing,
                        code = code,
                        port = port,
                        manualExpanded = manualExpanded,
                        onCodeChange = { code = it },
                        onPortChange = { port = it },
                        onToggleManual = { manualExpanded = !manualExpanded },
                        onClearFallback = { fallbackStep = null },
                        onStepConfirm = { confirmed = confirmed + step; revisit = null },
                        onStepFallbackConfirm = { confirmed = confirmed + step; fallbackStep = null; revisit = null },
                        onOpenSettings = { intent, pairBeforeOpen, fallbackText ->
                            openSettings(intent, pairBeforeOpen, fallbackText, step)
                        },
                        onNotificationAction = { notificationAction(it) },
                    )
                }
                PairingWizardFlow.Mark.Todo -> {
                    Text("${index + 1}. $title", style = MaterialTheme.typography.bodyMedium)
                    PairingStepBody(
                        step = step,
                        view = view,
                        enabled = enabled,
                        fallbackStep = fallbackStep,
                        fallbackConfirmation = fallbackConfirmation,
                        state = state,
                        pairing = pairing,
                        code = code,
                        port = port,
                        manualExpanded = manualExpanded,
                        onCodeChange = { code = it },
                        onPortChange = { port = it },
                        onToggleManual = { manualExpanded = !manualExpanded },
                        onClearFallback = { fallbackStep = null },
                        onStepConfirm = { confirmed = confirmed + step; revisit = null },
                        onStepFallbackConfirm = { confirmed = confirmed + step; fallbackStep = null; revisit = null },
                        onOpenSettings = { intent, pairBeforeOpen, fallbackText ->
                            openSettings(intent, pairBeforeOpen, fallbackText, step)
                        },
                        onNotificationAction = { notificationAction(it) },
                    )
                }
            }
        }

        if (view.phase == PairingWizardFlow.Phase.Failed && revisit == null && view.suspect != null) {
            val suspect = view.suspect
            TextButton(enabled = enabled, onClick = {
                confirmed = confirmed - suspect
                revisit = suspect
            }) {
                Text("Back to '${stepTitle(suspect)}'")
            }
        }

        if (state.armed && view.marks[PairingWizardFlow.Step.PairingCode] != PairingWizardFlow.Mark.Current) {
            Text("Waiting for the pairing dialog…", style = MaterialTheme.typography.bodySmall)
            Button(enabled = enabled, modifier = Modifier.testTag("app_control_pairing_stop"), onClick = pairing::disarm) {
                Text("Stop")
            }
        }

        if (view.currentStep == PairingWizardFlow.Step.PairingCode && view.phase == PairingWizardFlow.Phase.Working && !state.armed && state.attemptInFlight) {
            Text("Pairing…", style = MaterialTheme.typography.bodySmall)
        }

        TextButton(enabled = enabled, modifier = Modifier.testTag("app_control_pairing_revoke"), onClick = pairing::revoke) {
            Text("Revoke pairing")
        }
        Text(
            "Revoking stops app control until you pair again. Tasks stop instead of using your main screen.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
}

@Composable
private fun OperatedDisplayCheckControls(
    enabled: Boolean,
    running: Boolean,
    lines: List<String>,
    onRun: () -> Unit,
) {
    Column {
        TextButton(
            enabled = enabled && !running,
            modifier = Modifier.testTag("operated_display_check"),
            onClick = onRun,
        ) { Text(if (running) "Operated display check running…" else "Operated display check") }
        lines.forEach { line ->
            Text(line, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("operated_display_check_result"))
        }
    }
}


@Composable
private fun PairingStepBody(
    step: PairingWizardFlow.Step,
    view: PairingWizardFlow.View,
    enabled: Boolean,
    fallbackStep: PairingWizardFlow.Step?,
    fallbackConfirmation: String,
    state: PairingSetupState,
    pairing: PairingSetupController,
    code: String,
    port: String,
    manualExpanded: Boolean,
    onCodeChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onToggleManual: () -> Unit,
    onClearFallback: () -> Unit,
    onStepConfirm: () -> Unit,
    onStepFallbackConfirm: () -> Unit,
    onOpenSettings: (Intent, Boolean, String) -> Unit,
    onNotificationAction: (PairingWizardFlow.Step) -> Unit,
) {
    when (step) {
        PairingWizardFlow.Step.Accessibility -> {
            Text("Turn on \"Faraday screen control\" in Accessibility → Installed apps. Faraday needs that switch on so it can read the pairing code for you — no typing.", style = MaterialTheme.typography.bodySmall)
            Text("If the switch is greyed out or says 'Restricted setting': open Faraday's App info, tap the ⋮ menu, choose 'Allow restricted settings', then come back here.", style = MaterialTheme.typography.bodySmall)
            if (fallbackStep == step) {
                Text("Open Android Settings → Accessibility → Installed apps → Faraday screen control and turn it on.", style = MaterialTheme.typography.bodySmall)
            } else {
                Button(enabled = enabled, onClick = { onOpenSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), false, "") }) { Text("Open Accessibility settings") }
            }
        }
        PairingWizardFlow.Step.DeveloperOptions -> {
            Text("Tap Build number 7 times.", style = MaterialTheme.typography.bodySmall)
            if (fallbackStep == step) {
                Button(enabled = enabled, onClick = { onStepFallbackConfirm() }) {
                    Text("I've turned it on, next")
                }
            } else {
                Button(enabled = enabled, onClick = { onOpenSettings(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), false, "I've turned it on, next") }) { Text("Open Device info") }
            }
            if (fallbackStep != step) confirmButton(enabled) { onStepConfirm() }
        }
        PairingWizardFlow.Step.UsbDebugging -> {
            Text("Turn on USB debugging, then come back.", style = MaterialTheme.typography.bodySmall)
            if (fallbackStep == step) {
                Button(enabled = enabled, onClick = { onStepFallbackConfirm() }) {
                    Text("I've turned it on, next")
                }
            } else {
                Button(enabled = enabled, onClick = { onOpenSettings(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), false, "I've turned it on, next") }) { Text("Open Developer options") }
            }
            if (fallbackStep != step) confirmButton(enabled) { onStepConfirm() }
        }
        PairingWizardFlow.Step.WirelessDebugging -> {
            if (view.wifiMissing) {
                Text("Wireless debugging needs Wi-Fi. Join any Wi-Fi network first (it doesn't need internet).", style = MaterialTheme.typography.bodySmall)
                if (fallbackStep == step) {
                    Button(enabled = enabled, onClick = { onStepFallbackConfirm() }) {
                        Text("I've joined Wi-Fi, next")
                    }
                } else {
                    Button(enabled = enabled, onClick = { onOpenSettings(Intent(Settings.ACTION_WIFI_SETTINGS), false, "I've turned it on, next") }) { Text("Open Wi-Fi settings") }
                }
            } else {
                Text("Turn on Wireless debugging. Tick 'Always allow on this network', then tap Allow.", style = MaterialTheme.typography.bodySmall)
                if (fallbackStep == step) {
                    Button(enabled = enabled, onClick = { onStepFallbackConfirm() }) {
                        Text("I've turned it on, next")
                    }
                } else {
                    Button(enabled = enabled, onClick = { onOpenSettings(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), false, "I've turned it on, next") }) { Text("Open Developer options") }
                }
            }
            if (fallbackStep != step) confirmButton(enabled) { onStepConfirm() }
        }
        PairingWizardFlow.Step.PairingCode -> {
            Text(
                if (view.autoRead) {
                    "When the code appears, wait a few seconds — Faraday reads it and finishes pairing by itself. Tap the words 'Wireless debugging', then 'Pair device with pairing code', and leave that dialog open."
                } else {
                    "Tap the words 'Wireless debugging', then 'Pair device with pairing code', and leave that dialog open. Faraday's notification will pop up over it — type the 6 digits there. Don't leave the dialog: the code stops working if it closes."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (state.armed) {
                Text("Waiting for the pairing dialog…", style = MaterialTheme.typography.bodySmall)
                Button(enabled = enabled, modifier = Modifier.testTag("app_control_pairing_stop"), onClick = pairing::disarm) {
                    Text("Stop")
                }
            } else if (fallbackStep == step) {
                Button(enabled = enabled, modifier = Modifier.testTag("app_control_pairing_start"), onClick = { onClearFallback() }) {
                    Text(fallbackConfirmation)
                }
            } else if (view.needsNotifications) {
                Button(enabled = enabled, onClick = { onNotificationAction(step) }) { Text("Turn on notifications") }
            } else {
                Button(enabled = enabled, modifier = Modifier.testTag("app_control_pairing_start"), onClick = {
                    onOpenSettings(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), true, "I've opened Wireless debugging, next")
                }) { Text("Open Wireless debugging") }
            }
            TextButton(
                enabled = enabled,
                modifier = Modifier.testTag("app_control_pairing_manual_toggle"),
                onClick = { onToggleManual() },
            ) { Text(if (manualExpanded) "Hide code entry" else "No notification? Enter it here") }
            if (manualExpanded) {
                Text("Going back to Faraday closes the pairing dialog — use split screen, with the dialog on one side and Faraday on the other.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = code,
                    onValueChange = { raw -> onCodeChange(raw.filter(Char::isDigit).take(6)) },
                    enabled = enabled,
                    label = { Text("Pairing code") },
                    modifier = Modifier.fillMaxWidth().testTag("app_control_pairing_code"),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
                if (!state.dialogFound) {
                    OutlinedTextField(
                        value = port,
                        onValueChange = { raw -> onPortChange(raw.filter(Char::isDigit).take(5)) },
                        enabled = enabled,
                        label = { Text("Port (optional)") },
                        modifier = Modifier.fillMaxWidth().testTag("app_control_pairing_port"),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                    )
                }
                Button(
                    enabled = enabled,
                    modifier = Modifier.testTag("app_control_pairing_manual"),
                    onClick = { pairing.submitManualCode(code, if (!state.dialogFound) port.toIntOrNull() else null) },
                ) { Text("Pair with this code") }
            }
        }
        PairingWizardFlow.Step.Connect -> Text(
            "Connecting… Faraday is starting the helper over wireless debugging. " +
                "If this does not finish within a minute, the helper status line above names the last failure; " +
                "save diagnostics from Settings and send that file.",
            style = MaterialTheme.typography.bodySmall)
    }
}

private val switchSteps = setOf(
    PairingWizardFlow.Step.Accessibility,
    PairingWizardFlow.Step.DeveloperOptions,
    PairingWizardFlow.Step.UsbDebugging,
    PairingWizardFlow.Step.WirelessDebugging,
)

@Composable
private fun confirmButton(enabled: Boolean, onClick: () -> Unit) {
    TextButton(enabled = enabled, onClick = onClick) { Text("I've turned it on, next") }
}

private fun stepTitle(step: PairingWizardFlow.Step): String = when (step) {
    PairingWizardFlow.Step.Accessibility -> "Accessibility"
    PairingWizardFlow.Step.DeveloperOptions -> "Developer options"
    PairingWizardFlow.Step.UsbDebugging -> "USB debugging"
    PairingWizardFlow.Step.WirelessDebugging -> "Wireless debugging"
    PairingWizardFlow.Step.PairingCode -> "Pairing code"
    PairingWizardFlow.Step.Connect -> "Connect"
}

private fun helperStatusText(present: Boolean, reason: String?): String = when {
    present -> "Helper status: connected."
    reason?.contains("did not establish") == true ->
        "Helper status: not connected — Faraday couldn't start the helper." +
            (reason.substringAfter("last failure:", "").trim().takeIf { it.isNotEmpty() }
                ?.let { " Last failure: $it" } ?: "")
    reason?.contains("pairing was revoked") == true -> "Helper status: not connected — pairing was revoked. Pair again to turn app control back on."
    reason?.contains("has not been set up") == true -> "Helper status: not connected — app control has not been paired yet. Follow the steps below to pair."
    reason?.contains("requires user consent") == true -> "Helper status: not connected — Faraday needs your permission to reconnect."
    else -> "Helper status: not connected — Faraday couldn't connect."
}

private fun pairingFailureText(reason: String): String {
    val text = reason.lowercase()
    return when {
        "code" in text && listOf("wrong", "expired", "reject").any { text.contains(it) } ->
            "That code did not work. Open a new pairing dialog and try again."
        listOf("endpoint", "unreachable", "connect", "wireless-debugging", "wireless debugging", "pairing transport")
            .any { text.contains(it) } ->
            "Faraday couldn't reach Wireless debugging. Check that it is on and that Wi-Fi is connected."
        reason.startsWith("Faraday hasn't found the pairing dialog yet") -> reason
        reason.startsWith("That is not the 6-digit code") ->
            "Enter the 6-digit code shown in the pairing dialog."
        else -> "Pairing did not finish. Check the current step and try again."
    }
}
