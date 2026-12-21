package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdSkipPolicyTest {
    @Test fun matchesOnlyExactSkipLabelsOnYoutube() {
        assertEquals("sKiP aD", AdSkipPolicy.target("com.google.android.youtube", listOf(
            RecipeNode("Skip intro", null, "", emptySet()),
            RecipeNode("sKiP aD", null, "", emptySet()))))
    }

    @Test fun rejectsWrongPackagePartialLabelsAndEmptyTrees() {
        val nodes = listOf(RecipeNode("Skip intro", null, "", emptySet()))
        assertNull(AdSkipPolicy.target("com.example.video", nodes))
        assertNull(AdSkipPolicy.target("com.google.android.youtube", nodes))
        assertNull(AdSkipPolicy.target("com.google.android.youtube", emptyList()))
    }
}
