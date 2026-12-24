package com.battlesbudz.jarvis.v2.actions

import java.util.UUID
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * M3 MCP server management (D07, T17): guided setup, custom URLs, secure
 * stored auth, session/version negotiation, discovery refresh, explicit
 * unavailable/denied states, scope limits and schema-change handling.
 *
 * Pricing policy (from the plan): free-only is the default until service
 * enablement — only FREE tools are enabled by setup; PAID and UNKNOWN stay
 * disabled until explicitly enabled. Paid enablement never waives purchase
 * confirmation ([ProviderCallResult.NeedsPurchaseConfirmation]); an unknown
 * price is never claimed to be free ([ProviderWireNames.describePricing]).
 */
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    /** Opaque credential-store reference. The secret itself is never here. */
    val authRef: String?,
    val enabled: Boolean = true
) {
    init {
        require(id.matches(Regex("[a-z0-9._-]{1,48}"))) { "Server id is not usable." }
        require(name.isNotBlank() && name.length <= 64)
        require(authRef == null || authRef.matches(Regex("[a-z0-9._-]{1,64}")))
    }

    /** Redacted view for logs, receipts and settings: the secret never appears. */
    fun redacted(): String = "McpServerConfig(id=$id, name=$name, url=$url, " +
        "authRef=${if (authRef == null) "none" else "[stored]"}, enabled=$enabled)"
}

enum class McpServerState {
    NOT_CONFIGURED, CONNECTED, UNAVAILABLE, DENIED, VERSION_MISMATCH, SCHEMA_CHANGED, DISABLED
}

data class McpServerStatus(
    val config: McpServerConfig,
    val state: McpServerState,
    val explanation: String,
    val tools: List<McpTool> = emptyList(),
    /** Tools the user enabled. Setup enables only FREE tools by default. */
    val enabledTools: Set<String> = emptySet(),
    /**
     * Whole-list fingerprint at the last explicit review point (setup or
     * [McpRegistry.acknowledgeSchemaChange]). The newly discovered
     * fingerprint lives in [pendingSchemaHash] until it is explicitly
     * reviewed: a failed refresh or a disconnect must never promote it.
     */
    val schemaHash: String? = null,
    /**
     * Per-tool review fingerprints at the last explicit review point. A
     * review-relevant change must never silently re-enable a changed tool:
     * [changedToolNames] records exactly which tools changed since the user
     * last reviewed them.
     */
    val toolSchemaHashes: Map<String, String> = emptyMap(),
    /** Tool names whose review surface changed (or which are new) since the last review. */
    val changedToolNames: Set<String> = emptySet(),
    /**
     * The newly discovered whole-list fingerprint awaiting explicit review.
     * Non-null if and only if a review is pending: it is set when a refresh
     * discovers a different tool list and cleared only by explicit
     * acknowledgment (or an honest revert). Survives failed refreshes and
     * disconnects, so recovery from a failure can never grant review.
     */
    val pendingSchemaHash: String? = null,
    val protocolVersion: String? = null,
    val sessionId: String? = null
)

/**
 * Per-tool review fingerprint: covers the full review surface (input
 * schema, description, scopes, pricing and safety annotations), not just the schema document.
 * A scope-only change lands in [McpServerStatus.changedToolNames] and must
 * be re-enabled explicitly, exactly like a schema change.
 */
private fun toolReviewFingerprint(tool: McpTool): String = McpProtocol.schemaHash(
    listOf(
        tool.name,
        tool.description,
        McpProtocol.canonicalSchema(tool.inputSchemaJson),
        tool.scopes.sorted().joinToString(","),
        tool.pricing.toString(),
        tool.annotations.toString()
    ).joinToString("\n")
)

