package com.battlesbudz.jarvis.v2.recipes

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.provider.MediaStore
import com.battlesbudz.jarvis.v2.privilege.IPrivilegeHelper
import com.battlesbudz.jarvis.v2.privilege.PrivilegeHandoffState
import com.battlesbudz.jarvis.v2.privilege.ShellCommandResult
import io.droidmcp.accessibility.AccessibilityServiceHolder
import io.droidmcp.accessibility.DroidMcpAccessibilityService
import io.droidmcp.accessibility.GlobalActionTool
import io.droidmcp.apps.LaunchAppTool
import io.droidmcp.intent.OpenDeepLinkTool
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.coroutines.resume

/**
 * Faraday's main-screen recipe accessibility service: the vendored
 * droid-mcp base class (Apache-2.0, vendor/droid-mcp/VENDOR.md), declared
 * in the manifest with the module's shipped config. Battles enables it in
 * Settings > Accessibility; until then main-screen recipes fail honestly
 * (observe returns null) instead of claiming success.
 */
class RecipeAccessibilityService : DroidMcpAccessibilityService()

/**
 * Main/forefront-screen [RecipeDevice] — the first executor target
 * (Battles 2026-12-17, superseding operated-display-first; the operated
 * session remains for the later target). Primitives are the vendored
 * droid-mcp SDK modules called in-process: launch_app, open_deep_link and
 * global_action tools, plus the accessibility service holder for exact
 * tree reads/taps. Generic droid-mcp tools are never exposed to Gemma or
 * the local door; only this adapter calls them, behind the registry
 * fences (valid package syntax, exact text, no password nodes).
 *
 * Exact-match discipline: droid-mcp's find_and_tap matches substrings,
 * which is too loose for recipe fences (click-text on a query matching
 * the search field is the proven failure), so node selection here is
 * exact text/contentDescription equality on the live tree, bounds-pinned
 * when the executor selected a specific row.
 */
