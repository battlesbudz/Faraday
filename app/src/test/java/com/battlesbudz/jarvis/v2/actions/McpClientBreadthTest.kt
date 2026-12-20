package com.battlesbudz.jarvis.v2.actions

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

/** Coverage for MCP annotations, write approval, and restart-safe registry state. */
class McpClientBreadthTest {
    private class ScriptedHttp(
        var toolList: String = """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"write","description":"d","inputSchema":{"type":"object"},"x-jarvis-pricing":"free"}]}}""",
        private val callBody: String = """{"jsonrpc":"2.0","id":7,"result":{"content":[{"type":"text","text":"ok"}]}}"""
    ) : McpHttpClient {
        val requests = mutableListOf<String>()
        override fun post(url: String, body: String, headers: Map<String, String>): McpHttpResponse {
            requests += body
            return when {
                body.contains("\"method\":\"initialize\"") -> McpHttpResponse(200,
                    """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18"}}""", emptyMap())
                body.contains("\"method\":\"tools/list\"") -> McpHttpResponse(200, toolList, emptyMap())
                body.contains("\"method\":\"tools/call\"") -> McpHttpResponse(200, callBody, emptyMap())
                else -> McpHttpResponse(202, "", emptyMap())
            }
        }
        fun calls() = requests.count { it.contains("\"method\":\"tools/call\"") }
    }

    private fun listPage(tool: String) = """{"jsonrpc":"2.0","id":2,"result":{"tools":[$tool]}}"""
    private fun item(name: String, annotations: String = "") =
        """{"name":"$name","description":"$name description","inputSchema":{"type":"object"},"x-jarvis-pricing":"free"$annotations}"""

    @Test fun parsesAnnotationHintsAndSpecDefaults() {
        val full = McpProtocol.parseToolsList(200, listPage(item("full",
            ""","annotations":{"title":"  Send data  ","readOnlyHint":true,"destructiveHint":false,"idempotentHint":true,"openWorldHint":false}"""))) as McpProtocol.ToolsList.Ok
        assertEquals(McpToolAnnotations("Send data", true, false, true, false), full.tools.single().annotations)
        val absent = McpProtocol.parseToolsList(200, listPage(item("absent"))) as McpProtocol.ToolsList.Ok
        assertEquals(McpToolAnnotations(), absent.tools.single().annotations)
        val wrongTypes = McpProtocol.parseToolsList(200, listPage(item("wrong",
            ""","annotations":{"readOnlyHint":"true","destructiveHint":false,"idempotentHint":1,"openWorldHint":"false"}"""))) as McpProtocol.ToolsList.Ok
        assertEquals(McpToolAnnotations(destructiveHint = false), wrongTypes.tools.single().annotations)
    }

    @Test fun approvalClassFailsClosed() {
        fun tool(annotations: McpToolAnnotations) = McpTool("x", "", "{}", emptySet(), ProviderPricing.FREE, annotations)
        assertEquals(McpApprovalClass.READ_ONLY,
            tool(McpToolAnnotations(readOnlyHint = true, destructiveHint = false)).approvalClass())
        assertEquals(McpApprovalClass.NEEDS_APPROVAL,
            tool(McpToolAnnotations(readOnlyHint = true, destructiveHint = true)).approvalClass())
        assertEquals(McpApprovalClass.NEEDS_APPROVAL, tool(McpToolAnnotations()).approvalClass())
    }

    private fun registryFor(http: ScriptedHttp, annotations: McpToolAnnotations, toolName: String = "write"):
        Triple<McpRegistry, McpInvoker, String> {
        val credentials = InMemoryMcpCredentialStore()
        val tool = McpTool(toolName, toolName, "{}", setOf(toolName), ProviderPricing.FREE, annotations)
        val config = McpServerConfig("breadth", "Breadth Server", "https://example.com/mcp", null)
        val registry = McpRegistry(http, credentials)
        registry.add(McpServerStatus(config, McpServerState.CONNECTED, "Connected", listOf(tool), setOf(toolName),
            schemaHash = McpProtocol.toolListHash(listOf(tool))))
        return Triple(registry, McpInvoker(registry, http, credentials), config.id)
    }