/** Store reviewed server metadata only. Credentials and live sessions stay elsewhere. */
fun encodeMcpServers(statuses: List<McpServerStatus>): String = JSONObject()
    .put("version", 1)
    .put("servers", JSONArray().apply {
        statuses.forEach { status ->
            put(JSONObject()
                .put("config", JSONObject()
                    .put("id", status.config.id)
                    .put("name", status.config.name)
                    .put("url", status.config.url)
                    .put("authRef", status.config.authRef ?: JSONObject.NULL)
                    .put("enabled", status.config.enabled))
                .put("state", status.state.name)
                .put("explanation", status.explanation)
                .put("tools", JSONArray().apply {
                    status.tools.forEach { tool -> put(JSONObject()
                        .put("name", tool.name)
                        .put("description", tool.description)
                        .put("inputSchemaJson", tool.inputSchemaJson)
                        .put("scopes", JSONArray(tool.scopes.toList()))
                        .put("pricing", tool.pricing.name)
                        .put("annotations", JSONObject()
                            .put("title", tool.annotations.title ?: JSONObject.NULL)
                            .put("readOnlyHint", tool.annotations.readOnlyHint)
                            .put("destructiveHint", tool.annotations.destructiveHint)
                            .put("idempotentHint", tool.annotations.idempotentHint)
                            .put("openWorldHint", tool.annotations.openWorldHint))) }
                })
                .put("enabledTools", JSONArray(status.enabledTools.toList()))
                .put("schemaHash", status.schemaHash ?: JSONObject.NULL)
                .put("toolSchemaHashes", JSONObject().apply {
                    status.toolSchemaHashes.forEach { (name, hash) -> put(name, hash) }
                })
                .put("changedToolNames", JSONArray(status.changedToolNames.toList()))
                .put("pendingSchemaHash", status.pendingSchemaHash ?: JSONObject.NULL)
                .put("protocolVersion", status.protocolVersion ?: JSONObject.NULL))
        }
    }).toString()

/** Bad files are ignored, and individual invalid server configs are skipped. */
fun decodeMcpServers(text: String): List<McpServerStatus> {
    if (text.isBlank()) return emptyList()
    return try {
        val entries = JSONObject(text).optJSONArray("servers") ?: return emptyList()
        buildList {
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: continue
                val configJson = entry.optJSONObject("config") ?: continue
                val config = try {
                    McpServerConfig(
                        id = configJson.optString("id", ""),
                        name = configJson.optString("name", ""),
                        url = configJson.optString("url", ""),
                        authRef = if (configJson.isNull("authRef")) null else configJson.optString("authRef", ""),
                        enabled = configJson.optBoolean("enabled", true)
                    )
                } catch (_: Exception) { continue }
                val stateName = entry.optString("state", "")
                val storedState = try { McpServerState.valueOf(stateName) }
                    catch (_: Exception) { McpServerState.UNAVAILABLE }
                val restoredState = if (storedState == McpServerState.CONNECTED)
                    McpServerState.UNAVAILABLE else storedState
                val tools = entry.optJSONArray("tools")?.let { array ->
                    (0 until array.length()).mapNotNull { i ->
                        val item = array.optJSONObject(i) ?: return@mapNotNull null
                        val pricing = try { ProviderPricing.valueOf(item.optString("pricing", "UNKNOWN")) }
                            catch (_: Exception) { ProviderPricing.UNKNOWN }
                        val scopes = item.optJSONArray("scopes")?.let { values ->
                            (0 until values.length()).mapNotNull { values.optString(it, null) }.toSet()
                        } ?: emptySet()
                        val raw = item.optJSONObject("annotations")
                        fun hint(name: String, default: Boolean) = (raw?.opt(name) as? Boolean) ?: default
                        val title = raw?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() }?.take(128)
                        McpTool(item.optString("name", ""), item.optString("description", ""),
                            item.optString("inputSchemaJson", "{}"), scopes, pricing,
                            McpToolAnnotations(title, hint("readOnlyHint", false),
                                hint("destructiveHint", true), hint("idempotentHint", false),
                                hint("openWorldHint", true)))
                    }
                } ?: emptyList()
                val hashes = entry.optJSONObject("toolSchemaHashes")?.let { obj ->
                    obj.keys().asSequence().associateWith { obj.optString(it, "") }
                } ?: emptyMap()
                val explanation = if (storedState == McpServerState.CONNECTED)
                    "Restored after restart. Refresh to reconnect before calls run."
                else entry.optString("explanation", "")
                add(McpServerStatus(config, restoredState, explanation, tools,
                    entry.optJSONArray("enabledTools")?.stringsSet() ?: emptySet(),
                    entry.optStringOrNull("schemaHash"), hashes,
                    entry.optJSONArray("changedToolNames")?.stringsSet() ?: emptySet(),
                    entry.optStringOrNull("pendingSchemaHash"), entry.optStringOrNull("protocolVersion"),
                    sessionId = null))
            }
        }
    } catch (_: Exception) { emptyList() }
}

