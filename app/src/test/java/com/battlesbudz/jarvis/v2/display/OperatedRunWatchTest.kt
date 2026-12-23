package com.battlesbudz.jarvis.v2.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperatedRunWatchTest {
    @Test fun publishClearAndUpdateWhenNull() {
        val state = OperatedRunWatch.State("recipe", "app", -1, null, 10L, false)
        OperatedRunWatch.publish(state)
        OperatedRunWatch.update { it.copy(displayId = 4) }
        assertEquals(4, OperatedRunWatch.state.value?.displayId)
        OperatedRunWatch.clear()
        OperatedRunWatch.update { it.copy(displayId = 5) }
        assertEquals(null, OperatedRunWatch.state.value)
    }

    @Test fun spillRequiresEqualNonBlankPackages() {
        assertTrue(OperatedRunWatch.isSpill("com.example.app", "com.example.app"))
        assertFalse(OperatedRunWatch.isSpill("com.example.app", "com.example.other"))
        assertFalse(OperatedRunWatch.isSpill(null, "com.example.app"))
        assertFalse(OperatedRunWatch.isSpill("com.example.app", null))
        assertFalse(OperatedRunWatch.isSpill(" ", "com.example.app"))
        assertFalse(OperatedRunWatch.isSpill("com.example.app", " "))
    }

    @Test fun requestStopMarksStateAndCallsCurrentHandler() {
        OperatedRunWatch.clear()
        OperatedRunWatch.publish(OperatedRunWatch.State("recipe", "app", -1, null, 10L, false))
        var calls = 0
        OperatedRunWatch.onStop = { calls++ }
        OperatedRunWatch.requestStop()
        OperatedRunWatch.requestStop()
        assertTrue(OperatedRunWatch.state.value?.stopRequested == true)
        assertEquals(2, calls)
        OperatedRunWatch.clear()
        OperatedRunWatch.requestStop()
        assertEquals(2, calls)
        assertEquals(null, OperatedRunWatch.onStop)
    }

    @Test fun pauseAndHandBackAreProjectedAndClearTheHeldState() {
        OperatedRunWatch.publish(OperatedRunWatch.State("recipe", "app", 2, null, 10L, false))
        OperatedRunWatch.update { it.copy(paused = true, handedOver = true) }
        assertTrue(OperatedRunWatch.state.value!!.paused)
        assertTrue(OperatedRunWatch.state.value!!.handedOver)
        OperatedRunWatch.update { it.copy(paused = false, handedOver = false) }
        assertFalse(OperatedRunWatch.state.value!!.paused)
        assertFalse(OperatedRunWatch.state.value!!.handedOver)
        OperatedRunWatch.clear()
    }
}
