package com.battlesbudz.jarvis.v2.ui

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.battlesbudz.jarvis.v2.JarvisRuntime
import com.battlesbudz.jarvis.v2.recipes.RecipeAccessibilityService
import com.battlesbudz.jarvis.v2.recipes.RecipeDoorSettings
import com.battlesbudz.jarvis.v2.recipes.RecipeImportStore
import com.battlesbudz.jarvis.v2.recipes.mergedRecipeRegistry
import io.droidmcp.accessibility.AccessibilityServiceHolder
import kotlinx.coroutines.delay

/**
 * Settings section for the local recipe door: Scout pushes named recipes
 * (typed inputs -> verified JSON) skipping Gemma while main-screen
 * primitives are proven. Off by default; token-gated; recipe-shaped only
 * (registry fences + class C approval still apply). Toggling takes effect
 * as soon as the setting changes.
 */
@Composable
internal fun RecipeDoorSettingsSection(enabled: Boolean, onDoorChanged: () -> Unit = {}) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var importMessage by remember { mutableStateOf("") }
    val recipeImportStore = remember(context) { RecipeImportStore(context.applicationContext) }
    val importedRecipes = remember(refresh) {
        mergedRecipeRegistry(recipeImportStore.loadAll()).filter { it.source == "imported" }
    }
    val recipeFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val result = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Could not read selected file")
            }.fold(
                onSuccess = recipeImportStore::importRecipe,
                onFailure = { com.battlesbudz.jarvis.v2.recipes.RecipeImportResult(errors = listOf(it.message ?: "Could not read file")) },
            )
            importMessage = if (result.imported) "Imported ${result.name} v${result.version}; it is available immediately."
                else "Recipe rejected: ${result.errors.joinToString("; ")}"
            refresh++
            JarvisRuntime.get(context.applicationContext).refreshRecipeDoor()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            refresh++
        }
    }
    val doorOn = remember(refresh) { RecipeDoorSettings.isEnabled(context) }
    val accessibilityConnected = remember(refresh) { AccessibilityServiceHolder.isConnected() }
    val accessibilityEnabled = remember(refresh) {
        isRecipeAccessibilityEnabled(
            android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            context.packageName)
    }
    val powerManager = remember(context) {
        context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
    }
    val batteryUnrestricted = remember(refresh) {
        powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    Column {
        Text("Recipe door", style = MaterialTheme.typography.titleMedium)
        Text(
            "Local door for Scout to run named phone recipes directly " +
                "(port ${RecipeDoorSettings.PORT}, token required). Recipes only; " +
                "sending a message still needs your exact approval each time. " +
                "Starts immediately — never force-stop Faraday to start it; " +
                "force-stop turns recipe control accessibility off.",
            style = MaterialTheme.typography.bodySmall)
        Row {
            Text("Recipe door on", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = doorOn,
                enabled = enabled,
                onCheckedChange = { checked ->
                    RecipeDoorSettings.setEnabled(context, checked)
                    refresh++
                    JarvisRuntime.get(context.applicationContext).refreshRecipeDoor()
                    onDoorChanged()
                },
                modifier = androidx.compose.ui.Modifier.testTag("recipe-door-toggle"))
        }
        if (doorOn) {
            Text(
                "Token: ${RecipeDoorSettings.token(context)}",
                style = MaterialTheme.typography.bodySmall)
        }
        Text("Imported recipes hot-load without an APK rebuild or restart. Class C still needs exact approval.",
            style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = enabled, onClick = { recipeFilePicker.launch(arrayOf("application/json", "text/plain")) }) {
            Text("Import recipe file")
        }
        if (importedRecipes.isNotEmpty()) {
            Text("Imported: ${importedRecipes.joinToString { "${it.name} v${it.version}" }}",
                style = MaterialTheme.typography.bodySmall)
        }
        if (importMessage.isNotBlank()) Text(importMessage, style = MaterialTheme.typography.bodySmall)
        Text(
            when {
                accessibilityConnected -> "Faraday recipe control accessibility: on (connected)"
                accessibilityEnabled -> "Faraday recipe control accessibility: enabled but not connected yet — " +
                    "if it stays like this, toggle it off/on in accessibility settings. Do not force-stop Faraday."
                else -> "Faraday recipe control accessibility: OFF — tap below, choose Faraday recipe control, turn it on."
            },
            style = MaterialTheme.typography.bodySmall)
        if (!accessibilityConnected) {
            TextButton(
                enabled = enabled,
                onClick = {
                    val component = android.content.ComponentName(
                        context, RecipeAccessibilityService::class.java).flattenToString()
                    val detailsIntent = android.content.Intent(
                        // This platform action is @SystemApi/@hide and is not in the public
                        // compileSdk stubs, so use its framework action string directly.
                        "android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
                        .putExtra("android.provider.extra.ACCESSIBILITY_SERVICE_COMPONENT_NAME", component)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(detailsIntent)
                    } catch (_: Exception) {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }) { Text("Turn on Faraday recipe control") }
        }
        if (!batteryUnrestricted) {
            Text(
                "Samsung sleep and battery limits can turn accessibility off. Allow unrestricted battery for Faraday.",
                style = MaterialTheme.typography.bodySmall)
            TextButton(
                enabled = enabled,
                onClick = {
                    val requestIntent = android.content.Intent(
                        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(android.net.Uri.parse("package:${context.packageName}"))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(requestIntent)
                    } catch (_: Exception) {
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }) { Text("Allow unrestricted battery") }
        }
    }
}

internal fun isRecipeAccessibilityEnabled(enabledServices: String?, packageName: String): Boolean {
    if (enabledServices.isNullOrBlank()) return false
    val expectedClass = "$packageName.recipes.RecipeAccessibilityService"
    return enabledServices.split(':').any { service ->
        val separator = service.indexOf('/')
        if (separator < 0) return@any false
        val servicePackage = service.substring(0, separator)
        val serviceClass = service.substring(separator + 1)
        servicePackage.equals(packageName, ignoreCase = true) &&
            (serviceClass.equals(expectedClass, ignoreCase = true) ||
                serviceClass.equals(".recipes.RecipeAccessibilityService", ignoreCase = true))
    }
}