private fun JSONArray.stringsSet(): Set<String> =
    (0 until length()).mapNotNull { optString(it, null) }.toSet()

private fun JSONObject.optStringOrNull(name: String): String? =
    if (!has(name) || isNull(name)) null else optString(name, "").ifBlank { null }

class McpServerStore(private val file: File) {
    @Synchronized fun load(): List<McpServerStatus> = try {
        if (!file.isFile) emptyList() else decodeMcpServers(file.readText())
    } catch (_: Exception) { emptyList() }

    @Synchronized fun save(statuses: List<McpServerStatus>) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile ?: File("."), "${file.name}.tmp")
        temp.writeText(encodeMcpServers(statuses))
        if (!temp.renameTo(file)) {
            temp.delete()
            throw IllegalStateException("Could not save MCP server settings.")
        }
    }
}

/** Per-tool review fingerprints, for change detection finer than the whole-list hash. */
private fun toolSchemaHashes(tools: List<McpTool>): Map<String, String> =
    tools.associate { it.name to toolReviewFingerprint(it) }

private fun authenticationHeaders(
    credentials: McpCredentialStore,
    authRef: String?
): MutableMap<String, String> = mutableMapOf<String, String>().apply {
    authRef?.let { ref ->
        credentials.getSecret(ref)?.let { secret -> this["Authorization"] = "Bearer $secret" }
    }
}

/** Hard cap on tools/list pages followed during one discovery (item 3). */
internal const val MAX_TOOLS_LIST_PAGES = 20

/**
 * Fetch a server's complete tool list, following `nextCursor` pagination
 * for up to [MAX_TOOLS_LIST_PAGES] pages. A failed page fails the whole
 * discovery with that page's reason: a partial list is never presented
 * as the server's full surface. Transport exceptions propagate to the
 * caller's existing failure handling.
 */
internal fun fetchAllTools(
    http: McpHttpClient,
    url: String,
    headers: Map<String, String>,
    nextId: () -> Int
): McpProtocol.ToolsList {
    val discovered = arrayListOf<McpTool>()
    var cursor: String? = null
    var pages = 0
    while (true) {
        val id = nextId()
        val response = http.postForResponse(
            url, McpProtocol.toolsListRequest(id, cursor), headers, id, McpPhase.LIST)
        when (val parsed = McpProtocol.parseToolsList(response.status, response.body)) {
            is McpProtocol.ToolsList.Failed -> return parsed
            is McpProtocol.ToolsList.Ok -> {
                discovered += parsed.tools
                pages++
                val next = parsed.nextCursor
                if (next == null || pages >= MAX_TOOLS_LIST_PAGES) {
                    return McpProtocol.ToolsList.Ok(discovered)
                }
                cursor = next
            }
        }
    }
}

/**
 * Guided setup (D07): URL entry with validation, version negotiation,
 * tool discovery, then scope/pricing review. Each stage fails with an
 * explicit reason; no stage is skipped silently.
 */
