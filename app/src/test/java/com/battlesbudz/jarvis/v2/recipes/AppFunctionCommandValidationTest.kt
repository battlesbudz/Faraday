package com.battlesbudz.jarvis.v2.recipes

import com.battlesbudz.jarvis.v2.privilege.AppFunctionCommandValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFunctionCommandValidationTest {
    @Test fun rejectsShellLikePackagesAndFunctionIds() {
        listOf(
            "com.example; rm -rf /", "com.example app", "com.example;whoami",
            "com.example|id", "com.example&echo", "com.example`id`", "com.example$(id)",
        ).forEach { packageName ->
            assertNotNull(AppFunctionCommandValidation.invalidReason("list", packageName, "", ""))
        }
        listOf("my function", "my\"function", "my'function", "my;function").forEach { functionId ->
            assertNotNull(AppFunctionCommandValidation.invalidReason("execute", "com.example.app", functionId, "{}"))
        }
    }

    @Test fun rejectsBadExecuteJsonOversizeAndListArguments() {
        assertNotNull(AppFunctionCommandValidation.invalidReason("execute", "com.example.app", "fn", "not-json"))
        assertNotNull(AppFunctionCommandValidation.invalidReason("execute", "com.example.app", "fn", "\"primitive\""))
        assertNotNull(AppFunctionCommandValidation.invalidReason("execute", "com.example.app", "fn", "{" + "x".repeat(8192) + "}"))
        assertNotNull(AppFunctionCommandValidation.invalidReason("list", "com.example.app", "fn", ""))
        assertNotNull(AppFunctionCommandValidation.invalidReason("list", "com.example.app", "", "{}"))
    }

    @Test fun acceptsNormalPackageAndKeepsStepSetsInSync() {
        assertNull(AppFunctionCommandValidation.invalidReason("list", "com.example.app_2", "", ""))
        assertNull(AppFunctionCommandValidation.invalidReason("execute", "com.example.app_2", "function-id.v1", "{}"))
        assertNull(AppFunctionCommandValidation.invalidReason("execute", "com.example.app_2", "function-id.v1", "[]"))
        val stepSets = listOf(
            RecipeValidator.STEP_TYPES,
            RecipeImport.executableSteps,
            RecipeExecutor.HANDLED_STEP_TYPES,
        )
        assertEquals(stepSets.first(), stepSets[1])
        assertEquals(stepSets.first(), stepSets[2])
        stepSets.forEach { assertTrue("app_function_list" in it) }
    }
}
