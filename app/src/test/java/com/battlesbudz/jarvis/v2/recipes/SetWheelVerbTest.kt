package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetWheelVerbTest {
    @Test fun recognizesOnlyNumberPickerClasses() {
        assertTrue(SetWheelVerb.isWheelClass("android.widget.NumberPicker"))
        assertTrue(SetWheelVerb.isWheelClass("com.example.Custom.NumberPicker"))
        assertTrue(SetWheelVerb.isWheelClass("NumberPicker"))
        assertFalse(SetWheelVerb.isWheelClass("android.widget.DatePicker"))
        assertFalse(SetWheelVerb.isWheelClass("android.widget.TimePicker"))
        assertFalse(SetWheelVerb.isWheelClass("android.widget.SeekBar"))
        assertFalse(SetWheelVerb.isWheelClass("android.widget.EditText"))
    }

    @Test fun validatesTargetAndIntegerOrPlaceholderValue() {
        assertTrue(SetWheelVerb.validate(mapOf("text" to "Month", "value" to "-2")).isEmpty())
        assertTrue(SetWheelVerb.validate(mapOf("view_id" to "picker", "value" to "{month}")).isEmpty())
        assertTrue(SetWheelVerb.validate(mapOf("value" to "2")).any { it.contains("needs text") })
        assertTrue(SetWheelVerb.validate(mapOf("text" to "Month")).any { it.contains("value") })
        assertTrue(SetWheelVerb.validate(mapOf("text" to "Month", "value" to "next")).any { it.contains("integer") })
    }

    @Test fun plansBoundedForwardBackwardAndNoOpSteps() {
        assertEquals(SetWheelVerb.Plan.Steps("scroll_forward", 4), SetWheelVerb.plan(2, 0, 10, 6))
        assertEquals(SetWheelVerb.Plan.Steps("scroll_backward", 3), SetWheelVerb.plan(6, 0, 10, 3))
        assertEquals(SetWheelVerb.Plan.Steps("scroll_forward", 0), SetWheelVerb.plan(3, 0, 10, 3))
        val outOfRange = SetWheelVerb.plan(3, 0, 10, 11)
        assertTrue(outOfRange is SetWheelVerb.Plan.Refused)
        assertTrue((outOfRange as SetWheelVerb.Plan.Refused).reason.contains("0..10"))
        val tooFar = SetWheelVerb.plan(0, 0, 1000, SetWheelVerb.MAX_STEPS + 1)
        assertTrue(tooFar is SetWheelVerb.Plan.Refused)
        assertTrue((tooFar as SetWheelVerb.Plan.Refused).reason.contains("${SetWheelVerb.MAX_STEPS}"))
    }
}
