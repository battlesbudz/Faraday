package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DragElementTest {
    @Test fun plansUpAndDownFromBoundsCenter() {
        val bounds = RecipeBounds(100, 200, 300, 260)
        assertEquals(DragElement.Plan(DragElement.Point(200, 230), DragElement.Point(200, 0)),
            DragElement.plan(bounds, "up", 800))
        assertEquals(DragElement.Plan(DragElement.Point(200, 230), DragElement.Point(200, 530)),
            DragElement.plan(bounds, "down", 800))
    }

    @Test fun rejectsInvalidDirectionAndDegenerateBounds() {
        assertNull(DragElement.plan(RecipeBounds(0, 0, 0, 10), "up"))
        assertNull(DragElement.plan(RecipeBounds(0, 0, 10, 10), "left"))
    }
}
