package com.battlesbudz.jarvis.v2.adkspike

import com.battlesbudz.jarvis.v2.actions.ExecutionResult
import com.battlesbudz.jarvis.v2.actions.MobileAction
import com.battlesbudz.jarvis.v2.actions.MobileActionPipeline
import com.battlesbudz.jarvis.v2.actions.MobileToolCatalog
import com.google.adk.kt.types.Type
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-level proof of the ADK spike's tool leg: the ADK tool's declaration is
 * Faraday's catalog entry for `open_app`, and a model-issued call runs
 * Faraday's own validation + executor pipeline and returns the executor's
 * receipt as the tool response. The executor is faked here (the Android one
 * needs a device); validation, argument handling and result mapping are the
 * production code.
 */
class OpenAppToolTest {

    @Test
    fun declarationMirrorsFaradaysOpenAppCatalogEntry() {
        val tool = OpenAppTool(MobileActionPipeline { ExecutionResult(true, "ok") })

        val declaration = tool.declaration()

        val catalogEntry = MobileToolCatalog.find("open_app")
        assertNotNull(catalogEntry)
        assertEquals("open_app", declaration.name)
        assertEquals(catalogEntry!!.description, declaration.description)
        assertEquals(catalogEntry.description, tool.description)
        val parameters = requireNotNull(declaration.parameters)
        assertEquals(Type.OBJECT, parameters.type)
        assertEquals(listOf("app"), parameters.required)
        val appProperty = requireNotNull(parameters.properties)["app"]
        assertNotNull(appProperty)
        assertEquals(Type.STRING, appProperty!!.type)
    }

    @Test
    fun runExecutesValidatedOpenAppThroughThePipeline() = runBlocking {
        var executed: MobileAction? = null
        val tool = OpenAppTool(
            MobileActionPipeline { action ->
                executed = action
                ExecutionResult(true, "Opened YouTube.")
            }
        )

        val response = tool.execute(mapOf("app" to "YouTube"))

        val action = executed
        assertTrue(action is MobileAction.OpenApp)
        assertEquals("YouTube", (action as MobileAction.OpenApp).appName)
        assertEquals(true, response["success"])
        assertEquals("SUCCEEDED", response["outcome"])
        assertEquals("Opened YouTube.", response["result"])
    }

    @Test
    fun runReportsFaradaysValidationRejectionForBlankApp() = runBlocking {
        var executorCalled = false
        val tool = OpenAppTool(
            MobileActionPipeline {
                executorCalled = true
                ExecutionResult(true, "should not happen")
            }
        )

        val response = tool.execute(mapOf("app" to "  "))

        assertFalse(executorCalled)
        assertEquals(false, response["success"])
        assertEquals("REJECTED_VALIDATION", response["outcome"])
        assertEquals("An installed app name is required.", response["result"])
    }
}
