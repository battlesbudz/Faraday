package com.battlesbudz.jarvis.v2.privilege

import org.junit.Assert.*
import org.junit.Test

class LifecycleRestoreTest {
    @Test fun accessibilityPlanCoversConsentAndBoundState() {
        for (inList in listOf(false, true)) for (bound in listOf(false, true)) {
            assertEquals(AccessibilityRepairPlan.NONE, accessibilityRepairPlan(inList, bound, false))
        }
        assertEquals(AccessibilityRepairPlan.ENABLE, accessibilityRepairPlan(false, false, true))
        assertEquals(AccessibilityRepairPlan.ENABLE, accessibilityRepairPlan(false, true, true))
        assertEquals(AccessibilityRepairPlan.REBIND, accessibilityRepairPlan(true, false, true))
        assertEquals(AccessibilityRepairPlan.NONE, accessibilityRepairPlan(true, true, true))
    }

    @Test fun componentListsTreatShortAndExpandedNamesAsOneService() {
        val short = "com.battlesbudz.jarvis.v2/.actions.ScreenControlService"
        val long = "com.battlesbudz.jarvis.v2/com.battlesbudz.jarvis.v2.actions.ScreenControlService"
        val other = "other.pkg/.OtherService"
        assertTrue(listContainsComponent(short, short))
        assertTrue(listContainsComponent(long, short))
        assertTrue(listContainsComponent(short, long))
        assertFalse(listContainsComponent(null, short))
        assertEquals("", withoutComponent(null, short))
        assertEquals(short, withComponent("", short))
        assertEquals(other, withoutComponent("$short::$other:$long", short))
        assertEquals("$other:$short", withComponent("$other:$short:$long", long))
        assertEquals(short, withComponent(short, long))
        assertEquals(long, withComponent(long, short))
        assertEquals("$other:$short", withComponent("$other::$other", short))
        assertEquals(other, withoutComponent("$long:$short:$other", short))
    }

    @Test fun wirelessDebuggingActionCoversConsentPermissionAndCurrentSetting() {
        for (consent in listOf(false, true)) for (held in listOf(false, true)) {
            assertEquals(WirelessDebuggingAction.ALREADY_ON, wirelessDebuggingAction(consent, held, 1))
            val expected = when {
                !consent -> WirelessDebuggingAction.BLOCKED_NO_CONSENT
                !held -> WirelessDebuggingAction.BLOCKED_NO_PERMISSION
                else -> WirelessDebuggingAction.TURN_ON
            }
            assertEquals(expected, wirelessDebuggingAction(consent, held, 0))
        }
    }

    @Test fun appRelaunchNeedsRestoreWishAndInstalledPackage() {
        assertTrue(shouldRelaunchApp(true, true))
        assertFalse(shouldRelaunchApp(false, true))
        assertFalse(shouldRelaunchApp(true, false))
        assertFalse(shouldRelaunchApp(false, false))
    }
}
