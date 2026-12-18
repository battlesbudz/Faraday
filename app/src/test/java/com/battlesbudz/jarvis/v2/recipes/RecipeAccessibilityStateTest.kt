package com.battlesbudz.jarvis.v2.recipes

import com.battlesbudz.jarvis.v2.ui.isRecipeAccessibilityEnabled
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeAccessibilityStateTest {
    private val packageName = "com.battlesbudz.jarvis"

    @Test fun recognizesFullComponentForm() {
        assertTrue(isRecipeAccessibilityEnabled(
            "other.pkg/other.pkg.OtherService:$packageName/$packageName.recipes.RecipeAccessibilityService",
            packageName))
    }

    @Test fun recognizesShortComponentFormCaseInsensitively() {
        assertTrue(isRecipeAccessibilityEnabled(
            "${packageName.uppercase()}/.recipes.RecipeAccessibilityService",
            packageName))
    }

    @Test fun ignoresOtherServices() {
        assertFalse(isRecipeAccessibilityEnabled(
            "$packageName/$packageName.recipes.OtherService",
            packageName))
    }

    @Test fun nullAndEmptySettingsAreDisabled() {
        assertFalse(isRecipeAccessibilityEnabled(null, packageName))
        assertFalse(isRecipeAccessibilityEnabled("", packageName))
    }
}