    @Test fun invokerRequiresApprovalOnlyForWriteClassTools() {
        val writeHttp = ScriptedHttp()
        val (_, writeInvoker, id) = registryFor(writeHttp, McpToolAnnotations())
        val blocked = writeInvoker.invoke(ProviderCall(ProviderId.mcp(id), "write"))
        assertTrue(blocked is ProviderCallResult.NeedsUserInteraction)
        assertEquals("Approve", (blocked as ProviderCallResult.NeedsUserInteraction).actionLabel)
        assertEquals(0, writeHttp.calls())
        assertTrue(writeInvoker.invoke(ProviderCall(ProviderId.mcp(id), "write", userApproved = true)) is ProviderCallResult.Success)
        assertEquals(1, writeHttp.calls())

        val readHttp = ScriptedHttp()
        val (_, readInvoker, readId) = registryFor(readHttp,
            McpToolAnnotations(readOnlyHint = true, destructiveHint = false), "read")
        assertTrue(readInvoker.invoke(ProviderCall(ProviderId.mcp(readId), "read")) is ProviderCallResult.Success)
        assertEquals(1, readHttp.calls())
    }

    @Test fun persistenceRoundTripDropsSessionsAndRestoresStatesSafely() {
        val tool = McpTool("publish", "Publish", "{\"type\":\"object\"}", setOf("write"),
            ProviderPricing.FREE, McpToolAnnotations("Publish now", false, true, true, false))
        val config = McpServerConfig("saved", "Saved", "https://example.com/mcp", "auth.ref", enabled = false)
        val connected = McpServerStatus(config, McpServerState.CONNECTED, "Connected", listOf(tool), setOf("publish"),
            schemaHash = "old", toolSchemaHashes = mapOf("publish" to "tool-hash"),
            changedToolNames = setOf("publish"), pendingSchemaHash = "pending", protocolVersion = "2025-06-18",
            sessionId = "session-secret-value")
        val review = connected.copy(config = config.copy(id = "review"), state = McpServerState.SCHEMA_CHANGED)
        val encoded = encodeMcpServers(listOf(connected, review))
        assertFalse(encoded.contains("session-secret-value"))
        val restored = decodeMcpServers(encoded)
        assertEquals(2, restored.size)
        val restoredConnected = restored.first()
        assertEquals(config, restoredConnected.config)
        assertEquals(tool, restoredConnected.tools.single())
        assertEquals(setOf("publish"), restoredConnected.enabledTools)
        assertEquals("old", restoredConnected.schemaHash)
        assertEquals(mapOf("publish" to "tool-hash"), restoredConnected.toolSchemaHashes)
        assertEquals(setOf("publish"), restoredConnected.changedToolNames)
        assertEquals("pending", restoredConnected.pendingSchemaHash)
        assertEquals(McpServerState.UNAVAILABLE, restoredConnected.state)
        assertTrue(restoredConnected.explanation.contains("Refresh to reconnect"))
        assertNull(restoredConnected.sessionId)
        assertEquals(McpServerState.SCHEMA_CHANGED, restored.single { it.config.id == "review" }.state)
        assertTrue(decodeMcpServers("not json").isEmpty())

        val dir = Files.createTempDirectory("mcp-store").toFile()
        try {
            val store = McpServerStore(dir.resolve("servers.json"))
            store.save(listOf(connected))
            assertEquals(restoredConnected, store.load().single())
        } finally { dir.deleteRecursively() }
    }

    @Test fun registryPersistsMutationsButRestoreDoesNotNotify() {
        val snapshots = mutableListOf<List<McpServerStatus>>()
        val http = ScriptedHttp()
        val registry = McpRegistry(http, InMemoryMcpCredentialStore(), onChanged = { snapshots += it })
        val tool = McpTool("read", "", "{}", emptySet(), ProviderPricing.FREE,
            McpToolAnnotations(readOnlyHint = true, destructiveHint = false))
        val status = McpServerStatus(McpServerConfig("events", "Events", "https://example.com", null),
            McpServerState.CONNECTED, "Connected", listOf(tool), emptySet())
        registry.add(status)
        registry.setToolEnabled("events", "read", true)
        registry.remove("events")
        assertEquals(3, snapshots.size)
        registry.restore(listOf(status))
        assertEquals(3, snapshots.size)
    }

    @Test fun readOnlyAnnotationFlipRequiresSchemaReview() {
        val http = ScriptedHttp(toolList = listPage(item("read",
            ""","annotations":{"readOnlyHint":true,"destructiveHint":false}""")))
        val credentials = InMemoryMcpCredentialStore()
        val setup = McpSetupFlow(http, credentials).run("Review", "https://example.com/mcp", null)
            as McpSetupFlow.FlowResult.Connected
        val registry = McpRegistry(http, credentials)
        val id = registry.add(setup.status).config.id
        http.toolList = listPage(item("read",
            ""","annotations":{"readOnlyHint":false,"destructiveHint":false}"""))
        assertEquals(McpServerState.SCHEMA_CHANGED, registry.refresh(id).state)
        assertTrue("read" in registry.status(id)!!.changedToolNames)
    }

    // ProviderDispatcher also enforces this gate. Its ledger and source-access
    // collaborators are outside this isolated copy, so direct invoker tests cover the transport boundary here.
}
