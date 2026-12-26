package com.battlesbudz.jarvis.v2.recipes

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import com.battlesbudz.jarvis.v2.actions.AndroidKeyEventMapper
import com.battlesbudz.jarvis.v2.actions.LiveOperatedNode
import com.battlesbudz.jarvis.v2.actions.OperatedInputInjector
import com.battlesbudz.jarvis.v2.actions.OperatedLiveNodeReader
import com.battlesbudz.jarvis.v2.actions.OperatedNodeKey
import com.battlesbudz.jarvis.v2.actions.OperatedObservationReader
import com.battlesbudz.jarvis.v2.actions.OperatedTapExecutor
import com.battlesbudz.jarvis.v2.actions.OperatedTapRequest
import com.battlesbudz.jarvis.v2.actions.OperatedTextEntry
import com.battlesbudz.jarvis.v2.actions.TaskLocation
import com.battlesbudz.jarvis.v2.actions.TaskLocationProvider
import com.battlesbudz.jarvis.v2.display.HelperOperatedDisplay
import com.battlesbudz.jarvis.v2.display.OperatedAppLauncher
import com.battlesbudz.jarvis.v2.display.OperatedDisplayIdentity
import com.battlesbudz.jarvis.v2.display.OperatedFrameFeed
import com.battlesbudz.jarvis.v2.display.FinishDisplayPolicy
import com.battlesbudz.jarvis.v2.privilege.IPrivilegeHelper
import com.battlesbudz.jarvis.v2.privilege.PrivilegeHandoffState
import com.battlesbudz.jarvis.v2.perception.OperatedObservation
import com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Production [RecipeDevice]. Operated recipes run on the helper virtual
 * display through the existing app-control helper, accessibility tree and
 * tap executor — the same surface the operated search loop uses, never the
 * main display. Phone-local controls (torch, volume, brightness, media,
 * home) act on the phone with device readbacks where Android provides one.
 * The display is created lazily on first operated use and released on
 * [close]; simple recipes never create one.
 */
