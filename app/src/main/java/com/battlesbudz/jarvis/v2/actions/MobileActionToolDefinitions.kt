package com.battlesbudz.jarvis.v2.actions

import com.google.ai.edge.litertlm.OpenApiTool

/**
 * The tool declarations supplied to the selected model. The model must select from
 * these names; Kotlin remains responsible for validation and execution.
 */
object MobileActionToolDefinitions {
    fun all(): List<OpenApiTool> = MobileToolCatalog.all().map(::CatalogTool)

    /** Filter at conversation creation while preserving the caller's ordered names for native declarations. */
    internal fun filter(tools: List<OpenApiTool>, names: Set<String>): List<OpenApiTool> {
        val byName = tools.filterIsInstance<CatalogTool>().associateBy { it.name }
        return names.mapNotNull(byName::get)
    }

    private class CatalogTool(private val tool: MobileToolCatalog.Tool) : OpenApiTool {
        val name: String get() = tool.name
        override fun getToolDescriptionJsonString(): String = tool.schemaJson()

        /** Automatic LiteRT tool execution is disabled; validated runtime dispatch owns side effects. */
        override fun execute(paramsJsonString: String): String =
            "{\"error\":\"Native tool execution is disabled; Jarvis must validate and dispatch this request.\"}"
    }
}
