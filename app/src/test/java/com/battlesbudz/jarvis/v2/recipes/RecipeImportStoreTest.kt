package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecipeImportStoreTest {
    @Test fun importsExactShellProofAndListsIt() {
        val context = RuntimeEnvironment.getApplication()
        context.filesDir.resolve("recipes-imported").deleteRecursively()
        val json = """{"app":"com.battlesbudz.jarvis.v2","approval":{"per_action":true,"required":true},"class":"C","idempotency":"run_once","inputs":{"dedupe_key":{"max_length":64,"required":true,"type":"string"}},"name":"probe-shell-command","notes":"proof","on_failure":"escalate","proven_against":"Not yet run.","status":"draft","steps":[{"shell_command":{"command":"id; printf 'faraday-shell-ok\\n'","timeout_ms":"5000"}},{"write_audit":true}],"title":"Shell command identity proof","verify":[{"manual":"approval exact"}],"version":1}"""
        val store = RecipeImportStore(context)
        val result = store.importRecipe(json)
        assertTrue(result.errors.toString(), result.imported)
        assertEquals("probe-shell-command", result.name)
        context.filesDir.resolve("recipes-imported/bad.json").writeText("not recipe JSON")
        val loaded = store.loadAll().single()
        assertEquals(result.name, loaded.name)
        assertEquals("id; printf 'faraday-shell-ok\\n'", loaded.steps.first().fields["command"])
    }
}
