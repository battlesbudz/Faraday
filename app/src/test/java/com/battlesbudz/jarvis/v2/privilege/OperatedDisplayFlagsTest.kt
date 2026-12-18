package com.battlesbudz.jarvis.v2.privilege

import android.hardware.display.DisplayManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OperatedDisplayFlagsTest {
    @Test fun modernSdkGetsTrustedOwnFocusDisplay() {
        val flags = OperatedDisplayFlags.forSdk(35)
        assertTrue(flags and DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC != 0)
        assertTrue(flags and DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION != 0)
        assertTrue(flags and DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY != 0)
        assertTrue(flags and OperatedDisplayFlags.SUPPORTS_TOUCH != 0)
        assertTrue(flags and OperatedDisplayFlags.DESTROY_CONTENT_ON_REMOVAL != 0)
        assertTrue(flags and OperatedDisplayFlags.TRUSTED != 0)
        assertTrue(flags and OperatedDisplayFlags.OWN_DISPLAY_GROUP != 0)
        assertTrue(flags and OperatedDisplayFlags.ALWAYS_UNLOCKED != 0)
        assertTrue(flags and OperatedDisplayFlags.OWN_FOCUS != 0)
        assertTrue(flags and OperatedDisplayFlags.DEVICE_DISPLAY_GROUP != 0)
    }

    @Test fun olderSdkOmitsFlagsItDoesNotKnow() {
        val flags32 = OperatedDisplayFlags.forSdk(32)
        assertEquals(0, flags32 and OperatedDisplayFlags.TRUSTED)
        assertEquals(0, flags32 and OperatedDisplayFlags.OWN_FOCUS)
        val flags33 = OperatedDisplayFlags.forSdk(33)
        assertTrue(flags33 and OperatedDisplayFlags.TRUSTED != 0)
        assertEquals(0, flags33 and OperatedDisplayFlags.OWN_FOCUS)
        assertEquals(0, flags33 and OperatedDisplayFlags.DEVICE_DISPLAY_GROUP)
    }
}
