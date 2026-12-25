package com.battlesbudz.jarvis.v2.recipes

import android.content.SharedPreferences
import com.battlesbudz.jarvis.v2.actions.PersonalContentMasker
import com.battlesbudz.jarvis.v2.diagnostics.DiagnosticRecorder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

class PrivacyReleaseGateTest {
    @Test fun passwordNodesAndOtherAppTargetsAreRemovedBeforeUse() {
        val observation = RecipeObservation("com.target.app", listOf(
            RecipeNode("hunter2", "pw", "EditText", setOf("password"), contentDescription = "private description", descendantLabel = "private descendant", hintText = "private hint", windowPackage = "com.target.app"),
            RecipeNode("other app content", null, "TextView", emptySet(), windowPackage = "com.other.app"),
            RecipeNode("target chrome", null, "TextView", emptySet(), windowPackage = "com.target.app"),
        ), "fingerprint")
        val sanitized = observation.sanitized("com.target.app")
        assertEquals(2, sanitized.nodes.size)
        val password = sanitized.nodes.first()
        assertNull(password.text)
        assertNull(password.contentDescription)
        assertNull(password.descendantLabel)
        assertNull(password.hintText)
        assertFalse(sanitized.nodes.any { it.text == "other app content" })
    }

    @Test fun checklistNamesTheUnitTestsThatGateEachPrivacyAndTimingClaim() {
        val checklist = listOf(File("docs/privacy-release-checklist.md"), File("../docs/privacy-release-checklist.md"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("docs/privacy-release-checklist.md not found from ${File(".").canonicalPath}")
        listOf("PersonalContentMaskerTest", "DiagnosticRecorderTest", "RecipeEngineTest", "StageTimingTest", "PrivacyReleaseGateTest")
            .forEach { assertTrue("missing test gate $it", checklist.contains(it)) }
    }

    @Test fun maskerRecorderAndRecipeEvidenceShareThePrivacyBoundary() = runBlocking {
        val masked = PersonalContentMasker.mask("query=lofi beats outcome=Completed email=avery@example.com")
        assertFalse(masked.contains("lofi beats"))
        assertFalse(masked.contains("avery@example.com"))
        assertTrue(masked.contains("outcome=Completed"))

        val stored = linkedMapOf<String, String>()
        lateinit var preferences: SharedPreferences
        val editor = Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "putString" -> { stored[args!![0] as String] = args[1] as String; proxy }
                "remove" -> { stored.remove(args!![0] as String); proxy }
                "clear" -> { stored.clear(); proxy }
                "apply", "commit" -> if (method.name == "commit") true else null
                else -> null
            }
        } as SharedPreferences.Editor
        preferences = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "edit" -> editor
                "getString" -> stored[args!![0] as String] ?: args[1]
                "getLong" -> stored[args!![0] as String]?.toLongOrNull() ?: args[1]
                "getBoolean" -> args!![1]
                "contains" -> stored.containsKey(args!![0] as String)
                else -> null
            }
        } as SharedPreferences
        val recorder = DiagnosticRecorder(preferences)
        recorder.record("query=lofi beats email=avery@example.com")
        assertFalse(recorder.snapshot().contains("lofi beats"))
        assertFalse(recorder.snapshotJson().toString().contains("avery@example.com"))

        val device = FakeDevice()
        val recipe = RecipeRegistry.find("youtube-search")!!
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(
            "youtube-search", mapOf("query" to "lofi beats"))
        assertTrue(result.evidence.any { "query=len10" in it })
        assertFalse(result.evidence.joinToString("\n").contains("lofi beats"))
    }
}
