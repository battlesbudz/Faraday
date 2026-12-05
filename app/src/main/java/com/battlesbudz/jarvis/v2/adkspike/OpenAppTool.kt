package com.battlesbudz.jarvis.v2.adkspike

import android.content.Context
import com.battlesbudz.jarvis.v2.actions.ActionRequest
import com.battlesbudz.jarvis.v2.actions.AndroidMobileActionExecutor
import com.battlesbudz.jarvis.v2.actions.MobileActionPipeline
import com.battlesbudz.jarvis.v2.actions.MobileToolCatalog
import com.google.adk.kt.tools.BaseTool
import com.google.adk.kt.tools.ToolContext
import com.google.adk.kt.types.FunctionDeclaration
import com.google.adk.kt.types.Schema
import com.google.adk.kt.types.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ADK-spike adapter for Faraday's real `open_app` tool (branch
 * spike/adk-fork-adoption; see adk-vendor/VENDOR.md).
 *
 * The declaration is built from [MobileToolCatalog]'s own `open_app` entry,
 * so the ADK agent sees exactly the name, description and parameter schema
 * Faraday's harness offers its native conversations — not a paraphrase.
 * Execution runs Faraday's production path unchanged:
 * [MobileActionPipeline] (catalog validation via `MobileActionValidator`)
 * into [AndroidMobileActionExecutor], whose [com.battlesbudz.jarvis.v2.actions.ExecutionResult]
 * — success flag, outcome and the human-readable receipt — is mapped back
 * into the ADK conversation as the tool response. Nothing about how the
 * action itself is performed is reimplemented here.
 */
class OpenAppTool(
    private val pipeline: MobileActionPipeline,
) : BaseTool(name = TOOL_NAME, description = catalogTool().description) {

    /** Production wiring: Faraday's executor over the application context. */
    constructor(context: Context) : this(
        MobileActionPipeline(
            executor = AndroidMobileActionExecutor(context.applicationContext)
        )
    )

    override fun declaration(): FunctionDeclaration {
        val tool = catalogTool()
        val properties = tool.parameters.associate { parameter ->
            parameter.name to Schema(
                type = when (parameter.type) {
                    MobileToolCatalog.ParameterType.STRING -> Type.STRING
                    MobileToolCatalog.ParameterType.INTEGER -> Type.INTEGER
                },
                description = parameter.description,
            )
        }
        return FunctionDeclaration(
            name = tool.name,
            description = tool.description,
            parameters = Schema(
                type = Type.OBJECT,
                properties = properties,
                required = tool.parameters.map { it.name },
            ),
        )
    }

    override suspend fun run(context: ToolContext, args: Map<String, Any?>): Any =
        execute(args)

    /**
     * The tool body, separated from [run] so unit tests can drive it without
     * fabricating an ADK [ToolContext]. The argument arrives as decoded JSON
     * from the model; only the catalog's declared `app` parameter is read.
     */
    internal suspend fun execute(args: Map<String, Any?>): Map<String, Any> {
        val app = (args[ARG_APP] as? String)?.trim().orEmpty()
        val result = withContext(Dispatchers.IO) {
            pipeline.execute(ActionRequest(TOOL_NAME, mapOf(ARG_APP to app)))
        }
        return mapOf(
            "success" to result.succeeded,
            "outcome" to result.outcome.name,
            "result" to result.message,
        )
    }

    companion object {
        const val TOOL_NAME = "open_app"
        const val ARG_APP = "app"

        private fun catalogTool(): MobileToolCatalog.Tool =
            requireNotNull(MobileToolCatalog.find(TOOL_NAME)) {
                "MobileToolCatalog no longer carries $TOOL_NAME"
            }
    }
}