class McpSetupFlow(
    private val http: McpHttpClient,
    private val credentials: McpCredentialStore
) {
    enum class Stage { URL, NEGOTIATION, DISCOVERY, REVIEW }

    sealed interface FlowResult {
        data class Connected(val status: McpServerStatus) : FlowResult
        data class Failed(val stage: Stage, val reason: String) : FlowResult
    }

    private var requestId = 0
    private fun nextId(): Int = ++requestId

    fun run(serverName: String, rawUrl: String, authToken: String?): FlowResult {
        val name = serverName.trim().ifBlank { "MCP server" }.take(64)
        val serverId = ProviderId.sanitize(name.ifBlank { "server" })
        // Stage 1: URL.
        val url = when (val validation = McpUrlPolicy.validate(rawUrl)) {
            is McpUrlPolicy.Validation.Invalid ->
                return FlowResult.Failed(Stage.URL, validation.reason)
            is McpUrlPolicy.Validation.Valid -> validation.url
        }
        // Stage 2: version negotiation.
        val headers = mutableMapOf<String, String>()
        val token = authToken?.trim().orEmpty()
        if (token.isNotEmpty()) headers["Authorization"] = "Bearer $token"
        val initId = nextId()
        val initResponse = try {
            http.postForResponse(url, McpProtocol.initializeRequest(initId), headers,
                initId, McpPhase.DISCOVERY)
        } catch (_: Exception) {
            return FlowResult.Failed(Stage.NEGOTIATION,
                "The server could not be reached at $url. Check the URL and network.")
        }
        val negotiation = when (val result = McpProtocol.parseInitializeResponse(
            initResponse.status, initResponse.body, initResponse.headers)) {
            is McpProtocol.Negotiation.Failed ->
                return FlowResult.Failed(Stage.NEGOTIATION, result.reason)
            is McpProtocol.Negotiation.Ok -> result
        }
        // Best-effort initialized notification; a failure here is not fatal.
        try {
            val sessionHeaders = headers + sessionHeader(negotiation.sessionId)
            http.post(url, McpProtocol.initializedNotification(), sessionHeaders)
        } catch (_: Exception) { }
        // Stage 3: discovery (paginated; see fetchAllTools).
        val sessionHeaders = headers + sessionHeader(negotiation.sessionId)
        val discovery = try {
            fetchAllTools(http, url, sessionHeaders) { nextId() }
        } catch (_: Exception) {
            return FlowResult.Failed(Stage.DISCOVERY, "The server stopped responding during tool discovery.")
        }
        val tools = when (discovery) {
            is McpProtocol.ToolsList.Failed -> return FlowResult.Failed(Stage.DISCOVERY, discovery.reason)
            is McpProtocol.ToolsList.Ok -> discovery.tools
        }
        // Stage 4: review — free-only default; the caller persists the config
        // and stores the secret under its opaque reference.
        // The credential reference is unique per setup run and independent of
        // the display-name-derived server id: McpRegistry.add resolves id
        // collisions AFTER this point, so a name-based ref would overwrite
        // another server's secret and leave both configs sharing one slot.
        val authRef = if (token.isNotEmpty()) "mcp.${UUID.randomUUID()}.bearer".also {
            credentials.putSecret(it, token)
        } else null
        val config = McpServerConfig(serverId, name, url, authRef)
        return FlowResult.Connected(McpServerStatus(
            config = config,
            state = McpServerState.CONNECTED,
            explanation = buildString {
                append("Connected to $name: ${tools.size} tool(s) discovered; ")
                val free = tools.count { it.pricing == ProviderPricing.FREE }
                append("$free free tool(s) enabled by default.")
                val rest = tools.size - free
                if (rest > 0) append(" $rest tool(s) need review (paid or unknown price).")
            },
            tools = tools,
            enabledTools = tools.filter { it.pricing == ProviderPricing.FREE }.map { it.name }.toSet(),
            schemaHash = McpProtocol.toolListHash(tools),
            toolSchemaHashes = toolSchemaHashes(tools),
            protocolVersion = negotiation.protocolVersion,
            sessionId = negotiation.sessionId
        ))
    }

    private fun sessionHeader(sessionId: String?): Map<String, String> =
        if (sessionId.isNullOrBlank()) emptyMap() else mapOf(McpProtocol.SESSION_HEADER to sessionId)
}

/**
 * The connected MCP servers: refresh, enablement, disconnect and removal.
 * Schema changes invalidate cached discovery and block calls until the
 * user re-reviews; disconnect is explicit and honest.
 */
