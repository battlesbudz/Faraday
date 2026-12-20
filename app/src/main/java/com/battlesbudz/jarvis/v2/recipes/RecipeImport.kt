package com.battlesbudz.jarvis.v2.recipes

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Validated import boundary for portable registry JSON recipe files. */
object RecipeImport {
    data class Imported(val recipe: Recipe)
    data class Rejected(val errors: List<String>)

    private val executableSteps = setOf(
        "launch_app", "wait_seconds", "press_back", "intent_view", "ui_click",
        "click_text", "torch", "volume_step", "brightness", "go_home",
        "media_control", "write_audit", "open_thread", "focus_field",
        "type_text", "send_message", "ui_click_xy_percent", "ui_click_identity",
        "set_timer", "set_alarm",
    )
    private val uiTargets = setOf("spotify-first-result-row", "spotify-playlist-play-button")

    fun parse(json: String): Imported? = when (val result = validate(json)) {
        is Validation.Accepted -> result.recipe.let(::Imported)
        is Validation.Rejected -> null
    }

    sealed interface Validation {
        data class Accepted(val recipe: Recipe) : Validation
        data class Rejected(val errors: List<String>) : Validation
    }

    fun validate(json: String): Validation {
        val parsed = when (val result = RecipeJson.parse(json)) {
            is RecipeJson.Result.Parsed -> result.recipe
            is RecipeJson.Result.Rejected -> return Validation.Rejected(result.errors)
        }
        val errors = mutableListOf<String>()
        parsed.steps.forEachIndexed { index, step ->
            if (step.type !in executableSteps) errors += "step $index: '${step.type}' is not supported by the import interpreter"
            when (step.type) {
                "ui_click" -> if (step.fields["target"] !in uiTargets)
                    errors += "step $index: ui_click target must be one of ${uiTargets.sorted()}"
                "wait_seconds" -> {
                    val seconds = (step.fields["value"] ?: step.fields["seconds"])?.toDoubleOrNull()
                    if (seconds == null || seconds < 0 || seconds > 30)
                        errors += "step $index: wait_seconds must be between 0 and 30"
                }
                "set_timer" -> {
                    val raw = step.fields["value"] ?: step.fields["seconds"]
                    if (!validIntegerSlotOrLiteral(parsed, raw, 1, 86400))
                        errors += "step $index: set_timer seconds must be an integer from 1 to 86400"
                }
                "set_alarm" -> {
                    val raw = step.fields["value"] ?: step.fields["time"]
                    val valid = if (raw != null) {
                        val match = Regex("^(\\{[a-z][a-z0-9_]*}|[0-9]{1,2}):(\\{[a-z][a-z0-9_]*}|[0-9]{1,2})$").matchEntire(raw)
                        if (match == null) false else {
                            val hour = match.groupValues[1]
                            val minute = match.groupValues[2]
                            validIntegerSlotOrLiteral(parsed, hour, 0, 23) &&
                                validIntegerSlotOrLiteral(parsed, minute, 0, 59)
                        }
                    } else validIntegerSlotOrLiteral(parsed, step.fields["hour"], 0, 23) &&
                        validIntegerSlotOrLiteral(parsed, step.fields["minute"], 0, 59)
                    if (!valid) errors += "step $index: set_alarm needs hour 0..23 and minute 0..59"
                }
                "intent_view" -> {
                    val packageName = step.fields["package"].orEmpty()
                    if (!allowedPackageValue(parsed, packageName, emptySet()))
                        errors += "step $index: intent_view package has invalid package syntax"
                    if (step.fields["uri"].isNullOrBlank()) errors += "step $index: intent_view needs uri"
                }
                "launch_app" -> {
                    val value = step.fields["value"] ?: step.fields["app"] ?: step.fields["package"].orEmpty()
                    if (!allowedPackageValue(parsed, value, emptySet(), friendlyNames = true))
                        errors += "step $index: launch_app value must be a friendly app name or valid package"
                }
                "press_back" -> if (!allowedSurfaceValue(parsed, step.fields["surface"], emptySet()))
                    errors += "step $index: press_back surface has invalid package syntax"
                "click_text" -> {
                    val surface = step.fields["surface"]
                    if (!allowedSurfaceValue(parsed, surface, emptySet()))
                        errors += "step $index: click_text surface has invalid package syntax"
                    val text = step.fields["text"]
                    if (text.isNullOrBlank()) errors += "step $index: click_text needs exact text"
                }
                "open_thread", "send_message" -> if (!allowedSurfaceValue(
                    parsed, step.fields["surface"], RecipeFences.SEND_SURFACES))
                    errors += "step $index: ${step.type} surface is not allowlisted"
                "focus_field", "type_text" -> if (!allowedSurfaceValue(parsed, step.fields["surface"], emptySet()))
                    errors += "step $index: ${step.type} surface has invalid package syntax"
            }
            if (step.type == "send_message" && (parsed.recipeClass != RecipeClass.C ||
                    !parsed.approvalRequired || !parsed.approvalPerAction))
                errors += "step $index: send_message requires class C and required per-action approval"
        }
        if (parsed.steps.any { it.type == "send_message" } && parsed.recipeClass != RecipeClass.C)
            errors += "send_message recipes must be class C with required per-action approval"
        if (parsed.steps.any { it.type == "send_message" }) {
            val requiredSendInputs = setOf("surface", "recipient", "text", "dedupe_key")
            val missing = requiredSendInputs - parsed.inputs.map { it.name }.toSet()
            if (missing.isNotEmpty()) errors += "send_message recipe is missing required inputs: ${missing.sorted()}"
        }
        return if (errors.isEmpty()) Validation.Accepted(parsed) else Validation.Rejected(errors.distinct())
    }