class MainScreenRecipeDevice(
    private val context: Context,
    private val diagnostics: (String) -> Unit = {},
    private val subAgents: com.battlesbudz.jarvis.v2.agents.SubAgentRegistry? = null,
) : RecipeDevice, AutoCloseable {
    override fun isLocked(): Boolean? = try {
        context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked
    } catch (_: Throwable) { null }

    override suspend fun runShellCommand(command: String, timeoutMs: Int): ShellCommandResult {
        return try {
            val binder = PrivilegeHandoffState.helper.get() ?: return ShellCommandResult(-1, "", "helper unavailable")
            val raw = IPrivilegeHelper.Stub.asInterface(binder).runShellCommand(command, timeoutMs)
            val json = JSONObject(raw)
            ShellCommandResult(json.optInt("exitCode", -1), json.optString("stdout", ""),
                json.optString("stderr", "malformed helper response"), json.optBoolean("timedOut", false),
                json.optBoolean("truncated", false))
        } catch (t: Throwable) {
            ShellCommandResult(-1, "", t.message ?: "helper unavailable")
        }
    }
    private val phoneLocal = PhoneLocalControls(context)
    private val appUsersDelegate = lazy(LazyThreadSafetyMode.NONE) { AppUserControls(context, diagnostics) }
    private val appUsers by appUsersDelegate
    internal fun appUserControlsInitializedForTest(): Boolean = appUsersDelegate.isInitialized()
    private val launchApp = LaunchAppTool(context)
    private val openDeepLink = OpenDeepLinkTool(context)
    private val globalAction = GlobalActionTool(context)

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

    private fun service(): DroidMcpAccessibilityService? = AccessibilityServiceHolder.service

    override suspend fun launch(packageName: String): Boolean {
        if (!RecipeFences.validPackageName(packageName)) {
            diagnostics("Recipe main_launch_blocked package=$packageName reason=invalid_package_syntax")
            return false
        }
        if (observe()?.foregroundPackage == packageName) return true
        val result = launchApp.execute(mapOf("package_name" to packageName))
        diagnostics("Recipe main_launch package=$packageName ok=${result.isSuccess}")
        return result.isSuccess
    }

    override suspend fun listAppFunctions(packageName: String): String {
        val binder = PrivilegeHandoffState.helper.get()
            ?: return "{\"exitCode\":-1,\"stdout\":\"\",\"stderr\":\"helper unavailable\"}"
        return try {
            IPrivilegeHelper.Stub.asInterface(binder).runAppFunctionCommand("list", packageName, "", "")
        } catch (failure: Throwable) {
            org.json.JSONObject().put("exitCode", -1).put("stdout", "")
                .put("stderr", failure.message ?: failure.javaClass.simpleName).toString()
        }
    }
    override fun listUsers(): List<RecipeUserInfo> = appUsers.listUsers()
    override fun listPackages(userId: Int): List<String> = appUsers.listPackages(userId)

    override suspend fun launchInUser(packageName: String, userId: Int): Boolean {
        if (!RecipeFences.validPackageName(packageName)) {
            diagnostics("Recipe main_launch_blocked package=$packageName reason=invalid_package_syntax")
            return false
        }
        return appUsers.launchInUser(packageName, userId, null)
    }

    override suspend fun restartApp(packageName: String, userId: Int): Boolean {
        if (!appUsers.forceStop(packageName, userId)) return false
        return if (userId == 0) launch(packageName) else launchInUser(packageName, userId)
    }

    override suspend fun observe(): RecipeObservation? {
        val svc = service() ?: return null
        val windows = try {
            svc.windows.orEmpty().asSequence()
                .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.layer }
                .toList()
        } catch (_: RuntimeException) { emptyList() }
        if (windows.isEmpty()) return null
        val topLayer = windows.maxOf { it.layer }
        val rootLayer = windows.firstOrNull { it.layer == topLayer }?.layer
        val screen = RecipeBounds(0, 0, svc.resources.displayMetrics.widthPixels, svc.resources.displayMetrics.heightPixels)
        var root = try { windows.firstNotNullOfOrNull { runCatching { it.root }.getOrNull() } }
            catch (_: RuntimeException) { null } ?: return null
        val activePackage = root.packageName?.toString().orEmpty()
        if (isTransientWindowPackage(activePackage)) { root.recycle(); return null }
        return try {
            val foreground = root.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return null
            val nodes = mutableListOf<RecipeNode>()
            var visited = 0
            var previousNamed: String? = null
            fun walk(node: AccessibilityNodeInfo, depth: Int) {
                if (visited >= MAX_NODES || depth > MAX_DEPTH) return
                visited++
                val rawText = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val rawDescription = node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val descendantLabel = if (node.isClickable) descendantLabel(node) else null
                val nodeName = rawText ?: rawDescription ?: descendantLabel
                val flags = buildSet {
                    if (node.isClickable) add("clickable")
                    if (node.isEditable) add("editable")
                    if (node.isEnabled) add("enabled")
                    if (node.isFocusable) add("focusable")
                    if (node.isFocused) add("focused")
                    if (node.isCheckable) add("checkable")
                    if (node.isChecked) add("checked")
                    if (node.isSelected) add("selected")
                    if (node.isScrollable) add("scrollable")
                    if (node.isPassword) add("password")
                }
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                if (rawText != null || rawDescription != null || descendantLabel != null || node.viewIdResourceName != null || flags.isNotEmpty()) {
                    nodes += RecipeNode(
                        text = if ("password" in flags) null else rawText,
                        viewId = node.viewIdResourceName,
                        className = node.className?.toString().orEmpty(),
                        flags = flags,
                        bounds = if (bounds.width() > 0 && bounds.height() > 0)
                            RecipeBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
                        else null,
                        actions = node.actionList.mapNotNull { ACTION_NAMES[it.id] }.toSet(),
                        contentDescription = if ("password" in flags) null else rawDescription,
                        descendantLabel = if ("password" in flags) null else descendantLabel,
                        context = previousNamed,
                        inList = inList(node),
                        windowType = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
                        windowPackage = node.packageName?.toString(),
                        hintText = if ("password" in flags) null else node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                        visibleToUser = node.isVisibleToUser,
                        windowLayer = rootLayer)
                }
                if ("password" !in flags && !nodeName.isNullOrBlank()) previousNamed = nodeName
                for (index in 0 until node.childCount) {
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null }
                        ?: continue
                    try { walk(child, depth + 1) } finally { child.recycle() }
                }
            }
            walk(root, 0)
            val annotated = nodes.map { node ->
                val reason = RecipeIdentity.visibilityReason(node, topLayer, screen)
                node.copy(visibilityReason = reason)
            }
            val safeNodes = RecipeObservation(foreground, annotated, "", screen, topLayer).sanitized().nodes
            RecipeObservation(foreground, safeNodes, fingerprint(foreground, safeNodes), screen, topLayer)
        } finally {
            root.recycle()
        }
    }

    private fun isTransientWindowPackage(packageName: String): Boolean {
        val value=packageName.lowercase()
        return value=="android" || value=="com.android.systemui" || "inputmethod" in value || "keyboard" in value || "honeyboard" in value || "swiftkey" in value || value.endsWith(".ime")
    }

    private fun fingerprint(foreground: String, nodes: List<RecipeNode>): String {
        val material = buildString {
            append(foreground)
            nodes.forEach { node ->
                append('\n').append(node.className).append('|')
                    .append(node.viewId.orEmpty()).append('|')
                    .append(node.text.orEmpty()).append('|')
                    .append(node.flags.sorted().joinToString(","))
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** Live node matching [match], exact selection on the current tree. */
    private fun findLive(match: (RecipeNode) -> Boolean): AccessibilityNodeInfo? {
        val svc = service() ?: return null
        val roots = try {
            val appWindows = svc.windows.orEmpty().filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            val topLayer = appWindows.maxOfOrNull { it.layer }
            appWindows.filter { it.layer == topLayer }
                .mapNotNull { runCatching { it.root }.getOrNull() }
        } catch (_: RuntimeException) { emptyList() }
        if (roots.isEmpty()) return null
        val found = mutableListOf<AccessibilityNodeInfo>()
        var visited = 0
        var previousNamed: String? = null
        fun walk(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (visited >= MAX_NODES || depth > MAX_DEPTH) return false
            visited++
            val recipeNode = node.toRecipeNode().copy(context = previousNamed, inList = inList(node))
            val bounds = recipeNode.bounds
            val screen = svc.resources.displayMetrics
            val onScreen = bounds != null && bounds.right > 0 && bounds.bottom > 0 &&
                bounds.left < screen.widthPixels && bounds.top < screen.heightPixels
            if (node.isVisibleToUser && onScreen && "password" !in recipeNode.flags && match(recipeNode))
                found += AccessibilityNodeInfo.obtain(node)
            RecipeIdentity.name(recipeNode)?.let { previousNamed = it }
            for (index in 0 until node.childCount) {
                val child = try { node.getChild(index) } catch (_: RuntimeException) { null }
                    ?: continue
                val hit = try { walk(child, depth + 1) } finally { child.recycle() }
            }
            return false
        }
        roots.forEach { root -> try { walk(root, 0) } finally { root.recycle() } }
        if (found.size != 1) {
            found.forEach { it.recycle() }
            return null
        }
        return found.single()
    }

    private fun AccessibilityNodeInfo.toRecipeNode(): RecipeNode {
        val rawText = text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val rawDescription = contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val flags = buildSet {
            if (isClickable) add("clickable")
            if (isEditable) add("editable")
            if (isEnabled) add("enabled")
            if (isFocusable) add("focusable")
            if (isFocused) add("focused")
            if (isPassword) add("password")
        }
        val bounds = Rect().also { getBoundsInScreen(it) }
        return RecipeNode(
            text = if ("password" in flags) null else rawText,
            viewId = viewIdResourceName,
            className = className?.toString().orEmpty(),
            flags = flags,
            bounds = if (bounds.width() > 0 && bounds.height() > 0)
                RecipeBounds(bounds.left, bounds.top, bounds.right, bounds.bottom) else null,
            actions = actionList.mapNotNull { ACTION_NAMES[it.id] }.toSet(),
            contentDescription = if ("password" in flags) null else rawDescription,
            descendantLabel = if ("password" in flags && isPassword) null else descendantLabel(this),
            windowType = android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
            windowPackage = packageName?.toString(),
            hintText = if ("password" in flags) null else hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() })
    }

    private fun descendantLabel(node: AccessibilityNodeInfo): String? {
        var visited = 0
        fun find(current: AccessibilityNodeInfo, depth: Int): String? {
            if (visited++ >= 80 || depth > 5) return null
            for (index in 0 until current.childCount) {
                val child = try { current.getChild(index) } catch (_: RuntimeException) { null } ?: continue
                try {
                    if (child.isPassword) continue
                    val label = child.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                        ?: child.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    if (label != null) return label
                    find(child, depth + 1)?.let { return it }
                } finally { child.recycle() }
            }
            return null
        }
        return find(node, 0)
    }

    private fun inList(node: AccessibilityNodeInfo): Boolean {
        var parent = try { node.parent } catch (_: RuntimeException) { null }
        var depth = 0
        while (parent != null && depth++ < 6) {
            val isList = parent.className?.toString().orEmpty().let { it.contains("Recycler", true) || it.contains("ListView", true) }
            val next = try { parent.parent } catch (_: RuntimeException) { null }
            parent.recycle()
            if (isList) { next?.recycle(); return true }
            parent = next
        }
        parent?.recycle()
        return false
    }

    override suspend fun nodeAction(identityNode: RecipeNode, action:String,args:Map<String,String>):Boolean {
        val node=findLive { RecipeIdentity.same(identityNode, it) } ?: return false
        return try {
            if ((action in setOf("scroll_up","scroll_down","scroll_left","scroll_right","show_on_screen","context_click") && Build.VERSION.SDK_INT < 23) ||
                (action == "set_progress" && Build.VERSION.SDK_INT < 24) ||
                (action == "move_window" && Build.VERSION.SDK_INT < 26) ||
                (action in setOf("page_up","page_down","page_left","page_right") && Build.VERSION.SDK_INT < 29) ||
                (action == "press_and_hold" && Build.VERSION.SDK_INT < 30)) return false
            val id=ACTION_IDS[action] ?: return false
            val b=Bundle()
            when(action){"set_text"->b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,args["text_value"]);"set_selection"->{b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT,args["selection_start"]!!.toInt());b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,args["selection_end"]!!.toInt())};"set_progress"->b.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,args["progress_value"]!!.toFloat());"move_window"->{b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVE_WINDOW_X,args["x"]!!.toInt());b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVE_WINDOW_Y,args["y"]!!.toInt())};"next_at_movement_granularity","previous_at_movement_granularity"->b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT,AccessibilityNodeInfo.MOVEMENT_GRANULARITY_CHARACTER)}
            node.performAction(id,b)
        } finally { node.recycle() }
    }

    override suspend fun setWheel(identityNode: RecipeNode, value: Int): FileVerbResult {
        val initial = findLive { SetWheelVerb.isWheelClass(it.className) && RecipeIdentity.same(identityNode, it) }
            ?: return FileVerbResult(false, "Picker wheel target was not found on the live screen.")
        val initialRecipe = try { initial.toRecipeNode() } catch (_: RuntimeException) {
            initial.recycle()
            return FileVerbResult(false, "Picker wheel target could not be read on the live screen.")
        }
        if (!SetWheelVerb.isWheelClass(initialRecipe.className)) {
            initial.recycle()
            return FileVerbResult(false, "Target node class '${initialRecipe.className}' is not a NumberPicker wheel.")
        }
        val identityClass = initialRecipe.className
        val identityBounds = initialRecipe.bounds
        val identityViewId = initialRecipe.viewId
        if (identityViewId.isNullOrBlank() && identityBounds == null) {
            initial.recycle()
            return FileVerbResult(false, "Picker wheel has no stable view ID or bounds for safe step-by-step tracking.")
        }
        val initialRange = if (Build.VERSION.SDK_INT >= 19) initial.rangeInfo else null
        if (initialRange == null) {
            initial.recycle()
            return FileVerbResult(false, "NumberPicker wheel exposes no range info; it cannot be set deterministically.")
        }
        val plan = SetWheelVerb.plan(initialRange.current.toInt(), initialRange.min.toInt(), initialRange.max.toInt(), value)
        initial.recycle()
        if (plan is SetWheelVerb.Plan.Refused) return FileVerbResult(false, plan.reason)
        plan as SetWheelVerb.Plan.Steps
        val action = if (plan.direction == "scroll_forward") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        var moved = 0
        repeat(plan.count) {
            val live = findLive { candidate ->
                if (!SetWheelVerb.isWheelClass(candidate.className)) false
                else if (!identityViewId.isNullOrBlank()) candidate.viewId == identityViewId
                else candidate.className == identityClass && candidate.bounds == identityBounds
            } ?: return FileVerbResult(false, "Picker wheel disappeared after $moved of ${plan.count} steps; the value may be part-way.")
            val accepted = try { live.performAction(action) } catch (_: RuntimeException) { false } finally { live.recycle() }
            if (!accepted)
                return FileVerbResult(false, "Picker wheel stopped after $moved of ${plan.count} steps; the value may be part-way.")
            moved++
        }
        val finalNode = findLive { candidate ->
            if (!SetWheelVerb.isWheelClass(candidate.className)) false
            else if (!identityViewId.isNullOrBlank()) candidate.viewId == identityViewId
            else candidate.className == identityClass && candidate.bounds == identityBounds
        } ?: return FileVerbResult(false, "Picker wheel disappeared before readback after $moved steps; the value may be part-way.")
        val actual = try {
            if (Build.VERSION.SDK_INT >= 19) finalNode.rangeInfo?.current?.toInt() else null
        } finally { finalNode.recycle() }
        if (actual == null) return FileVerbResult(false, "Picker wheel range info was unavailable for readback after $moved steps.")
        if (actual != value) return FileVerbResult(false, "Picker wheel read back $actual after setting target $value.")
        return FileVerbResult(true, if (plan.count == 0) "Wheel was already set to $value and read back." else "Wheel set to $value and read back.")
    }

    override suspend fun globalAction(action:String):Boolean {
        val svc=service()?:return false
        val id=when(action){"back"->1;"home"->2;"recents"->3;"notifications"->4;"quick_settings"->5;"power_dialog"->6;"toggle_split_screen"->if(Build.VERSION.SDK_INT>=24)7 else return false;"lock_screen"->if(Build.VERSION.SDK_INT>=28)8 else return false;"take_screenshot"->if(Build.VERSION.SDK_INT>=28)9 else return false;"keycode_headset_hook"->10;"accessibility_button"->if(Build.VERSION.SDK_INT>=30)11 else return false;"accessibility_button_chooser"->if(Build.VERSION.SDK_INT>=30)12 else return false;"accessibility_shortcut"->if(Build.VERSION.SDK_INT>=30)13 else return false;"dismiss_notification_shade"->if(Build.VERSION.SDK_INT>=31)14 else return false;"dpad_up"->if(Build.VERSION.SDK_INT>=33)15 else return false;"dpad_down"->if(Build.VERSION.SDK_INT>=33)16 else return false;"dpad_left"->if(Build.VERSION.SDK_INT>=33)17 else return false;"dpad_right"->if(Build.VERSION.SDK_INT>=33)18 else return false;"dpad_center"->if(Build.VERSION.SDK_INT>=33)19 else return false;else->return false}
        return svc.performGlobalAction(id)
    }

    override suspend fun gesturePercent(paths:String,durationMs:Long):Boolean {
        val svc=service()?:return false;val m=context.resources.displayMetrics;val builder=GestureDescription.Builder()
        paths.split(';').forEach { s->val ps=s.split('>').map{it.split(',').map(String::toDouble)};val p=Path().apply{moveTo((m.widthPixels*ps[0][0]/100).toFloat(),(m.heightPixels*ps[0][1]/100).toFloat());ps.drop(1).forEach{lineTo((m.widthPixels*it[0]/100).toFloat(),(m.heightPixels*it[1]/100).toFloat())}};builder.addStroke(GestureDescription.StrokeDescription(p,0,durationMs)) }
        return suspendCancellableCoroutine{c->val sent=svc.dispatchGesture(builder.build(),object:AccessibilityService.GestureResultCallback(){override fun onCompleted(gestureDescription:GestureDescription?){if(c.isActive)c.resume(true)};override fun onCancelled(gestureDescription:GestureDescription?){if(c.isActive)c.resume(false)}},null);if(!sent&&c.isActive)c.resume(false)}
    }
    override suspend fun clearFocusedText():Boolean {val n=findLive{"editable" in it.flags && "focused" in it.flags && "password" !in it.flags}?:return false;return try{n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply{putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,"")})}finally{n.recycle()}}
    override suspend fun pressKey(key:String):Boolean { if(key!="enter")return false;val n=findLive{"editable" in it.flags && "focused" in it.flags}?:return false;return try{n.performAction(16908372)}finally{n.recycle()} }
    override fun listApps(): List<Pair<String, String>> = try {
        context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            .mapNotNull { app ->
                if (context.packageManager.getLaunchIntentForPackage(app.packageName) == null) null
                else context.packageManager.getApplicationLabel(app).toString() to app.packageName
            }
            .sortedBy { it.first.lowercase() }
            .take(200)
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun tapNode(match: (RecipeNode) -> Boolean, description: String): Boolean {
        val node = findLive(match) ?: run {
            diagnostics("Recipe main_tap_target_missing $description")
            return false
        }
        try {
            val identity = node.toRecipeNode()
            diagnostics("Recipe main_selector label_len=${RecipeIdentity.name(identity)?.length ?: 0} resource_id=${identity.viewId} role=${identity.className} bounds=${identity.bounds} route=identity")
            // Prefer the node's own click action (identity, not coordinates);
            // walk to a clickable ancestor when the label node is not clickable.
            var current: AccessibilityNodeInfo? = node
            var hops = 0
            while (current != null && hops < 6) {
                if (current.isClickable && current.isEnabled &&
                    current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    diagnostics("Recipe main_tap $description via=action")
                    return true
                }
                val parent = try { current.parent } catch (_: RuntimeException) { null }
                if (current !== node) current.recycle()
                current = parent
                hops++
            }
            current?.let { if (it !== node) it.recycle() }
            // Gesture fallback at the selected node's live center.
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (bounds.width() <= 0 || bounds.height() <= 0) return false
            val tapped = dispatchTap(bounds.centerX().toFloat(), bounds.centerY().toFloat())
            diagnostics("Recipe main_tap $description via=gesture ok=$tapped")
            return tapped
        } finally {
            node.recycle()
        }
    }

    private suspend fun dispatchTap(x: Float, y: Float): Boolean {
        val svc = service() ?: return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return suspendCancellableCoroutine { continuation ->
            val dispatched = svc.dispatchGesture(gesture, object :
                AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(false)
                }
            }, null)
            if (!dispatched && continuation.isActive) continuation.resume(false)
        }
    }

    override suspend fun tapText(text: String): Boolean =
        tapNode({ it.text.equals(text, true) }, "text_len=${text.length}")

    override suspend fun tapNodeIdentity(node: RecipeNode): Boolean =
        tapNode({ RecipeIdentity.same(it, node) }, "identity=${RecipeIdentity.name(node)?.take(64) ?: "blank"}")

    override suspend fun tapTextAt(text: String, top: Int): Boolean =
        tapNode({ it.text.equals(text, true) && it.bounds != null &&
            kotlin.math.abs(it.bounds.top - top) <= 4 }, "text_len=${text.length} top=$top")

    override suspend fun tapPoint(x: Int, y: Int): Boolean {
        diagnostics("Recipe main_tap_point x=$x y=$y")
        return dispatchTap(x.toFloat(), y.toFloat())
    }

    override suspend fun tapEditor(hintContains: String?): Boolean {
        val observation = observe() ?: return false
        val editor = observation.editor(hintContains) ?: return false
        return tapNode(
            { node -> node.className == editor.className && node.text == editor.text &&
                node.viewId == editor.viewId &&
                (editor.bounds == null || node.bounds?.top == editor.bounds.top) },
            "editor hint=${hintContains ?: "any"}")
    }

    override suspend fun tapSend(): Boolean =
        tapNode(RecipeIdentity::isSend, "send")

    override suspend fun type(text: String): Boolean {
        // Set-text on the focused editor first (exact, no keyboard race);
        // the executor readback-verifies the field afterwards either way.
        val node = findLive { "editable" in it.flags && "focused" in it.flags }
            ?: findLive { "editable" in it.flags }
            ?: return false
        try {
            val arguments = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments))
                return true
            // Paste fallback through the clipboard primitive path.
            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                ?: return false
            clipboard.setPrimaryClip(
                SensitiveClipboard.clip(text))
            return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } finally {
            node.recycle()
        }
    }

    override suspend fun toast(message: String): Boolean {
        Handler(Looper.getMainLooper()).post { android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show() }
        return true
    }
    override suspend fun notification(title: String, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            diagnostics("Recipe notification_failed reason=POST_NOTIFICATIONS_not_granted")
            return false
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channelId = "faraday_recipe"
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(channelId) == null)
            manager.createNotificationChannel(NotificationChannel(channelId, "Faraday", NotificationManager.IMPORTANCE_DEFAULT))
        return try {
            val builder = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(context, channelId) else android.app.Notification.Builder(context)
            val icon = context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
            manager.notify((System.currentTimeMillis() and 0x7fffffff).toInt(), builder.setSmallIcon(icon)
                .setContentTitle(title).setContentText(text).setStyle(android.app.Notification.BigTextStyle().bigText(text)).build())
            true
        } catch (failure: Exception) { diagnostics("Recipe notification_failed error=${failure.javaClass.simpleName}"); false }
    }
    override suspend fun screenshot(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val svc = service() ?: return false
        return suspendCancellableCoroutine { continuation ->
            try {
                svc.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, context.mainExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                            val bitmap = try { Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace) } catch (_: Exception) { null }
                            result.hardwareBuffer.close()
                            val saved = bitmap?.let { image ->
                                try {
                                    val values = android.content.ContentValues().apply {
                                        put(MediaStore.Images.Media.DISPLAY_NAME, "faraday-${System.currentTimeMillis()}.png")
                                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                                        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Faraday")
                                    }
                                    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@let false
                                    context.contentResolver.openOutputStream(uri)?.use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: false
                                } catch (_: Exception) { false } finally { image.recycle() }
                            } ?: false
                            diagnostics("Recipe screenshot saved=$saved")
                            if (continuation.isActive) continuation.resume(saved)
                        }
                        override fun onFailure(errorCode: Int) {
                            diagnostics("Recipe screenshot_failed code=$errorCode")
                            if (continuation.isActive) continuation.resume(false)
                        }
                    })
            } catch (_: Exception) { if (continuation.isActive) continuation.resume(false) }
        }
    }
    override suspend fun clipboardWrite(text: String): ClipboardWriteResult {
        return phoneLocal.clipboardWriteSensitive(text)
    }
    override suspend fun pasteFromClipboard(): Boolean {
        val node=findLive { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags } ?: return false
        return try { node.performAction(AccessibilityNodeInfo.ACTION_PASTE) } finally { node.recycle() }
    }
    override suspend fun longPressText(text: String): Boolean = longPressNode({it.text.equals(text,true)}, "text_len=${text.length}")
    private suspend fun longPressNode(match:(RecipeNode)->Boolean, description:String):Boolean {
        val node=findLive(match)?:return false
        try {
            var current:AccessibilityNodeInfo?=node;var hops=0
            while(current!=null&&hops<6){if(current.isClickable&&current.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)){diagnostics("Recipe main_long_press $description via=action");return true};val parent=try{current.parent}catch(_:RuntimeException){null};if(current!==node)current.recycle();current=parent;hops++}
            current?.let{if(it!==node)it.recycle()};val b=Rect().also{node.getBoundsInScreen(it)};if(b.width()<=0||b.height()<=0)return false
            return dispatchLongPress(b.centerX().toFloat(),b.centerY().toFloat())
        } finally { node.recycle() }
    }
    private suspend fun dispatchLongPress(x:Float,y:Float):Boolean {
        val svc=service()?:return false;val path=Path().apply{moveTo(x,y)};val g=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,600)).build()
        return suspendCancellableCoroutine{c->val sent=svc.dispatchGesture(g,object:AccessibilityService.GestureResultCallback(){override fun onCompleted(gestureDescription:GestureDescription?){if(c.isActive)c.resume(true)};override fun onCancelled(gestureDescription:GestureDescription?){if(c.isActive)c.resume(false)}},null);if(!sent&&c.isActive)c.resume(false)}
    }
    override suspend fun tapPercent(xPercent:Double,yPercent:Double):Boolean { val m=context.resources.displayMetrics;diagnostics("Recipe main_tap_percent x=$xPercent y=$yPercent");return dispatchTap((m.widthPixels*xPercent/100).toFloat(),(m.heightPixels*yPercent/100).toFloat()) }
    override suspend fun swipePercent(startX:Double,startY:Double,endX:Double,endY:Double,durationMs:Long):Boolean {
        val svc=service()?:return false;val m=context.resources.displayMetrics;val p=Path().apply{moveTo((m.widthPixels*startX/100).toFloat(),(m.heightPixels*startY/100).toFloat());lineTo((m.widthPixels*endX/100).toFloat(),(m.heightPixels*endY/100).toFloat())};val g=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p,0,durationMs.coerceIn(50,2000))).build()
        return suspendCancellableCoroutine{c->val sent=svc.dispatchGesture(g,object:AccessibilityService.GestureResultCallback(){override fun onCompleted(gestureDescription:GestureDescription?){if(c.isActive)c.resume(true)};override fun onCancelled(gestureDescription:GestureDescription?){if(c.isActive)c.resume(false)}},null);if(!sent&&c.isActive)c.resume(false)}
    }
    override suspend fun dragElement(bounds: RecipeBounds, direction: String): Boolean {
        val metrics = context.resources.displayMetrics
        val plan = DragElement.plan(bounds, direction, metrics.heightPixels) ?: return false
        val svc = service() ?: return false
        val path = Path().apply {
            moveTo(plan.start.x.toFloat(), plan.start.y.toFloat())
            lineTo(plan.end.x.toFloat(), plan.end.y.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 450))
            .build()
        return suspendCancellableCoroutine { continuation ->
            val sent = svc.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) continuation.resume(false)
                }
            }, null)
            if (!sent && continuation.isActive) continuation.resume(false)
        }
    }
    override suspend fun sendIntent(action:String,data:String?,packageName:String?,extras:Map<String,String>,flags:Int):Boolean {
        if(action !in RecipeFences.INTENT_ACTIONS)return false
        return try { val intent=Intent(action);if(!data.isNullOrBlank())intent.data=Uri.parse(data);if(!packageName.isNullOrBlank())intent.setPackage(packageName);if(action==Intent.ACTION_SEND)intent.type=extras["android.intent.extra.MIME_TYPE"] ?: "text/plain";intent.addFlags(flags or Intent.FLAG_ACTIVITY_NEW_TASK)
            extras.forEach{(name,encoded)->if(name!="android.intent.extra.MIME_TYPE"){val split=encoded.indexOf(':');val kind=if(encoded.startsWith("\u0001")&&split>0)encoded.substring(1,split) else "1";val value=if(kind!="1")encoded.substring(split+1) else encoded;when(kind){"2"->intent.putExtra(name,value.toBoolean());"3"->intent.putExtra(name,value.toIntOrNull()?:0);"4"->intent.putExtra(name,value.toLongOrNull()?:0L);"5"->intent.putExtra(name,value.toFloatOrNull()?:0f);"6"->intent.putExtra(name,value.toDoubleOrNull()?:0.0);else->intent.putExtra(name,value)}}};val launch=if(action==Intent.ACTION_SEND && packageName.isNullOrBlank())Intent.createChooser(intent,null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else intent;context.startActivity(launch);true
        }catch(e:Exception){diagnostics("Recipe main_intent_failed action=$action error=${e.javaClass.simpleName}");false}
    }

    override suspend fun key(key: RecipeKey): Boolean = when (key) {
        RecipeKey.BACK -> globalAction.execute(mapOf("action" to "back")).isSuccess
        RecipeKey.ENTER, RecipeKey.SEARCH -> {
            // No global action for enter/search; dispatch the key to the
            // focused editor's IME action when available.
            val node = findLive { "editable" in it.flags && "focused" in it.flags }
            if (node == null) false else try {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } finally { node.recycle() }
        }
    }

    override suspend fun intentView(packageName: String, uri: String): Boolean {
        if (!RecipeFences.validPackageName(packageName)) return false
        val result = openDeepLink.execute(
            mapOf("uri" to uri, "package_name" to packageName))
        diagnostics("Recipe main_deep_link package=$packageName ok=${result.isSuccess}")
        return result.isSuccess
    }

    // -- phone-local controls (shared readback implementation) ---------------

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
    override fun setBrightness(levelPercent: Int): BrightnessResult =
        phoneLocal.setBrightness(levelPercent)
    override fun media(command: String): Boolean = phoneLocal.media(command)
    override fun goHome(): Boolean = phoneLocal.goHome()
    override fun mainForegroundPackage(): String? = observeForeground()
    override fun launcherPackage(): String? = phoneLocal.launcherPackage()

    private fun observeForeground(): String? {
        val root = service()?.rootInActiveWindow ?: return null
        return try { root.packageName?.toString() } finally { root.recycle() }
    }

    override fun close() = phoneLocal.close()

    private companion object {
        const val MAX_NODES = 300
        const val MAX_DEPTH = 32
        // Raw public AccessibilityAction IDs keep this route buildable against older compile SDKs; runtime API guards are in nodeAction.
        val ACTION_IDS=mapOf("click" to 16,"long_click" to 32,"focus" to 1,"clear_focus" to 2,"accessibility_focus" to 64,"clear_accessibility_focus" to 128,"select" to 4,"clear_selection" to 8,"copy" to 16384,"paste" to 32768,"cut" to 65536,"set_text" to 2097152,"scroll_forward" to 4096,"scroll_backward" to 8192,"scroll_up" to 16908344,"scroll_left" to 16908345,"scroll_down" to 16908346,"scroll_right" to 16908347,"expand" to 262144,"collapse" to 524288,"dismiss" to 1048576,"next_at_movement_granularity" to 256,"previous_at_movement_granularity" to 512,"next_html_element" to 1024,"previous_html_element" to 2048,"show_on_screen" to 16908342,"ime_enter" to 16908372,"set_selection" to 131072,"set_progress" to 16908349,"move_window" to 16908354,"page_up" to 16908358,"page_down" to 16908359,"page_left" to 16908360,"page_right" to 16908361,"context_click" to 16908348,"press_and_hold" to 16908362)
        val ACTION_NAMES=ACTION_IDS.entries.associate{it.value to it.key}
    }
}
