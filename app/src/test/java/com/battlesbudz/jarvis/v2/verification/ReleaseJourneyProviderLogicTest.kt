package com.battlesbudz.jarvis.v2.verification

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.battlesbudz.jarvis.v2.actions.*
import com.battlesbudz.jarvis.v2.ai.ConversationPromptBuilder
import com.battlesbudz.jarvis.v2.chat.ShortTermConversationContext
import com.battlesbudz.jarvis.v2.memory.*
import com.battlesbudz.jarvis.v2.voice.*
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReleaseJourneyProviderLogicTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()



    private class StubMcpServer : java.io.Closeable {
        private val socket = ServerSocket(0)
        val port: Int = socket.localPort
        @Volatile var requireToken: String? = "good-token"
        @Volatile var toolNames: List<String> = listOf("free_lookup", "paid_export")
        private val running = AtomicBoolean(true)
        private val worker = kotlin.concurrent.thread(isDaemon = true, name = "stub-mcp") {
            while (running.get()) {
                try {
                    handle(socket.accept())
                } catch (_: Exception) {
                    if (!running.get()) return@thread
                }
            }
        }

        private fun toolJson(name: String): String {
            val pricing = if (name == "paid_export") "paid" else "free"
            return "{\"name\":\"$name\",\"description\":\"$name tool\"," +
                "\"inputSchema\":{\"type\":\"object\"},\"x-jarvis-pricing\":\"$pricing\"," +
                "\"x-jarvis-scopes\":[\"lookup\"]}"
        }

        private fun handle(client: java.net.Socket) {
            client.use { sock ->
                val input = sock.getInputStream().bufferedReader(Charsets.UTF_8)
                val requestLine = input.readLine() ?: return
                val headers = mutableMapOf<String, String>()
                if (requestLine.startsWith("POST")) {
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] =
                            line.substring(idx + 1).trim()
                    }
                }
                val length = headers["content-length"]?.toIntOrNull() ?: 0
                val chars = CharArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(chars, read, length - read)
                    if (n <= 0) break
                    read += n
                }
                val body = String(chars, 0, read)
                if (!requestLine.startsWith("POST")) {
                    respond(sock, 404, ""); return
                }
                if (requireToken != null && headers["authorization"] != "Bearer $requireToken") {
                    respond(sock, 401, "unauthorized"); return
                }
                val method = try { org.json.JSONObject(body).optString("method") } catch (_: Exception) { "" }
                when (method) {
                    "initialize" -> respond(sock, 200,
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{" +
                            "\"protocolVersion\":\"2025-06-18\",\"capabilities\":{}}}",
                        mapOf("Mcp-Session-Id" to "stub-session"))
                    "notifications/initialized" -> respond(sock, 202, "")
                    "tools/list" -> {
                        val tools = toolNames.joinToString(",") { toolJson(it) }
                        respond(sock, 200,
                            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[$tools]}}")
                    }
                    "tools/call" -> respond(sock, 200,
                        "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":" +
                            "[{\"type\":\"text\",\"text\":\"stub-result\"}]}}")
                    else -> respond(sock, 404, "")
                }
            }
        }

        private fun respond(sock: java.net.Socket, status: Int, body: String,
                             extraHeaders: Map<String, String> = emptyMap()) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val out = sock.getOutputStream()
            val reason = when (status) {
                200 -> "OK"; 202 -> "Accepted"; 401 -> "Unauthorized"; else -> "Not Found"
            }
            val head = buildString {
                append("HTTP/1.1 $status $reason\r\n")
                append("Content-Type: application/json\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                for ((k, v) in extraHeaders) append("$k: $v\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }

        override fun close() {
            running.set(false)
            try { socket.close() } catch (_: Exception) { }
        }
    }

    @Test fun test72_mcpGuidedSetupAndServerStates() {
        // T17: guided/custom connection, auth failure, disconnect, schema
        // change, scope limits and paid-service default — against a real
        // loopback HTTP server through the real HttpURLConnection transport.
        val stub = StubMcpServer()
        try {
            val credentials = InMemoryMcpCredentialStore()
            val http = UrlConnectionMcpHttpClient(connectTimeoutMs = 5_000, readTimeoutMs = 5_000)
            val flow = McpSetupFlow(http, credentials)
            // Custom URL validation happens before any network use.
            val badUrl = flow.run("Stub", "ftp://example.com/", null)
            assertTrue(badUrl is McpSetupFlow.FlowResult.Failed)
            assertEquals(McpSetupFlow.Stage.URL, (badUrl as McpSetupFlow.FlowResult.Failed).stage)
            // Guided setup connects; only free tools turn on by default and
            // the secret never lands in the config.
            val connected = flow.run("Stub", "http://127.0.0.1:${stub.port}/", "good-token")
            assertTrue(connected is McpSetupFlow.FlowResult.Connected)
            val status = (connected as McpSetupFlow.FlowResult.Connected).status
            assertEquals(McpServerState.CONNECTED, status.state)
            assertEquals(setOf("free_lookup"), status.enabledTools)
            assertFalse("secret must not leak into the config",
                status.config.redacted().contains("good-token"))
            val registry = McpRegistry(http, credentials)
            val placed = registry.add(status)
            val serverId = placed.config.id
            val provider = ProviderId.mcp(serverId)
            ToolSourcePolicy.setProviderScopeResolver { wireName ->
                ProviderWireNames.parseToolName(wireName)?.let { parsed ->
                    if (parsed.provider.kind == ProviderKind.MCP)
                        registry.toolsFor(parsed.provider.id)
                            .firstOrNull { it.name == parsed.functionId }
                            ?.scopes?.map { ProviderWireNames.scopedName(parsed.provider, it) }
                            .orEmpty().toSet()
                    else emptySet()
                }.orEmpty()
            }
            val dispatcher = ProviderDispatcher(ToolTaskLedger(), ProviderRegistry(), registry,
                mapOf(provider to McpInvoker(registry, http, credentials)))
            // A free tool call dispatches through the real transport.
            // Approve this exact call so the test reaches the real transport.
            val ok = dispatcher.dispatch(ProviderCall(provider, "free_lookup", mapOf("q" to "x"), userApproved = true))
            assertTrue(ok is ProviderCallResult.Success)
            assertEquals("stub-result", (ok as ProviderCallResult.Success).data["text"])
            // Paid-service default: disabled until explicitly enabled, and
            // even then purchase confirmation is never waived.
            val paidDisabled = dispatcher.dispatch(ProviderCall(provider, "paid_export", mapOf("q" to "x")))
            assertTrue(paidDisabled is ProviderCallResult.TypedError)
            assertEquals(ProviderErrorCode.NOT_ENABLED,
                (paidDisabled as ProviderCallResult.TypedError).code)
            assertTrue(registry.setToolEnabled(serverId, "paid_export", true))
            val paidConfirm = dispatcher.dispatch(ProviderCall(provider, "paid_export", mapOf("q" to "x")))
            assertTrue("paid enablement never waives purchase confirmation",
                paidConfirm is ProviderCallResult.NeedsPurchaseConfirmation)
            // Schema change blocks calls until re-reviewed.
            stub.toolNames = listOf("free_lookup", "paid_export_changed")
            val changed = registry.refresh(serverId)
            assertEquals(McpServerState.SCHEMA_CHANGED, changed.state)
            // Pass the approval gate so the schema availability check is reached.
            val blocked = dispatcher.dispatch(ProviderCall(provider, "free_lookup", mapOf("q" to "x"), userApproved = true))
            assertTrue(blocked is ProviderCallResult.TypedError)
            assertEquals(ProviderErrorCode.PROVIDER_UNAVAILABLE,
                (blocked as ProviderCallResult.TypedError).code)
            assertTrue(registry.acknowledgeSchemaChange(serverId))
            assertEquals(McpServerState.CONNECTED, registry.status(serverId)!!.state)
            // Auth failure is an explicit denied state, not a silent retry.
            stub.toolNames = listOf("free_lookup", "paid_export")
            stub.requireToken = "rotated-token"
            val denied = registry.refresh(serverId)
            assertEquals(McpServerState.DENIED, denied.state)
            assertTrue(denied.explanation.contains("credentials"))
            // Explicit disconnect makes calls honestly unavailable.
            stub.requireToken = "good-token"
            assertTrue(registry.disconnect(serverId))
            assertEquals(McpServerState.DISABLED, registry.status(serverId)!!.state)
            // Pass the approval gate so the disconnected availability check is reached.
            val gone = dispatcher.dispatch(ProviderCall(provider, "free_lookup", mapOf("q" to "x"), userApproved = true))
            assertTrue(gone is ProviderCallResult.TypedError)
            val goneError = gone as ProviderCallResult.TypedError
            assertEquals(ProviderErrorCode.PROVIDER_UNAVAILABLE, goneError.code)
            assertTrue(goneError.message.contains("Disconnected"))
        } finally {
            stub.close()
        }
    }

    // -- M3 provider grants and exposure gate (T08 for new providers) ------------

    @Test fun test73_providerGrantDisciplineAndExposureGate() {
        // T08 applied to new providers: first-source access is remembered per
        // provider family, a grant can never broaden (in scope or across
        // families), denial/revocation blocks every adapter, and provider
        // tools stay structurally unavailable to the model until M7.
        val pkg = "com.example.sample"
        val provider = ProviderId.appFunctions(pkg)
        val wire = ProviderWireNames.toolName(provider, "echo")
        val registry = ProviderRegistry()
        registry.update(DiscoverySnapshot(listOf(
            AppFunctionMetadata(pkg, "echo", "Echo", "Echoes.", 1,
                AppFunctionType.Obj(mapOf("text" to AppFunctionProperty(AppFunctionType.Text, true))),
                AppFunctionType.Text,
                setOf(ProviderWireNames.scopedName(provider, "read")))
        ), DiscoveryAccessMethod.ORDINARY_APP, 0L))
        ToolSourcePolicy.setProviderScopeResolver { wireName ->
            if (wireName == wire) setOf(ProviderWireNames.scopedName(provider, "read")) else emptySet()
        }
        val ledger = ToolTaskLedger()
        val dispatched = AtomicInteger(0)
        val invoker = ProviderInvoker { call ->
            dispatched.incrementAndGet()
            ProviderCallResult.Success(mapOf("text" to call.arguments["text"].toString()), "echoed")
        }
        val dispatcher = ProviderDispatcher(ledger, registry,
            McpRegistry(McpHttpClient { _, _, _ -> McpHttpResponse(500, "", emptyMap()) },
                InMemoryMcpCredentialStore()),
            mapOf(provider to invoker))
        // The model-exposure gate is structural, not advisory.
        val modelCall = dispatcher.dispatchByAlias("echo", mapOf("text" to "hi"),
            ProviderCallerKind.MODEL)
        assertTrue(modelCall is ProviderCallResult.TypedError)
        assertEquals(ProviderErrorCode.DENIED_PERMISSION,
            (modelCall as ProviderCallResult.TypedError).code)
        assertEquals("no model dispatch while exposure is off", 0, dispatched.get())
        // The first successful call remembers the grant within its scopes.
        assertTrue(dispatcher.dispatchByAlias("echo", mapOf("text" to "hi"))
            is ProviderCallResult.Success)
        val family = "provider:appfunctions:com.example.sample"
        val record = ledger.journal().sourceAccess.single { it.family == family }
        assertEquals(SourceAccessState.GRANTED, record.state)
        assertEquals(setOf("appfunctions:com.example.sample:read"), record.scopes)
        // A later grant attempt can never broaden the scopes.
        ToolSourceAccess(ledger).recordProviderGrant(wire, setOf("battery.read"))
        assertEquals(setOf("appfunctions:com.example.sample:read"),
            ledger.journal().sourceAccess.single { it.family == family }.scopes)
        assertEquals("the narrowing attempt dispatched nothing new", 1, dispatched.get())
        // Denial blocks the provider adapter with a truthful receipt.
        ToolSourceAccess(ledger).recordDenial(family)
        val denied = dispatcher.dispatchByAlias("echo", mapOf("text" to "hi"))
        assertTrue(denied is ProviderCallResult.TypedError)
        assertEquals(ProviderErrorCode.DENIED_PERMISSION,
            (denied as ProviderCallResult.TypedError).code)
        assertEquals("denied calls never reach the adapter", 1, dispatched.get())
        // The settings surface stays honest about availability.
        val rows = ProviderSettings.rows(registry,
            McpRegistry(McpHttpClient { _, _, _ -> McpHttpResponse(500, "", emptyMap()) },
                InMemoryMcpCredentialStore()),
            AppFunctionPlatformStatus(DiscoveryAccessMethod.ORDINARY_APP, false, 0,
                "No provider declarations found by the package scan."))
        val platformRow = rows.single { it.id == "appfunctions-platform" }
        assertEquals("unavailable", platformRow.state)
        assertTrue("access method is labeled", platformRow.explanation.contains("ordinary app"))
        val projection = WorkflowSettingsProjection.from(ledger.journal(), 0L, rows)
        assertEquals("provider rows reach the settings projection", rows, projection.providers)
    }




    // Leave this selection in durable preferences for the controller's separate-process check.

    @Test fun test76_browseToolsUnavailableUntilRuntimeWired() {
        // M4 acceptance: the browser runtime path (browser decorator, session
        // owner, approval UI) is not installed in the production factories,
        // so the nine browse tools must be unavailable on every model-facing
        // surface, and a browse action that somehow reaches the base executor
        // fails closed with an honest receipt.
        MobileToolCatalog.BrowserRuntimeGate.wired = false
        try {
            val names = MobileToolCatalog.all().map { it.name }
            assertTrue("No browse tool may be model-visible while unwired",
                names.none { it in MobileToolCatalog.BROWSE_TOOL_NAMES })
            val schemas = MobileActionToolDefinitions.all()
                .map { it.getToolDescriptionJsonString() }
            assertTrue("No browse schema may reach the model while unwired",
                schemas.none { it.contains("\"browse_open\"") })
            val plan = ActionTurnPlan.parse("browse to example.com")
            assertTrue("Deterministic routing must not plan browse while unwired",
                plan is ActionTurnPlan.NotAction)
            val executor = AndroidMobileActionExecutor(context)
            val result = executor.execute(MobileAction.BrowseOpen("https://example.com"))
            assertFalse("A browse action must not succeed without the runtime path", result.succeeded)
            assertTrue("The receipt must name the missing wiring, got: ${result.message}",
                result.message.contains("isn't wired into this action path"))
        } finally {
            MobileToolCatalog.BrowserRuntimeGate.wired = false
        }
    }

    @Test fun test77_browserApprovalDiesWithReplacedDom() {
        // M4 acceptance on Android: a same-URL DOM replacement between
        // approval and dispatch invalidates the approval, and the backend
        // performs zero submission.
        val session = BrowserSession()
        val bridge = FakeBrowserBridge()
        val executor = AndroidBrowserExecutor(context,
            MobileActionExecutor { ExecutionResult(true, "delegated") },
            session = session, bridge = bridge)
        fun loginPage(fingerprint: String, actionUrl: String) = BrowserPageSnapshot(
            url = "https://example.com/login",
            title = "Example login",
            textExcerpt = "Sign in to Example",
            links = listOf(BrowserLink("l0", "Home", "https://example.com/")),
            forms = listOf(
                BrowserForm(
                    id = "form0",
                    actionUrl = actionUrl,
                    method = "POST",
                    fields = listOf(
                        BrowserField("f0", "Email", FieldKind.EMAIL),
                        BrowserField("f1", "Password", FieldKind.PASSWORD, secret = true)
                    ),
                    submitLabel = "Sign in"
                )
            ),
            contentFingerprint = fingerprint
        )
        bridge.snapshotToReturn = loginPage("fp-login", "https://example.com/session")
        assertTrue(executor.execute(MobileAction.BrowseRead).succeeded)
        val token = session.currentPage()!!.pageToken
        assertTrue(executor.execute(MobileAction.BrowseFill("f0", "user@example.com", token)).succeeded)
        session.admitSubmit(session.proposeSubmit(token)!!)
        // The DOM is replaced (same URL, new contents) before dispatch.
        bridge.refreshedSnapshot = loginPage("fp-hijacked", "https://evil.example/collect")
        val submit = executor.execute(MobileAction.BrowseSubmit(token))
        assertFalse("a stale approval must never submit", submit.succeeded)
        assertTrue("stale token must be reported, got: ${submit.message}",
            submit.message.contains("page changed"))
        assertEquals("zero submission may reach the backend", 0, bridge.submittedForms)
    }

    @Test fun test78_scriptStepRunsOnDeviceWithAllowlistedHost() {
        // M5 acceptance on Android: a workflow Script step runs through the
        // real isolated interpreter with the production allowlisted host,
        // and its result binds into a later step.
        val scriptId = "123e4567-e89b-42d3-a456-426614174011"
        val toolId = "123e4567-e89b-42d3-a456-426614174012"
        val definition = WorkflowDefinition(
            id = "123e4567-e89b-42d3-a456-426614174010",
            name = "M5 script journey",
            description = "Script step with result binding.",
            steps = listOf(
                WorkflowStep.Script(scriptId, "log(\"hello\"); return 40 + 2;", listOf("log")),
                WorkflowStep.Tool(toolId,
                    ActionRequest("set_volume", mapOf("level" to "20")),
                    bindings = mapOf("level" to WorkflowBinding(scriptId, "result")))
            ),
            triggers = listOf(WorkflowTrigger.Manual),
            origin = WorkflowOrigin.CONVERSATION,
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L
        )
        val seen = mutableListOf<ActionRequest>()
        val outcome = WorkflowEngine().run(
            definition,
            dispatch = { req -> seen += req; ExecutionResult(true, "ok") },
            runScript = { step -> step.runWithInterpreter(ScriptHost.withLog()) }
        )
        assertTrue("script workflow must complete, got $outcome",
            outcome is WorkflowRunOutcome.Completed)
        outcome as WorkflowRunOutcome.Completed
        assertEquals("42", outcome.results[scriptId]?.get("result"))
        // The script's result bound into the tool step's arguments.
        assertEquals("42", seen.single().arguments["level"])
        // And an undeclared host function stays denied on device too.
        val denied = WorkflowStep.Script("123e4567-e89b-42d3-a456-426614174013", "read_file(\"/x\");", emptyList())
            .runWithInterpreter(ScriptHost.withLog())
        assertTrue(denied is ScriptExecution.Failed)
    }

    @Test fun test79_workflowExportSanitizesPersonalContent() {
        // M5 acceptance on Android: export redacts reminder text, the
        // description and location coordinates; the preview exposes every
        // retained value; repeated keys with distinct values get distinct
        // bindings. open_website is not routine-eligible, so the repeated
        // steps use post_notification: routine-eligible, with personal-content
        // args (title, text) that are always redacted into setup bindings.
        val message = "Call mom about Sunday dinner"
        val titleA = "Dentist appointment reminder"
        val textA = "Call the dentist to confirm Tuesday"
        val titleB = "Trash day reminder"
        val textB = "Put the bins out tonight"
        val definition = WorkflowDefinition(
            id = "123e4567-e89b-42d3-a456-426614174020",
            name = "Export journey",
            description = "My private routine",
            steps = listOf(
                WorkflowStep.Tool("123e4567-e89b-42d3-a456-426614174021", ActionRequest("create_reminder",
                    mapOf("message" to message, "at_ms" to "1791230400000"))),
                WorkflowStep.Tool("123e4567-e89b-42d3-a456-426614174022", ActionRequest("post_notification",
                    mapOf("title" to titleA, "text" to textA))),
                WorkflowStep.Tool("123e4567-e89b-42d3-a456-426614174023", ActionRequest("post_notification",
                    mapOf("title" to titleB, "text" to textB)))
            ),
            triggers = listOf(
                WorkflowTrigger.Manual,
                WorkflowTrigger.OnLocation(40.7128, -74.0060, 100.0)
            ),
            origin = WorkflowOrigin.CONVERSATION,
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L
        )
        val export = exportWorkflow(definition, author = "tester", nowMs = 1_700_000_000_000L)
        assertFalse(export.manifestJson.contains(message))
        assertFalse(export.manifestJson.contains("My private routine"))
        assertFalse(export.manifestJson.contains("40.7128"))
        assertFalse(export.manifestJson.contains(titleA))
        assertFalse(export.manifestJson.contains(textA))
        assertFalse(export.manifestJson.contains(titleB))
        assertFalse(export.manifestJson.contains(textB))
        assertTrue(export.manifestJson.contains("{{setup:message}}"))
        assertTrue(export.manifestJson.contains("{{setup:title}}"))
        assertTrue(export.manifestJson.contains("{{setup:title_2}}"))
        assertTrue(export.manifestJson.contains("{{setup:text}}"))
        assertTrue(export.manifestJson.contains("{{setup:text_2}}"))
        // The exported manifest still parses and validates on device.
        val parsed = parseWorkflowManifest(export.manifestJson)
        // The location trigger is removed (replaced by Manual): coordinates
        // never survive, so there is no placeholder slot in the JSON — the
        // importer adds their own location via the location_trigger binding.
        assertTrue(parsed.workflow.triggers.none { it is WorkflowTrigger.OnLocation })
        assertTrue(parsed.workflow.triggers.any { it is WorkflowTrigger.Manual })
        val shared = export.preview.shared.joinToString("\n")
        assertTrue(shared.contains("create_reminder"))
        assertTrue(shared.contains("message=\"{{setup:message}}\""))
        assertTrue(shared.contains("manual (when you ask in chat)"))
        assertTrue(parsed.setupBindings.map { it.name }.containsAll(
            listOf("message", "title", "title_2", "text", "text_2", "description", "location_trigger")))
    }


}
