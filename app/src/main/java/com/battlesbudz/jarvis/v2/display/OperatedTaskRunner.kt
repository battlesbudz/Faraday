package com.battlesbudz.jarvis.v2.display

import android.content.Context
import android.view.KeyEvent
import com.battlesbudz.jarvis.v2.actions.*
import com.battlesbudz.jarvis.v2.perception.OperatedObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import java.util.UUID
import kotlin.coroutines.coroutineContext

fun interface SendApprovalGate {
    suspend fun awaitApproval(taskId: String, request: ActionRequest): ApprovalDecision
}

/** Owns the complete display, station and terminal-event lifetime for one operated task. */
class OperatedTaskRunner(
    private val context: Context,
    private val display: HelperOperatedDisplay,
    private val observations: OperatedObservationReader,
    private val liveNodes: (OperatedDisplayIdentity) -> List<LiveOperatedNode>,
    private val injector: OperatedInputInjector,
    private val launcher: OperatedAppLauncher,
    private val approvals: SendApprovalGate,
    private val clock: () -> Long = System::currentTimeMillis,
    private val diagnostics: (String) -> Unit = {},
    private val resolvePackage: (OperatedTaskRequest) -> String?,
    private val taskLocation: TaskLocationProvider = AccessibilityTaskLocationProvider(),
    private val screenSize: () -> Triple<Int, Int, Int>,
    private val textEntry: OperatedTextEntry = OperatedTextEntry(injector, AndroidKeyEventMapper),
    private val maxSteps: Int = 40,
    private val maxActiveMs: Long = 10 * 60_000L,
    private val onBeforeStart: () -> Unit = {},
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) : OperatedTaskControls.Runner {
    @Volatile private var activeTaskId: String? = null
    @Volatile private var paused = false
    @Volatile private var stopFact: String? = null
    private var steps = 0
    @Volatile private var activeStarted = 0L
    @Volatile private var pausedAt: Long? = null
    @Volatile private var pausedTotal = 0L
    private var frameFeed: OperatedFrameFeed? = null

    override fun pause(taskId: String) { if (activeTaskId == taskId) { pausedAt = clock(); paused = true; OperatedRunWatch.update { it.copy(paused = true, handedOver = false) } } }
    override fun stop(taskId: String) { if (activeTaskId == taskId) stopFact = "Task stopped." }
    /** The user is returning control to automation; awaitControl resumes at the next checkpoint. */
    override fun handBack(taskId: String) { resume(taskId) }
    fun resume(taskId: String) { if (activeTaskId == taskId) {
        pausedAt?.let { pausedTotal += (clock() - it).coerceAtLeast(0) }; pausedAt = null; paused = false
        OperatedRunWatch.update { it.copy(paused = false, handedOver = false) }
    } }

    suspend fun awaitControl() {
        while (paused && stopFact == null) kotlinx.coroutines.delay(50)
        stopFact?.let { throw IllegalStateException(it) }
        check(clock() - activeStarted - pausedTotal <= maxActiveMs) { "The operated task reached its 10-active-minute limit." }
        coroutineContext.ensureActive()
    }

    suspend fun run(request: OperatedTaskRequest): OperatedTaskOutcome {
        onBeforeStart()
        val taskId = UUID.randomUUID().toString()
        activeTaskId = taskId
        steps = 0; activeStarted = clock(); pausedTotal = 0; pausedAt = null; paused = false; stopFact = null
        OperatedRunWatch.publish(OperatedRunWatch.State(
            recipeName = if (request.kind == OperatedTaskRequest.Kind.APP_SEARCH) "Search in ${request.appName}" else "Send message",
            appLabel = request.appName, displayId = -1, bitmap = null, startedAtMs = activeStarted,
            stopRequested = false, taskId = taskId))
        OperatedRunWatch.onStop = { stop(taskId) }
        var terminal: OperatedTaskOutcome? = null
        val feedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        OperatedTaskControls.runner = this
        try {
            OperatedTaskService.start(context, taskId, request.appName,
                if (request.kind == OperatedTaskRequest.Kind.APP_SEARCH) "Search in ${request.appName}" else "Send message")
            val outcome = execute(taskId, request, feedScope)
            terminal = outcome
            return outcome
        } catch (cancelled: CancellationException) {
            val outcome = OperatedTaskOutcome.Failed(stopFact ?: "Task stopped.")
            terminal = outcome
            throw cancelled
        } catch (failure: Exception) {
            val outcome = OperatedTaskOutcome.Failed(stopFact ?: failure.message ?: "Task stopped.")
            terminal = outcome
            return outcome
        } finally {
            frameFeed?.stop()
            frameFeed = null
            feedScope.cancel()
            runCatching { diagnostics("TaskFinish " + display.finish(FinishDisplayPolicy.sort(emptyList(), emptySet(), context.packageName, null))) }
            activeTaskId = null
            if (OperatedTaskControls.runner === this) OperatedTaskControls.runner = null
            OperatedRunWatch.clear()
            runCatching { OperatedTaskService.end(context, taskId) }
            diagnostics("TaskEnded task=$taskId outcome=${terminal?.javaClass?.simpleName ?: "Failed"} message=${terminal?.message ?: "Task stopped."}")
        }
    }

    private suspend fun execute(taskId: String, request: OperatedTaskRequest, feedScope: CoroutineScope): OperatedTaskOutcome {
        if (request.kind == OperatedTaskRequest.Kind.APP_SEARCH) return executeAppSearch(request, feedScope)
        val recipient = request.recipient ?: return OperatedTaskOutcome.Failed("The request has no recipient.")
        val body = request.body ?: return OperatedTaskOutcome.Failed("The request has no message body.")
        checkpoint()
        val packageName = resolvePackage(request) ?: return OperatedTaskOutcome.Blocked("No Messages app package was found on this device.")
        when (taskLocation.location(packageName)) {
            TaskLocation.MAIN_DISPLAY -> return OperatedTaskOutcome.Blocked("${request.appName} is open on your main screen, so I left it alone.")
            TaskLocation.LIVE_VIRTUAL -> return OperatedTaskOutcome.Blocked("${request.appName} is already open on another virtual display, so I left it alone.")
            TaskLocation.DEAD_VIRTUAL, TaskLocation.NONE -> Unit
        }
        checkpoint()
        val (width, height, dpi) = screenSize()
        diagnostics("Operated task creating display app=${request.appName} package=$packageName")
        val identity = try { display.create(taskId, request.appName, width, height, dpi) }
        catch (failure: IllegalStateException) {
            return OperatedTaskOutcome.Failed(failure.message ?: "The app-control helper is unavailable. The task stopped.")
        } catch (failure: Exception) {
            return OperatedTaskOutcome.Failed("Operated display creation failed: ${failure.message ?: failure.javaClass.simpleName}")
        }
        if (identity.displayId <= 0) return OperatedTaskOutcome.Failed("The helper returned an invalid operated display.")
        OperatedFrameFeed(display).also { frameFeed = it; it.start(feedScope) }
        checkpoint()
        var observation = launchWithRetries(request.appName, packageName, identity)
            ?: return OperatedTaskOutcome.Failed(launchFailureMessage(request.appName, packageName, identity))

        var thread = false
        var searched = false
        for (attempt in 0 until 8) {
            observation = observe(identity) ?: return OperatedTaskOutcome.Failed("The operated app window could not be read.")
            val nodes = observation.nodes.filter { it.visibilityReason == null }
            val title = nodes.firstOrNull { it.viewId.orEmpty().contains("title", true) }?.text
                ?: nodes.firstOrNull { it.className.contains("Toolbar", true) }?.text
            if (titleMatches(title, recipient)) { thread = true; break }
            val matchingRows = nodes.filter { "clickable" in it.stateFlags &&
                (it.text.equals(recipient, true) || it.text?.startsWith(recipient, true) == true) }
            val exactRow = matchingRows.firstOrNull { it.text.equals(recipient, true) }
            val row = exactRow ?: matchingRows.singleOrNull()
            if (row != null) {
                val receipt = tap(identity, observation, row)
                if (receipt.reason == "tapped") {
                    val opened = observe(identity)
                    val openedTitle = opened?.nodes?.firstOrNull { it.viewId.orEmpty().contains("title", true) }?.text
                        ?: opened?.nodes?.firstOrNull { it.className.contains("Toolbar", true) }?.text
                    if (titleMatches(openedTitle, recipient)) { thread = true; break }
                    continue
                }
                if (receipt.reason != "target_missing") return OperatedTaskOutcome.Failed("Recipient row tap failed: ${receipt.reason}.")
            } else if (title != null && !title.equals(request.appName, true)) {
                injectKey(identity, KeyEvent.KEYCODE_BACK)
            } else {
                val compose = nodes.firstOrNull { node ->
                    val value = node.text.orEmpty()
                    value.contains("Start chat", true) || value.equals("New message", true) || value.equals("Compose", true)
                }
                if (compose == null) continue
                val receipt = tap(identity, observation, compose)
                if (receipt.reason != "tapped") return OperatedTaskOutcome.Failed("Compose control tap failed: ${receipt.reason}.")
                val afterCompose = observe(identity) ?: return OperatedTaskOutcome.Failed("The contact search screen could not be read.")
                val search = afterCompose.nodes.firstOrNull { it.visibilityReason == null && "editable" in it.stateFlags }
                    ?: return OperatedTaskOutcome.Failed("The opened compose screen had no editable search field.")
                val searchTap = tap(identity, afterCompose, search)
                if (searchTap.reason != "tapped") return OperatedTaskOutcome.Failed("Contact search field tap failed: ${searchTap.reason}.")
                if (!type(identity, recipient)) return OperatedTaskOutcome.Failed("The contact search text was not accepted by the operated display.")
                searched = true
                val resultsObs = observe(identity) ?: return OperatedTaskOutcome.Failed("Contact search results could not be read.")
                val results = resultsObs.nodes.filter { it.visibilityReason == null && "editable" !in it.stateFlags && "clickable" in it.stateFlags }
                val exact = results.firstOrNull { it.text.equals(recipient, true) }
                val starts = results.filter { it.text?.startsWith(recipient, true) == true }
                val result = exact ?: starts.singleOrNull()
                    ?: return OperatedTaskOutcome.Blocked("I opened ${request.appName} and searched, but there is no contact or conversation named \"$recipient\".")
                val resultTap = tap(identity, resultsObs, result)
                if (resultTap.reason != "tapped") return OperatedTaskOutcome.Failed("Contact result tap failed: ${resultTap.reason}.")
                val opened = observe(identity)
                val openedTitle = opened?.nodes?.firstOrNull { it.viewId.orEmpty().contains("title", true) }?.text
                    ?: opened?.nodes?.firstOrNull { it.className.contains("Toolbar", true) }?.text
                if (!titleMatches(openedTitle, recipient))
                    return OperatedTaskOutcome.Failed("The opened conversation title did not match $recipient.")
                thread = true
                break
            }
        }
        if (!thread) return if (searched)
            OperatedTaskOutcome.Blocked("I opened ${request.appName} and searched, but there is no contact or conversation named \"$recipient\".")
        else OperatedTaskOutcome.Failed("The ${request.appName} list showed no conversation or compose control.")

        observation = observe(identity) ?: return OperatedTaskOutcome.Failed("The message thread could not be read.")
        val editor = chooseEditor(observation.nodes, true)
            ?: return OperatedTaskOutcome.Failed("No message compose field was observed in the thread.")
        if (tap(identity, observation, editor).reason != "tapped") return OperatedTaskOutcome.Failed("Message compose field tap failed.")
        if (!type(identity, body)) return OperatedTaskOutcome.Failed("The message text was not accepted by the operated display.")
        observation = observe(identity) ?: return OperatedTaskOutcome.Failed("The message compose field could not be verified.")
        val typed = chooseEditor(observation.nodes, true)?.text.orEmpty()
        if (typed.isBlank() || !typed.startsWith(body)) return OperatedTaskOutcome.Failed("The message compose field did not show the entered text.")

        val action = ActionRequest("send_message", mapOf("app" to request.appName, "destination" to recipient, "message" to body))
        when (approvals.awaitApproval(taskId, action)) {
            ApprovalDecision.DENIED -> return OperatedTaskOutcome.Declined("The message to $recipient wasn't sent — you declined the approval.")
            ApprovalDecision.APPROVED -> Unit
            else -> return OperatedTaskOutcome.Failed("The send approval did not complete.")
        }
        val beforeSend = observation
        val send = beforeSend.nodes.firstOrNull { it.visibilityReason == null && (it.text.equals("Send", true) || it.viewId.orEmpty().contains("send", true)) }
            ?: return OperatedTaskOutcome.Failed("No send control was observed in the message thread.")
        if (tap(identity, beforeSend, send).reason != "tapped") return OperatedTaskOutcome.Failed("Send control tap failed.")
        val after = observe(identity) ?: return OperatedTaskOutcome.Failed("The message send result could not be observed.")
        val cleared = chooseEditor(after.nodes, true)?.text.isNullOrBlank()
        val bodyVisible = after.nodes.any { it.text?.contains(body) == true }
        if (cleared && (bodyVisible || after.screenFingerprint != beforeSend.screenFingerprint))
            return OperatedTaskOutcome.Completed("Message sent to $recipient: \"$body\"")
        return OperatedTaskOutcome.Failed("The message thread did not show a verified send result.")
    }

    /**
     * Multi-step app search on the operated display: launch, observe the UI
     * tree, tap the app's own search control, type the query, submit, and
     * observe again to verify results — iterating against what is actually
     * on screen at each step instead of firing one blind open_app call.
     */
    private suspend fun executeAppSearch(request: OperatedTaskRequest, feedScope: CoroutineScope): OperatedTaskOutcome {
        val query = request.query?.takeIf { it.isNotBlank() }
            ?: return OperatedTaskOutcome.Failed("The search request has no query.")
        checkpoint()
        val packageName = resolvePackage(request)
            ?: return OperatedTaskOutcome.Blocked("I could not find an installed app named ${request.appName}.")
        if (packageName == context.packageName)
            return OperatedTaskOutcome.Blocked("Faraday is already open here, so I did not run a search inside it.")
        when (taskLocation.location(packageName)) {
            TaskLocation.MAIN_DISPLAY -> return OperatedTaskOutcome.Blocked(
                "${request.appName} is open on your main screen, so I left it alone. Close it there and ask again if you want me to search in it.")
            TaskLocation.LIVE_VIRTUAL -> return OperatedTaskOutcome.Blocked(
                "${request.appName} is already open on another virtual display, so I left it alone.")
            TaskLocation.DEAD_VIRTUAL, TaskLocation.NONE -> Unit
        }
        checkpoint()
        val (width, height, dpi) = screenSize()
        diagnostics("Operated search creating display app=${request.appName} package=$packageName query=$query")
        val identity = try { display.create(activeTaskId.orEmpty(), request.appName, width, height, dpi) }
        catch (failure: IllegalStateException) {
            return OperatedTaskOutcome.Failed(failure.message ?: "The app-control helper is unavailable. The task stopped.")
        } catch (failure: Exception) {
            return OperatedTaskOutcome.Failed("Operated display creation failed: ${failure.message ?: failure.javaClass.simpleName}")
        }
        if (identity.displayId <= 0) return OperatedTaskOutcome.Failed("The helper returned an invalid operated display.")
        OperatedFrameFeed(display).also { frameFeed = it; it.start(feedScope) }
        checkpoint()
        diagnostics("Operated search start app=${request.appName} package=$packageName query=$query display=${identity.displayId}")
        var observation = launchWithRetries(request.appName, packageName, identity)
            ?: return OperatedTaskOutcome.Failed(launchFailureMessage(request.appName, packageName, identity))

        // Find and tap the search control, re-observing between attempts:
        // app home screens (YouTube especially) redraw constantly, so a
        // single stale observation must not end the task.
        var editor: com.battlesbudz.jarvis.v2.perception.ObservedNode? = null
        var searchTapped = false
        for (attempt in 0 until 6) {
            observation = observe(identity) ?: continue
            if (observation.foregroundPackage != packageName) { delay(500); continue }
            editor = chooseSearchEditor(observation.nodes)
            if (editor != null) break
            val searchControl = chooseSearchControl(observation.nodes)
            if (searchControl == null) {
                diagnostics("Operated search no_search_control attempt=$attempt nodes=" +
                    observation.nodes.mapNotNull { it.text }.take(20).joinToString("|"))
                delay(700); continue
            }
            val receipt = tap(identity, observation, searchControl)
            diagnostics("Operated search tap_search attempt=$attempt result=${receipt.reason}")
            if (receipt.reason == "tapped" || receipt.reason == "tapped_readback_unavailable") {
                searchTapped = true
                delay(600)
            } else delay(400)
        }
        if (editor == null) {
            observation = observe(identity) ?: observation
            editor = chooseSearchEditor(observation.nodes)
        }
        val searchField = editor ?: return OperatedTaskOutcome.Failed(
            if (searchTapped) "I opened ${request.appName} and tapped its search control, but no search field appeared, so I did not search for \"$query\"."
            else "I opened ${request.appName}, but I could not find its search control, so I did not search for \"$query\".")
        if ("focused" !in searchField.stateFlags) {
            val receipt = tap(identity, observation, searchField)
            diagnostics("Operated search tap_field result=${receipt.reason}")
            if (receipt.reason != "tapped" && receipt.reason != "tapped_readback_unavailable")
                return OperatedTaskOutcome.Failed("I opened ${request.appName}, but its search field could not be tapped (${receipt.reason}), so I did not search for \"$query\".")
            delay(400)
        }
        if (!type(identity, query))
            return OperatedTaskOutcome.Failed("I opened ${request.appName}, but the search text was not accepted, so I did not search for \"$query\".")
        observation = observe(identity) ?: observation
        val typed = chooseSearchEditor(observation.nodes)?.text.orEmpty()
        diagnostics("Operated search typed query=$query fieldText=$typed")
        // Submit with Enter; some apps expose a Search IME action on the
        // same key. Then observe until the results screen settles.
        injectKey(identity, KeyEvent.KEYCODE_ENTER)
        var results: List<String> = emptyList()
        var submitted = false
        for (attempt in 0 until 8) {
            delay(700)
            val after = observe(identity) ?: continue
            observation = after
            if (after.foregroundPackage != packageName) continue
            val fieldNow = chooseSearchEditor(after.nodes)
            val fieldText = fieldNow?.text.orEmpty()
            val visible = after.nodes.mapNotNull { it.text?.trim()?.takeIf { t -> t.length >= 3 } }
                .filterNot { it.equals(query, true) || it.equals("Search", true) || it.equals(request.appName, true) }
                .distinct()
            val queryTokens = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
            val matching = visible.filter { text ->
                queryTokens.any { token -> text.lowercase().contains(token) }
            }
            // Submitted when the editor cleared/closed, or result rows
            // mentioning the query replaced the suggestion list.
            if (fieldNow == null || fieldText.isBlank() || matching.size >= 2) {
                submitted = true
                results = (matching + visible).distinct().take(5)
                break
            }
            if (attempt == 3) injectKey(identity, KeyEvent.KEYCODE_SEARCH)
            results = visible.take(5)
        }
        diagnostics("Operated search done submitted=$submitted results=${results.joinToString("|")}")
        if (!submitted)
            return OperatedTaskOutcome.Failed(
                "I opened ${request.appName} and typed \"$query\" into its search field, but the search did not submit, so I cannot confirm any results.")
        val preview = results.take(3).joinToString("; ")
        return OperatedTaskOutcome.Completed(
            "I opened ${request.appName} on the operated display and searched for \"$query\"." +
                if (preview.isNotBlank()) " Top results I could see: $preview" else " The results screen loaded.")
    }

    private var launchStartedAt = 0L
    private var launchAttempts = 0
    private var lastForeground: String? = null
    private var lastDispatched = "false"

    private suspend fun launchWithRetries(
        appName: String, packageName: String, identity: OperatedDisplayIdentity,
    ): OperatedObservation? {
        launchStartedAt = clock()
        launchAttempts = 0
        lastForeground = null
        lastDispatched = "false"
        while (launchAttempts < 10 && clock() - launchStartedAt < 30_000L) {
            checkpoint()
            launchAttempts++
            lastDispatched = try {
                launcher.launch(packageName, identity).toString()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failure.javaClass.simpleName
            }
            var state = "none"
            repeat(4) { poll ->
                if (clock() - launchStartedAt >= 30_000L) return@repeat
                awaitControl()
                val seen = observations.read(identity)
                lastForeground = seen?.foregroundPackage
                state = if (seen == null) "none" else if (seen.foregroundPackage == packageName) "focused target" else "other package"
                val elapsed = (clock() - launchStartedAt).coerceAtLeast(0)
                diagnostics("Operated launch attempt=$launchAttempts elapsedMs=$elapsed app=$appName package=$packageName displayId=${identity.displayId} launchDispatched=$lastDispatched observedForegroundPackage=${lastForeground ?: "none"} windowState=$state helper=unknown accessibility=unknown")
                if (seen?.foregroundPackage == packageName) return seen
                if (poll < 3 && clock() - launchStartedAt < 30_000L) sleeper(500)
            }
        }
        diagnostics("Operated launch failure app=$appName package=$packageName displayId=${identity.displayId} attempts=$launchAttempts elapsedMs=${(clock() - launchStartedAt).coerceAtLeast(0)} lastForeground=${lastForeground ?: "none"} launchDispatched=$lastDispatched windowState=${if (lastForeground == null) "none" else "other package"} helper=unknown accessibility=unknown")
        return null
    }

    private fun launchFailureMessage(appName: String, packageName: String, identity: OperatedDisplayIdentity): String =
        "$appName ($packageName) never focused on operated display ${identity.displayId} after $launchAttempts launch attempts in ${(clock() - launchStartedAt).coerceAtLeast(0) / 1000.0} seconds; last foreground was ${lastForeground ?: "none"}; launch intent dispatched on the last attempt: $lastDispatched."

    private fun chooseSearchEditor(nodes: List<com.battlesbudz.jarvis.v2.perception.ObservedNode>) =
        nodes.filter { it.visibilityReason == null && "editable" in it.stateFlags && "password" !in it.stateFlags }
            .sortedByDescending { node ->
                (if (node.viewId.orEmpty().contains("search", true)) 4 else 0) +
                    (if (node.text.orEmpty().contains("search", true)) 2 else 0) +
                    (if ("focused" in node.stateFlags) 1 else 0)
            }.firstOrNull()

    private fun chooseSearchControl(nodes: List<com.battlesbudz.jarvis.v2.perception.ObservedNode>) =
        nodes.filter { it.visibilityReason == null && "clickable" in it.stateFlags && "password" !in it.stateFlags }
            .sortedByDescending { node ->
                val text = node.text.orEmpty()
                val viewId = node.viewId.orEmpty()
                (if (text.equals("Search", true)) 8 else 0) +
                    (if (viewId.contains("search", true)) 6 else 0) +
                    (if (text.contains("search", true)) 4 else 0)
            }.firstOrNull { node ->
                node.text.orEmpty().contains("search", true) ||
                    node.viewId.orEmpty().contains("search", true)
            }


    private suspend fun checkpoint() {
        check(++steps <= maxSteps) { "The operated task reached its 40-step limit." }
        awaitControl()
    }
    private suspend fun observe(identity: OperatedDisplayIdentity): OperatedObservation? { checkpoint(); return observations.read(identity) }
    private suspend fun type(identity: OperatedDisplayIdentity, text: String): Boolean {
        checkpoint()
        return textEntry.type(identity.displayId, text).succeeded
    }
    private suspend fun injectKey(identity: OperatedDisplayIdentity, key: Int) {
        checkpoint(); check(identity.displayId > 0)
        if (!injector.inject(identity.displayId, android.os.Bundle().apply { putString("type", "key"); putInt("keyCode", key); putInt("metaState", 0) }))
            throw IllegalStateException("The Back key was not accepted by the operated display.")
    }
    private suspend fun tap(identity: OperatedDisplayIdentity, old: OperatedObservation, node: com.battlesbudz.jarvis.v2.perception.ObservedNode): OperatedTapReceipt {
        checkpoint()
        val key = node.viewId?.let(OperatedNodeKey::ViewId) ?: OperatedNodeKey.ClassAndText(node.className, node.text.orEmpty())
        val liveReader = OperatedLiveNodeReader { displayIdentity -> liveNodes(displayIdentity).firstOrNull { live ->
            if (node.viewId != null) live.viewId == node.viewId else live.className == node.className && live.text == node.text
        } }
        val fresh = observations.read(identity) ?: return OperatedTapReceipt(false, "target_missing")
        checkpoint()
        val receipt = OperatedTapExecutor(liveReader, injector, observations).execute(
            OperatedTapRequest(old, fresh, identity, key, paymentMarked = false, cancelled = false))
        checkpoint()
        return receipt
    }
    private fun chooseEditor(nodes: List<com.battlesbudz.jarvis.v2.perception.ObservedNode>, preferMessage: Boolean) =
        nodes.filter { it.visibilityReason == null && "editable" in it.stateFlags }.sortedByDescending { node ->
            (if (node.viewId.orEmpty().contains("compose", true)) 4 else 0) +
                (if (preferMessage && node.text.orEmpty().contains("message", true)) 2 else 0)
        }.firstOrNull()

    private fun titleMatches(title: String?, recipient: String): Boolean {
        val value = title?.trim().orEmpty()
        return value.equals(recipient, ignoreCase = true) ||
            (value.startsWith(recipient, ignoreCase = true) && value.getOrNull(recipient.length)?.let { it.isWhitespace() || it in "·•-" } == true)
    }
}