class McpRegistry(
    private val http: McpHttpClient,
    private val credentials: McpCredentialStore,
    private val onChanged: (List<McpServerStatus>) -> Unit = {}
) {
    private val servers = linkedMapOf<String, McpServerStatus>()
    private var requestId = 1000
    private fun nextId(): Int = ++requestId

    /** Adds a setup-flow status, assigning a unique id on collision. */
    fun add(status: McpServerStatus): McpServerStatus {
        var id = status.config.id
        var counter = 2
        while (servers.containsKey(id)) id = "${status.config.id}-$counter".also { counter++ }
        val placed = if (id == status.config.id) status
            else status.copy(config = status.config.copy(id = id))
        servers[id] = placed
        onChanged(all())
        return placed
    }

    fun remove(id: String): Boolean {
        val status = servers.remove(id) ?: return false
        status.config.authRef?.let { credentials.deleteSecret(it) }
        onChanged(all())
        return true
    }

    fun status(id: String): McpServerStatus? = servers[id]

    fun all(): List<McpServerStatus> = servers.values.toList()

    fun providerIdFor(serverId: String): ProviderId = ProviderId.mcp(serverId)

    fun toolsFor(serverId: String): List<McpTool> = servers[serverId]?.tools.orEmpty()

    fun enabledToolsFor(serverId: String): Set<String> = servers[serverId]?.enabledTools.orEmpty()

    /** Explicit per-tool enablement (service enablement for paid/unknown-price tools). */
    fun setToolEnabled(serverId: String, toolName: String, enabled: Boolean): Boolean {
        val status = servers[serverId] ?: return false
        if (status.tools.none { it.name == toolName }) return false
        servers[serverId] = status.copy(
            enabledTools = if (enabled) status.enabledTools + toolName else status.enabledTools - toolName)
        onChanged(all())
        return true
    }

    /** Explicit disconnect: the server stays configured but calls stop honestly. */
    fun disconnect(serverId: String): Boolean {
        val status = servers[serverId] ?: return false
        servers[serverId] = status.copy(state = McpServerState.DISABLED,
            explanation = "Disconnected. Calls to this server are unavailable until you reconnect.")
        onChanged(all())
        return true
    }

    /**
     * Re-run negotiation and discovery. A changed tool list moves the
     * server to SCHEMA_CHANGED and blocks calls until re-reviewed; network
     * or auth failures move it to UNAVAILABLE/DENIED with the reason.
     *
     * A pending review is independent of connection health: failure and
     * disconnect paths keep [McpServerStatus.pendingSchemaHash],
     * [McpServerStatus.changedToolNames] and the reviewed fingerprints, so
     * recovering from a failure can never silently grant review.
     */
    fun refresh(serverId: String): McpServerStatus {
        val status = servers[serverId] ?: return McpServerStatus(
            McpServerConfig("unknown", "Unknown server", "", null, enabled = false),
            McpServerState.NOT_CONFIGURED, "No MCP server is configured with id '$serverId'.")
        val headers = authenticationHeaders(credentials, status.config.authRef)
        val initId = nextId()
        val initResponse = try {
            http.postForResponse(status.config.url, McpProtocol.initializeRequest(initId),
                headers, initId, McpPhase.DISCOVERY)
        } catch (_: Exception) {
            return put(serverId, status.copy(state = McpServerState.UNAVAILABLE,
                explanation = "The server could not be reached at ${status.config.url}."))
        }
        when (val negotiation = McpProtocol.parseInitializeResponse(
            initResponse.status, initResponse.body, initResponse.headers)) {
            is McpProtocol.Negotiation.Failed -> {
                val state = when {
                    negotiation.reason.contains("credentials") -> McpServerState.DENIED
                    negotiation.reason.startsWith("Version mismatch") -> McpServerState.VERSION_MISMATCH
                    else -> McpServerState.UNAVAILABLE
                }
                return put(serverId, status.copy(state = state, explanation = negotiation.reason))
            }
            is McpProtocol.Negotiation.Ok -> {
                val sessionHeaders = headers +
                    (negotiation.sessionId?.let { mapOf(McpProtocol.SESSION_HEADER to it) }.orEmpty())
                val discovery = try {
                    fetchAllTools(http, status.config.url, sessionHeaders) { nextId() }
                } catch (_: Exception) {
                    return put(serverId, status.copy(state = McpServerState.UNAVAILABLE,
                        explanation = "The server stopped responding during tool discovery."))
                }
                val tools = when (discovery) {
                    is McpProtocol.ToolsList.Failed -> return put(serverId,
                        status.copy(state = McpServerState.UNAVAILABLE, explanation = discovery.reason))
                    is McpProtocol.ToolsList.Ok -> discovery.tools
                }
                val newListHash = McpProtocol.toolListHash(tools)
                val newPerTool = toolSchemaHashes(tools)
                // Compare against the REVIEWED per-tool map: the pending
                // discovery must never become its own baseline.
                val changed = tools
                    .filter { toolReviewFingerprint(it) != status.toolSchemaHashes[it.name] }
                    .map { it.name }.toSet()
                val currentNames = tools.map { it.name }.toSet()
                return if (status.schemaHash != null && newListHash != status.schemaHash) {
                    // Review pending (or still pending): the reviewed
                    // baseline is untouched and the discovery is parked in
                    // pendingSchemaHash. The failure and disconnect paths
                    // use status.copy without naming these fields, so they
                    // survive them by construction.
                    put(serverId, status.copy(state = McpServerState.SCHEMA_CHANGED,
                        explanation = if (status.pendingSchemaHash != null)
                            "Still waiting for review: the server's tools changed since setup."
                        else "The server's tools changed since setup. Review them before any call runs.",
                        tools = tools, pendingSchemaHash = newListHash,
                        changedToolNames = status.changedToolNames + changed,
                        protocolVersion = negotiation.protocolVersion,
                        sessionId = negotiation.sessionId))
                } else {
                    // Either the discovered list matches the reviewed
                    // fingerprint again (the server reverted: clear the
                    // pending review honestly — nothing new was granted,
                    // the reviewed baseline simply holds) or there was
                    // never a pending review: same connected state.
                    put(serverId, status.copy(state = McpServerState.CONNECTED,
                        explanation = "Connected: ${tools.size} tool(s) available.",
                        tools = tools,
                        enabledTools = status.enabledTools.intersect(currentNames),
                        schemaHash = newListHash, toolSchemaHashes = newPerTool,
                        changedToolNames = emptySet(), pendingSchemaHash = null,
                        protocolVersion = negotiation.protocolVersion,
                        sessionId = negotiation.sessionId))
                }
            }
        }
    }

    /**
     * Re-run the initialize handshake for a server whose stored session
     * the server has dropped (a tools/call answered 404), and store the
     * fresh session id so the caller can retry its call exactly once
     * (item 3). Exactly one handshake is attempted; on any failure the
     * stored status is left untouched and false is returned. Only the
     * session id and protocol version change here — tools, state and
     * every review field are preserved: recovery restores reachability,
     * it can never grant or clear a pending review.
     */
    fun reestablishSession(serverId: String): Boolean {
        val status = servers[serverId] ?: return false
        val headers = authenticationHeaders(credentials, status.config.authRef)
        val initId = nextId()
        val initResponse = try {
            http.postForResponse(status.config.url, McpProtocol.initializeRequest(initId),
                headers, initId, McpPhase.DISCOVERY)
        } catch (_: Exception) {
            return false
        }
        val negotiation = when (val result = McpProtocol.parseInitializeResponse(
            initResponse.status, initResponse.body, initResponse.headers)) {
            is McpProtocol.Negotiation.Failed -> return false
            is McpProtocol.Negotiation.Ok -> result
        }
        // Best-effort initialized notification, mirroring the setup flow;
        // a failure here is not fatal.
        try {
            val sessionHeaders = headers +
                (negotiation.sessionId?.let { mapOf(McpProtocol.SESSION_HEADER to it) }.orEmpty())
            http.post(status.config.url, McpProtocol.initializedNotification(), sessionHeaders)
        } catch (_: Exception) { }
        servers[serverId] = status.copy(
            sessionId = negotiation.sessionId,
            protocolVersion = negotiation.protocolVersion)
        return true
    }

    /** Startup restoration does not write the same data back to disk. */
    fun restore(statuses: List<McpServerStatus>) {
        statuses.forEach { servers[it.config.id] = it }
    }

    /**
     * Acknowledge a schema change after review: previously enabled tools
     * that are unchanged stay enabled; changed or new tools stay disabled
     * until explicitly enabled.
     *
     * The pending discovery parked in [McpServerStatus.pendingSchemaHash] is
     * promoted to the reviewed baseline here, explicitly, and only here: a
     * server that failed and recovered must refresh back to SCHEMA_CHANGED
     * before it can be reviewed. Recovery never grants review on its own.
     */
    fun acknowledgeSchemaChange(serverId: String): Boolean {
        val status = servers[serverId] ?: return false
        if (status.state != McpServerState.SCHEMA_CHANGED) return false
        val reviewable = status.tools
            .filter { it.pricing == ProviderPricing.FREE && it.name !in status.changedToolNames }
            .map { it.name }.toSet()
        servers[serverId] = status.copy(state = McpServerState.CONNECTED,
            explanation = "Connected: schema change reviewed; changed tools need explicit re-enablement.",
            enabledTools = status.enabledTools.intersect(reviewable),
            // The pending discovery becomes the reviewed baseline, by
            // explicit user action. It is never promoted implicitly by a refresh.
            schemaHash = status.pendingSchemaHash,
            toolSchemaHashes = toolSchemaHashes(status.tools),
            pendingSchemaHash = null,
            changedToolNames = emptySet())
        onChanged(all())
        return true
    }

    private fun put(id: String, status: McpServerStatus): McpServerStatus {
        servers[id] = status
        onChanged(all())
        return status
    }
}

