package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class BundledPhoneRecipesTest {
    @Test fun pingAndOperatedCalculatorAreAvailableWithoutImportsWithFrozenShapes() {
        val registry = mergedRecipeRegistry(emptyList())
        val ping = registry.single { it.name == "ping" }
        assertEquals(RecipeClass.A, ping.recipeClass)
        assertEquals(RecipeStatus.PROVEN, ping.status)
        assertEquals(listOf(RecipeInput("message", RecipeInputType.STRING, false, 80, default = "PRE ping")), ping.inputs)
        assertEquals(listOf("toast", "write_audit"), ping.steps.map { it.type })
        assertEquals("{message}", ping.steps.first().fields["message"])

        val calculator = registry.single { it.name == "operated-calculator" }
        assertEquals(RecipeClass.B, calculator.recipeClass)
        assertEquals(RecipeStatus.DRAFT, calculator.status)
        assertEquals(listOf("dedupe_key"), calculator.inputs.map { it.name })
        assertEquals(listOf("launch_app", "wait_seconds", "write_audit"), calculator.steps.map { it.type })
        assertEquals("com.sec.android.app.popupcalculator", calculator.steps[0].fields["value"])
        assertEquals("30", calculator.steps[1].fields["value"])
        assertNotNull(RecipeRegistry.find("ping"))
    }

    @Test fun importedRecipeAtSameVersionOverridesBundledEntry() {
        val bundled = RecipeRegistry.find("ping")!!
        val imported = bundled.copy(title = "Imported ping", source = "imported")
        assertEquals("Imported ping", mergedRecipeRegistry(listOf(imported)).single { it.name == "ping" }.title)
    }
}
