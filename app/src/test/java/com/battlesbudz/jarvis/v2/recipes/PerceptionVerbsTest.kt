package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerceptionVerbsTest {
    private fun node(
        text: String? = null, flags: Set<String> = emptySet(), viewId: String? = null,
        cls: String = "android.widget.TextView", bounds: RecipeBounds? = null,
    ) = RecipeNode(text, viewId, cls, flags, bounds)

    private fun obs(vararg nodes: RecipeNode) = RecipeObservation("com.example.app", nodes.toList(), "fp-test")

    @Test fun findTextMatchesExactAndContainsWithoutPasswords() {
        val observation = obs(node("Dismiss"), node("Please DISMISS"), node("Dismiss", setOf("password")))
        assertEquals(listOf("Dismiss"), PerceptionVerbs.findText(observation, "Dismiss", true).matches.map { it.text })
        assertEquals(2, PerceptionVerbs.findText(observation, "dismiss", false).matches.size)
        assertTrue(PerceptionVerbs.findText(observation, " ", false).matches.isEmpty())
    }

    @Test fun listElementsAppliesFlagContainsLimitAndPasswordRules() {
        val observation = obs(
            node("Alpha", setOf("clickable")), node("Beta", setOf("editable")),
            node("Secret Alpha", setOf("clickable", "password")), node("Alpha", setOf("clickable")),
        )
        assertEquals(3, PerceptionVerbs.listElements(observation, "clickable", null, 10).size)
        assertEquals(2, PerceptionVerbs.listElements(observation, null, "alpha", 10).size)
        assertEquals(1, PerceptionVerbs.listElements(observation, null, null, 1).size)
    }

    @Test fun extractTextsFiltersViewAndTextSkipsPasswordsAndBlanks() {
        val observation = obs(
            node("Hello world", viewId = "panel/title"), node("Hello other", viewId = "panel/body"),
            node("Hello secret", setOf("password"), "panel/title"), node("  ", viewId = "panel/title"),
            node("Hello elsewhere", viewId = "other/title"),
        )
        assertEquals(listOf("Hello world", "Hello elsewhere"), PerceptionVerbs.extractTexts(observation, "hello", "TITLE"))
        assertEquals(listOf("Hello world", "Hello other", "Hello elsewhere"), PerceptionVerbs.extractTexts(observation, "hello", null))
        val many = RecipeObservation("com.example.app", (1..105).map { node("item-$it") }, "fp-many")
        assertEquals(100, PerceptionVerbs.extractTexts(many, null, null).size)
    }

    @Test fun dialogStateUsesMarkersOrTwoKnownButtons() {
        assertTrue(PerceptionVerbs.dialogState(obs(node(cls = "android.app.AlertDialog"))).present)
        val twoButtons = PerceptionVerbs.dialogState(obs(node("OK", setOf("clickable")), node("Cancel", setOf("clickable"))))
        assertTrue(twoButtons.present)
        assertEquals(listOf("OK", "Cancel"), twoButtons.buttons)
        assertFalse(PerceptionVerbs.dialogState(obs(node("OK", setOf("clickable")))).present)
        val plain = PerceptionVerbs.dialogState(obs(node("Welcome")))
        assertFalse(plain.present)
        assertEquals("no dialog markers", plain.reason)
    }

    @Test fun diagnoseCountsFlagsAndRedactsFocusedPassword() {
        val d = PerceptionVerbs.diagnose(obs(
            node("Go", setOf("clickable", "focused")),
            node("hidden", setOf("editable", "password", "focused")),
            node("Title", viewId = "screen/title"),
        ))
        assertEquals(3, d.nodeCount)
        assertEquals(1, d.clickable)
        assertEquals(1, d.editable)
        assertEquals(1, d.passwordFields)
        assertEquals("Go", d.focusedText)
        val passwordFirst = PerceptionVerbs.diagnose(obs(node("hidden", setOf("password", "focused"))))
        assertEquals("[password]", passwordFirst.focusedText)
        assertTrue(PerceptionVerbs.diagnose(obs()).emptyTree)
    }

    @Test fun describeNodeRedactsTextAndFormatsEvidence() {
        val safe = PerceptionVerbs.describeNode(node("Open", setOf("clickable", "focused"), "app/open", "android.widget.Button", RecipeBounds(1, 2, 3, 4)))
        assertEquals("text=Open id=app/open class=Button flags=clickable,focused bounds=1,2,3,4", safe)
        assertTrue(PerceptionVerbs.describeNode(node("secret", setOf("password"))).contains("text=[password]"))
    }
}