class AndroidRecipeSession(
    private val context: Context,
    private val display: HelperOperatedDisplay,
    private val observations: OperatedObservationReader,
    private val liveNodes: (OperatedDisplayIdentity) -> List<LiveOperatedNode>,
    private val injector: OperatedInputInjector,
    private val launcher: OperatedAppLauncher,
    private val taskLocation: TaskLocationProvider,
    private val screenSize: () -> Triple<Int, Int, Int>,
    private val diagnostics: (String) -> Unit = {},
    private val onDisplayCreated: (Int, Int, Int, Int) -> Unit = { _, _, _, _ -> },
    private val prepareMainIme: suspend () -> Boolean = { true },
    private val subAgents: com.battlesbudz.jarvis.v2.agents.SubAgentRegistry? = null,
) : RecipeDevice, AutoCloseable {
    // This operated-display route only exposes snapshot nodes and tap/text
    // injection; it cannot perform AccessibilityNodeInfo actions or inject
    // multi-stroke gestures on that display. New generic routes therefore
    // inherit RecipeDevice's false defaults here rather than claim dispatch.
    private val taskId = UUID.randomUUID().toString()
    private var identity: OperatedDisplayIdentity? = null
    private var finished = false
    private val launchedPackages = linkedSetOf<String>()
    private var frameFeed: OperatedFrameFeed? = null
    private var displaySuspect = false
    var operatedDisplayId: Int? = null
        private set
    var lastLaunchPackage: String? = null
        private set
    var launchBlockReason: String? = null
        private set
    var lastLaunchSucceeded: Boolean? = null
        private set
    var lastLaunchError: String? = null
        private set

    fun currentFrameBitmap(): Bitmap? = frameFeed?.currentBitmap()
    private val feedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val textEntry = OperatedTextEntry(injector, AndroidKeyEventMapper)
    private var adSkipJob: Job? = null

    /** Start the held-session YouTube ad check. Call when keep-alive begins. */
    fun startAdSkipKeepAliveChecks() {
        if (adSkipJob?.isActive == true) return
        adSkipJob = feedScope.launch {
            while (isActive) {
                delay(2_000)
                val observation = observe() ?: continue
                val label = AdSkipPolicy.target(observation.foregroundPackage, observation.nodes) ?: continue
                if (observation.foregroundPackage != AdSkipPolicy.YOUTUBE_PACKAGE) continue
                if (tapNode({ it.text.equals(label, ignoreCase = true) }, "ad_skip"))
                    diagnostics("Recipe ad_skip=clicked label=${label.trim()}")
            }
        }
    }

    /** Stop held-session checks before a new recipe starts. */
    fun stopAdSkipKeepAliveChecks() {
        adSkipJob?.cancel()
        adSkipJob = null
    }

    override fun onRecipeStarting() = stopAdSkipKeepAliveChecks()

    override fun spawnAgent(fields: Map<String, String>): FileVerbResult = SpawnAgentVerb.spawn(subAgents, fields)

    override suspend fun webCapture(url: String): FileVerbResult {
        val root = phoneLocal.workspaceRootFile()
        WebVerbs.modeRefusal(root, url)?.let { return FileVerbResult(false, it) }
        val r = com.battlesbudz.jarvis.v2.web.HiddenBrowser.read(context, url)
        return WebVerbs.captureMessage(WebVerbs.PageResult(r.ok, r.title, r.text, r.finalUrl, r.host, r.error))
    }
    override suspend fun webEvaluateJs(url: String, script: String): FileVerbResult {
        val root = phoneLocal.workspaceRootFile()
        WebVerbs.modeRefusal(root, url)?.let { return FileVerbResult(false, it) }
        val r = com.battlesbudz.jarvis.v2.web.HiddenBrowser.evaluate(context, url, script)
        return WebVerbs.evaluateMessage(WebVerbs.PageResult(r.ok, r.title, r.text, r.finalUrl, r.host, r.error))
    }
    override fun webSiteMode(fields: Map<String, String>): FileVerbResult {
        val root = phoneLocal.workspaceRootFile()
        val host = fields["host"].orEmpty().lowercase()
        return if (fields["action"] == "get") WebVerbs.getSiteMode(root, host)
        else WebVerbs.setSiteMode(root, host, fields["mode"].orEmpty())
    }
    override fun webScript(fields: Map<String, String>): FileVerbResult {
        val root = phoneLocal.workspaceRootFile()
        return when (fields["action"]) {
            "save" -> WebScripts.saveScript(root, fields["name"].orEmpty(), fields["script"].orEmpty())
            "list" -> WebScripts.listScripts(root)
            "delete" -> WebScripts.deleteScript(root, fields["name"].orEmpty())
            else -> FileVerbResult(false, "Unsupported web_script device action.")
        }
    }
    override fun webScriptLoad(name: String): String? = WebScripts.loadScript(phoneLocal.workspaceRootFile(), name)
    override fun webSiteCommand(fields: Map<String, String>): FileVerbResult {
        val root = phoneLocal.workspaceRootFile()
        return when (fields["action"]) {
            "list" -> WebScripts.listSiteCommands(root, fields["host"])
            "add" -> WebScripts.addSiteCommand(root, fields["host"].orEmpty().lowercase(), fields["name"].orEmpty(), fields["kind"].orEmpty(), fields["target"].orEmpty())
            "remove" -> WebScripts.removeSiteCommand(root, fields["host"].orEmpty().lowercase(), fields["name"].orEmpty())
            else -> FileVerbResult(false, "Unsupported web_site_command device action.")
        }
    }
    override fun webSiteCommandLookup(host: String, name: String): WebScripts.SiteCommand? = WebScripts.lookupSiteCommand(phoneLocal.workspaceRootFile(), host, name)
    override fun webModeRefusal(url: String): String? = WebVerbs.modeRefusal(phoneLocal.workspaceRootFile(), url)
    private val appUsersDelegate = lazy(LazyThreadSafetyMode.NONE) { AppUserControls(context, diagnostics) }
    private val appUsers by appUsersDelegate
    internal fun appUserControlsInitializedForTest(): Boolean = appUsersDelegate.isInitialized()

    private fun ensureDisplay(appLabel: String): OperatedDisplayIdentity? {
        if (finished) return null
        val (width, height, dpi) = screenSize()
        identity?.let { cached ->
            val foregroundHasDisplay = OperatedTreeAccessibilityService.displayForegroundPackages().containsKey(cached.displayId)
            val frameReadSucceeded = runCatching { display.readFrame() != null }.getOrDefault(false)
            val helperAvailable = display.helperConfirmsLive(cached)
            val stale = displaySuspect || com.battlesbudz.jarvis.v2.display.OperatedLaunchLadder.shouldRecreateStaleDisplay(
                foregroundHasDisplay, frameReadSucceeded, helperAvailable)
            if (!stale) return cached
            val replacement = display.recreateStale(cached)
            if (replacement == null) {
                frameFeed?.stop()
                frameFeed = null
                identity = null
                operatedDisplayId = null
                diagnostics("Recipe display_recreate_stale_failed displayId=${cached.displayId} app=$appLabel")
                return null
            }
            frameFeed?.stop()
            identity = replacement
            operatedDisplayId = replacement.displayId
            displaySuspect = false
            OperatedFrameFeed(display).also { frameFeed = it; it.start(feedScope) }
            diagnostics("Recipe display_recreated_stale displayId=${replacement.displayId} previousDisplayId=${cached.displayId} app=$appLabel")
            onDisplayCreated(replacement.displayId, width, height, dpi)
            return replacement
        }
        val created = try {
            display.create(taskId, appLabel, width, height, dpi)
        } catch (failure: IllegalStateException) {
            diagnostics("Recipe display_create_failed displayId=-1 ${failure.message}")
            return null
        }
        if (created.displayId <= 0) {
            diagnostics("Recipe display_invalid displayId=${created.displayId}")
            return null
        }
        identity = created
        operatedDisplayId = created.displayId
        displaySuspect = false
        OperatedFrameFeed(display).also { frameFeed = it; it.start(feedScope) }
        diagnostics("Recipe display_created displayId=${created.displayId} app=$appLabel")
        onDisplayCreated(created.displayId, width, height, dpi)
        return created
    }

    override suspend fun launch(packageName: String): Boolean {
        lastLaunchPackage = packageName
        launchBlockReason = null
        lastLaunchSucceeded = null
        lastLaunchError = null
        if (!RecipeFences.validPackageName(packageName)) {
            launchBlockReason = "invalid_package_syntax"
            diagnostics("Recipe launch_blocked displayId=${operatedDisplayId ?: -1} package=$packageName reason=invalid_package_syntax")
            return false
        }
        when (taskLocation.location(packageName)) {
            TaskLocation.MAIN_DISPLAY -> {
                launchBlockReason = "open_on_main_screen"
                diagnostics("Recipe launch_blocked displayId=0 package=$packageName reason=open_on_main_screen")
                return false
            }
            TaskLocation.LIVE_VIRTUAL -> {
                launchBlockReason = "open_on_virtual_display"
                diagnostics("Recipe launch_blocked displayId=${operatedDisplayId ?: -1} package=$packageName reason=open_on_virtual_display")
                return false
            }
            TaskLocation.DEAD_VIRTUAL, TaskLocation.NONE -> Unit
        }
        val label = RecipeFences.APP_LABELS.entries.firstOrNull { it.value == packageName }?.key ?: packageName
        val target = ensureDisplay(label) ?: return false
        return try {
            val launched = if (launcher is com.battlesbudz.jarvis.v2.display.AndroidOperatedAppLauncher) {
                launcher.launchWithLadder(packageName, target, display) { replacement ->
                    identity = replacement
                    operatedDisplayId = replacement.displayId
                    frameFeed?.stop()
                    OperatedFrameFeed(display).also { frameFeed = it; it.start(feedScope) }
                    diagnostics("Recipe display_recreated displayId=${replacement.displayId} app=$label")
                    val (width, height, dpi) = screenSize()
                    onDisplayCreated(replacement.displayId, width, height, dpi)
                }
            } else launcher.launch(packageName, target)
            lastLaunchSucceeded = launched
            if (launched) launchedPackages += packageName else {
                launchBlockReason = "All operated-display launch methods were exhausted without foreground confirmation."
                lastLaunchError = launchBlockReason
            }
            launched
        } catch (failure: Exception) {
            if (failure.message?.contains("exhausted", ignoreCase = true) == true) displaySuspect = true
            lastLaunchError = failure.message ?: "Operated-display launch failed."
            launchBlockReason = lastLaunchError
            diagnostics("Recipe launch_exhausted displayId=${operatedDisplayId ?: -1} package=$packageName reason=${lastLaunchError}")
            false
        }
    }

    override fun listUsers(): List<RecipeUserInfo> = appUsers.listUsers()
    override fun listPackages(userId: Int): List<String> = appUsers.listPackages(userId)

    override suspend fun launchInUser(packageName: String, userId: Int): Boolean {
        if (!RecipeFences.validPackageName(packageName)) {
            diagnostics("Recipe launch_blocked package=$packageName reason=invalid_package_syntax")
            return false
        }
        if (taskLocation.location(packageName) == TaskLocation.MAIN_DISPLAY) {
            diagnostics("Recipe launch_blocked package=$packageName reason=open_on_main_screen")
            return false
        }
        val label = RecipeFences.APP_LABELS.entries.firstOrNull { it.value == packageName }?.key ?: packageName
        val target = ensureDisplay(label) ?: return false
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(target.displayId).toBundle()
        val launched = appUsers.launchInUser(packageName, userId, options)
        if (launched) launchedPackages += packageName
        return launched
    }

    override suspend fun restartApp(packageName: String, userId: Int): Boolean {
        if (!appUsers.forceStop(packageName, userId)) return false
        return if (userId == 0) launch(packageName) else launchInUser(packageName, userId)
    }

    override suspend fun observe(): RecipeObservation? {
        val target = identity ?: return null
        val observation = observations.read(target) ?: return null
        // Merge live bounds (the compact observation strips them) so
        // first-result selection can order rows visually. Matching consumes
        // live nodes so duplicate class/text pairs keep distinct bounds.
        val live = liveNodes(target).toMutableList()
        val nodes = observation.nodes.map { node ->
            val index = live.indexOfFirst {
                it.className == node.className && it.viewId == node.viewId && it.text == node.text
            }
            val bounds = if (index >= 0) live.removeAt(index).bounds else null
            RecipeNode(node.text, node.viewId, node.className, node.stateFlags.toSet(),
                bounds?.let { RecipeBounds(it.left, it.top, it.right, it.bottom) },
                contentDescription = node.contentDescription,
                descendantLabel = node.descendantLabel, context = node.context, inList = node.inList,
                windowType = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
                windowPackage = observation.foregroundPackage,
                visibleToUser = node.visibleToUser,
                windowLayer = node.windowLayer,
                visibilityReason = node.visibilityReason)
        }
        return RecipeObservation(observation.foregroundPackage, nodes, observation.screenFingerprint).sanitized(observation.foregroundPackage)
    }

    private suspend fun tapNode(match: (RecipeNode) -> Boolean, description: String): Boolean {
        val target = identity ?: return false
        val rawBefore = observations.read(target) ?: return false
        val before = rawBefore.sanitized(rawBefore.foregroundPackage)
        val live = liveNodes(target).toMutableList()
        val matches = before.nodes
            .map { observed ->
                val index = live.indexOfFirst {
                    it.className == observed.className && it.viewId == observed.viewId && it.text == observed.text
                }
                val bounds = if (index >= 0) live.removeAt(index).bounds else null
                RecipeNode(observed.text, observed.viewId, observed.className,
                    observed.stateFlags.toSet(),
                    bounds?.let { RecipeBounds(it.left, it.top, it.right, it.bottom) },
                    contentDescription = observed.contentDescription,
                    descendantLabel = observed.descendantLabel, context = observed.context,
                    inList = observed.inList,
                    windowType = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
                    windowPackage = before.foregroundPackage)
            }
            .filter { "password" !in it.flags }
            .sortedByDescending { if ("clickable" in it.flags) 1 else 0 }
            .filter(match)
        val node = matches.singleOrNull() ?: run {
                diagnostics("Recipe tap_ambiguous $description candidates=${matches.size}")
                return false
            }
        diagnostics("Recipe selector label_len=${RecipeIdentity.name(node)?.length ?: 0} resource_id=${node.viewId} role=${node.className} bounds=${node.bounds} route=identity")
        val key = node.viewId?.let(OperatedNodeKey::ViewId)
            ?: OperatedNodeKey.ClassAndText(node.className, node.text.orEmpty())
        val liveReader = OperatedLiveNodeReader { displayIdentity ->
            // Bounds-aware: duplicate class/text/viewId rows (search results)
            // must resolve to the row that was actually selected.
            liveNodes(displayIdentity).firstOrNull { live ->
                val identity = if (node.viewId != null) live.viewId == node.viewId
                    else live.className == node.className && live.text == node.text
                val bounds = node.bounds
                identity && (bounds == null ||
                    (live.className == node.className && live.text == node.text &&
                        kotlin.math.abs(live.bounds.top - bounds.top) <= 4 &&
                        kotlin.math.abs(live.bounds.left - bounds.left) <= 4))
            }
        }
        val fresh = observations.read(target) ?: return false
        val receipt = OperatedTapExecutor(liveReader, injector, observations).execute(
            OperatedTapRequest(before, fresh, target, key, paymentMarked = false, cancelled = false))
        diagnostics("Recipe tap $description result=${receipt.reason}")
        return receipt.reason == "tapped" || receipt.reason == "tapped_readback_unavailable"
    }

    override suspend fun tapText(text: String): Boolean =
        tapNode({ it.text.equals(text, true) }, "text_len=${text.length}")

    override suspend fun tapNodeIdentity(node: RecipeNode): Boolean =
        tapNode({ RecipeIdentity.same(it, node) }, "identity=${RecipeIdentity.name(node)?.take(64) ?: "blank"}")

    override suspend fun tapTextAt(text: String, top: Int): Boolean =
        tapNode({ it.text.equals(text, true) && it.bounds != null &&
            kotlin.math.abs(it.bounds.top - top) <= 4 }, "text_len=${text.length} top=$top")

    override suspend fun tapPoint(x: Int, y: Int): Boolean {
        val target = identity ?: return false
        val accepted = try {
            injector.inject(target.displayId, Bundle().apply {
                putString("type", "tap")
                putFloat("x", x.toFloat())
                putFloat("y", y.toFloat())
            })
        } catch (_: Exception) { false }
        diagnostics("Recipe tap_point x=$x y=$y accepted=$accepted")
        return accepted
    }

    override suspend fun tapEditor(hintContains: String?): Boolean {
        val observation = observe() ?: return false
        val editor = observation.editor(hintContains) ?: return false
        return tapNode(
            { node -> node.className == editor.className && node.text == editor.text && node.viewId == editor.viewId },
            "editor hint=${hintContains ?: "any"}",
        )
    }

    override suspend fun tapSend(): Boolean =
        tapNode(RecipeIdentity::isSend, "send")

    override suspend fun type(text: String): Boolean {
        val target = identity ?: return false
        if (!prepareForTyping()) return false
        return textEntry.type(target.displayId, text).succeeded
    }

    override suspend fun prepareForTyping(): Boolean = prepareMainIme()

    override suspend fun pressKey(key: String): Boolean {
        val keyCode = CtrlKeys.keyCode(key) ?: return false
        val target = identity ?: return false
        val accepted = try { injector.inject(target.displayId, Bundle().apply {
            putString("type", "key")
            putInt("keyCode", keyCode)
            putInt("metaState", CtrlKeys.metaState())
        }) } catch (_: Exception) { false }
        diagnostics("Recipe ctrl_key key=$key accepted=$accepted")
        return accepted
    }

    override suspend fun clipboardWrite(text: String): ClipboardWriteResult {
        val binder = PrivilegeHandoffState.helper.get()?.takeIf { it.isBinderAlive }
        val helperAccepted = binder?.let { runCatching { IPrivilegeHelper.Stub.asInterface(it).setClipboardText(text) }.getOrDefault(false) } == true
        if (helperAccepted) {
            diagnostics("Recipe clipboard_write route=helper result=set_readback_unavailable")
            return ClipboardWriteResult.SET_READBACK_UNAVAILABLE
        }
        val result = phoneLocal.clipboardWriteSensitive(text)
        diagnostics("Recipe clipboard_write route=phone_local result=${result.name.lowercase()}")
        return result
    }

    override suspend fun pasteFromClipboard(): Boolean = pressKey("ctrl_v")

    private fun doFinish(keepOpen: Set<String>): String? {
        val active = identity ?: return null
        val plan = FinishDisplayPolicy.sort(launchedPackages, keepOpen, context.packageName, phoneLocal.launcherPackage())
        val report = display.finish(plan)
        identity = null
        finished = true
        diagnostics("Recipe $report")
        return report
    }

    override suspend fun finishDisplay(keepOpenPackages: Set<String>): String? = doFinish(keepOpenPackages)

    override suspend fun key(key: RecipeKey): Boolean {
        val target = identity ?: return false
        val keyCode = when (key) {
            RecipeKey.BACK -> KeyEvent.KEYCODE_BACK
            RecipeKey.ENTER -> KeyEvent.KEYCODE_ENTER
            RecipeKey.SEARCH -> KeyEvent.KEYCODE_SEARCH
        }
        return injector.inject(target.displayId, Bundle().apply {
            putString("type", "key"); putInt("keyCode", keyCode); putInt("metaState", 0)
        })
    }

    override suspend fun dragElement(bounds: RecipeBounds, direction: String): Boolean {
        val target = identity ?: return false
        val (_, height, _) = screenSize()
        val plan = DragElement.plan(bounds, direction, height) ?: return false
        return try {
            injector.inject(target.displayId, Bundle().apply {
                putString("type", "drag")
                putInt("x", plan.start.x)
                putInt("y", plan.start.y)
                putInt("endX", plan.end.x)
                putInt("endY", plan.end.y)
                putLong("durationMs", 450)
            })
        } catch (_: Exception) { false }
    }

    private fun startOnOperatedDisplay(intent: Intent, label: String, packageName: String? = null): Boolean {
        val target = ensureDisplay(label) ?: return false
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(target.displayId)
            context.startActivity(intent, options.toBundle())
            if (packageName != null) launchedPackages += packageName
            true
        } catch (failure: Exception) {
            diagnostics("Recipe intent_failed displayId=${identity?.displayId ?: -1} label=$label error=${failure.message}")
            false
        }
    }

    override suspend fun intentView(packageName: String, uri: String): Boolean {
        if (!RecipeFences.validPackageName(packageName)) return false
        return startOnOperatedDisplay(
            Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(packageName), packageName, packageName)
    }

    override suspend fun sendIntent(action: String, data: String?, packageName: String?, extras: Map<String, String>, flags: Int): Boolean {
        if (action !in RecipeFences.INTENT_ACTIONS) return false
        if (packageName != null && !RecipeFences.validPackageName(packageName)) return false
        val intent = try { Intent(action).apply {
            if (!data.isNullOrBlank()) this.data = Uri.parse(data)
            if (packageName != null) setPackage(packageName)
            if (action == Intent.ACTION_SEND) type = extras["android.intent.extra.MIME_TYPE"] ?: "text/plain"
            extras.forEach { (key, encoded) ->
                if (action == Intent.ACTION_SEND && key == "android.intent.extra.MIME_TYPE") return@forEach
                val split = encoded.indexOf(':')
                val kind = if (encoded.startsWith("\u0001") && split > 0) encoded.substring(1, split) else "1"
                val value = if (kind != "1") encoded.substring(split + 1) else encoded
                when (kind) {
                    "2" -> putExtra(key, value.toBoolean())
                    "3" -> putExtra(key, value.toIntOrNull() ?: 0)
                    "4" -> putExtra(key, value.toLongOrNull() ?: 0L)
                    "5" -> putExtra(key, value.toFloatOrNull() ?: 0f)
                    "6" -> putExtra(key, value.toDoubleOrNull() ?: 0.0)
                    else -> putExtra(key, value)
                }
            }
            addFlags(flags)
        } } catch (_: Exception) { return false }
        val launchIntent = if (action == Intent.ACTION_SEND && packageName == null)
            Intent.createChooser(intent, null) else intent
        // Intents are delivered on the operated display when one can be created.
        return startOnOperatedDisplay(launchIntent, packageName ?: "Recipe intent", packageName)
    }

    // -- phone-local controls (shared with the main-screen device) -----------

    private val phoneLocal = PhoneLocalControls(context)

    override fun readWorkspaceFile(path: String): FileVerbResult = phoneLocal.readWorkspaceFile(path)
    override fun writeWorkspaceFile(path: String, text: String, append: Boolean): FileVerbResult = phoneLocal.writeWorkspaceFile(path, text, append)
    override fun searchWorkspaceFiles(query: String, subPath: String?): FileVerbResult = phoneLocal.searchWorkspaceFiles(query, subPath)
    override fun editProfile(field: String, value: String): FileVerbResult = phoneLocal.editProfile(field, value)
    override fun shareWorkspaceFile(path: String, packageName: String?): Boolean = phoneLocal.shareWorkspaceFile(path, packageName)
    override fun brightnessLevel(): Int? = phoneLocal.brightnessLevel()
    override fun setVolumeLevel(level: Int): Boolean = phoneLocal.setVolumeLevel(level)
    override suspend fun locationPing(): LocationPingResult = phoneLocal.locationPing()
    override fun torchState(): Boolean? = phoneLocal.torchState()
    override fun torch(state: String): TorchResult = phoneLocal.torch(state)
    override fun volumeLevel(): Int? = phoneLocal.volumeLevel()
    override fun volumeMax(): Int? = phoneLocal.volumeMax()
    override fun volumeStep(direction: String): Boolean = phoneLocal.volumeStep(direction)
    override fun setBrightness(levelPercent: Int): BrightnessResult = phoneLocal.setBrightness(levelPercent)
    override fun media(command: String): Boolean = phoneLocal.media(command)
    override fun goHome(): Boolean = phoneLocal.goHome()

    override fun mainForegroundPackage(): String? =
        OperatedTreeAccessibilityService.displayForegroundPackages()[0]

    override fun launcherPackage(): String? = phoneLocal.launcherPackage()

    override fun close() {
        stopAdSkipKeepAliveChecks()
        frameFeed?.stop()
        frameFeed = null
        feedScope.cancel()
        phoneLocal.close()
        if (identity != null) runCatching { doFinish(emptySet()) }
        runCatching { display.close() }
        identity = null
    }
}
