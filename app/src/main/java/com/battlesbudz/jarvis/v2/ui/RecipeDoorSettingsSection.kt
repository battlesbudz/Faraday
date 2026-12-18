package com.battlesbudz.jarvis.v2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.battlesbudz.jarvis.v2.recipes.RecipeDoorSettings
import io.droidmcp.accessibility.AccessibilityServiceHolder

/**
 * Settings section for the local recipe door: Scout pushes named recipes
 * (typed inputs -> verified JSON) skipping Gemma while main-screen
 * primitives are proven. Off by default; token-gated; recipe-shaped only
 * (registry fences + class C approval still apply). Toggling takes effect
 * on next app start, or immediately when the runtime refreshes the door.
 */
@Composable
internal fun RecipeDoorSettingsSection(enabled: Boolean, onDoorChanged: () -> Unit = {}) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val doorOn = remember(refresh) { RecipeDoorSettings.isEnabled(context) }
    val accessibilityOn = AccessibilityServiceHolder.isConnected()

    Column {
        Text("Recipe door", style = MaterialTheme.typography.titleMedium)
        Text(
            "Local door for Scout to run named phone recipes directly " +
                "(port ${RecipeDoorSettings.PORT}, token required). Recipes only; " +
                "sending a message still needs your exact approval each time.",
            style = MaterialTheme.typography.bodySmall)
        Row {
            Text("Recipe door on", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = doorOn,
                enabled = enabled,
                onCheckedChange = { checked ->
                    RecipeDoorSettings.setEnabled(context, checked)
                    refresh++
                    onDoorChanged()
                },
                modifier = androidx.compose.ui.Modifier.testTag("recipe-door-toggle"))
        }
        if (doorOn) {
            Text(
                "Token: ${RecipeDoorSettings.token(context)}",
                style = MaterialTheme.typography.bodySmall)
        }
        Text(
            if (accessibilityOn) "Faraday recipe control accessibility: on"
            else "Faraday recipe control accessibility: OFF — enable it in " +
                "Settings > Accessibility > Installed apps for main-screen recipes.",
            style = MaterialTheme.typography.bodySmall)
        if (!accessibilityOn) {
            TextButton(
                enabled = enabled,
                onClick = {
                    context.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Open accessibility settings") }
        }
    }
}