    private fun allowedPackageValue(
        recipe: Recipe, value: String, allowed: Set<String>, friendlyNames: Boolean = false,
    ): Boolean {
        fun valid(candidate: String): Boolean = candidate in allowed ||
            (allowed.isEmpty() && RecipeFences.validPackageName(candidate)) ||
            (friendlyNames && candidate.lowercase() in RecipeFences.APP_PACKAGES)
        return if (value.startsWith("{") && value.endsWith("}")) {
            val inputName = value.substring(1, value.length - 1)
            val input = recipe.input(inputName)
            val derived = recipe.derivedInputs.firstOrNull { it.name == inputName && it.transform == "app_package" }
            val enum = input?.enumValues ?: derived
                ?.let { spec -> recipe.input(spec.from)?.enumValues?.mapNotNull { candidate ->
                    RecipeFences.APP_PACKAGES[candidate.lowercase()] ?: candidate.takeIf(RecipeFences::validPackageName)
                } }
            when {
                enum != null -> enum.isNotEmpty() && enum.all(::valid)
                derived != null -> true // The app_package transform rejects invalid runtime input.
                input != null && allowed.isEmpty() -> true // Runtime package syntax is checked after expansion.
                else -> false
            }
        } else valid(value)
    }

    private fun allowedSurfaceValue(recipe: Recipe, value: String?, allowed: Set<String>): Boolean =
        value != null && allowedPackageValue(recipe, value, allowed)

    private fun validIntegerSlotOrLiteral(recipe: Recipe, raw: String?, min: Int, max: Int): Boolean {
        if (raw == null) return false
        if (raw.startsWith("{") && raw.endsWith("}")) {
            val input = recipe.input(raw.substring(1, raw.length - 1)) ?: return false
            return input.type == RecipeInputType.INTEGER || input.type == RecipeInputType.STRING
        }
        val value = raw.toIntOrNull() ?: return false
        return value in min..max
    }
}

data class RecipeImportResult(val name: String? = null, val version: Int? = null, val errors: List<String> = emptyList()) {
    val imported: Boolean get() = name != null && errors.isEmpty()
}

fun recipeImportVersionError(name: String, version: Int, bundledVersion: Int, importedVersion: Int): String? {
    val active = maxOf(bundledVersion, importedVersion)
    return if (version < active) "version $version is below active version $active for $name" else null
}

/** Filesystem-backed imports survive APK updates and are visible on the next registry read. */
class RecipeImportStore(context: Context) {
    private val directory = File(context.filesDir, "recipes-imported")

    @Synchronized fun loadAll(): List<Recipe> = directory.listFiles()
        .orEmpty().filter { it.isFile && (it.extension.equals("json", true) || it.extension.equals("macro", true)) }
        .mapNotNull { file -> runCatching {
            val text = file.readText()
            if (file.extension.equals("macro", true)) (MacroDroidMacro.parse(text) as? MacroDroidMacro.Result.Accepted)?.recipe
            else RecipeImport.parse(text)?.recipe
        }.getOrNull() }
        .sortedWith(compareBy<Recipe> { it.name }.thenBy { it.version })

    @Synchronized fun importRecipe(jsonText: String): RecipeImportResult {
        if (MacroDroidMacro.isMacroText(jsonText)) {
            val parsed = when (val result = MacroDroidMacro.parse(jsonText)) {
                is MacroDroidMacro.Result.Accepted -> result.recipe
                is MacroDroidMacro.Result.Rejected -> return RecipeImportResult(errors = result.errors)
            }
            return storeText(parsed, jsonText, "macro")
        }
        val recipe = when (val result = RecipeImport.validate(jsonText)) {
            is RecipeImport.Validation.Accepted -> result.recipe
            is RecipeImport.Validation.Rejected -> return RecipeImportResult(errors = result.errors)
        }
        return storeText(recipe, jsonText, "json")
    }

    private fun storeText(recipe: Recipe, text: String, extension: String): RecipeImportResult {
        val bundledVersion = RecipeRegistry.all.firstOrNull { it.name == recipe.name }?.version ?: 0
        val importedVersion = loadAll().filter { it.name == recipe.name }.maxOfOrNull { it.version } ?: 0
        recipeImportVersionError(recipe.name, recipe.version, bundledVersion, importedVersion)?.let {
            return RecipeImportResult(errors = listOf(it))
        }
        if (!directory.exists() && !directory.mkdirs())
            return RecipeImportResult(errors = listOf("could not create imported recipes directory"))
        val target = File(directory, "${recipe.name}-v${recipe.version}.$extension")
        val temp = File(directory, target.name + ".tmp")
        return try {
            temp.writeText(text)
            if (!temp.renameTo(target)) { temp.copyTo(target, overwrite = true); temp.delete() }
            RecipeImportResult(recipe.name, recipe.version)
        } catch (failure: Exception) {
            temp.delete()
            RecipeImportResult(errors = listOf("could not store recipe: ${failure.message ?: "I/O error"}"))
        }
    }
}

fun mergedRecipeRegistry(imported: List<Recipe>): List<Recipe> {
    val bundledByName = RecipeRegistry.all.associateBy { it.name }
    val importsByName = imported.filter { it.status != RecipeStatus.BROKEN }.groupBy { it.name }
        .mapValues { (_, versions) -> versions.maxBy { it.version } }
        .filter { (name, recipe) -> recipe.version >= (bundledByName[name]?.version ?: 0) }
    return (RecipeRegistry.all.filter { it.name !in importsByName } + importsByName.values)
        .sortedBy { it.name }
}
