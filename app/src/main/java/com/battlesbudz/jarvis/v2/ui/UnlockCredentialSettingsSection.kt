package com.battlesbudz.jarvis.v2.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.battlesbudz.jarvis.v2.actions.AndroidUnlockCredentialStore
import com.battlesbudz.jarvis.v2.actions.UnlockCredentialKind

private tailrec fun Context.unlockSettingsActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.unlockSettingsActivity()
    else -> null
}

@Composable
internal fun UnlockCredentialSettingsSection(enabled: Boolean) {
    val context = LocalContext.current
    val activity = remember(context) { context.unlockSettingsActivity() }
    DisposableEffect(activity) {
        val window = activity?.window
        // Hide this sensitive field in screenshots and the recent-apps preview.
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val store = remember(context) { AndroidUnlockCredentialStore.create(context) }
    var refresh by remember { mutableIntStateOf(0) }
    var value by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(UnlockCredentialKind.PATTERN) }
    var patternPoints by remember { mutableStateOf(listOf<Int>()) }
    var message by remember { mutableStateOf("") }
    val state = remember(store, refresh) { store.state() }

    Column {
        Text("Unlock credential", style = MaterialTheme.typography.titleMedium)
        Text(
            if (state.isSet && state.kind != null)
                "Unlock credential: set (${state.kind.name.lowercase()})"
            else if (state.isSet) "Unlock credential: stored data needs attention; paused"
            else "Unlock credential: not set",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "Battles types it himself here only, never chat or voice. Faraday never shows it back; there is no show button. " +
                "If you change your phone lock, update it here too. One attempt per authorized run; a failure pauses " +
                "until you check it here. Fingerprint cannot be automated.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row {
            TextButton(enabled = enabled, onClick = { kind = UnlockCredentialKind.PIN }) {
                Text(if (kind == UnlockCredentialKind.PIN) "PIN selected" else "PIN")
            }
            TextButton(enabled = enabled, onClick = { kind = UnlockCredentialKind.PASSWORD }) {
                Text(if (kind == UnlockCredentialKind.PASSWORD) "Password selected" else "Password")
            }
            TextButton(enabled = enabled, onClick = { kind = UnlockCredentialKind.PATTERN }) {
                Text(if (kind == UnlockCredentialKind.PATTERN) "Pattern selected" else "Pattern")
            }
        }
        if (kind == UnlockCredentialKind.PATTERN) {
            Text(
                "Tap your pattern points in order (at least 4). Points are never shown back after saving.",
                style = MaterialTheme.typography.bodySmall,
            )
            for (row in 0..2) {
                Row {
                    for (col in 0..2) {
                        val point = row * 3 + col
                        TextButton(
                            enabled = enabled && point !in patternPoints,
                            onClick = { patternPoints = patternPoints + point },
                            modifier = Modifier.size(56.dp).testTag("unlock-pattern-point-$point"),
                        ) { Text(if (point in patternPoints) "●" else "○") }
                    }
                }
            }
            Text("${patternPoints.size} points selected", style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = enabled && patternPoints.isNotEmpty(), onClick = { patternPoints = emptyList() }) {
                Text("Clear pattern")
            }
        }
        if (kind != UnlockCredentialKind.PATTERN) OutlinedTextField(
            value = value,
            onValueChange = { value = it },
            label = { Text(if (kind == UnlockCredentialKind.PIN) "Phone PIN" else "Phone password") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (kind == UnlockCredentialKind.PIN) KeyboardType.NumberPassword else KeyboardType.Password,
                autoCorrect = false,
            ),
            singleLine = true,
            enabled = enabled,
            modifier = Modifier.testTag("unlock-credential-field"),
        )
        TextButton(enabled = enabled && if (kind == UnlockCredentialKind.PATTERN) patternPoints.size >= 4 else value.isNotEmpty(), onClick = {
            // Compose field state is a String and is cleared right after save; persistent storage contains encrypted bytes.
            val chars = if (kind == UnlockCredentialKind.PATTERN) patternPoints.joinToString("") { it.toString() }.toCharArray() else value.toCharArray()
            try {
                store.set(kind, chars)
                message = "Unlock credential saved."
            } catch (failure: IllegalArgumentException) {
                message = failure.message ?: "That credential could not be saved."
            } catch (_: Exception) {
                message = "Could not save the unlock credential."
            } finally {
                chars.fill('\u0000')
                value = ""
                patternPoints = emptyList()
                refresh++
            }
        }) { Text("Save unlock credential") }

        if (state.isSet && state.kind != null) {
            Row {
                Text("Unlock credential enabled", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = state.enabled,
                    enabled = enabled,
                    onCheckedChange = { checked -> runCatching { store.setEnabled(checked) }; refresh++ },
                    modifier = Modifier.testTag("unlock-credential-toggle"),
                )
            }
            if (state.paused || state.attemptInProgress) {
                Text("Unlock attempts are paused. Check the saved credential before allowing another try.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = enabled, onClick = {
                    runCatching { store.clearAttemptAndPause() }
                    refresh++
                }) { Text("I checked my lock — allow trying again") }
            }
        }
        if (state.isSet) TextButton(enabled = enabled, onClick = {
            store.delete()
            message = "Unlock credential deleted."
            refresh++
        }) { Text("Delete unlock credential") }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
    }
}
