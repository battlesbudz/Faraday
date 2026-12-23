package com.battlesbudz.jarvis.v2.ui

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PermissionsWizardTest {
    @Test fun catalogCoversEveryManifestPermissionOnceAndIncludesAccessibility() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val declared = Regex("<uses-permission\\s+android:name=\"([^\"]+)\"").findAll(manifest)
            .map { it.groupValues[1] }.toList()
        val catalog = PermissionsWizardCatalog.steps.flatMap { it.permissions }
        assertEquals(19, declared.size)
        assertEquals(declared.toSet(), catalog.toSet())
        assertEquals(catalog.size, catalog.distinct().size)
        assertTrue(PermissionsWizardCatalog.steps.any { it.kind == PermissionKind.ACCESSIBILITY && it.action == PermissionAction.ACCESSIBILITY })
    }

    @Test fun stepsAreExplainedAndGroupedNormalPermissionsHaveNoGrantAction() {
        assertTrue(PermissionsWizardCatalog.steps.all { it.what.isNotBlank() && it.why.isNotBlank() && it.denied.isNotBlank() })
        assertEquals(3, PermissionsWizardCatalog.steps.count { it.kind == PermissionKind.RUNTIME })
        assertEquals(5, PermissionsWizardCatalog.steps.count { it.kind == PermissionKind.SPECIAL })
        assertTrue(PermissionsWizardCatalog.steps.filter { it.kind == PermissionKind.RUNTIME }
            .all { it.action == PermissionAction.RUNTIME && it.permissions.size == 1 })
        assertTrue(PermissionsWizardCatalog.steps.filter { it.kind == PermissionKind.SPECIAL }
            .all { it.action != PermissionAction.NONE && it.permissions.size == 1 })
        val normal = PermissionsWizardCatalog.steps.filter { it.kind == PermissionKind.NORMAL }
        assertEquals(2, normal.size)
        assertTrue(normal.all { it.permissions.size > 1 && it.action == PermissionAction.NONE })
        assertEquals(11, PermissionsWizardCatalog.steps.size)
    }

    @Test fun readySummaryCountsOnlyCurrentlyReadySteps() {
        val ready = PermissionsWizardCatalog.steps.associate { it.id to (it.id == "microphone" || it.id == "camera") }
        assertEquals(2, PermissionsWizardCatalog.readyCount(PermissionsWizardCatalog.steps, ready))
    }

    @Test fun permissionActionsRemainAvailableUntilTheStepIsReady() {
        val runtime = PermissionsWizardCatalog.steps.first { it.action == PermissionAction.RUNTIME }
        val settings = PermissionsWizardCatalog.steps.first { it.action == PermissionAction.OVERLAY }
        val accessibility = PermissionsWizardCatalog.steps.first { it.action == PermissionAction.ACCESSIBILITY }

        assertTrue(shouldShowPermissionAction(runtime, ready = false))
        assertTrue(shouldShowPermissionAction(settings, ready = false))
        assertTrue(shouldShowPermissionAction(accessibility, ready = false))
        assertFalse(shouldShowPermissionAction(runtime, ready = true))
        assertFalse(shouldShowPermissionAction(settings, ready = true))
        assertFalse(shouldShowPermissionAction(accessibility, ready = true))
        assertFalse(shouldShowPermissionAction(runtime, ready = false, runtimePermissionRequired = false))
    }
}
