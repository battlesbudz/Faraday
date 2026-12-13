package com.battlesbudz.jarvis.v2.conversation

import java.io.File
import java.util.Properties
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSurfaceGovernanceTest {
    @Test fun unfilledPlaceholderIsRejected() {
        assertRejected("unfilled placeholder") {
            PromptSurfaceGovernance.requireNoUnfilledPlaceholders("Hello \${user_name}")
        }
    }

    @Test fun systemLayerRejectsKnownToolNames() {
        assertRejected("system layer tool name") {
            PromptSurfaceGovernance.requireSystemLayerHasNoToolNames(
                "You may call open_app when useful.", listOf("open_app", "set_volume"))
        }
    }

    @Test fun overBudgetPromptSizeIsRejected() {
        assertRejected("over-budget size") {
            PromptSurfaceGovernance.requireWithinBudgets(mapOf("identity.kt" to 10), mapOf("identity.kt" to 11))
        }
    }

    @Test fun underBudgetPromptSizeIsAccepted() {
        // Ordinary deliberate prompt edits no longer trip the guard (pass 33):
        // growth up to the budget passes silently.
        PromptSurfaceGovernance.requireWithinBudgets(mapOf("identity.kt" to 10), mapOf("identity.kt" to 9))
    }

    @Test fun missingPromptSurfaceIsRejected() {
        assertRejected("missing surface") {
            PromptSurfaceGovernance.requireWithinBudgets(mapOf("identity.kt" to 10), emptyMap())
        }
    }

    @Test fun emptyBudgetInventoryIsRejected() {
        assertRejected("empty inventory") {
            PromptSurfaceGovernance.requireWithinBudgets(emptyMap(), mapOf("identity.kt" to 10))
        }
    }

    @Test fun checkedInPromptSourcesStayWithinBudgets() {
        val repositoryRoot = if (File("app/src/test/resources/prompt-surface-sizes.properties").exists()) {
            File(".")
        } else {
            File("..")
        }
        val budgets = Properties().apply {
            repositoryRoot.resolve("app/src/test/resources/prompt-surface-sizes.properties")
                .inputStream().use { load(it) }
        }.entries.associate { it.key.toString() to it.value.toString().toInt() }
        val actual = budgets.keys.associateWith { path -> repositoryRoot.resolve(path).readBytes().size }
        PromptSurfaceGovernance.requireWithinBudgets(budgets, actual)
        assertTrue("The budget inventory must contain prompt sources", budgets.isNotEmpty())
    }

    private fun assertRejected(label: String, block: () -> Unit) {
        try {
            block()
            fail("Expected invariant rejection: $label")
        } catch (expected: IllegalArgumentException) {
            // The negative specimen proves the guard fails closed.
        }
    }
}
