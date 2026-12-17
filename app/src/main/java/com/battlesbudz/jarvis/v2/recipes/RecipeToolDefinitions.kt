package com.battlesbudz.jarvis.v2.recipes

import com.battlesbudz.jarvis.v2.actions.MobileToolCatalog

/**
 * Tool definitions generated from the registry: Gemma picks one recipe and
 * fills its declared slots as a JSON object string. The description is
 * built from the same registry data the executor validates against, so
 * the model can never be offered a recipe or slot Kotlin would reject.
 * Class C recipes stay gated inside the executor (exact recipient + exact
 * text approval every run), never by the model's say-so.
 */
object RecipeToolDefinitions {
    const val TOOL_NAME = "run_recipe"

    fun recipePattern(): String =
        "^(" + RecipeRegistry.offered.joinToString("|") { it.name } + ")$"

    fun description(): String = buildString {
        append("Run one deterministic phone recipe by name, with its slots as a JSON object string ")
        append("in 'slots' (use {} when a recipe takes no slots). Recipes are fixed, verified ")
        append("state machines; pick the recipe and fill only its declared slots. Available recipes: ")
        RecipeRegistry.offered.forEach { recipe ->
            append(recipe.name).append(" (").append(recipe.title)
            append(", class ").append(recipe.recipeClass)
            if (recipe.recipeClass == RecipeClass.C) append(", requires the user's exact approval each run")
            if (recipe.status == RecipeStatus.DRAFT) append(", draft")
            append(")")
            if (recipe.inputs.isNotEmpty()) {
                append(" slots: ")
                append(recipe.inputs.joinToString(", ") { input ->
                    buildString {
                        append(input.name)
                        input.enumValues?.let { append(" one of ").append(it.joinToString("|")) }
                        if (!input.required) append(" (optional")
                        input.default?.let { append(", default ").append(it) }
                        if (!input.required) append(")")
                    }
                })
            }
            append("; ")
        }
        append("Example: recipe=flashlight slots={\"state\":\"on\"}.")
    }

    fun catalogTool(): MobileToolCatalog.Tool = MobileToolCatalog.Tool(
        name = TOOL_NAME,
        description = description(),
        parameters = listOf(
            MobileToolCatalog.Parameter(
                name = "recipe",
                type = MobileToolCatalog.ParameterType.STRING,
                description = "The recipe name, one of: " +
                    RecipeRegistry.offered.joinToString(", ") { it.name } + ".",
                minLength = 1,
                pattern = recipePattern(),
            ),
            MobileToolCatalog.Parameter(
                name = "slots",
                type = MobileToolCatalog.ParameterType.STRING,
                description = "JSON object string with only the recipe's declared slots, e.g. " +
                    "{\"query\":\"lofi beats\"}; {} when the recipe takes no slots.",
                minLength = 2,
            ),
        ),
    )
}