/** Invoker that executes MCP tool calls through the registry's HTTP transport. */
class McpInvoker(
    private val registry: McpRegistry,
    private val http: McpHttpClient,
    private val credentials: McpCredentialStore
) : ProviderInvoker {
    private var requestId = 5000
    private fun nextId(): Int = ++requestId

    override fun invoke(call: ProviderCall): ProviderCallResult {
        val status = registry.status(call.provider.id)
            ?: return ProviderCallResult.TypedError(ProviderErrorCode.NOT_FOUND,
                "No MCP server is configured with id '${call.provider.id}'.")
        if (status.state != McpServerState.CONNECTED) {
            return ProviderCallResult.TypedError(ProviderErrorCode.PROVIDER_UNAVAILABLE, status.explanation)
        }
        val tool = status.tools.firstOrNull { it.name == call.functionId }
            ?: return ProviderCallResult.TypedError(ProviderErrorCode.NOT_FOUND,
                "The server '${status.config.name}' has no tool '${call.functionId}'.")
        if (tool.name !in status.enabledTools) {
            return ProviderCallResult.TypedError(ProviderErrorCode.NOT_ENABLED,
                "'${tool.name}' is not enabled on '${status.config.name}'. " +
                    "(${ProviderWireNames.describePricing(tool.pricing)})")
        }
        if (tool.approvalClass() == McpApprovalClass.NEEDS_APPROVAL && !call.userApproved) {
            return ProviderCallResult.NeedsUserInteraction(
                "'${tool.name}' on '${status.config.name}' can change, send, or delete data and needs approval.",
                "Approve")
        }
        val headers = authenticationHeaders(credentials, status.config.authRef)
        status.sessionId?.let { headers[McpProtocol.SESSION_HEADER] = it }
        var response = postCall(status, tool, call.arguments, headers)
            ?: return ProviderCallResult.TypedError(ProviderErrorCode.NETWORK_ERROR,
                "The server could not be reached for '${tool.name}'. Nothing was confirmed.")
        // Expired-session recovery (item 3): the server answered 404 for
        // the session we hold, meaning it dropped that session. Re-run
        // the handshake exactly once and retry the call exactly once with
        // the fresh session id; a second failure surfaces the honest
        // error from the parse below. Without a held session there is
        // nothing to recover and the 404 stands as the error.
        if (response.status == 404 && status.sessionId != null &&
            registry.reestablishSession(call.provider.id)) {
            val retryHeaders = authenticationHeaders(credentials, status.config.authRef)
            registry.status(call.provider.id)?.sessionId?.let {
                retryHeaders[McpProtocol.SESSION_HEADER] = it
            }
            response = postCall(status, tool, call.arguments, retryHeaders)
                ?: return ProviderCallResult.TypedError(ProviderErrorCode.NETWORK_ERROR,
                    "The server could not be reached for '${tool.name}'. Nothing was confirmed.")
        }
        return McpProtocol.parseCallToolResponse(response.status, response.body)
    }

    /** One tools/call POST on the streaming contract; null on transport failure. */
    private fun postCall(
        status: McpServerStatus,
        tool: McpTool,
        arguments: Map<String, Any?>,
        headers: Map<String, String>
    ): McpHttpResponse? {
        val id = nextId()
        return try {
            http.postForResponse(status.config.url,
                McpProtocol.callToolRequest(id, tool.name, arguments), headers, id, McpPhase.CALL)
        } catch (_: Exception) {
            null
        }
    }
}
