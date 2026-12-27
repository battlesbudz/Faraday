package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.runBlocking
import com.battlesbudz.jarvis.v2.agents.SubAgentRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scriptable fake device: UI-tree observations plus phone-local readbacks. */
internal class FakeDevice : RecipeDevice {
    val subAgentRegistry = SubAgentRegistry(newId = { "agent-1" })
    var foreground: String = ""
    var nodes: List<RecipeNode> = emptyList()
    var fingerprint: String = "fp1"
    val launched = mutableListOf<String>()
    var users: List<RecipeUserInfo> = listOf(RecipeUserInfo(0, "Owner", true), RecipeUserInfo(10, "Secure Folder", false))
    var packages: List<String> = listOf("com.example.app", "com.example.two")
    val restarted = mutableListOf<Pair<String, Int>>()
    val launchedInUser = mutableListOf<Pair<String, Int>>()
    val tappedTexts = mutableListOf<String>()
    val identityTaps = mutableListOf<RecipeNode>()
    var typedText: String? = null
    var editorText: String = ""
    var sendTaps = 0
    var mediaCommands = mutableListOf<String>()
    var keys = mutableListOf<RecipeKey>()
    var intentViewResult = true
    val intentUris = mutableListOf<String>()
    val intents = mutableListOf<Triple<String,String?,String?>>()
    val intentExtras = mutableListOf<Map<String, String>>()
    val percentTaps = mutableListOf<Pair<Double,Double>>()
    val pointTaps = mutableListOf<Pair<Int,Int>>()
    val longPressed = mutableListOf<String>()
    val toasts = mutableListOf<String>()
    val notifications = mutableListOf<Pair<String,String>>()
    val clipboard = mutableListOf<String>()
    val swipes = mutableListOf<List<Any>>()
    val elementDrags = mutableListOf<Pair<RecipeBounds, String>>()
    var elementDragSucceeds = true
    val nodeActions = mutableListOf<Triple<String,String?,String?>>()
    val wheelCalls = mutableListOf<Triple<String?, String?, Int>>()
    var wheelResult = FileVerbResult(true, "Wheel set and read back.")
    val globalActions = mutableListOf<String>()
    val gestures = mutableListOf<Pair<String,Long>>()
    val pressedKeys = mutableListOf<String>()
    var apps: List<Pair<String,String>> = listOf("Demo" to "demo.app")
    var screenshots = 0
    var pasteClipboard = 0
    val finishCalls = mutableListOf<Set<String>>()
    var finishReport: String? = null
    var onIntentView: ((String, String) -> Unit)? = null
    var tapTextResult = true
    var torch = false
    var torchReadback = true
    var volume = 5
    var volumeCap = 15
    var volumeStepMoves = true
    var scriptedVolumeLevels: MutableList<Int> = mutableListOf()
    var brightnessPercent: Int? = 50
    var writeSettings = true
    var homeForeground: String? = "com.sec.android.app.launcher"
    var onTapText: ((String) -> Unit)? = null
    var onTapIdentity: ((RecipeNode) -> Unit)? = null
    var onSend: (() -> Unit)? = null
    var onType: (() -> Unit)? = null
    var onKey: ((RecipeKey) -> Unit)? = null
    var prepareTyping = true
    var prepareTypingCount = 0
    var observeCount = 0
    var onObserve: (() -> Unit)? = null
    var toastFailure: Throwable? = null
    var observationForegrounds: List<String> = emptyList()
    var scriptedObservations: MutableList<RecipeObservation?> = mutableListOf()
    var observationOverrides: Map<Int, RecipeObservation?> = emptyMap()
    val workspaceFiles = mutableMapOf<String, String>("doc.txt" to "readable content")
    val profile = mutableMapOf<String, String>()
    val workspaceWrites = mutableListOf<Triple<String, String, Boolean>>()
    val workspaceShares = mutableListOf<Pair<String, String?>>()
    val webCaptureCalls = mutableListOf<String>()
    val webEvaluateCalls = mutableListOf<Pair<String, String>>()
    val webSiteModeCalls = mutableListOf<Map<String, String>>()
    val webModes = mutableMapOf<String, String>()
    val webRoot = java.nio.file.Files.createTempDirectory("recipe-web-").toFile()
    val webScriptCalls = mutableListOf<Map<String, String>>()
    val webSiteCommandCalls = mutableListOf<Map<String, String>>()
    val webModeRefusals = mutableMapOf<String, String>()
    override fun webScript(fields: Map<String, String>): FileVerbResult {
        webScriptCalls += fields
        return when (fields["action"]) {
            "save" -> WebScripts.saveScript(webRoot, fields["name"].orEmpty(), fields["script"].orEmpty())
            "list" -> WebScripts.listScripts(webRoot)
            "delete" -> WebScripts.deleteScript(webRoot, fields["name"].orEmpty())
            else -> FileVerbResult(false, "Unsupported web_script device action.")
        }
    }
    override fun webScriptLoad(name: String): String? = WebScripts.loadScript(webRoot, name)
    override fun webSiteCommand(fields: Map<String, String>): FileVerbResult {
        webSiteCommandCalls += fields
        return when (fields["action"]) {
            "list" -> WebScripts.listSiteCommands(webRoot, fields["host"])
            "add" -> WebScripts.addSiteCommand(webRoot, fields["host"].orEmpty(), fields["name"].orEmpty(), fields["kind"].orEmpty(), fields["target"].orEmpty())
            "remove" -> WebScripts.removeSiteCommand(webRoot, fields["host"].orEmpty(), fields["name"].orEmpty())
            else -> FileVerbResult(false, "Unsupported web_site_command device action.")
        }
    }
    override fun webSiteCommandLookup(host: String, name: String): WebScripts.SiteCommand? = WebScripts.lookupSiteCommand(webRoot, host, name)
    override fun webModeRefusal(url: String): String? = webModeRefusals[url]
    override suspend fun webCapture(url: String): FileVerbResult {
        webCaptureCalls += url
        return WebVerbs.captureMessage(WebVerbs.PageResult(true, "Private page title", "Private page text", url))
    }
    override suspend fun webEvaluateJs(url: String, script: String): FileVerbResult {
        webEvaluateCalls += url to script
        return WebVerbs.evaluateMessage(WebVerbs.PageResult(true, text = "Private JS result", finalUrl = url))
    }
    override fun webSiteMode(fields: Map<String, String>): FileVerbResult {
        webSiteModeCalls += fields
        val host = fields["host"].orEmpty().lowercase()
        return if (fields["action"] == "get") FileVerbResult(true, "Site mode for $host: ${webModes[host] ?: "hidden"}.${if (host in webModes) "" else " (default)"}")
        else {
            webModes[host] = fields["mode"].orEmpty()
            FileVerbResult(true, "Site mode for $host set to ${webModes[host]} (read back).")
        }
    }
    var locationPingResult: LocationPingResult? = LocationPingResult(
        37.4219999, -122.0840575, 4.2f, "gps", 123456789L, 87, true, true, false, true,
    )
    var launchForegrounds: MutableList<String> = mutableListOf()
    var launchNeverLands = false
    var clipboardResult: ClipboardWriteResult = ClipboardWriteResult.VERIFIED
    var pasteChangesText = true
    var ctrlEffects: MutableMap<String, Boolean> = mutableMapOf()
    var accessibilityActionsWork = true
    private var lastCutText: String? = null

    var locked: Boolean? = null
    var shellResult = com.battlesbudz.jarvis.v2.privilege.ShellCommandResult(0, "", "")
    var shellCommand: Pair<String, Int>? = null

    override fun isLocked(): Boolean? = locked
    override suspend fun runShellCommand(command: String, timeoutMs: Int): com.battlesbudz.jarvis.v2.privilege.ShellCommandResult {
        shellCommand = command to timeoutMs
        return shellResult
    }
    override suspend fun launch(packageName: String): Boolean {
        launched += packageName
        foreground = if (launchNeverLands) "com.android.launcher" else if (launchForegrounds.isNotEmpty()) launchForegrounds.removeAt(0) else packageName
        return true
    }
    override fun listUsers(): List<RecipeUserInfo> = users
    override fun listPackages(userId: Int): List<String> = packages
    override suspend fun restartApp(packageName: String, userId: Int): Boolean { restarted += packageName to userId; foreground = packageName; return true }
    override suspend fun launchInUser(packageName: String, userId: Int): Boolean { launchedInUser += packageName to userId; foreground = packageName; return true }
    override suspend fun observe(): RecipeObservation? {
        observeCount++
        onObserve?.invoke()
        if (observeCount in observationOverrides) return observationOverrides[observeCount]
        if (scriptedObservations.isNotEmpty()) return scriptedObservations.removeAt(0)
        val observed=observationForegrounds.getOrNull(observeCount-1) ?: foreground
        return if (observed.isBlank()) null else RecipeObservation(observed, nodes, fingerprint)
    }
    override suspend fun tapText(text: String): Boolean {
        tappedTexts += text; onTapText?.invoke(text); return tapTextResult
    }
    override suspend fun tapNodeIdentity(node: RecipeNode): Boolean {
        identityTaps += node
        onTapIdentity?.invoke(node)
        (node.text ?: node.contentDescription ?: node.descendantLabel ?: node.viewId)?.let { label ->
            tappedTexts += label
            onTapText?.invoke(label)
        }
        return tapTextResult
    }
    override suspend fun tapPercent(xPercent: Double, yPercent: Double): Boolean { percentTaps += xPercent to yPercent; return true }
    override suspend fun tapPoint(x: Int, y: Int): Boolean { pointTaps += x to y; return true }
    override suspend fun longPressText(text: String): Boolean { longPressed += text; return true }
    override suspend fun toast(message: String): Boolean { toastFailure?.let { throw it }; toasts += message; return true }
    override suspend fun notification(title: String, text: String): Boolean { notifications += title to text; return true }
    override suspend fun screenshot(): Boolean { screenshots++; return true }
    override suspend fun locationPing(): LocationPingResult? = locationPingResult
    override suspend fun clipboardWrite(text: String): ClipboardWriteResult {
        if (clipboardResult != ClipboardWriteResult.FAILED) clipboard += text
        return clipboardResult
    }
    override suspend fun pasteFromClipboard(): Boolean {
        pasteClipboard++
        if (pasteChangesText) editFocused { current -> current.copy(text=current.text.orEmpty() + (clipboard.lastOrNull() ?: "pasted")) }
        return true
    }
    override suspend fun finishDisplay(keepOpenPackages: Set<String>): String? {
        finishCalls += keepOpenPackages
        return finishReport ?: "finish_display keep_open=$keepOpenPackages moved_to_main=${keepOpenPackages.toList()} move_failed=[] close=[] ignored_keep_open=[]"
    }
    override suspend fun sendIntent(action: String, data: String?, packageName: String?, extras: Map<String,String>, flags: Int): Boolean { intents += Triple(action,data,packageName); intentExtras += extras; return true }
    override suspend fun swipePercent(startX: Double, startY: Double, endX: Double, endY: Double, durationMs: Long): Boolean { swipes += listOf(startX,startY,endX,endY,durationMs); return true }
    override suspend fun dragElement(bounds: RecipeBounds, direction: String): Boolean { elementDrags += bounds to direction; return elementDragSucceeds }
    override suspend fun nodeAction(node: RecipeNode, action:String,args:Map<String,String>):Boolean {
        nodeActions += Triple(action,node.text,node.viewId)
        if (!accessibilityActionsWork) return false
        when (action) {
            "cut" -> if (ctrlEffects["accessibility_cut"] != false) editFocused { current -> lastCutText = current.text.orEmpty(); clipboard += current.text.orEmpty(); current.copy(text="") }
            "copy" -> if (ctrlEffects["accessibility_copy"] != false) nodes.firstOrNull { "editable" in it.flags && "focused" in it.flags }?.text?.let { clipboard += it }
            "paste" -> if (ctrlEffects["accessibility_paste"] != false) editFocused { current -> current.copy(text=current.text.orEmpty() + (clipboard.lastOrNull() ?: "pasted")) }
            "select" -> if (ctrlEffects["accessibility_select"] != false) editFocused { current -> current.copy(flags=current.flags + "selected") }
        }
        return true
    }
    override suspend fun setWheel(node: RecipeNode, value: Int): FileVerbResult {
        wheelCalls += Triple(node.text, node.viewId, value)
        return wheelResult
    }
    override suspend fun globalAction(action:String):Boolean { globalActions += action; return true }
    override suspend fun gesturePercent(paths:String,durationMs:Long):Boolean { gestures += paths to durationMs; return true }
    override suspend fun clearFocusedText():Boolean = true
    override suspend fun pressKey(key:String):Boolean {
        pressedKeys += key
        if (key == "enter") return true
        if (!key.startsWith("ctrl_")) return false
        if (ctrlEffects[key] != false) when (key) {
            "ctrl_x" -> editFocused { current -> lastCutText = current.text.orEmpty(); clipboard += current.text.orEmpty(); current.copy(text="") }
            "ctrl_v" -> editFocused { current -> current.copy(text=current.text.orEmpty() + (clipboard.lastOrNull() ?: "pasted")) }
            "ctrl_z" -> if (lastCutText != null) editFocused { current -> current.copy(text=lastCutText) }
            "ctrl_a" -> editFocused { current -> current.copy(flags=current.flags + "selected") }
            "ctrl_c" -> nodes.firstOrNull { "editable" in it.flags && "focused" in it.flags }?.text?.let { clipboard += it }
        }
        return true
    }
    private fun editFocused(transform: (RecipeNode) -> RecipeNode) {
        nodes = nodes.map { current -> if ("editable" in current.flags && "focused" in current.flags) transform(current) else current }
    }
    override fun listApps():List<Pair<String,String>> = apps
    override suspend fun tapEditor(hintContains: String?): Boolean = true
    override suspend fun tapSend(): Boolean { sendTaps++; onSend?.invoke(); return true }
    override suspend fun type(text: String): Boolean {
        typedText = text; editorText = text; onType?.invoke(); return true
    }
    override suspend fun prepareForTyping(): Boolean { prepareTypingCount++; return prepareTyping }
    override suspend fun key(key: RecipeKey): Boolean { keys += key; onKey?.invoke(key); return true }
    override suspend fun intentView(packageName: String, uri: String): Boolean {
        intentUris += uri
        if (intentViewResult) { foreground = packageName; onIntentView?.invoke(packageName, uri) }
        return intentViewResult
    }
    override fun torchState(): Boolean? = if (torchReadback) torch else null
    override fun torch(state: String): TorchResult {
        torch = when (state) { "on" -> true; "off" -> false; else -> !torch }
        return TorchResult(true, if (torchReadback) torch else null)
    }
    override fun volumeLevel(): Int = if (scriptedVolumeLevels.isNotEmpty()) scriptedVolumeLevels.removeAt(0) else volume
    override fun volumeMax(): Int = volumeCap
    override fun volumeStep(direction: String): Boolean {
        if (volumeStepMoves) volume = if (direction == "up") minOf(volumeCap, volume + 1) else maxOf(0, volume - 1)
        return true
    }
    override fun setBrightness(levelPercent: Int): BrightnessResult {
        if (!writeSettings) return BrightnessResult(false, null, false)
        brightnessPercent = levelPercent
        return BrightnessResult(true, brightnessPercent, true)
    }
    override fun media(command: String): Boolean { mediaCommands += command; return true }
    override fun goHome(): Boolean = true
    override fun mainForegroundPackage(): String? = homeForeground
    override fun launcherPackage(): String? = "com.sec.android.app.launcher"
    override fun readWorkspaceFile(path: String): FileVerbResult = workspaceFiles[path]?.let { FileVerbResult(true, it) } ?: FileVerbResult(false, "File not found.")
    override fun writeWorkspaceFile(path: String, text: String, append: Boolean): FileVerbResult {
        workspaceWrites += Triple(path, text, append)
        workspaceFiles[path] = (if (append) workspaceFiles[path].orEmpty() else "") + text
        return FileVerbResult(true, "Wrote ${workspaceFiles[path]!!.length} characters to $path.")
    }
    override fun searchWorkspaceFiles(query: String, subPath: String?): FileVerbResult = FileVerbResult(true, "notes.txt:1: $query found")
    override fun editProfile(field: String, value: String): FileVerbResult {
        if (ProfileStore.validate(field, value).isNotEmpty() || field !in ProfileStore.FIELDS) return FileVerbResult(false, "Profile field is invalid.")
        if (value.isEmpty()) profile.remove(field) else profile[field] = value
        val matches = if (value.isEmpty()) field !in profile else profile[field] == value
        return if (matches) FileVerbResult(true, "Profile field $field ${if (value.isEmpty()) "removed" else "set"} (read back).") else FileVerbResult(false, "Profile field $field could not be verified.")
    }
    override fun spawnAgent(fields: Map<String, String>): FileVerbResult = SpawnAgentVerb.spawn(subAgentRegistry, fields)
    override fun shareWorkspaceFile(path: String, packageName: String?): Boolean { workspaceShares += path to packageName; return true }
    override fun brightnessLevel(): Int? = brightnessPercent
    override fun setVolumeLevel(level: Int): Boolean { volume = level.coerceIn(0, volumeCap); return true }
}

private fun node(
    text: String?, flags: Set<String> = emptySet(), viewId: String? = null,
    cls: String = "android.widget.TextView", bounds: RecipeBounds? = null,
    actions: Set<String> = setOf("click","set_text","scroll_up","ime_enter"),
    contentDescription: String? = null, descendantLabel: String? = null, hintText: String? = null,
) = RecipeNode(text, viewId, cls, flags, bounds, actions, contentDescription, descendantLabel, hintText=hintText)

class RecipeEngineTest {
    private val importedRecipes = mutableListOf<Recipe>()
    private val registryView = object : AbstractList<Recipe>() {
        override val size: Int
            get() = RecipeRegistry.all.size + importedRecipes.size

        override fun get(index: Int): Recipe =
            if (index < RecipeRegistry.all.size) RecipeRegistry.all[index]
            else importedRecipes[index - RecipeRegistry.all.size]
    }

    @Test fun producerAnswerPlaceholderRequiresEarlierQuestionStep() {
        fun recipe(name: String, steps: List<RecipeStep>, inputs: List<RecipeInput> = emptyList()) = Recipe(
            name=name, version=1, title="Answer slot", recipeClass=RecipeClass.B,
            status=RecipeStatus.DRAFT, idempotency=RecipeIdempotency.SAFE_TO_REPEAT,
            onFailure=RecipeOnFailure.ESCALATE, approvalRequired=false, approvalPerAction=false,
            inputs=inputs, source="imported", steps=steps,
            verify=listOf(RecipeVerify("manual", "done")))
        val answerToast = RecipeStep("toast", mapOf("text" to "Answer: {answer}"))
        val ask = RecipeStep("ask_user", mapOf("question" to "Choose?"))
        val obstacleAsk = RecipeStep("handle_obstacle", mapOf("obstacle" to "Choose?", "strategy" to "ask_user"))

        assertTrue(RecipeValidator.validate(recipe("answer-after-ask", listOf(ask, answerToast))).isEmpty())
        assertTrue(RecipeValidator.validate(recipe("answer-before-ask", listOf(answerToast, ask)))
            .any { "placeholder {answer}" in it })
        assertTrue(RecipeValidator.validate(recipe("answer-no-ask", listOf(answerToast)))
            .any { "placeholder {answer}" in it })
        assertTrue(RecipeValidator.validate(recipe("answer-after-obstacle", listOf(obstacleAsk, answerToast))).isEmpty())
        assertTrue(RecipeValidator.validate(recipe("answer-declared", listOf(answerToast), listOf(
            RecipeInput("answer", RecipeInputType.STRING, true, maxLength=100)))).isEmpty())
        val verifyAnswer = recipe("answer-verify", listOf(ask)).copy(
            verify=listOf(RecipeVerify("foreground_package", "{answer}")))
        assertTrue(RecipeValidator.validate(verifyAnswer).isEmpty())
    }

    @Test fun hiddenNotesEditorDuplicateDoesNotMakeVisibleMoreOptionsAmbiguous() {
        val visible = node("More options", setOf("clickable"), "notes:id/editor_more").copy(
            bounds = RecipeBounds(900, 40, 980, 100), windowLayer = 8)
        val behind = node("More options", setOf("clickable"), "notes:id/list_more").copy(
            bounds = RecipeBounds(900, 40, 980, 100), windowLayer = 3, visibilityReason = "behind-layer")
        assertEquals(visible, RecipeIdentity.unique(listOf(visible, behind)) { RecipeIdentity.name(it) == "More options" })
    }

    @Test fun visibilityModelExcludesDialogMenuUnderlyingOffscreenAndObscuredControls() {
        val screen = RecipeBounds(0, 0, 1000, 1800)
        val app = node("Settings", setOf("clickable"), "app:id/settings", bounds = RecipeBounds(10, 10, 100, 100)).copy(windowLayer = 1)
        val dialog = app.copy(windowLayer = 4)
        val menu = app.copy(windowLayer = 5)
        assertEquals("behind-layer", RecipeIdentity.visibilityReason(app, 4, screen))
        assertEquals(null, RecipeIdentity.visibilityReason(dialog, 4, screen))
        assertEquals("behind-layer", RecipeIdentity.visibilityReason(dialog, 5, screen))
        assertEquals(null, RecipeIdentity.visibilityReason(menu, 5, screen))
        assertEquals("off-screen", RecipeIdentity.visibilityReason(app.copy(bounds = RecipeBounds(1100, 10, 1200, 100)), 1, screen))
        assertEquals("obscured-center", RecipeIdentity.visibilityReason(app, 1, screen,
            listOf(2 to RecipeBounds(40, 40, 60, 60))))
    }

    private fun startRecipe(expected: String = "list", screens: Map<String, List<RecipeScreenMarker>> = mapOf(
        "list" to listOf(RecipeScreenMarker("text", "Create note")),
        "editor" to listOf(RecipeScreenMarker("content_description", "Title")),
        "menu" to listOf(RecipeScreenMarker("text", "More options")),
    )) = Recipe(
        name = "start-normalize", version = 1, title = "Start normalize", recipeClass = RecipeClass.B,
        status = RecipeStatus.DRAFT, idempotency = RecipeIdempotency.SAFE_TO_REPEAT,
        onFailure = RecipeOnFailure.ESCALATE, approvalRequired = false, approvalPerAction = false,
        inputs = emptyList(), steps = listOf(RecipeStep("toast", mapOf("text" to "Ready"))),
        verify = emptyList(), source = "imported",
        startState = RecipeStartState("com.example.notes", expected, screens),
    )

    @Test fun startStateListAlreadyCorrectUsesNoSetupBackTap() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.notes"; nodes = listOf(node("Create note")) }
        val result = RecipeExecutor(device, registry = listOf(startRecipe())).run("start-normalize", emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertTrue(device.keys.isEmpty())
        assertTrue(result.evidence.any { "starting=correct_start" in it && "tries=0" in it })
    }

    @Test fun startStateMenuOpenBacksOnceAndVerifiesList() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.notes"; nodes = listOf(node("More options")) }
        device.onKey = { device.nodes = listOf(node("Create note")) }
        val result = RecipeExecutor(device, registry = listOf(startRecipe())).run("start-normalize", emptyMap())
        assertEquals(listOf(RecipeKey.BACK), device.keys)
        assertTrue(result.evidence.any { "recovery=back" in it && "verification=passed" in it })
    }

    @Test fun startStateEditorIsUsedWhenEditorRequired() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.notes"; nodes = listOf(node(null, setOf("editable")).copy(contentDescription = "Title")) }
        val result = RecipeExecutor(device, registry = listOf(startRecipe("editor"))).run("start-normalize", emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertTrue(device.keys.isEmpty())
    }

    @Test fun startStateEmptyEditorBacksToVerifiedListButUnsavedEditorIsPreserved() = runBlocking {
        val empty = FakeDevice().apply { foreground = "com.example.notes"; nodes = listOf(
            node("Title", setOf("editable")).copy(contentDescription = "Title", hintText = "Title")) }
        empty.onKey = { empty.nodes = listOf(node("Create note")) }
        val accepted = RecipeExecutor(empty, registry = listOf(startRecipe())).run("start-normalize", emptyMap())
        assertTrue(accepted.evidence.any { "recovery=back" in it && "verification=passed" in it })

        val dirty = FakeDevice().apply { foreground = "com.example.notes"; nodes = listOf(node("Draft text", setOf("editable")).copy(contentDescription = "Title")) }
        val refused = RecipeExecutor(dirty, registry = listOf(startRecipe())).run("start-normalize", emptyMap())
        assertTrue(refused.outcome is RecipeOutcome.Failed)
        assertTrue(dirty.keys.isEmpty())
        assertTrue(refused.evidence.any { "refused_unsaved_editor" in it })
    }

    @Test fun startStateWrongAppLaunchesTargetAndVerifiesMarkers() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.other"; nodes = emptyList() }
        device.onObserve = { if (device.foreground == "com.example.notes") device.nodes = listOf(node("Create note")) }
        val result = RecipeExecutor(device, registry = listOf(startRecipe())).run("start-normalize", emptyMap())
        assertEquals(listOf("com.example.notes"), device.launched)
        assertTrue(result.evidence.any { "recovery=launch" in it && "verification=passed" in it })
    }

    @Test fun startStateUnknownFailsWithoutBlindBack() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.notes"; nodes = listOf(node("Unrecognized screen")) }
        val result = RecipeExecutor(device, registry = listOf(startRecipe())).run("start-normalize", emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertTrue(device.keys.isEmpty())
        assertTrue(result.evidence.any { "state=unknown" in it })
    }

    @Test fun startStateRecoveryVerificationFailureStopsAtThreeAttempts() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.notes"; nodes = listOf(node("More options")) }
        val result = RecipeExecutor(device, registry = listOf(startRecipe())).run("start-normalize", emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertEquals(3, device.keys.size)
        assertTrue(result.evidence.any { "limit=3" in it })
    }

    @Test fun malformedStartStateIsRejectedByImport() {
        val json = """{"name":"bad-start","version":1,"title":"Bad","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"start_state":{"package":"com.example.notes","expected":"list","screens":{"list":[{"kind":"unknown","value":"Create note"}]}},"steps":[{"toast":"ok"}],"verify":[{"manual":"ok"}]}"""
        val result = RecipeImport.validate(json)
        assertTrue(result is RecipeImport.Validation.Rejected)
        assertTrue((result as RecipeImport.Validation.Rejected).errors.any { "marker kind" in it })
    }

    @Test fun recipeImportPreservesValidStartStateMarkers() {
        val json = """{"name":"good-start","version":1,"title":"Good","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"start_state":{"package":"com.example.notes","expected":"list","screens":{"list":[{"kind":"text","value":"Create note"},{"kind":"resource_id","value":"com.example.notes:id/title","present":false}]}},"steps":[{"toast":"ok"}],"verify":[{"manual":"ok"}]}"""
        val result = RecipeImport.validate(json)
        assertTrue(result is RecipeImport.Validation.Accepted)
        val start = (result as RecipeImport.Validation.Accepted).recipe.startState
        assertEquals("list", start?.expected)
        assertEquals(false, start?.screens?.get("list")?.get(1)?.present)
    }

    @Test fun editorSelectionFailsWhenHintAndFocusScoresTie() {
        val first = node("Message", flags=setOf("editable"), viewId="app:id/first")
        val second = node("Message", flags=setOf("editable"), viewId="app:id/second")
        assertNull(RecipeObservation("com.example.app", listOf(first, second), "test").editor("message"))
        assertEquals(first, RecipeObservation("com.example.app", listOf(first), "test").editor("message"))
    }

    @Test fun playlistPlayButtonDuplicatesFailUniqueSelection() {
        val recipeJson = """{"name":"playlist-play-unique","version":1,"title":"Play playlist","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click":{"surface":"com.spotify.music","target":"spotify-playlist-play-button"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(recipeJson) as RecipeImport.Validation.Accepted).recipe
        val play = node("Play playlist", flags=setOf("clickable"), bounds=RecipeBounds(700, 200, 900, 260))
        val other = play.copy(bounds=RecipeBounds(700, 400, 900, 460))
        val device = FakeDevice().apply { foreground="com.spotify.music"; nodes=listOf(play,other,node("Player", bounds=RecipeBounds(0, 900, 900, 1000))) }
        val result = runBlocking { executor(device, registry=listOf(recipe)).run(recipe.name, emptyMap()) }
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertTrue(device.tappedTexts.isEmpty())
    }

    @Test fun tapSendMatchesExactLabelOrExactResourceIdSuffixOnly() {
        assertTrue(RecipeIdentity.isSend(node("Send")))
        assertTrue(RecipeIdentity.isSend(node(null, viewId = "com.example.app:id/send")))
        assertFalse(RecipeIdentity.isSend(node("Sending")))
        assertFalse(RecipeIdentity.isSend(node(null, viewId = "com.example.app:id/send_button")))
        assertFalse(RecipeIdentity.isSend(node(null, viewId = "com.example.app:id/resend")))
    }

    @Test fun uiClickFabChoosesCreateNoteByIdentityAndRejectsDuplicateSemanticControls() = runBlocking {
        val json = """{"name":"fab-identity","version":1,"title":"Create","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click_fab":{"surface":"com.example.app"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val bounds = RecipeBounds(800, 850, 940, 990)
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(
                node("Create note", setOf("clickable", "enabled"), "com.example.app:id/create_note", "android.widget.Button", bounds),
                node("Meet", setOf("clickable", "enabled"), "com.example.app:id/meet", "android.widget.ImageButton", RecipeBounds(850, 850, 930, 930)),
            )
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertEquals(listOf("Create note"), device.tappedTexts)
        assertTrue(result.evidence.any { "route=fab_selector" in it })

        val duplicate = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(device.nodes.first(), device.nodes.first()) }
        val failed = RecipeExecutor(duplicate, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertEquals(1, duplicate.tappedTexts.size)

        val unlabeled = node(null, setOf("clickable", "enabled"), "com.example.app:id/action", "android.widget.ImageButton", bounds)
            .copy(context = "Notes", windowType = 1)
        val fallback = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(unlabeled) }
        val fallbackResult = RecipeExecutor(fallback, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(fallbackResult.outcome is RecipeOutcome.DispatchedUnverified)

        val duplicateIcons = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(unlabeled, unlabeled.copy(viewId = "com.example.app:id/action2"))
        }
        val duplicateIconsResult = RecipeExecutor(duplicateIcons, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(duplicateIconsResult.outcome is RecipeOutcome.Failed)
        assertTrue(duplicateIcons.tappedTexts.isEmpty())

        val keyboardM = node("M", setOf("clickable", "enabled"), cls = "android.widget.Button", bounds = bounds, actions = setOf("click"))
        val keyboard = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(keyboardM) }
        val keyboardResult = RecipeExecutor(keyboard, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(keyboardResult.outcome is RecipeOutcome.Failed)
        assertTrue(keyboard.tappedTexts.isEmpty())

        val anonymous = unlabeled.copy(viewId = null, context = null)
        val noIdentity = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(anonymous) }
        val noIdentityResult = RecipeExecutor(noIdentity, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(noIdentityResult.outcome is RecipeOutcome.Failed)
        assertTrue(noIdentity.tappedTexts.isEmpty())

        val compose = node(null, setOf("clickable", "enabled"), "com.example.app:id/compose", "android.widget.Button", RecipeBounds(650, 850, 960, 980))
            .copy(descendantLabel = "Compose", windowType = 1)
        val composeDevice = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(compose, node("Meet", setOf("clickable", "enabled"), cls = "android.widget.Button"))
        }
        val composeResult = RecipeExecutor(composeDevice, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(composeResult.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(listOf("Compose"), composeDevice.tappedTexts)

        val wrongSurface = FakeDevice().apply { foreground = "com.other.app"; nodes = listOf(device.nodes.first()) }
        val wrongSurfaceResult = RecipeExecutor(wrongSurface, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(wrongSurfaceResult.outcome is RecipeOutcome.Failed)
        assertTrue(wrongSurface.tappedTexts.isEmpty())

        val meetOnly = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(node("Meet", setOf("clickable", "enabled"), "com.example.app:id/meet", "android.widget.ImageButton", bounds))
        }
        val meetOnlyResult = RecipeExecutor(meetOnly, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(meetOnlyResult.outcome is RecipeOutcome.Failed)
        assertTrue(meetOnly.tappedTexts.isEmpty())

        val tapFailure = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(device.nodes.first()); tapTextResult = false }
        val tapFailureResult = RecipeExecutor(tapFailure, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(tapFailureResult.outcome is RecipeOutcome.Failed)
        assertTrue(tapFailure.percentTaps.isEmpty())

        listOf(2, 4, 5, 6).forEach { windowType ->
            val excluded = FakeDevice().apply {
                foreground = "com.example.app"
                nodes = listOf(device.nodes.first().copy(windowType = windowType))
            }
            val excludedResult = RecipeExecutor(excluded, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
            assertTrue("window type $windowType must be excluded", excludedResult.outcome is RecipeOutcome.Failed)
            assertTrue(excluded.tappedTexts.isEmpty())
        }
    }

    @Test fun dragElementRequiresIdentityFieldsAndDispatchesOnlyBoundedExactNodes() = runBlocking {
        fun import(fields: String) = RecipeImport.validate(
            """{"name":"drag-target","version":1,"title":"Drag target","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"drag_element":{$fields}}],"verify":[{"manual":"done"}]}""")
        val valid = import("\"surface\":\"com.example.app\",\"text\":\"Feed\",\"direction\":\"up\"")
        assertTrue(valid is RecipeImport.Validation.Accepted)
        val recipe = (valid as RecipeImport.Validation.Accepted).recipe
        val bounds = RecipeBounds(100, 200, 300, 260)
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(node("Feed", bounds = bounds))
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(listOf(bounds to "up"), device.elementDrags)

        val missing = FakeDevice().apply { foreground = "com.example.app" }
        val failed = RecipeExecutor(missing, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertTrue(failed.outcome.message.contains("not found"))
        val coordinates = import("\"surface\":\"com.example.app\",\"text\":\"Feed\",\"direction\":\"up\",\"x\":\"50\"")
        assertTrue(coordinates is RecipeImport.Validation.Rejected)
    }

    private val exactSetAlarmV3 = """{"app":"com.sec.android.app.clockpackage","approval":{"per_action":false,"required":false},"class":"B","exec":{"extra1_name":"android.intent.extra.alarm.HOUR","extra1_value":"{hour}","extra2_name":"android.intent.extra.alarm.MINUTES","extra2_value":"{minute}","intent_action":"android.intent.action.SET_ALARM","intent_data":"","message":"{label}","op":"intent","package":"com.sec.android.app.clockpackage","verify_package":"com.sec.android.app.clockpackage"},"idempotency":"safe_to_repeat","inputs":{"hour":{"max":23,"min":0,"required":true,"type":"integer"},"label":{"default":"","max_length":60,"required":false,"type":"string"},"minute":{"max":59,"min":0,"required":true,"type":"integer"}},"name":"set-alarm","notes":"Sets an alarm in Clock. Check the app to confirm it was saved.","on_failure":"escalate","status":"draft","steps":[{"set_alarm":"{hour}:{minute}"},{"wait_seconds":3},{"write_audit":true}],"title":"Set an alarm in the Clock app","verify":[{"foreground_package":"com.sec.android.app.clockpackage"},{"manual":"Check that the alarm appears in Clock"}],"version":3}"""

    @Test fun exactSetAlarmV3AndCanonicalV4ParseWithoutThrowing() {
        val canonicalV4 = exactSetAlarmV3
            .replace("\"version\":3", "\"version\":4")
            .replace("\"set_alarm\":\"{hour}:{minute}\"", "\"set_alarm\":{\"time\":\"{hour}:{minute}\",\"label\":\"{label}\"}")
        for ((json, expectedVersion) in listOf(exactSetAlarmV3 to 3, canonicalV4 to 4)) {
            val result = RecipeImport.validate(json)
            assertTrue("set-alarm v$expectedVersion rejected: ${(result as? RecipeImport.Validation.Rejected)?.errors}",
                result is RecipeImport.Validation.Accepted)
            val recipe = (result as RecipeImport.Validation.Accepted).recipe
            assertEquals("set-alarm", recipe.name)
            assertEquals(expectedVersion, recipe.version)
            assertEquals("set_alarm", recipe.steps.first().type)
        }

        // Simulate stored files being parsed again after previous imports.
        repeat(2) { assertTrue(RecipeJson.parse(exactSetAlarmV3) is RecipeJson.Result.Parsed) }
        assertTrue(RecipeJson.parse(canonicalV4) is RecipeJson.Result.Parsed)
        val poisonedObjectVariant = exactSetAlarmV3.replace(
            "\"set_alarm\":\"{hour}:{minute}\"", "\"set_alarm\":{\"time\":{}}")
        assertTrue(RecipeJson.parse(poisonedObjectVariant) is RecipeJson.Result.Rejected)
        assertTrue(RecipeImport.validate(poisonedObjectVariant) is RecipeImport.Validation.Rejected)
    }

    @Test fun provenStructuredStepFieldsRemainImportable() {
        fun recipe(name: String, step: String) = """{"name":"$name","version":1,"title":"Structured field","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$step],"verify":[{"manual":"ok"}]}"""

        val click = RecipeImport.validate(recipe("structured-click", """{"ui_click":{"target":"spotify-first-result-row","exclude_text_prefixes":["Sponsored","Ad"]}}"""))
        assertTrue("exclude_text_prefixes array rejected: ${(click as? RecipeImport.Validation.Rejected)?.errors}", click is RecipeImport.Validation.Accepted)
        assertEquals("Sponsored,Ad", (click as RecipeImport.Validation.Accepted).recipe.steps.single().fields["exclude_text_prefixes"])

        val extras = RecipeImport.validate(recipe("structured-extras", """{"intent_view":{"package":"com.spotify.music","uri":"https://example.com","extras":{"from":"recipe"}}}"""))
        assertTrue("intent_view extras object rejected: ${(extras as? RecipeImport.Validation.Rejected)?.errors}", extras is RecipeImport.Validation.Accepted)
        assertEquals("{\"from\":\"recipe\"}", (extras as RecipeImport.Validation.Accepted).recipe.steps.single().fields["extras"])

        val point = RecipeImport.validate(recipe("structured-point", """{"ui_click_identity":{"xy_point":{"x":40,"y":19}}}"""))
        assertTrue("coordinate identity route must be rejected", point is RecipeImport.Validation.Rejected)

        val badPrefixes = RecipeImport.validate(recipe("bad-prefixes", """{"ui_click":{"target":"spotify-first-result-row","exclude_text_prefixes":["Sponsored",7]}}"""))
        assertTrue(badPrefixes is RecipeImport.Validation.Rejected)
        assertTrue((badPrefixes as RecipeImport.Validation.Rejected).errors.any { it.contains("steps 0") && it.contains("exclude_text_prefixes") })

        val badAlarmTime = RecipeImport.validate(recipe("bad-alarm-time", """{"set_alarm":{"time":{"hour":7}}}"""))
        assertTrue(badAlarmTime is RecipeImport.Validation.Rejected)
        assertTrue((badAlarmTime as RecipeImport.Validation.Rejected).errors.any { it.contains("steps 0") && it.contains("time") })
    }

    private fun executor(
        device: FakeDevice,
        approvals: RecipeApprovalGate? = null,
        dedupe: RecipeDedupeStore = RecipeDedupeStore(),
        registry: List<Recipe> = registryView,
    ) = RecipeExecutor(device, approvals, dedupe, sleeper = {}, registry = registry)

    private fun clickIfPresentRecipe(fields: String): Recipe {
        val json = """{"name":"optional-click","version":1,"title":"Optional click","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"click_if_present":{$fields}}],"verify":[{"manual":"ok"}]}"""
        return (RecipeJson.parse(json) as RecipeJson.Result.Parsed).recipe
    }

    private fun repeatJson(actionJson: String, verification: String, maxAttempts: Int = 3): String =
        """{"name":"repeat-until-check","version":1,"title":"Repeat until check","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"repeat_until":{"action":$actionJson,$verification,"surface":"com.example.app","max_attempts":$maxAttempts}}],"verify":[{"manual":"ok"}]}"""

    private fun repeatRecipe(actionJson: String, verification: String, maxAttempts: Int = 3): Recipe =
        (RecipeJson.parse(repeatJson(actionJson, verification, maxAttempts)) as RecipeJson.Result.Parsed).recipe

    @Test fun repeatUntilVerifiesOnFirstReadWithoutActions() = runBlocking {
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(node("Ready"))
        }
        val recipe = repeatRecipe("{\"press_back\":{}}", "\"verify_text\":\"Ready\"", 4)
        val result = RecipeExecutor(device, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertTrue(result.evidence.any { "repeat_until=verified attempts=0" in it })
        assertTrue(device.keys.isEmpty())
    }

    @Test fun repeatUntilVerifiesAfterKActions() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.app" }
        var backs = 0
        device.onKey = { backs++; if (backs == 2) device.nodes = listOf(node("Ready")) }
        val recipe = repeatRecipe("{\"press_back\":{}}", "\"verify_text\":\"Ready\"", 5)
        val result = RecipeExecutor(device, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals(2, device.keys.size)
        assertTrue(result.evidence.any { "repeat_until=verified attempts=2" in it })
    }

    @Test fun repeatUntilExhaustionFailsWithBoundedAttemptEvidence() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.app" }
        val recipe = repeatRecipe("{\"press_back\":{}}", "\"verify_text\":\"Ready\"", 3)
        val result = RecipeExecutor(device, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertEquals(3, device.keys.size)
        assertTrue(result.evidence.any { "repeat_until=exhausted attempts=3" in it })
    }

    @Test fun repeatUntilTwentyIsTheMaximumActionCount() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.app" }
        val recipe = repeatRecipe("{\"press_back\":{}}", "\"verify_identity\":\"ready_id\"", 20)
        val result = RecipeExecutor(device, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertEquals(20, device.keys.size)
        assertTrue(result.evidence.any { "repeat_until=exhausted attempts=20" in it })
    }

    @Test fun repeatUntilRecursionAndAttemptBoundsAreRejected() {
        val recursive = RecipeImport.validate(repeatJson("{\"repeat_until\":{}}", "\"verify_text\":\"Ready\"", 1))
        assertTrue(recursive is RecipeImport.Validation.Rejected)
        assertTrue((recursive as RecipeImport.Validation.Rejected).errors.any { it.contains("cannot recurse") })
        val outOfRange = RecipeImport.validate(repeatJson("{\"wait_seconds\":{\"value\":\"0\"}}", "\"verify_text\":\"Ready\"", 21))
        assertTrue(outOfRange is RecipeImport.Validation.Rejected)
        assertTrue((outOfRange as RecipeImport.Validation.Rejected).errors.any { it.contains("max_attempts") })
    }

    @Test fun imeSpillDecisionDetectsContainsRetriesAndEscalates() {
        assertTrue(ImeSpillDecision.isImeForeground("com.google.android.inputmethod.latin", "com.google.android.inputmethod.latin"))
        assertTrue(ImeSpillDecision.isImeForeground("com.samsung.android.honeyboard", null))
        assertFalse(ImeSpillDecision.isImeForeground("com.example.app", "com.google.android.inputmethod.latin"))
        assertEquals(ImeSpillDecision.Result.CONTAINED, ImeSpillDecision.decide(true, true, 1))
        assertEquals(ImeSpillDecision.Result.RETRY, ImeSpillDecision.decide(true, false, 1))
        assertEquals(ImeSpillDecision.Result.ESCALATE, ImeSpillDecision.decide(true, false, 3))
        assertEquals(ImeSpillDecision.Result.CLEAR, ImeSpillDecision.decide(false, false, 0))
    }

    @Test fun operatedTypeTextRequiresImePreparationFirst() = runBlocking {
        val json = """{"name":"typed-text-check","version":1,"title":"Type text check","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"type_text":{"surface":"com.example.app","text":"hello"}}],"verify":[{"manual":"ok"}]}"""
        val recipe = (RecipeJson.parse(json) as RecipeJson.Result.Parsed).recipe
        val blockedDevice = FakeDevice().apply { foreground = "com.example.app"; prepareTyping = false }
        val blocked = RecipeExecutor(blockedDevice, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertTrue(blocked.outcome is RecipeOutcome.Failed)
        assertEquals(1, blockedDevice.prepareTypingCount)
        assertEquals(null, blockedDevice.typedText)

        val allowedDevice = FakeDevice().apply { foreground = "com.example.app" }
        RecipeExecutor(allowedDevice, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertEquals(1, allowedDevice.prepareTypingCount)
        assertEquals("hello", allowedDevice.typedText)
    }

    @Test fun clickIfPresentAbsentContinuesAndRecordsEvidence() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.app" }
        val recipe = clickIfPresentRecipe("\"surface\":\"com.example.app\",\"text\":\"Continue\"")
        val result = RecipeExecutor(device, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertTrue(result.evidence.any { "click_if_present=absent" in it })
        assertTrue(device.tappedTexts.isEmpty())
    }

    @Test fun clickIfPresentPresentClicksOnce() = runBlocking {
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(node("Continue", flags = setOf("clickable")))
        }
        val recipe = clickIfPresentRecipe("\"surface\":\"com.example.app\",\"text\":\"Continue\"")
        val result = RecipeExecutor(device, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertTrue(result.evidence.any { "click_if_present=clicked" in it })
        assertEquals(listOf("Continue"), device.tappedTexts)
    }

    @Test fun clickIfPresentMalformedFieldsAreBlocked() = runBlocking {
        val device = FakeDevice().apply { foreground = "com.example.app" }
        val recipe = clickIfPresentRecipe("\"surface\":\"com.example.app\",\"text\":\"A\",\"content_description\":\"B\"")
        val result = RecipeExecutor(device, registry = listOf(recipe), sleeper = {}).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Blocked)
        assertTrue(device.tappedTexts.isEmpty())
    }

    @Test fun youtubeAdSkipMatcherUsesOnlyExactLabels() {
        assertTrue(YouTubeAdSkipMatcher.matches("Skip"))
        assertTrue(YouTubeAdSkipMatcher.matches("Skip ad"))
        assertTrue(YouTubeAdSkipMatcher.matches("Skip Ads"))
        assertFalse(YouTubeAdSkipMatcher.matches("Skip intro"))
        assertFalse(YouTubeAdSkipMatcher.matches("skip"))
        assertFalse(YouTubeAdSkipMatcher.matches("Skip ads"))
    }

    private fun macroFixture(actions: String = """{"m_classType":"SetVariableAction","m_isDisabled":false,"m_variable":{"m_name":"pre_result","m_type":2},"m_newStringValue":"ok"}"""): String =
        """{"macro":{"m_name":"PRE Router","m_description":"router v28","localVariables":[{"m_name":"pre_cmd","m_type":2,"m_stringValue":""}],"m_triggerList":[{"variableWhiteList":["pre_cmd","pre_op","pre_query","pre_query_urlencoded","pre_approval_token"]}],"m_actionList":[$actions]}}"""

    @Test fun setWheelRunsInClassBAndRequiresObservedWheel() = runBlocking {
        fun imported(step: String): Recipe {
            val json = """{"name":"wheel-step","version":1,"title":"Set wheel","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$step],"verify":[{"manual":"read result"}]}"""
            return (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        }
        val wheel = node("3", viewId="com.example:id/wheel", cls="android.widget.NumberPicker")
        val device = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(wheel) }
        val recipe = imported("""{"set_wheel":{"text":"3","view_id":"com.example:id/wheel","value":7}}""")
        val result = executor(device, registry=listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals(listOf(Triple("3", "com.example:id/wheel", 7)), device.wheelCalls)

        device.wheelResult = FileVerbResult(false, "Range unavailable.")
        val failed = executor(device, registry=listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertEquals("Range unavailable.", failed.outcome.message)

        device.nodes = listOf(node("3", viewId="com.example:id/field"))
        device.wheelCalls.clear()
        val missing = executor(device, registry=listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(missing.outcome is RecipeOutcome.Failed)
        assertTrue(device.wheelCalls.isEmpty())
    }

    @Test fun setWheelImportRejectsMissingOrNonIntegerValue() {
        fun json(step: String) = """{"name":"wheel-import","version":1,"title":"Set wheel","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$step],"verify":[{"manual":"read result"}]}"""
        assertTrue(RecipeImport.validate(json("""{"set_wheel":{"text":"Month"}}""")) is RecipeImport.Validation.Rejected)
        assertTrue(RecipeImport.validate(json("""{"set_wheel":{"text":"Month","value":"next"}}""")) is RecipeImport.Validation.Rejected)
    }

    private fun imported(name: String, steps: String): Recipe =
        (RecipeImport.validate("""{"name":"$name","version":1,"title":"$name","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$steps],"verify":[{"manual":"done"}]}""") as RecipeImport.Validation.Accepted)
            .recipe.also { importedRecipes += it }

    @Test fun unavailableClipboardSetContinuesAndPasteReadbackVerifiesWithoutLeakingText() = runBlocking {
        val marker = "clipboard-secret-marker"
        val recipe = imported("clipboard-paste-unavailable", """{"clipboard_write":{"text":"$marker"}},{"paste_clipboard":{"surface":"com.example.app"}}""")
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            clipboardResult = ClipboardWriteResult.SET_READBACK_UNAVAILABLE
            nodes = listOf(node("before", flags=setOf("editable", "focused"), cls="android.widget.EditText"))
        }
        val result = executor(device).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals(1, device.pasteClipboard)
        assertTrue(result.evidence.none { marker in it })
    }

    @Test fun failedClipboardSetStopsBeforePaste() = runBlocking {
        val recipe = imported("clipboard-paste-failed", """{"clipboard_write":{"text":"secret-marker"}},{"paste_clipboard":{}}""")
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            clipboardResult = ClipboardWriteResult.FAILED
            nodes = listOf(node("before", flags=setOf("editable", "focused"), cls="android.widget.EditText"))
        }
        val result = executor(device).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertEquals(0, device.pasteClipboard)
        assertTrue(result.evidence.none { "secret-marker" in it })
    }

    @Test fun pasteWithoutFocusedEditorFailsWithoutDispatchEvenAfterOtherReadbacks() = runBlocking {
        val recipe = imported("paste-no-focused-editor", """{"launch_app":{"value":"com.example.app"}},{"read_screen":true},{"paste_clipboard":{}}""")
        val device = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(node("Notes")) }
        val result = executor(device).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertEquals(0, device.pasteClipboard)
    }

    @Test fun pasteRequiresChangedEditorTextAndVerifiesChangedText() = runBlocking {
        val recipe = imported("paste-editor-readback", """{"paste_clipboard":{}}""")
        val unchanged = FakeDevice().apply {
            foreground = "com.example.app"
            pasteChangesText = false
            nodes = listOf(node("same", flags=setOf("editable", "focused"), cls="android.widget.EditText"))
        }
        assertTrue(executor(unchanged).run(recipe.name, emptyMap()).outcome is RecipeOutcome.Failed)
        assertEquals(1, unchanged.pasteClipboard)

        val changed = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(node("before", flags=setOf("editable", "focused"), cls="android.widget.EditText"))
        }
        assertTrue(executor(changed).run(recipe.name, emptyMap()).outcome is RecipeOutcome.Verified)
    }

    @Test fun importedLaunchRetriesWhenFirstObservationIsLauncher() = runBlocking {
        val recipe = imported("launch-retry", """{"launch_app":{"value":"com.example.app"}}""")
        val landsOnRetry = FakeDevice().apply {
            launchForegrounds = mutableListOf("com.android.launcher", "com.android.launcher", "com.example.app")
        }
        assertTrue(executor(landsOnRetry).run(recipe.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals(listOf("com.example.app", "com.example.app", "com.example.app"), landsOnRetry.launched)

        val neverLands = FakeDevice().apply {
            launchNeverLands = true
        }
        assertTrue(executor(neverLands).run(recipe.name, emptyMap()).outcome is RecipeOutcome.Failed)
        assertEquals(10, neverLands.launched.size)
        val failed = executor(FakeDevice().apply { launchNeverLands = true }).run(recipe.name, emptyMap()).outcome
        assertTrue(failed is RecipeOutcome.Failed)
        assertTrue(failed.message.contains("com.example.app"))
        assertTrue(failed.message.contains("never focused"))
        assertTrue(failed.message.contains("10 launch attempts"))
        assertTrue(failed.message.contains("com.android.launcher"))
    }

    @Test fun finishDisplayOutcomeFollowsItsReportEvenAfterEarlierReadbacks() = runBlocking {
        val pkg = "com.example.app"
        val movedReport = "finish_display keep_open=[$pkg] moved_to_main=[$pkg] move_failed=[] close=[com.example.other] ignored_keep_open=[]"
        val failedReport = "finish_display keep_open=[$pkg] moved_to_main=[] move_failed=[$pkg] close=[com.example.other] ignored_keep_open=[]"
        val ignoredReport = "finish_display keep_open=[$pkg] moved_to_main=[] move_failed=[] close=[] ignored_keep_open=[$pkg]"
        val recipe = imported("finish-display-honest", """{"launch_app":{"value":"$pkg"}},{"read_screen":true},{"finish_display":{"keep_open":"$pkg"}}""")
        fun runWith(report: String) = FakeDevice().apply { finishReport = report }

        val moved = runWith(movedReport)
        val verified = executor(moved).run(recipe.name, emptyMap())
        assertTrue(verified.outcome is RecipeOutcome.Verified)
        assertTrue(verified.outcome.message.contains(movedReport))

        val failed = runWith(failedReport)
        val failure = executor(failed).run(recipe.name, emptyMap())
        assertTrue(failure.outcome is RecipeOutcome.Failed)
        assertTrue(failure.outcome.message.contains(failedReport))

        val ignored = runWith(ignoredReport)
        assertTrue(executor(ignored).run(recipe.name, emptyMap()).outcome is RecipeOutcome.Failed)

        val noKeep = imported("finish-display-no-keep", """{"finish_display":{}}""")
        val noKeepResult = executor(FakeDevice()).run(noKeep.name, emptyMap())
        assertTrue(noKeepResult.outcome is RecipeOutcome.DispatchedUnverified)
        assertFalse(noKeepResult.outcome is RecipeOutcome.Verified)
    }

    @Test fun controlKeysRequireFocusedEditorAndVerifyOrReportHonestly() = runBlocking {
        fun recipe(key: String) = imported("control-${key.replace('_', '-')}", """{"press_key":{"key":"$key"}}""")
        fun device(text: String = "editor text") = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(node(text, flags=setOf("editable", "focused"), cls="android.widget.EditText"))
        }
        val cut = device()
        assertTrue(executor(cut).run(recipe("ctrl_x").name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals("", cut.nodes.single().text)

        val accessibleCut = device().apply {
            ctrlEffects["ctrl_x"] = false
            nodes = nodes.map { it.copy(actions = it.actions + "cut") }
        }
        assertTrue(executor(accessibleCut).run(recipe("ctrl_x").name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals("cut", accessibleCut.nodeActions.single().first)
        assertEquals("", accessibleCut.nodes.single().text)

        val failedCut = device().apply { ctrlEffects["ctrl_x"] = false; accessibilityActionsWork = false }
        assertTrue(executor(failedCut).run(recipe("ctrl_x").name, emptyMap()).outcome is RecipeOutcome.Failed)

        val failedPaste = device().apply { ctrlEffects["ctrl_v"] = false; accessibilityActionsWork = false }
        assertTrue(executor(failedPaste).run(recipe("ctrl_v").name, emptyMap()).outcome is RecipeOutcome.Failed)
        val failedUndo = device().apply { ctrlEffects["ctrl_z"] = false }
        assertTrue(executor(failedUndo).run(recipe("ctrl_z").name, emptyMap()).outcome is RecipeOutcome.Failed)

        val selectUnexposed = device().apply { ctrlEffects["ctrl_a"] = false; accessibilityActionsWork = false }
        assertTrue(executor(selectUnexposed).run(recipe("ctrl_a").name, emptyMap()).outcome is RecipeOutcome.DispatchedUnverified)
        val copyDevice = device()
        val copyRecipe = imported("control-copy-privacy", """{"clipboard_write":{"text":"private-proof-marker"}},{"press_key":{"key":"ctrl_c"}}""")
        val copyResult = executor(copyDevice).run(copyRecipe.name, emptyMap())
        assertTrue(copyResult.outcome is RecipeOutcome.DispatchedUnverified)
        assertTrue(copyResult.evidence.none { "private-proof-marker" in it })

        val noEditor = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(node("label")) }
        assertTrue(executor(noEditor).run(recipe("ctrl_x").name, emptyMap()).outcome is RecipeOutcome.Failed)
        assertTrue(noEditor.pressedKeys.isEmpty())
        assertTrue(failedCut.pressedKeys.isNotEmpty())
        assertTrue(failedCut.clipboard.none { "editor text" in it })
    }

    private fun shellRecipe(command: String = "id; printf 'faraday-shell-ok\\n'") =
        """{"name":"probe-shell-command","version":1,"title":"Shell command identity proof","class":"C","status":"draft","idempotency":"run_once","on_failure":"escalate","approval":{"required":true,"per_action":true},"inputs":{"dedupe_key":{"type":"string","required":true,"max_length":64}},"steps":[{"shell_command":{"command":${org.json.JSONObject.quote(command)},"timeout_ms":"5000"}}],"verify":[{"manual":"approval exact"}]}"""

    @Test fun shellImportAcceptsExactDeviceProofAndRejectsMalformedFences() {
        val exact = """{"app":"com.battlesbudz.jarvis.v2","approval":{"per_action":true,"required":true},"class":"C","idempotency":"run_once","inputs":{"dedupe_key":{"max_length":64,"required":true,"type":"string"}},"name":"probe-shell-command","notes":"proof","on_failure":"escalate","proven_against":"Not yet run.","status":"draft","steps":[{"shell_command":{"command":"id; printf 'faraday-shell-ok\\n'","timeout_ms":"5000"}},{"write_audit":true}],"title":"Shell command identity proof","verify":[{"manual":"approval exact"}],"version":1}"""
        assertTrue(RecipeImport.validate(exact) is RecipeImport.Validation.Accepted)
        val base = shellRecipe()
        val badRecipes = listOf(
            shellRecipe(" "),
            base.replace("\"5000\"", "\"later\""),
            base.replace("\"5000\"", "\"60001\""),
            base.replace("\"5000\"", "5000"), // JSON integer timeouts are accepted as their decimal value.
            base.replace("\"class\":\"C\"", "\"class\":\"B\""),
            base.replace("\"per_action\":true", "\"per_action\":false"),
            base.replace("\"required\":true", "\"required\":false"),
        )
        assertTrue("JSON numeric timeout is accepted", RecipeImport.validate(badRecipes[3]) is RecipeImport.Validation.Accepted)
        listOf(0, 1, 2, 4, 5, 6).forEach { index ->
            assertTrue("invalid shell recipe $index", RecipeImport.validate(badRecipes[index]) is RecipeImport.Validation.Rejected)
        }
    }

    @Test fun shellApprovalUsesExactCommandAndPreservesLockMixedStepAndRedactionFences() = runBlocking {
        val command = "id; printf 'faraday-shell-ok\\n'"
        var gateValues: Map<String, String>? = null
        val gate = RecipeApprovalGate { _, values -> gateValues = values; true }
        val device = FakeDevice().apply {
            shellResult = com.battlesbudz.jarvis.v2.privilege.ShellCommandResult(0, "uid=2000(shell) token=topsecret faraday-shell-ok", "")
        }
        val evidence = mutableListOf<String>()
        val recipe = (RecipeImport.validate(shellRecipe(command)) as RecipeImport.Validation.Accepted).recipe
        val result = RecipeExecutor(device, gate, evidenceSink = evidence::add, sleeper = {}, registry = listOf(recipe))
            .run(recipe.name, mapOf("dedupe_key" to "shell-test"))
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals(command to 5000, device.shellCommand)
        assertEquals(command, gateValues?.get("shell_command"))
        assertEquals("5000", gateValues?.get("shell_timeout_ms"))
        assertEquals("none", gateValues?.get("shell_irreversible_flags"))
        val shellEvidence = (result.evidence + evidence).joinToString(" ")
        assertTrue(shellEvidence.contains("exitCode=0"))
        assertTrue(shellEvidence.contains("uid=2000(shell)"))
        assertTrue(shellEvidence.contains("faraday-shell-ok"))
        assertFalse(shellEvidence.contains("topsecret"))
        assertTrue(shellEvidence.contains("[REDACTED]"))

        var lockedApprovalCalls = 0
        val locked = FakeDevice().apply { this.locked = true }
        val lockedResult = RecipeExecutor(locked, RecipeApprovalGate { _, _ -> lockedApprovalCalls++; true }, sleeper = {}, registry = listOf(recipe))
            .run(recipe.name, mapOf("dedupe_key" to "locked-test"))
        assertTrue(lockedResult.outcome is RecipeOutcome.Blocked)
        assertEquals(0, lockedApprovalCalls)

        val mixed = recipe.copy(steps = recipe.steps + RecipeStep("send_message", mapOf(
            "surface" to "com.whatsapp", "recipient" to "contact", "text" to "hello", "dedupe_key" to "message")))
        val mixedResult = RecipeExecutor(FakeDevice(), gate, sleeper = {}, registry = listOf(mixed))
            .run(mixed.name, mapOf("dedupe_key" to "mixed-test"))
        assertTrue(mixedResult.outcome is RecipeOutcome.Blocked)
        assertTrue((mixedResult.outcome as RecipeOutcome.Blocked).message.contains("cannot be mixed"))
    }

    @Test fun setWheelTwoUnlabeledWheelsFailAmbiguous() = runBlocking {
        val json = """{"name":"wheel-ambiguous","version":1,"title":"Set wheel","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"set_wheel":{"value":7}}],"verify":[{"manual":"read result"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val wheel1 = node(null, cls="android.widget.NumberPicker")
        val wheel2 = node(null, cls="android.widget.NumberPicker")
        val device = FakeDevice().apply { foreground = "com.example.app"; nodes = listOf(wheel1, wheel2) }
        val result = executor(device, registry=listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertTrue(result.outcome.message.contains("uniquely"))
        assertTrue(device.wheelCalls.isEmpty())
    }

    @Test fun dragElementDuplicateHandlesFailAndUniqueHandleUsesItsBounds() = runBlocking {
        fun imported(): Recipe {
            val json = """{"name":"drag-identity","version":1,"title":"Drag handle","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"drag_element":{"surface":"com.example.app","text":"Expand Add reminder","direction":"down"}}],"verify":[{"manual":"done"}]}"""
            return (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        }
        val first = node("Expand Add reminder", flags=setOf("clickable"), bounds=RecipeBounds(1, 2, 30, 40))
        val second = node("Expand Add reminder", flags=setOf("clickable"), bounds=RecipeBounds(1, 50, 30, 90))
        val device = FakeDevice().apply { foreground="com.example.app"; nodes=listOf(first,second) }
        val failed = executor(device, registry=listOf(imported())).run("drag-identity", emptyMap())
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertTrue(device.elementDrags.isEmpty())
        device.nodes = listOf(first)
        val succeeded = executor(device, registry=listOf(imported())).run("drag-identity", emptyMap())
        assertTrue(succeeded.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(listOf(first.bounds!! to "down"), device.elementDrags)
        assertTrue(succeeded.evidence.any { "selector=drag_element" in it && "bounds=" in it })
    }

    @Test fun nodeActionDuplicateDeleteFailsAndSurfaceIsRequired() = runBlocking {
        val json = """{"name":"node-delete","version":1,"title":"Delete control","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"node_action":{"action":"click","text":"Delete","surface":"com.example.app"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val delete = node("Delete", flags=setOf("clickable"), actions=setOf("click"))
        val device = FakeDevice().apply { foreground="com.example.app"; nodes=listOf(delete,delete.copy()) }
        val result = executor(device, registry=listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertTrue(device.nodeActions.isEmpty())
        assertTrue(RecipeImport.validate(json.replace(",\"surface\":\"com.example.app\"", "")) is RecipeImport.Validation.Rejected)
    }

    @Test fun everyValidatorTypeIsImportableAndHandledByExecutor() = runBlocking {
        val samples = linkedMapOf(
            "toast" to """{"toast":"hello"}""",
            "notification" to """{"notification":{"title":"Hi","text":"There"}}""",
            "media_play_from_search" to """{"media_play_from_search":{"package":"com.spotify.music","query":"jazz"}}""",
            "open_url" to """{"open_url":"https://example.com"}""",
            "take_picture" to """{"take_picture":true}""",
            "screenshot" to """{"screenshot":true}""",
            "get_location" to """{"get_location":true}""",
            "long_press_text" to """{"long_press_text":{"text":"Target"}}""",
            "clipboard_write" to """{"clipboard_write":{"text":"copied"}}""",
            "paste_clipboard" to """{"paste_clipboard":{"surface":"com.example.app"}}""",
            "dismiss_overlay" to """{"dismiss_overlay":{"surface":"com.example.app"}}""",
            "probe_state" to """{"probe_state":{"surface":"com.example.app"}}""",
            "node_action" to """{"node_action":{"action":"click","text":"Dismiss","surface":"com.example.app"}}""",
            "global_action" to """{"global_action":{"action":"back"}}""",
            "clear_text" to """{"clear_text":true}""",
            "scroll" to """{"scroll":{"direction":"up"}}""",
            "press_key" to """{"press_key":{"key":"enter"}}""",
            "finish_display" to """{"finish_display":{"keep_open":"com.example.app"}}""",
            "wait_for" to """{"wait_for":{"text":"Dismiss","timeout_ms":500}}""",
            "click_if_present" to """{"click_if_present":{"surface":"com.example.app","text":"Maybe later"}}""",
            "repeat_until" to """{"repeat_until":{"action":{"wait_seconds":{"value":0}},"verify_text":"Dismiss","surface":"com.example.app","max_attempts":3}}""",
            "read_screen" to """{"read_screen":true}""",
            "find_text" to """{"find_text":{"text":"Dismiss","match":"exact"}}""",
            "list_elements" to """{"list_elements":{"filter":"clickable"}}""",
            "extract_text" to """{"extract_text":true}""",
            "dialog_state" to """{"dialog_state":true}""",
            "diagnose_screen" to """{"diagnose_screen":true}""",
            "list_apps" to """{"list_apps":true}""",
            "list_users" to """{"list_users":true}""",
            "list_packages" to """{"list_packages":{"user":"0"}}""",
            "restart_app" to """{"restart_app":{"package":"com.example.app"}}""",
            "share_text" to """{"share_text":{"text":"hello"}}""",
            "calendar_event" to """{"calendar_event":{"title":"Meet","begin_ms":"1000"}}""",
            "show_alarms" to """{"show_alarms":true}""",
            "dial" to """{"dial":{"number":"+123"}}""",
            "compose_email" to """{"compose_email":{"to":"a@example.com"}}""",
            "create_note" to """{"create_note":{"text":"note"}}""",
            "reminder" to """{"reminder":{"text":"call","due_ms":"1000"}}""",
            "ask_user" to """{"ask_user":{"question":"Choose?"}}""",
            "handle_obstacle" to """{"handle_obstacle":{"obstacle":"Blocked","strategy":"ask_user"}}""",
            "end_not_done" to """{"end_not_done":{"reason":"Stopped"}}""",
        )
        assertEquals(RecipeValidator.STEP_TYPES, RecipeImport.executableSteps)
        assertEquals(RecipeValidator.STEP_TYPES, RecipeExecutor.HANDLED_STEP_TYPES)
        samples.forEach { (type, stepJson) ->
            val slug = type.replace('_', '-')
            val json = """{"name":"step-$slug","version":1,"title":"Step $type","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$stepJson],"verify":[{"manual":"done"}]}"""
            val imported = RecipeImport.validate(json)
            assertTrue("$type import rejected: $imported", imported is RecipeImport.Validation.Accepted)
            val recipe = (imported as RecipeImport.Validation.Accepted).recipe
            val device = FakeDevice().apply {
                foreground = "com.example.app"
                nodes = if (type == "paste_clipboard") listOf(
                    node("before", flags=setOf("editable", "focused"), cls="android.widget.EditText"),
                ) else listOf(node("Dismiss", flags=setOf("clickable")))
            }
            val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
            if (type !in setOf("ask_user", "handle_obstacle", "end_not_done"))
                assertFalse("$type returned blocked: ${result.outcome.message}", result.outcome is RecipeOutcome.Blocked)
            if (type == "list_users") {
                assertTrue(result.outcome is RecipeOutcome.Verified)
                assertTrue(result.outcome.message.contains("Owner"))
                assertTrue(result.outcome.message.contains("Secure Folder"))
            }
            if (type in setOf("find_text", "list_elements", "extract_text", "dialog_state", "diagnose_screen"))
                assertEquals("$type should read the tree once", 1, device.observeCount)
            when (type) {
                "toast" -> assertEquals(listOf("hello"), device.toasts)
                "notification" -> assertEquals(listOf("Hi" to "There"), device.notifications)
                "media_play_from_search" -> assertEquals(listOf("android.media.action.MEDIA_PLAY_FROM_SEARCH"), device.intents.map { it.first })
                "open_url" -> assertEquals(listOf("https://example.com"), device.intents.mapNotNull { it.second })
                "take_picture" -> assertEquals(listOf("android.media.action.IMAGE_CAPTURE"), device.intents.map { it.first })
                "screenshot" -> assertEquals(1, device.screenshots)
                "get_location" -> {
                    assertTrue(result.outcome is RecipeOutcome.Verified)
                    assertTrue(result.outcome.message.contains("lat=37.422000"))
                    assertTrue(result.outcome.message.contains("lon=-122.084058"))
                    assertTrue(result.outcome.message.contains("battery_percent=87"))
                    assertFalse(result.evidence.any { it.contains("37.422000") || it.contains("-122.084058") })
                }
                "long_press_text" -> assertEquals(listOf("Target"), device.longPressed)
                "clipboard_write" -> assertEquals(listOf("copied"), device.clipboard)
                "paste_clipboard" -> assertEquals(1, device.pasteClipboard)
                "dismiss_overlay" -> assertEquals(listOf("Dismiss"), device.tappedTexts)
                "probe_state" -> assertTrue(result.outcome is RecipeOutcome.Verified)
                "node_action" -> assertEquals(listOf("click"), device.nodeActions.map { it.first })
                "global_action" -> assertEquals(listOf("back"), device.globalActions)
                "press_key" -> assertEquals(listOf("enter"), device.pressedKeys)
                "wait_for", "read_screen", "list_apps", "list_users", "list_packages",
                "find_text", "list_elements", "extract_text", "dialog_state", "diagnose_screen" -> assertTrue(result.outcome is RecipeOutcome.Verified)
                "restart_app" -> assertEquals(listOf("com.example.app" to 0), device.restarted)
                "finish_display" -> assertEquals(listOf(setOf("com.example.app")), device.finishCalls)
                "calendar_event" -> assertEquals(listOf("android.intent.action.INSERT"),device.intents.map { it.first })
                "show_alarms" -> assertEquals(listOf("android.intent.action.SHOW_ALARMS"),device.intents.map { it.first })
                "dial" -> assertEquals(listOf("android.intent.action.DIAL"),device.intents.map { it.first })
                "compose_email" -> assertEquals(listOf("android.intent.action.SENDTO"),device.intents.map { it.first })
            }
        }
        val invalids = listOf(
            """{"toast":"   "}""", """{"open_url":"file:///tmp/a"}""",
            """{"swipe":{"direction":"diagonal"}}""", """{"long_press_text":{"text":" "}}""",
            """{"node_action":{"action":"invented","text":"Dismiss"}}""",
            """{"global_action":{"action":"invented"}}""",
            """{"gesture":{"paths":"101,0>20,20","duration_ms":10}}""",
            """{"double_tap":{"x_percent":101,"y_percent":50}}""",
            """{"scroll":{"direction":"diagonal"}}""",
            """{"press_key":{"key":"power"}}""",
            """{"wait_for":{"text":"x","timeout_ms":30001}}""",
            """{"find_text":{"text":" "}}""",
            """{"find_text":{"text":"x","match":"fuzzy"}}""",
            """{"list_elements":{"filter":"shiny"}}""",
            """{"list_elements":{"limit":"201"}}""",
            """{"extract_text":{"contains":" "}}""",
            """{"share_text":{"text":" "}}""",
            """{"restart_app":{"package":"not a package"}}""",
            """{"list_packages":{"user":"1000"}}""",
            """{"launch_app":{"package":"com.example.app","user":"-1"}}""",
            """{"calendar_event":{"title":"","begin_ms":"no"}}""",
            """{"dial":{"number":"555abc"}}""",
            """{"compose_email":{}}""",
            """{"create_note":{}}""",
            """{"reminder":{"text":""}}""",
        )
        invalids.forEach { step ->
            val json = """{"name":"invalid-step","version":1,"title":"Invalid","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$step],"verify":[{"manual":"done"}]}"""
            assertTrue("invalid step unexpectedly imported: $step", RecipeImport.validate(json) is RecipeImport.Validation.Rejected)
        }
    }

    @Test fun launchAppUserDispatchesToCloneProfileAndVerifies() = runBlocking {
        val json = """{"name":"clone-launch","version":1,"title":"Clone launch","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"launch_app":{"package":"com.example.app","user":"10"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice()
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertEquals(listOf("com.example.app" to 10), device.launchedInUser)
        assertTrue(result.outcome is RecipeOutcome.Verified)
    }

    @Test fun shareTextSubjectAndTextReachIntentExtras() = runBlocking {
        val json = """{"name":"share-subject","version":1,"title":"Share subject","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"share_text":{"text":"hello","subject":"Greeting"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice()
        RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertEquals("hello", device.intentExtras.single()["android.intent.extra.TEXT"])
        assertEquals("Greeting", device.intentExtras.single()["android.intent.extra.SUBJECT"])
    }

    @Test fun getLocationWithoutPermissionIsBlocked() = runBlocking {
        val json = """{"name":"location-ping","version":1,"title":"Location ping","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"get_location":true}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice().apply { locationPingResult = LocationPingResult(null, null, null, null, null, 50, false, true, false, false) }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Blocked)
        assertTrue(result.outcome.message.contains("permission", ignoreCase = true))
    }

    @Test fun coordinateSelectorStepsAreRejectedByImportAndValidator() {
        val steps = listOf(
            "ui_click_xy_percent" to """{"ui_click_xy_percent":{"x_percent":20,"y_percent":30}}""",
            "gesture" to """{"gesture":{"paths":"10,10>20,20","duration_ms":300}}""",
            "double_tap" to """{"double_tap":{"x_percent":20,"y_percent":30}}""",
            "swipe" to """{"swipe":{"direction":"up"}}""",
        )
        steps.forEach { (type, step) ->
            val slug = type.replace('_', '-')
            val json = """{"name":"coordinate-$slug","version":1,"title":"Coordinate","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$step],"verify":[{"manual":"done"}]}"""
            assertTrue("$type should be rejected at import", RecipeImport.validate(json) is RecipeImport.Validation.Rejected)
        }
    }

    @Test fun uiClickIdentityRequiresForegroundSurfaceAndFailsDuplicateMatches() = runBlocking {
        val json = """{"name":"identity-surface","version":1,"title":"Identity","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click_identity":{"surface":"com.example.app","content_description":"Delete"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val wrongSurface = FakeDevice().apply { foreground = "com.other.app"; nodes = listOf(node("Delete", setOf("clickable"))) }
        val wrong = RecipeExecutor(wrongSurface, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(wrong.outcome is RecipeOutcome.Failed)
        assertTrue(wrongSurface.tappedTexts.isEmpty())

        val duplicate = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(
                node(null, setOf("clickable"), "com.example.app:id/delete1", "android.widget.Button").copy(contentDescription = "Delete"),
                node(null, setOf("clickable"), "com.example.app:id/delete2", "android.widget.Button").copy(contentDescription = "Delete"),
            )
        }
        val failed = RecipeExecutor(duplicate, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertTrue(duplicate.tappedTexts.isEmpty())
    }

    @Test fun clickTextAndClickIfPresentFailClosedOnDuplicateControls() = runBlocking {
        val steps = listOf(
            "click-text" to """{"click_text":{"surface":"com.example.app","text":"Save"}}""",
            "click-optional" to """{"click_if_present":{"surface":"com.example.app","text":"Save"}}""",
        )
        steps.forEach { (name, step) ->
            val json = """{"name":"$name","version":1,"title":"Click","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$step],"verify":[{"manual":"done"}]}"""
            val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
            val device = FakeDevice().apply {
                foreground = "com.example.app"
                nodes = listOf(
                    node("Save", setOf("clickable"), "com.example.app:id/save_top"),
                    node("Save", setOf("clickable"), "com.example.app:id/save_sheet"),
                )
            }
            val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
            assertTrue(result.outcome is RecipeOutcome.Failed)
            assertTrue(device.tappedTexts.isEmpty())
        }
    }

    @Test fun fabSemanticDuplicatesUseResourceIdAndContextRanking() = runBlocking {
        val json = """{"name":"fab-ranked","version":1,"title":"Create","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click_fab":{"surface":"com.example.app"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(
                node("Create note", setOf("clickable", "enabled"), "com.example.app:id/create_note", "android.widget.Button", RecipeBounds(800, 850, 950, 980)),
                node("Compose", setOf("clickable", "enabled"), "com.example.app:id/compose_action", "android.widget.Button", RecipeBounds(700, 850, 790, 980)).copy(context = "Mail"),
            )
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified || result.outcome is RecipeOutcome.Verified)
        assertEquals(listOf("Create note"), device.tappedTexts)
        assertTrue(result.evidence.any { "selector_rank" in it && "resource_id" in it })
    }

    @Test fun safeDuplicateNavigationTrialsRecoverWithBackAndVerifyNextCandidate() = runBlocking {
        val json = """{"name":"safe-duplicate-trial","version":1,"title":"Open settings","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"click_text":{"surface":"com.example.app","text":"Open settings","verify_text":"Settings"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(
                node("Open settings", setOf("clickable", "enabled"), "com.example.app:id/open_settings_a", "android.widget.Button"),
                node("Open settings", setOf("clickable", "enabled"), "com.example.app:id/open_settings_b", "android.widget.Button"),
            )
            onTapText = { label ->
                if (label == "Open settings") {
                    if (tappedTexts.size == 1) {
                        fingerprint = "wrong-screen"
                        nodes = nodes + node("Back", setOf("clickable"), "com.example.app:id/navigation_back", "android.widget.Button")
                    }
                    else { fingerprint = "settings-screen"; nodes = nodes + node("Settings", emptySet()) }
                }
            }
            onKey = { key -> if (key == RecipeKey.BACK) fingerprint = "fp1" }
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified || result.outcome is RecipeOutcome.Verified)
        assertEquals(listOf("Open settings", "Open settings"), device.tappedTexts)
        assertEquals(listOf(RecipeKey.BACK), device.keys)
    }

    @Test fun rankedDuplicateWithResourceIdWinnerTapsWithoutTrial() = runBlocking {
        val json = """{"name":"ranked-safe-duplicate","version":1,"title":"Open settings","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"click_text":{"surface":"com.example.app","text":"Open settings"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(
                node("Open settings", setOf("clickable", "enabled"), "com.example.app:id/other", "android.widget.TextView"),
                node("Open settings", setOf("clickable", "enabled"), "com.example.app:id/open_settings", "android.widget.Button"),
            )
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified || result.outcome is RecipeOutcome.Verified)
        assertEquals(1, device.tappedTexts.size)
    }

    @Test fun successfulDuplicateChoiceIsReusedForSameAppAndLabel() = runBlocking {
        val json = """{"name":"learned-choice","version":1,"title":"Open settings","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"click_text":{"surface":"com.example.app","text":"Open settings","verify_text":"Settings"}},{"click_text":{"surface":"com.example.app","text":"Open settings"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(
                node("Open settings", setOf("clickable", "enabled"), "com.example.app:id/open_settings_a", "android.widget.Button"),
                node("Open settings", setOf("clickable", "enabled"), "com.example.app:id/open_settings_b", "android.widget.Button"),
            )
            onTapText = {
                if (tappedTexts.size == 1) {
                    fingerprint = "settings-screen"
                    nodes = nodes + node("Settings", emptySet())
                }
            }
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified || result.outcome is RecipeOutcome.Verified)
        assertEquals(2, device.tappedTexts.size)
        assertTrue(device.keys.isEmpty())
    }

    @Test fun safeDuplicateTrialStopsAfterThreeVerifiedWrongScreens() = runBlocking {
        val json = """{"name":"bounded-duplicate-trial","version":1,"title":"Open settings","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"click_text":{"surface":"com.example.app","text":"Open settings","verify_text":"Expected page"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice().apply {
            foreground = "com.example.app"
            nodes = listOf(
                node("Open settings", setOf("clickable", "enabled"), "com.example.app:id/open_settings_a", "android.widget.Button"),
                node("Open settings", setOf("clickable", "enabled"), "com.example.app:id/open_settings_b", "android.widget.Button"),
                node("Back", setOf("clickable"), "com.example.app:id/navigation_back", "android.widget.Button"),
            )
            onTapText = { fingerprint = "wrong-${tappedTexts.size}" }
            onKey = { key -> if (key == RecipeKey.BACK) fingerprint = "fp1" }
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertEquals(3, device.tappedTexts.size)
        assertEquals(3, device.keys.count { it == RecipeKey.BACK })
    }

    @Test fun macroImportPreservesTextAndMapsInputs() {
        val text=macroFixture()
        val parsed=MacroDroidMacro.parse(text) as MacroDroidMacro.Result.Accepted
        assertEquals("pre-router",parsed.recipe.name);assertEquals(28,parsed.recipe.version)
        assertEquals("macro",parsed.recipe.source);assertEquals(text,parsed.recipe.macroText)
        assertTrue(parsed.recipe.inputs.map{it.name}.containsAll(listOf("pre_cmd","pre_op","pre_query")))
    }

    @Test fun macroRejectsUnsupportedAndUnbalancedControlFlow() {
        val unsupported=MacroDroidMacro.parse(macroFixture("""{"m_classType":"ShellScriptAction"}""")) as MacroDroidMacro.Result.Rejected
        assertTrue(unsupported.errors.any{it.contains("ShellScriptAction")})
        val unbalanced=MacroDroidMacro.parse(macroFixture("""{"m_classType":"IfConditionAction","m_constraintList":[]}""")) as MacroDroidMacro.Result.Rejected
        assertTrue(unbalanced.errors.any{it.contains("unbalanced If")})
    }

    @Test fun macroRunsActionsAndReportsItsOwnResult() = runBlocking {
        val text=macroFixture();val recipe=(MacroDroidMacro.parse(text) as MacroDroidMacro.Result.Accepted).recipe
        val device=FakeDevice();val logs=mutableListOf<String>()
        val result=RecipeExecutor(device, sleeper={}, registry=listOf(recipe)).run(recipe.name,mapOf("pre_cmd" to "ping"))
        assertTrue(result.outcome is RecipeOutcome.Verified);assertTrue(result.evidence.any{it.startsWith("macro_final pre_result=ok")})
    }

    @Test fun macroSpotifyLaunchIntentAndUiBranchesDispatchOnce() = runBlocking {
        fun cond(value:String)= """{"m_classType":"MacroDroidVariableConstraint","m_variable":{"m_name":"pre_op"},"m_stringValue":"$value","m_stringEqual":true,"checkCase":true,"enableRegex":false,"m_stringComparisonType":0}"""
        fun branch(kind:String, op:String)= """{"m_classType":"$kind","m_constraintList":[${cond(op)}]}"""
        fun setResult()= """{"m_classType":"SetVariableAction","m_variable":{"m_name":"pre_result","m_type":2},"m_newStringValue":"dispatched_unverified"}"""
        val actions="""${branch("IfConditionAction","launch")},{"m_classType":"LaunchActivityAction","m_packageToLaunch":"com.spotify.music"},${setResult()},${branch("ElseIfConditionAction","intent")},{"m_classType":"SendIntentAction","m_action":"android.intent.action.VIEW","m_data":"https://open.spotify.com/search/{lv=pre_query_urlencoded}","m_packageName":"com.spotify.music","m_flags":268435456},${setResult()},${branch("ElseIfConditionAction","ui-click")},{"m_classType":"UIInteractionAction","action":0,"uiInteractionConfiguration":{"type":"Click","clickOption":2,"xyPercentages":true,"xyPoint":{"x":40,"y":19}}},{"m_classType":"UIInteractionAction","action":0,"uiInteractionConfiguration":{"type":"Click","clickOption":3,"contentDescription":"Play playlist","textContent":""}},{"m_classType":"SetVariableAction","m_variable":{"m_name":"pre_result","m_type":2},"m_newStringValue":"dispatched_unverified"},{"m_classType":"EndIfAction"},{"m_classType":"HttpServerResponseAction","text":"{\"result\":\"{lv=pre_result}\",\"error\":\"{lv=pre_error}\"}"}"""
        val text=macroFixture(actions);val recipe=(MacroDroidMacro.parse(text) as MacroDroidMacro.Result.Accepted).recipe
        suspend fun run(op:String):Pair<FakeDevice,RecipeRunResult>{val d=FakeDevice().apply{foreground="com.spotify.music"};return d to RecipeExecutor(d,sleeper={},registry=listOf(recipe)).run(recipe.name,mapOf("pre_op" to op,"pre_query_urlencoded" to "lofi%20beats"))}
        val (launch,lr)=run("launch");assertEquals(listOf("com.spotify.music"),launch.launched);assertTrue(launch.intents.isEmpty());assertTrue(launch.percentTaps.isEmpty());assertTrue(lr.outcome is RecipeOutcome.DispatchedUnverified)
        val (intent,ir)=run("intent");assertEquals("https://open.spotify.com/search/lofi%20beats",intent.intents.single().second);assertTrue(intent.launched.isEmpty());assertTrue(intent.percentTaps.isEmpty());assertTrue(ir.outcome is RecipeOutcome.DispatchedUnverified)
        val (ui,ur)=run("ui-click");assertEquals(listOf(40.0 to 19.0),ui.percentTaps);assertEquals(listOf("Play playlist"),ui.tappedTexts);assertTrue(ui.launched.isEmpty());assertTrue(ui.intents.isEmpty());assertTrue(ur.outcome is RecipeOutcome.DispatchedUnverified);assertTrue(ur.evidence.any{"macro_response=" in it})
    }

    @Test fun macroActiveApplicationConstraintSelectsOnlyMatchingBranch() = runBlocking {
        val actions="""{"m_classType":"IfConditionAction","m_constraintList":[{"m_classType":"ActiveApplicationConstraint","m_packageNameList":["com.spotify.music"],"m_active":true,"m_foreground":true}]},{"m_classType":"SetVariableAction","m_variable":{"m_name":"pre_result","m_type":2},"m_newStringValue":"ok"},{"m_classType":"ElseAction"},{"m_classType":"SetVariableAction","m_variable":{"m_name":"pre_result","m_type":2},"m_newStringValue":"rejected"},{"m_classType":"EndIfAction"}"""
        val recipe=(MacroDroidMacro.parse(macroFixture(actions)) as MacroDroidMacro.Result.Accepted).recipe
        for((fg,expected) in listOf("com.spotify.music" to "Verified","com.facebook.orca" to "Failed")){
            val d=FakeDevice().apply{foreground=fg};val result=RecipeExecutor(d,sleeper={},registry=listOf(recipe)).run(recipe.name,emptyMap())
            assertEquals(expected,result.outcome.javaClass.simpleName)
        }
    }

    @Test fun macroPasteExpandsConfiguredTextOrUsesClipboard() = runBlocking {
        suspend fun run(useClipboard: Boolean): FakeDevice {
            val action = """{"m_classType":"UIInteractionAction","action":4,"uiInteractionConfiguration":{"type":"Paste","text":"{lv=pre_query}","useClipboard":$useClipboard}}"""
            val recipe = (MacroDroidMacro.parse(macroFixture(action)) as MacroDroidMacro.Result.Accepted).recipe
            val device = FakeDevice().apply { foreground = "com.spotify.music" }
            RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, mapOf("pre_query" to "expanded slot"))
            return device
        }
        val typed = run(false)
        assertEquals("expanded slot", typed.typedText)
        assertEquals(0, typed.pasteClipboard)
        val pasted = run(true)
        assertEquals(null, pasted.typedText)
        assertEquals(1, pasted.pasteClipboard)
    }

    @Test fun macroParseRejectsNamesOutsideRecipeValidatorLimits() {
        val shortName = MacroDroidMacro.parse(macroFixture().replace("PRE Router", "A")) as MacroDroidMacro.Result.Rejected
        assertTrue(shortName.errors.any { "2..64 characters" in it })
        val tooLongInput = "a" + "x".repeat(32)
        val badInput = MacroDroidMacro.parse(macroFixture().replace("pre_query", tooLongInput)) as MacroDroidMacro.Result.Rejected
        assertTrue(badInput.errors.any { "1..32 characters" in it && tooLongInput in it })
    }

    @Test fun macroUnknownCommandRunsElseAndReportsFailure() = runBlocking {
        fun condition(command: String) = """{"m_classType":"MacroDroidVariableConstraint","m_variable":{"m_name":"pre_cmd"},"m_stringValue":"$command","m_stringEqual":true,"checkCase":true,"enableRegex":false,"m_stringComparisonType":0}"""
        val actions = """{"m_classType":"IfConditionAction","m_constraintList":[${condition("ping")}]},{"m_classType":"SetVariableAction","m_variable":{"m_name":"pre_result","m_type":2},"m_newStringValue":"ok"},{"m_classType":"ElseAction"},{"m_classType":"SetVariableAction","m_variable":{"m_name":"pre_result","m_type":2},"m_newStringValue":"rejected"},{"m_classType":"SetVariableAction","m_variable":{"m_name":"pre_error","m_type":2},"m_newStringValue":"unknown_command"},{"m_classType":"EndIfAction"},{"m_classType":"HttpServerResponseAction","text":"{\"result\":\"{lv=pre_result}\",\"error\":\"{lv=pre_error}\"}"}"""
        val recipe = (MacroDroidMacro.parse(macroFixture(actions)) as MacroDroidMacro.Result.Accepted).recipe
        val ping = RecipeExecutor(FakeDevice(), sleeper = {}, registry = listOf(recipe)).run(recipe.name, mapOf("pre_cmd" to "ping"))
        assertTrue(ping.outcome is RecipeOutcome.Verified)
        val bogus = RecipeExecutor(FakeDevice(), sleeper = {}, registry = listOf(recipe)).run(recipe.name, mapOf("pre_cmd" to "bogus"))
        assertTrue(bogus.outcome is RecipeOutcome.Failed)
        assertTrue(bogus.outcome.message.contains("unknown_command"))
    }

    @Test fun macroLaunchAcceptsValidPackagesAndSendStillRequiresApprovalToken() = runBlocking {
        val launchRecipe=(MacroDroidMacro.parse(macroFixture("""{"m_classType":"LaunchActivityAction","m_packageToLaunch":"com.android.settings.secret"}""")) as MacroDroidMacro.Result.Accepted).recipe
        val acceptedLaunch=FakeDevice().let{d->d to RecipeExecutor(d,sleeper={},registry=listOf(launchRecipe)).run(launchRecipe.name,emptyMap())}
        assertTrue(acceptedLaunch.second.outcome is RecipeOutcome.Verified);assertEquals(listOf("com.android.settings.secret"), acceptedLaunch.first.launched)
        val invalidLaunch=(MacroDroidMacro.parse(macroFixture("""{"m_classType":"LaunchActivityAction","m_packageToLaunch":"bad-package"}""")) as MacroDroidMacro.Result.Accepted).recipe
        assertTrue(RecipeExecutor(FakeDevice(),sleeper={},registry=listOf(invalidLaunch)).run(invalidLaunch.name,emptyMap()).outcome is RecipeOutcome.Blocked)
        val send="""{"m_classType":"UIInteractionAction","action":0,"uiInteractionConfiguration":{"type":"Click","clickOption":1,"textContent":"Send"}}"""
        val sendRecipe=(MacroDroidMacro.parse(macroFixture(send)) as MacroDroidMacro.Result.Accepted).recipe
        val noToken=FakeDevice().apply{foreground="com.facebook.orca"}
        assertTrue(RecipeExecutor(noToken,sleeper={},registry=listOf(sendRecipe)).run(sendRecipe.name,emptyMap()).outcome is RecipeOutcome.Blocked)
        assertTrue(noToken.tappedTexts.isEmpty())
        val withToken=FakeDevice().apply{foreground="com.facebook.orca"}
        val sent=RecipeExecutor(withToken,sleeper={},registry=listOf(sendRecipe)).run(sendRecipe.name,mapOf("pre_approval_token" to "approved"))
        assertTrue(sent.outcome is RecipeOutcome.DispatchedUnverified);assertEquals(listOf("Send"),withToken.tappedTexts)
    }

    @Test fun macroFileAndPhotoActionsAreVisibleUnsupportedEvidence() = runBlocking {
        val actions="""{"m_classType":"WriteToFileAction"},{"m_classType":"TakePictureAction"},{"m_classType":"SetVariableAction","m_variable":{"m_name":"pre_result","m_type":2},"m_newStringValue":"ok"}"""
        val recipe=(MacroDroidMacro.parse(macroFixture(actions)) as MacroDroidMacro.Result.Accepted).recipe
        val result=RecipeExecutor(FakeDevice(),sleeper={},registry=listOf(recipe)).run(recipe.name,emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals(2,result.evidence.count{"unsupported_in_faraday" in it})
    }

    @Test fun fileReadSearchAndSettingsListRunForClassB() = runBlocking {
        val recipe = Recipe(name="file-read", version=1, title="File read", recipeClass=RecipeClass.B,
            status=RecipeStatus.DRAFT, idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=false, approvalPerAction=false, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep("read_file", mapOf("path" to "doc.txt")), RecipeStep("search_files", mapOf("query" to "needle")), RecipeStep("settings_list")),
            verify=listOf(RecipeVerify("manual", "done")))
        val device = FakeDevice()
        val result = executor(device, registry=listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertTrue(result.outcome.message.contains("torch:"))
        val read = recipe.copy(name="file-read-only", steps=listOf(RecipeStep("read_file", mapOf("path" to "doc.txt"))))
        val readRun = executor(device, registry=listOf(read)).run(read.name, emptyMap())
        assertTrue(readRun.outcome.message.contains("readable content"))
        assertFalse(readRun.evidence.any { "readable content" in it })
        val search = recipe.copy(name="file-search-only", steps=listOf(RecipeStep("search_files", mapOf("query" to "needle"))))
        val searchRun = executor(device, registry=listOf(search)).run(search.name, emptyMap())
        assertTrue(searchRun.outcome.message.contains("notes.txt:1:"))
        assertFalse(searchRun.evidence.any { "needle found" in it })
    }

    @Test fun controlStepsStopImportedRecipesAndValidateExpandedFields() = runBlocking {
        fun recipe(name: String, steps: List<RecipeStep>, inputs: List<RecipeInput> = emptyList()) = Recipe(
            name=name, version=1, title="Control test", recipeClass=RecipeClass.B, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=false, approvalPerAction=false, inputs=inputs, source="imported", steps=steps,
            verify=listOf(RecipeVerify("manual", "done")))
        suspend fun assertStops(r: Recipe, expected: Class<out RecipeOutcome>, message: String) {
            val device = FakeDevice()
            val result = executor(device, registry=listOf(r)).run(r.name, emptyMap())
            assertTrue("${r.name}: ${result.outcome}", expected.isInstance(result.outcome))
            assertEquals(message, result.outcome.message)
            assertTrue(device.toasts.isEmpty())
        }
        val toast = RecipeStep("toast", mapOf("text" to "must not run"))
        assertStops(recipe("ask-test", listOf(RecipeStep("ask_user", mapOf("question" to "Which?", "options" to "A or B")), toast)),
            RecipeOutcome.Blocked::class.java, "Needs your decision: Which?\nOptions: A or B")
        assertStops(recipe("ask-no-options", listOf(RecipeStep("ask_user", mapOf("question" to "Choose?")), toast)),
            RecipeOutcome.Blocked::class.java, "Needs your decision: Choose?")
        assertStops(recipe("obstacle-ask", listOf(RecipeStep("handle_obstacle", mapOf("obstacle" to "No route", "strategy" to "ask_user")), toast)),
            RecipeOutcome.Blocked::class.java, "Obstacle: No route. Needs your decision on how to handle it.")
        assertStops(recipe("obstacle-hand", listOf(RecipeStep("handle_obstacle", mapOf("obstacle" to "No route", "strategy" to "hand_to_user")), toast)),
            RecipeOutcome.Blocked::class.java, "Obstacle: No route. Handed to you.")
        assertStops(recipe("obstacle-end", listOf(RecipeStep("handle_obstacle", mapOf("obstacle" to "No route", "strategy" to "end_not_done")), toast)),
            RecipeOutcome.Failed::class.java, "Obstacle: No route. Ended not done.")
        assertStops(recipe("end-test", listOf(RecipeStep("end_not_done", mapOf("reason" to "Could not finish")), toast)),
            RecipeOutcome.Failed::class.java, "Ended not done: Could not finish")

        val questionInput = RecipeInput("question", RecipeInputType.STRING, true, maxLength=100)
        val placeholder = recipe("ask-placeholder", listOf(RecipeStep("ask_user", mapOf("question" to "{question}")), toast), listOf(questionInput))
        val placeholderDevice = FakeDevice()
        val expanded = executor(placeholderDevice, registry=listOf(placeholder)).run(placeholder.name, mapOf("question" to "Expanded question"))
        assertTrue(expanded.outcome is RecipeOutcome.Blocked)
        assertEquals("Needs your decision: Expanded question", expanded.outcome.message)
        assertTrue(placeholderDevice.toasts.isEmpty())

        val strategyInput = RecipeInput("strategy", RecipeInputType.STRING, true, maxLength=100)
        val badStrategy = recipe("bad-strategy", listOf(RecipeStep("handle_obstacle", mapOf("obstacle" to "No route", "strategy" to "{strategy}")), toast), listOf(strategyInput))
        val badStrategyDevice = FakeDevice()
        val blocked = executor(badStrategyDevice, registry=listOf(badStrategy)).run(badStrategy.name, mapOf("strategy" to "invented"))
        assertTrue(blocked.outcome is RecipeOutcome.Blocked)
        assertTrue(blocked.outcome.message.contains("strategy"))
        assertTrue(badStrategyDevice.toasts.isEmpty())

        fun importJson(step: String) = """{"name":"control-invalid","version":1,"title":"Control","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[$step],"verify":[{"manual":"done"}]}"""
        listOf(
            """{"ask_user":{"question":" "}}""",
            """{"handle_obstacle":{"obstacle":"Blocked","strategy":"mystery"}}""",
            """{"end_not_done":{}}""",
        ).forEach { assertTrue(RecipeImport.validate(importJson(it)) is RecipeImport.Validation.Rejected) }
        val invalidQuestion = recipe("invalid-question", listOf(RecipeStep("ask_user", mapOf("question" to " "))))
        assertTrue(RecipeValidator.validate(invalidQuestion).any { "ask_user question" in it })
        val invalidReason = recipe("invalid-reason", listOf(RecipeStep("end_not_done", emptyMap())))
        assertTrue(RecipeValidator.validate(invalidReason).any { "end_not_done reason" in it })
        val invalidStrategy = recipe("invalid-literal-strategy", listOf(RecipeStep("handle_obstacle", mapOf("obstacle" to "Blocked", "strategy" to "mystery"))))
        assertTrue(RecipeValidator.validate(invalidStrategy).any { "handle_obstacle strategy" in it })
    }

    @Test fun producerQuestionResumesInOrderAndExpandsAnswer() = runBlocking {
        val recipe = Recipe(name="ask-resume", version=1, title="Ask", recipeClass=RecipeClass.B,
            status=RecipeStatus.DRAFT, idempotency=RecipeIdempotency.SAFE_TO_REPEAT,
            onFailure=RecipeOnFailure.ESCALATE, approvalRequired=false, approvalPerAction=false,
            inputs=emptyList(), source="imported", steps=listOf(RecipeStep("ask_user", mapOf("question" to "Choose", "options" to "A; B,A")),
                RecipeStep("toast", mapOf("text" to "Answer: {answer}"))), verify=listOf(RecipeVerify("manual", "done")))
        val device = FakeDevice()
        val handler = object : com.battlesbudz.jarvis.v2.capsule.RecipeProducerHandler {
            override suspend fun ask(runKey: String, conversationId: String, prompt: String, options: List<String>): String? {
                assertEquals("Choose", prompt); assertEquals(listOf("A", "B"), options); return "B"
            }
            override suspend fun handOver(runKey: String, conversationId: String,
                reason: com.battlesbudz.jarvis.v2.capsule.TakeoverReason, message: String) =
                com.battlesbudz.jarvis.v2.capsule.ProducerWaitOutcome.Resumed
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe), producerHandler = handler).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(listOf("Answer: B"), device.toasts)
        assertFalse(result.evidence.any { "Answer: B" in it || "Choose" in it })
    }

    @Test fun handToUserResumesNextStepAndCancellationEndsHonestly() = runBlocking {
        val recipe = Recipe(name="handover-resume", version=1, title="Hand over", recipeClass=RecipeClass.B,
            status=RecipeStatus.DRAFT, idempotency=RecipeIdempotency.SAFE_TO_REPEAT,
            onFailure=RecipeOnFailure.ESCALATE, approvalRequired=false, approvalPerAction=false,
            inputs=emptyList(), source="imported", steps=listOf(RecipeStep("handle_obstacle", mapOf("obstacle" to "Check the screen", "strategy" to "hand_to_user")),
                RecipeStep("toast", mapOf("text" to "Continuing after hand-back"))), verify=listOf(RecipeVerify("manual", "done")))
        fun handler(outcome: com.battlesbudz.jarvis.v2.capsule.ProducerWaitOutcome) =
            object : com.battlesbudz.jarvis.v2.capsule.RecipeProducerHandler {
                override suspend fun ask(runKey: String, conversationId: String, prompt: String, options: List<String>) = null
                override suspend fun handOver(runKey: String, conversationId: String,
                    reason: com.battlesbudz.jarvis.v2.capsule.TakeoverReason, message: String) = outcome
            }
        val device = FakeDevice()
        val resumed = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe),
            producerHandler = handler(com.battlesbudz.jarvis.v2.capsule.ProducerWaitOutcome.Resumed)).run(recipe.name, emptyMap())
        assertTrue(resumed.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(listOf("Continuing after hand-back"), device.toasts)
        val cancelledDevice = FakeDevice()
        val cancelled = RecipeExecutor(cancelledDevice, sleeper = {}, registry = listOf(recipe),
            producerHandler = handler(com.battlesbudz.jarvis.v2.capsule.ProducerWaitOutcome.Cancelled)).run(recipe.name, emptyMap())
        assertTrue(cancelled.outcome is RecipeOutcome.Declined)
        assertTrue(cancelled.outcome.message.contains("stopped"))
        assertTrue(cancelledDevice.toasts.isEmpty())
    }

    @Test fun writeClassStepsRequireClassCAndExactApproval() = runBlocking {
        fun recipe(type: String, fields: Map<String, String>, cls: RecipeClass = RecipeClass.C, approve: Boolean = true) = Recipe(
            name="file-action", version=1, title="File action", recipeClass=cls, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=approve, approvalPerAction=approve, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep(type, fields)), verify=listOf(RecipeVerify("manual", "done")))
        val nonCdevice = FakeDevice()
        listOf(
            "write_file" to mapOf("path" to "out.txt", "text" to "x"),
            "share_file" to mapOf("path" to "doc.txt"),
            "settings_set" to mapOf("setting" to "volume", "value" to "6"),
        ).forEach { (type, fields) ->
            val nonC = recipe(type, fields, RecipeClass.B, false)
            assertTrue(executor(nonCdevice, registry=listOf(nonC)).run(nonC.name, emptyMap()).outcome is RecipeOutcome.Failed)
        }
        assertTrue(nonCdevice.workspaceWrites.isEmpty())
        assertTrue(nonCdevice.workspaceShares.isEmpty())
        assertEquals(5, nonCdevice.volume)

        val d = FakeDevice(); var received: Map<String, String>? = null
        val gate = RecipeApprovalGate { _, values -> received = values; true }
        val write = recipe("write_file", mapOf("path" to "out.txt", "text" to "exact text"))
        assertTrue(executor(d, gate, registry=listOf(write)).run(write.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals(Triple("out.txt", "exact text", false), d.workspaceWrites.single())
        assertEquals("out.txt", received!!["write_path"])
        assertEquals("exact text", received!!["write_text"])

        val declinedDevice = FakeDevice()
        val declined = RecipeApprovalGate { _, _ -> false }
        assertTrue(executor(declinedDevice, declined, registry=listOf(write)).run(write.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertTrue(declinedDevice.workspaceWrites.isEmpty())

        val share = recipe("share_file", mapOf("path" to "doc.txt"))
        assertTrue(executor(d, gate, registry=listOf(share)).run(share.name, emptyMap()).outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals("doc.txt", d.workspaceShares.last().first)
        assertTrue(executor(d, declined, registry=listOf(share)).run(share.name, emptyMap()).outcome is RecipeOutcome.Declined)
    }

    @Test fun spawnAgentRequiresClassCExactApprovalAndKeepsEvidencePrivate() = runBlocking {
        fun recipe(cls: RecipeClass = RecipeClass.C, title: String = "Private spawn title", task: String = "Private spawn task") = Recipe(
            name="spawn-agent", version=1, title="Spawn agent", recipeClass=cls, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=cls == RecipeClass.C, approvalPerAction=cls == RecipeClass.C, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep("spawn_agent", mapOf("title" to title, "task" to task,
                "max_tool_calls" to "12", "max_wall_minutes" to "4", "tool_groups" to "files,ui"))),
            verify=listOf(RecipeVerify("manual", "done")))

        val device = FakeDevice()
        var approvedValues: Map<String, String>? = null
        val approvingGate = RecipeApprovalGate { _, values -> approvedValues = values; true }
        val run = executor(device, approvingGate, registry=listOf(recipe())).run("spawn-agent", emptyMap())
        assertTrue(run.outcome is RecipeOutcome.Verified)
        assertEquals(1, device.subAgentRegistry.activeCount())
        assertEquals("QUEUED", device.subAgentRegistry.snapshot("agent-1")?.state?.name)
        assertEquals("Private spawn title", approvedValues!!["spawn_title"])
        assertEquals("Private spawn task", approvedValues!!["spawn_task"])
        assertEquals("12", approvedValues!!["spawn_max_tool_calls"])
        assertEquals("4", approvedValues!!["spawn_max_wall_minutes"])
        assertEquals("files,ui", approvedValues!!["spawn_tool_groups"])
        assertFalse(run.evidence.any { "Private spawn title" in it || "Private spawn task" in it })

        val declinedDevice = FakeDevice()
        val decliningGate = RecipeApprovalGate { _, _ -> false }
        val declined = executor(declinedDevice, decliningGate, registry=listOf(recipe())).run("spawn-agent", emptyMap())
        assertTrue(declined.outcome is RecipeOutcome.Declined)
        assertEquals(0, declinedDevice.subAgentRegistry.activeCount())

        val nonCDevice = FakeDevice()
        assertTrue(executor(nonCDevice, approvingGate, registry=listOf(recipe(RecipeClass.B)))
            .run("spawn-agent", emptyMap()).outcome is RecipeOutcome.Failed)
        assertEquals(0, nonCDevice.subAgentRegistry.activeCount())

        fun importJson(cls: String, approved: Boolean, task: String) = """{"name":"spawn-check","version":1,"title":"Spawn","class":"$cls","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":$approved,"per_action":$approved},"inputs":{},"steps":[{"spawn_agent":{"title":"Agent","task":"$task"}}],"verify":[{"manual":"done"}]}"""
        assertTrue(RecipeImport.validate(importJson("B", false, "task")) is RecipeImport.Validation.Rejected)
        assertTrue(RecipeImport.validate(importJson("C", true, " ")) is RecipeImport.Validation.Rejected)
    }

    @Test fun settingsSetUsesAllowlistAndReadbacks() = runBlocking {
        fun recipe(setting: String, value: String) = Recipe(name="set-setting", version=1, title="Set setting",
            recipeClass=RecipeClass.C, status=RecipeStatus.DRAFT, idempotency=RecipeIdempotency.SAFE_TO_REPEAT,
            onFailure=RecipeOnFailure.ESCALATE, approvalRequired=true, approvalPerAction=true, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep("settings_set", mapOf("setting" to setting, "value" to value))),
            verify=listOf(RecipeVerify("manual", "done")))
        val d = FakeDevice(); val gate = RecipeApprovalGate { _, _ -> true }
        val volume = recipe("volume", "8")
        assertTrue(executor(d, gate, registry=listOf(volume)).run(volume.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals(8, d.volume)
        val brightness = recipe("brightness", "70")
        assertTrue(executor(d, gate, registry=listOf(brightness)).run(brightness.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals(70, d.brightnessPercent)
        val invalid = recipe("{setting}", "x").copy(inputs=listOf(RecipeInput("setting", RecipeInputType.STRING, true, maxLength=40)))
        val outcome = executor(d, gate, registry=listOf(invalid)).run(invalid.name, mapOf("setting" to "api_key")).outcome
        assertTrue(outcome is RecipeOutcome.Blocked)
        assertEquals(8, d.volume)
    }

    // -- registry + schema validation ---------------------------------------

    @Test fun bundledRegistryIsValidAndOffersElevenRecipes() {
        assertEquals(11, RecipeRegistry.offered.size)
        RecipeRegistry.all.forEach { assertTrue(it.name, RecipeValidator.validate(it).isEmpty()) }
        assertEquals(
            setOf("open-app", "youtube-search", "flashlight", "volume-step", "brightness",
                "go-home", "media-control", "play-music", "send-message", "ping",
                "operated-calculator"),
            RecipeRegistry.offered.map { it.name }.toSet())
    }

    @Test fun validatorRejectsClassCWithoutPerActionApproval() {
        val send = RecipeRegistry.find("send-message")!!
        val errors = RecipeValidator.validate(send.copy(approvalPerAction = false))
        assertTrue(errors.any { "class C" in it })
    }

    @Test fun validatorRejectsRunOnceWithoutDedupeKeyAndUnknownStep() {
        val send = RecipeRegistry.find("send-message")!!
        val noDedupe = send.copy(inputs = send.inputs.filter { it.name != "dedupe_key" })
        assertTrue(RecipeValidator.validate(noDedupe).any { "dedupe_key" in it })
        val shell = send.copy(steps = listOf(RecipeStep("shell", mapOf("value" to "rm"))))
        assertTrue(RecipeValidator.validate(shell).any { "not allowed" in it })
    }

    @Test fun validatorRejectsUndeclaredPlaceholderAndProvenWithoutEvidence() {
        val yt = RecipeRegistry.find("youtube-search")!!
        val badPlaceholder = yt.copy(steps = listOf(RecipeStep("intent_view", mapOf("uri" to "https://x/{nope}"))))
        assertTrue(RecipeValidator.validate(badPlaceholder).any { "not a declared input" in it })
        assertTrue(RecipeValidator.validate(yt.copy(provenAgainst = null)).any { "proven_against" in it })
    }

    @Test fun jsonImportParsesRegistryShapeAndIgnoresUnknownFields() {
        val json = """
            {"name":"flashlight","version":2,"title":"Torch","class":"B","status":"draft",
             "idempotency":"safe_to_repeat","on_failure":"escalate",
             "approval":{"required":false,"per_action":false},
             "inputs":{"state":{"type":"string","required":false,"max_length":6,
                        "enum":["on","off","toggle"],"default":"toggle"}},
             "steps":[{"torch":"{state}"},{"write_audit":true}],
             "verify":[{"manual":"Check the result"}]}
        """.trimIndent()
        val parsed = RecipeJson.parse(json)
        assertTrue(parsed is RecipeJson.Result.Parsed)
        val withUnknown = json.replace("\"title\"", "\"bogus\":1,\"title\"")
        assertTrue(RecipeJson.parse(withUnknown) is RecipeJson.Result.Parsed)
        val classCNoApproval = json.replace("\"class\":\"B\"", "\"class\":\"C\"")
        assertTrue(RecipeJson.parse(classCNoApproval) is RecipeJson.Result.Rejected)
    }

    @Test fun importAcceptsPlayMusicShapeAndRejectsUnsafeSteps() {
        val playMusic = """
            {"name":"play-music-test","version":1,"title":"Play Spotify search result",
             "class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate",
             "approval":{"required":false,"per_action":false},
             "inputs":{"query":{"type":"string","required":true,"max_length":100}},
             "derived_inputs":{"query_urlencoded":{"from":"query","transform":"url_encode"}},
             "steps":[{"launch_app":"spotify"},{"wait_seconds":8},{"press_back":{"surface":"com.spotify.music"}},
               {"intent_view":{"package":"com.spotify.music","uri":"https://open.spotify.com/search/{query_urlencoded}"}},
               {"ui_click":{"target":"spotify-first-result-row"}},
               {"ui_click":{"target":"spotify-playlist-play-button"}}],
             "verify":[{"manual":"Check that playback changed as requested"}]}
        """.trimIndent()
        assertTrue(RecipeImport.validate(playMusic) is RecipeImport.Validation.Accepted)
        val classBMessage = playMusic.replace("\"steps\":[", "\"steps\":[{\"send_message\":true},")
        assertTrue(RecipeImport.validate(classBMessage) is RecipeImport.Validation.Rejected)
        val badTarget = playMusic.replace("spotify-first-result-row", "arbitrary-screen-node")
        assertTrue(RecipeImport.validate(badTarget) is RecipeImport.Validation.Rejected)
    }

    @Test fun sandboxCommandImportAndExecutionUseExactApprovedCommand() = runBlocking {
        fun json(step: String, cls: String = "C", approval: String = "true", perAction: String = approval) =
            """{"name":"sandbox-bridge","version":1,"title":"Run sandbox command","class":"$cls","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":$approval,"per_action":$perAction},"inputs":{"message":{"type":"string","required":true,"max_length":100}},"steps":[$step],"verify":[{"manual":"done"}]}"""
        val valid = json("""{"sandbox_command":{"command":"faraday-phone recipe ping message={message}","timeout_ms":"60000"}}""")
        assertTrue("valid accepted: ${RecipeImport.validate(valid)}", RecipeImport.validate(valid) is RecipeImport.Validation.Accepted)
        for (bad in listOf(
            json("""{"sandbox_command":{"command":"ok"}}""", cls = "A", approval = "false"),
            json("""{"sandbox_command":{"command":"ok"}}""", cls = "B", approval = "false"),
            json("""{"sandbox_command":{"command":"ok"}}""", approval = "true", perAction = "false"),
            json("""{"sandbox_command":{"command":" "}}"""),
            json("""{"sandbox_command":{"command":"x"}}""".replace("\"command\":\"x\"", "\"command\":\"${"x".repeat(8001)}\"")),
            json("""{"sandbox_command":{"command":"x\u0001y"}}"""),
            json("""{"sandbox_command":{"command":"x","timeout_ms":"999"}}"""),
            json("""{"sandbox_command":{"command":"x","timeout_ms":"soon"}}"""),
            json("""{"sandbox_command":{"command":"x","timeout_ms":"600001"}}"""),
            json("""{"sandbox_command":{"command":"x","extra":"no"}}"""),
        )) assertTrue("bad rejected: $bad", RecipeImport.validate(bad) is RecipeImport.Validation.Rejected)
        listOf("not-an-integer", "600001").forEach { invalid ->
            val rejected = RecipeImport.validate(json(
                """{"sandbox_command":{"command":"x","timeout_ms":"$invalid"}}"""))
            assertTrue("invalid timeout rejected: $invalid; result=$rejected", rejected is RecipeImport.Validation.Rejected)
            val message = (rejected as RecipeImport.Validation.Rejected).errors.joinToString(" ")
            assertTrue("timeout error wording: $message", message.contains("timeout_ms must be an integer"))
            assertFalse("timeout error leaks exception type: $message", message.contains("PatternSyntaxException"))
        }
        val mixed = valid.replace("\"steps\":[", "\"steps\":[{\"send_message\":true},")
        assertTrue("mixed steps rejected: ${RecipeImport.validate(mixed)}", RecipeImport.validate(mixed) is RecipeImport.Validation.Rejected)
        val validRecipe = (RecipeImport.validate(valid) as RecipeImport.Validation.Accepted).recipe
        val mixedStepDiagnostics = RecipeValidator.validate(validRecipe.copy(
            steps = validRecipe.steps + RecipeStep("send_message", mapOf("surface" to "x"))
        ))
        assertTrue("mixed step diagnostics: $mixedStepDiagnostics", mixedStepDiagnostics.any { it.contains("cannot be mixed") })

        val recipe = validRecipe
        var approvedValues: Map<String, String>? = null
        val calls = mutableListOf<Pair<String, Long>>()
        val runner: (String, Long) -> SandboxStepResult = { command, timeout ->
            calls += command to timeout
            SandboxStepResult(0, "pong", false, null)
        }
        val gate = RecipeApprovalGate { _, values -> approvedValues = values; true }
        val result = RecipeExecutor(FakeDevice(), approvals = gate, registry = listOf(recipe), sandboxRunner = runner)
            .run(recipe.name, mapOf("message" to "bridge2418"))
        assertTrue("outcome: ${result.outcome}", result.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals("calls: $calls", listOf("faraday-phone recipe ping message=bridge2418" to 60000L), calls)
        assertEquals("approved command values: $approvedValues", "faraday-phone recipe ping message=bridge2418", approvedValues?.get("sandbox_command"))
        assertEquals("approved timeout values: $approvedValues", "60000", approvedValues?.get("sandbox_timeout_ms"))
        assertTrue("evidence: ${result.evidence}", result.evidence.none { it.contains("faraday-phone recipe ping") })

        val diagnostics = mutableListOf<String>()
        val internalFailure = RecipeExecutor(FakeDevice(),
            approvals = RecipeApprovalGate { _, _ -> true }, registry = listOf(recipe),
            evidenceSink = diagnostics::add,
            sandboxRunner = { _, _ -> throw IllegalStateException("sandbox adapter failed") })
            .run(recipe.name, mapOf("message" to "private command"))
        assertTrue("internal failure outcome: ${internalFailure.outcome}", internalFailure.outcome is RecipeOutcome.Failed)
        assertTrue("diagnostics: $diagnostics", diagnostics.any { it.contains("exception type=java.lang.IllegalStateException") &&
            it.contains("message=[masked len=22]") && it.contains("where=") &&
            it.contains("RecipeExecutor.dispatchImportedGroup") })
        assertFalse("raw exception message leaked in diagnostics: $diagnostics", diagnostics.any { it.contains("sandbox adapter failed") })
        assertFalse("private command leaked in diagnostics: $diagnostics", diagnostics.any { it.contains("private command") })
    }

    @Test fun invalidInputPatternIsAPlainImportError() {
        val json = """{"name":"bad-pattern","version":1,"title":"Bad pattern","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{"value":{"type":"string","required":false,"max_length":20,"pattern":"[","default":"x"}},"steps":[{"write_audit":true}],"verify":[{"manual":"done"}]}"""
        val result = RecipeImport.validate(json)
        assertTrue(result is RecipeImport.Validation.Rejected)
        val errors = (result as RecipeImport.Validation.Rejected).errors.joinToString(" ")
        assertTrue(errors.contains("pattern"))
        assertFalse(errors.contains("PatternSyntaxException"))
    }

    @Test fun sandboxCommandDeclineLockMissingRunnerAndFailuresAreContained() = runBlocking {
        val json = """{"name":"sandbox-result","version":1,"title":"Run sandbox command","class":"C","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":true,"per_action":true},"inputs":{},"steps":[{"sandbox_command":{"command":"faraday-phone recipe ping"}}],"verify":[{"manual":"done"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        var calls = 0
        val runner: (String, Long) -> SandboxStepResult = { _, _ -> calls++; SandboxStepResult(1, "Bearer abc123 token=secret faraday-phone recipe ping unknown-recipe", false, null) }
        val declined = RecipeExecutor(FakeDevice(), approvals = RecipeApprovalGate { _, _ -> false }, registry = listOf(recipe), sandboxRunner = runner).run(recipe.name, emptyMap())
        assertTrue(declined.outcome is RecipeOutcome.Declined)
        assertEquals(0, calls)
        var asked = false
        val locked = RecipeExecutor(FakeDevice(), approvals = RecipeApprovalGate { _, _ -> asked = true; true }, registry = listOf(recipe), sandboxRunner = runner, deviceLocked = { true }).run(recipe.name, emptyMap())
        assertTrue(locked.outcome is RecipeOutcome.Blocked)
        assertFalse(asked)
        val missing = RecipeExecutor(FakeDevice(), approvals = RecipeApprovalGate { _, _ -> true }, registry = listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(missing.outcome is RecipeOutcome.Blocked)
        val failed = RecipeExecutor(FakeDevice(), approvals = RecipeApprovalGate { _, _ -> true }, registry = listOf(recipe), sandboxRunner = runner).run(recipe.name, emptyMap())
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertTrue(failed.outcome.message.contains("exit=1"))
        assertTrue(failed.outcome.message.contains("unknown-recipe"))
        assertFalse(failed.outcome.message.contains("abc123"))
        assertFalse(failed.outcome.message.contains("secret"))
        assertFalse(failed.evidence.any { it.contains("faraday-phone recipe ping") })
        assertFalse(failed.evidence.any { it.contains("abc123") || it.contains("secret") })
        val longOutput = RecipeExecutor(FakeDevice(), approvals = RecipeApprovalGate { _, _ -> true }, registry = listOf(recipe), sandboxRunner = { _, _ -> SandboxStepResult(0, "x".repeat(2500), false, null) }).run(recipe.name, emptyMap())
        assertTrue(longOutput.outcome is RecipeOutcome.DispatchedUnverified)
        assertTrue(longOutput.outcome.message.substringAfter(" output=").length <= 2000)
        val bridgeOff = RecipeExecutor(FakeDevice(), approvals = RecipeApprovalGate { _, _ -> true }, registry = listOf(recipe), sandboxRunner = { _, _ -> SandboxStepResult(127, "faraday-phone: not found", false, null) }).run(recipe.name, emptyMap())
        assertTrue(bridgeOff.outcome is RecipeOutcome.Failed)
        assertTrue(bridgeOff.outcome.message.contains("faraday-phone: not found"))
    }

    @Test fun spotifyChipClickNamesRemainAcceptedExactText() {
        val json="""{"name":"spotify-chip","version":1,"title":"Spotify chip","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"click_text":{"surface":"com.spotify.music","text":"Episodes"}}],"verify":[{"manual":"read result"}]}"""
        assertTrue(RecipeImport.validate(json) is RecipeImport.Validation.Accepted)
    }

    @Test fun importsAcceptGeneralPackageSurfacesButKeepSendFence() {
        fun recipe(step: String, inputs: String = "") = """{"name":"surface-check","version":1,"title":"Surface check","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{$inputs},"steps":[$step],"verify":[{"manual":"read result"}]}"""
        val notes = "com.samsung.android.app.notes"
        listOf(
            """{"type_text":{"surface":"$notes","text":"hello"}}""",
            """{"focus_field":{"surface":"$notes"}}""",
            """{"press_back":{"surface":"$notes"}}""",
            """{"click_text":{"surface":"$notes","text":"Save"}}""",
            """{"launch_app":"$notes"}""",
            """{"intent_view":{"package":"$notes","uri":"https://example.com"}}""",
        ).forEach { assertTrue(RecipeImport.validate(recipe(it)) is RecipeImport.Validation.Accepted) }
        assertTrue(RecipeImport.validate(recipe("""{"launch_app":"bad-package"}""")).let { it is RecipeImport.Validation.Rejected })

        val sendInputs = """"surface":{"type":"string","required":true,"max_length":100,"enum":["com.spotify.music"]},"recipient":{"type":"string","required":true,"max_length":100},"text":{"type":"string","required":true,"max_length":100},"dedupe_key":{"type":"string","required":true,"max_length":100}"""
        val send = recipe("""{"send_message":{"surface":"{surface}","recipient":"{recipient}","text":"{text}","dedupe_key":"{dedupe_key}"}}""", sendInputs)
            .replace("\"class\":\"B\"", "\"class\":\"C\"")
            .replace("\"required\":false,\"per_action\":false", "\"required\":true,\"per_action\":true")
        assertTrue(RecipeImport.validate(send) is RecipeImport.Validation.Rejected)
    }

    @Test fun importedGeneralSurfaceActionsRequireMatchingForeground() = runBlocking {
        val surface = "com.samsung.android.app.notes"
        suspend fun execute(type: String, matching: Boolean): RecipeRunResult {
            val device = FakeDevice().apply {
                foreground = if (matching) surface else "com.android.launcher"
                nodes = listOf(node("Save", flags = setOf("clickable")), node("", flags = setOf("editable")))
            }
            val fields = when (type) {
                "click_text" -> mapOf("surface" to surface, "text" to "Save")
                "type_text" -> mapOf("surface" to surface, "text" to "hello")
                else -> mapOf("surface" to surface)
            }
            val recipe = Recipe("surface-action", 1, "Surface action", RecipeClass.B, RecipeStatus.DRAFT,
                RecipeIdempotency.SAFE_TO_REPEAT, RecipeOnFailure.ESCALATE, false, false, emptyList(),
                steps = listOf(RecipeStep(type, fields)),
                verify = listOf(RecipeVerify("manual", "done")), source = "imported")
            return RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
        }
        for (type in listOf("type_text", "focus_field", "press_back", "click_text")) {
            assertTrue("$type should run on matching package", execute(type, true).outcome !is RecipeOutcome.Blocked && execute(type, true).outcome !is RecipeOutcome.Failed)
            assertTrue("$type should fail on foreground mismatch", execute(type, false).outcome is RecipeOutcome.Failed)
        }
    }

    @Test fun importedUiClickPollsPastTransientForeground() = runBlocking {
        val json="""{"name":"spotify-poll","version":1,"title":"Spotify poll","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click":{"target":"spotify-playlist-play-button"}}],"verify":[{"manual":"read result"}]}"""
        val recipe=(RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val d=FakeDevice().apply{foreground="com.spotify.music";observationForegrounds=listOf("com.android.systemui","com.spotify.music");nodes=listOf(node("Play playlist",flags=setOf("clickable"),bounds=RecipeBounds(700,500,900,700)))}
        val result=RecipeExecutor(d,sleeper={},registry=listOf(recipe)).run(recipe.name,emptyMap())
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified);assertEquals(2,d.observeCount);assertTrue(d.tappedTexts.contains("Play playlist"))
    }

    @Test fun importedUiClickFailsWhenForegroundNeverLeavesSystemUi() = runBlocking {
        val json="""{"name":"spotify-poll-fail","version":1,"title":"Spotify poll failure","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click":{"target":"spotify-playlist-play-button"}}],"verify":[{"manual":"read result"}]}"""
        val recipe=(RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val d=FakeDevice().apply {
            foreground="com.android.systemui"
            observationForegrounds=List(6) { "com.android.systemui" }
            nodes=listOf(node("Play playlist",flags=setOf("clickable"),bounds=RecipeBounds(700,500,900,700)))
        }
        val result=RecipeExecutor(d,sleeper={},registry=listOf(recipe)).run(recipe.name,emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertTrue(result.outcome.message.contains("com.android.systemui"))
        assertTrue(d.tappedTexts.isEmpty())
    }

    @Test fun operatedSpotifyAddTextAnchorsTapDerivedRowPointOnce() = runBlocking {
        val json = """{"name":"spotify-row","version":1,"title":"Spotify row","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{"query":{"type":"string","required":true,"max_length":80}},"steps":[{"ui_click":{"target":"spotify-first-result-row"}}],"verify":[{"manual":"read result"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val bounds = RecipeBounds(842, 293, 950, 419)
        val d = FakeDevice().apply {
            foreground = "com.spotify.music"
            nodes = listOf(
                node("", flags = setOf("editable", "focused"), bounds = RecipeBounds(100, 100, 700, 280)),
                node("Add Example Playlist to My Library", flags = setOf("clickable"), bounds = bounds),
                node(null, flags = setOf("clickable"), cls = "android.view.View", bounds = RecipeBounds(20, 900, 1000, 1000)),
                node("Play", flags = setOf("clickable"), bounds = RecipeBounds(500, 900, 600, 950)),
            )
            observationForegrounds = listOf("com.spotify.music", "com.spotify.music", "com.spotify.music")
        }
        val result = RecipeExecutor(d, sleeper = {}, registry = listOf(recipe)).run(recipe.name, mapOf("query" to "Example"))
        assertEquals(listOf(421 to 356), d.pointTaps)
        assertTrue(result.outcome is RecipeOutcome.Verified)
    }

    @Test fun spotifyAddButtonViewIdAnchorStillWorksAndRejectsUnsafeRegions() = runBlocking {
        val json = """{"name":"spotify-row-id","version":1,"title":"Spotify row","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click":{"target":"spotify-first-result-row"}}],"verify":[{"manual":"read result"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        suspend fun run(nodes: List<RecipeNode>): FakeDevice {
            val d = FakeDevice().apply { foreground = "com.spotify.music"; this.nodes = nodes }
            RecipeExecutor(d, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
            return d
        }
        val editor = node("", flags = setOf("editable"), bounds = RecipeBounds(100, 100, 700, 280))
        val safe = run(listOf(editor, node("Add", flags = setOf("clickable"), viewId = "com.spotify:id/add_button", bounds = RecipeBounds(842, 293, 950, 419)), node(null, flags = setOf("clickable"), bounds = RecipeBounds(20, 900, 1000, 1000))))
        assertEquals(listOf(421 to 356), safe.pointTaps)
        val unsafe = run(listOf(editor,
            node("Add First to My Library", flags = setOf("clickable"), bounds = RecipeBounds(842, 200, 950, 260)),
            node("Add Player to My Library", flags = setOf("clickable", "focused"), bounds = RecipeBounds(842, 800, 950, 860))))
        assertTrue(unsafe.pointTaps.isEmpty())
        val noAnchor = run(listOf(
            node("Add Orphan to My Library", flags = setOf("clickable"), bounds = RecipeBounds(842, 293, 950, 419)),
            node(null, flags = setOf("clickable"), bounds = RecipeBounds(20, 900, 1000, 1000))))
        assertTrue(noAnchor.pointTaps.isEmpty())
    }

    @Test fun spotifyPlaylistDeeplinkUiClickIsFencedAndVerified() = runBlocking {
        val id = "0123456789ABCDEFGHIJKL"
        fun imported(playlist: String) = (RecipeImport.validate("""{"name":"spotify-link","version":1,"title":"Spotify link","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click":{"target":"spotify-playlist-deeplink","playlist":"$playlist"}}],"verify":[{"manual":"read result"}]}""") as RecipeImport.Validation.Accepted).recipe
        val accepted = imported("https://open.spotify.com/playlist/$id?si=test")
        val d = FakeDevice().apply { nodes = listOf(node("Play playlist", flags = setOf("clickable"), bounds = RecipeBounds(200, 300, 500, 360))) }
        val result = RecipeExecutor(d, sleeper = {}, registry = listOf(accepted)).run(accepted.name, emptyMap())
        assertEquals(listOf("spotify:playlist:$id"), d.intentUris)
        assertTrue(result.outcome is RecipeOutcome.Verified)
        val invalid = imported("https://open.spotify.com/album/$id")
        val badDevice = FakeDevice()
        assertTrue(RecipeExecutor(badDevice, sleeper = {}, registry = listOf(invalid)).run(invalid.name, emptyMap()).outcome is RecipeOutcome.Blocked)
        assertTrue(badDevice.intentUris.isEmpty())
        val targetJson = """{"name":"spotify-target","version":1,"title":"Spotify target","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"ui_click":{"target":"spotify-playlist-deeplink","playlist":"$id"}}],"verify":[{"manual":"read result"}]}"""
        assertTrue(RecipeImport.validate(targetJson) is RecipeImport.Validation.Accepted)
        assertTrue(RecipeImport.validate(targetJson.replace("spotify-playlist-deeplink", "arbitrary-node")) is RecipeImport.Validation.Rejected)
    }

    @Test fun importedRecipeInterpreterRunsTorchAndWaitSteps() = runBlocking {
        val json = """
            {"name":"imported-torch","version":1,"title":"Imported torch",
             "class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate",
             "approval":{"required":false,"per_action":false},
             "inputs":{"state":{"type":"string","required":true,"max_length":6,"enum":["on","off"]}},
             "steps":[{"torch":"{state}"},{"wait_seconds":0}],
             "verify":[{"manual":"Torch readback"}]}
        """.trimIndent()
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice()
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe))
            .run(recipe.name, mapOf("state" to "on"))
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertTrue(device.torch)
        assertTrue(result.evidence.any { "imported_step=0" in it })
    }

    @Test fun importVersionAllowsEqualOrHigherAndRejectsDowngrade() {
        assertEquals(null, recipeImportVersionError("x", 4, 4, 3))
        assertEquals(null, recipeImportVersionError("x", 5, 4, 4))
        assertTrue(recipeImportVersionError("x", 3, 4, 2)!!.contains("below active version 4"))
    }

    @Test fun inputValidationRejectsUnknownMissingEnumAndControlChars() {
        val openApp = RecipeRegistry.find("open-app")!!
        assertTrue(RecipeInputs.validate(openApp, mapOf("app" to "dialer")) is RecipeInputValidation.Rejected)
        assertTrue(RecipeInputs.validate(openApp, emptyMap()) is RecipeInputValidation.Rejected)
        assertTrue(RecipeInputs.validate(openApp, mapOf("app" to "clock", "extra" to "x"))
            is RecipeInputValidation.Rejected)
        val yt = RecipeRegistry.find("youtube-search")!!
        assertTrue(RecipeInputs.validate(yt, mapOf("query" to "a\u0007b")) is RecipeInputValidation.Rejected)
        val valid = RecipeInputs.validate(openApp, mapOf("app" to "clock"))
        assertTrue(valid is RecipeInputValidation.Valid)
        assertEquals("com.sec.android.app.clockpackage",
            (valid as RecipeInputValidation.Valid).derived["package"])
    }

    @Test fun toolDefinitionsAreGeneratedFromRegistry() {
        val tool = RecipeToolDefinitions.catalogTool()
        assertEquals("run_recipe", tool.name)
        assertTrue(tool.description.contains("send-message"))
        assertTrue(tool.description.contains("exact approval"))
        val pattern = Regex(RecipeToolDefinitions.recipePattern())
        assertTrue(pattern.matches("play-music"))
        assertFalse(pattern.matches("delete-everything"))
        assertTrue(tool.schemaJson().contains("run_recipe"))
    }

    // -- simple recipes ------------------------------------------------------

    @Test fun openAppVerifiesForeground() = runBlocking {
        val device = FakeDevice()
        val result = executor(device).run("open-app", mapOf("app" to "clock"))
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals(listOf("com.sec.android.app.clockpackage"), device.launched)
    }

    @Test fun openAppAcceptsArbitraryValidPackage() = runBlocking {
        val device = FakeDevice()
        val result = executor(device).run("open-app", mapOf("app" to "com.samsung.android.app.notes"))
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals(listOf("com.samsung.android.app.notes"), device.launched)
    }

    @Test fun openAppRejectsInvalidPackageInput() = runBlocking {
        val result = executor(FakeDevice()).run("open-app", mapOf("app" to "dialer"))
        assertTrue(result.outcome is RecipeOutcome.Failed)
    }

    @Test fun youtubeSearchVerifiesResults() = runBlocking {
        val device = FakeDevice()
        device.nodes = listOf(node("lofi beats to relax to"), node("Search"))
        val result = executor(device).run("youtube-search", mapOf("query" to "lofi beats"))
        assertTrue(result.outcome is RecipeOutcome.Verified)
    }

    @Test fun youtubeSearchWaitsForResultsAfterForeground() = runBlocking {
        val device = FakeDevice()
        device.nodes = listOf(node("Loading"))
        device.onObserve = {
            if (device.observeCount >= 4) device.nodes = listOf(node("lofi beats official video"))
        }
        val result = executor(device).run("youtube-search", mapOf("query" to "lofi beats"))
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals(1, device.intentUris.size)
        assertTrue(result.evidence.any { "youtube_search foreground_verified=true results_visible=true" in it })
    }

    @Test fun youtubeSearchForegroundWithoutReadableResultsIsUnverified() = runBlocking {
        val device = FakeDevice().apply { nodes = listOf(node("Loading")) }
        val result = executor(device).run("youtube-search", mapOf("query" to "lofi beats"))
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(1, device.intentUris.size)
        assertTrue(result.evidence.any { "youtube_search foreground_verified=true results_visible=false" in it })
    }

    @Test fun flashlightReadbackVerifiesAndUnverifiedIsHonest() = runBlocking {
        val device = FakeDevice()
        val on = executor(device).run("flashlight", mapOf("state" to "on"))
        assertTrue(on.outcome is RecipeOutcome.Verified)
        assertEquals("Flashlight is now on.", (on.outcome as RecipeOutcome.Verified).message)
        assertFalse((on.outcome as RecipeOutcome.Verified).message.contains("read back"))
        device.torchReadback = false
        val unverified = executor(device).run("flashlight", mapOf("state" to "off"))
        assertTrue(unverified.outcome is RecipeOutcome.DispatchedUnverified)
    }

    @Test fun volumeStepVerifiesMovementAndBound() = runBlocking {
        val device = FakeDevice()
        assertTrue(executor(device).run("volume-step", mapOf("direction" to "up")).outcome
            is RecipeOutcome.Verified)
        device.volume = device.volumeCap
        val atBound = executor(device).run("volume-step", mapOf("direction" to "up"))
        assertTrue(atBound.outcome is RecipeOutcome.Verified)
        assertTrue(atBound.outcome.message.contains("limit"))
    }

    @Test fun volumeStepPollsStaleReadbackAndFailsWhenUnmoved() = runBlocking {
        val delayed = FakeDevice().apply { scriptedVolumeLevels = mutableListOf(5, 5, 6) }
        val moved = executor(delayed).run("volume-step", mapOf("direction" to "up"))
        assertTrue(moved.outcome is RecipeOutcome.Verified)
        assertTrue(moved.outcome.message.contains("5 to 6"))

        val stuck = FakeDevice().apply { volume = 5; volumeStepMoves = false }
        val failed = executor(stuck).run("volume-step", mapOf("direction" to "up"))
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertTrue(failed.outcome.message.contains("stayed at 5"))
    }

    @Test fun brightnessBlockedWithoutWriteSettings() = runBlocking {
        val device = FakeDevice().apply { writeSettings = false }
        val result = executor(device).run("brightness", mapOf("level" to "75"))
        assertTrue(result.outcome is RecipeOutcome.Blocked)
        assertTrue(result.outcome.message.contains("Modify system settings"))
        val ok = executor(FakeDevice()).run("brightness", mapOf("level" to "75"))
        assertTrue(ok.outcome is RecipeOutcome.Verified)
        for (level in listOf("5", "0", "100"))
            assertTrue("$level should be accepted", executor(FakeDevice()).run("brightness", mapOf("level" to level)).outcome is RecipeOutcome.Verified)
        for (level in listOf("101", "-1", "abc", "5.5")) {
            val badLevel = executor(FakeDevice()).run("brightness", mapOf("level" to level))
            assertTrue("$level should be blocked", badLevel.outcome is RecipeOutcome.Blocked)
            assertTrue(badLevel.outcome.message.contains("integer from 0 to 100"))
        }
    }

    @Test fun importedTimerAndAlarmStepsDispatchTypedAlarmClockIntents() = runBlocking {
        val timerJson = """{"name":"import-timer","version":1,"title":"Timer","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{"seconds":{"type":"integer","required":true,"min":1,"max":86400},"label":{"type":"string","required":false}},"steps":[{"set_timer":"{seconds}","label":"{label}"}],"verify":[{"manual":"timer"}]}"""
        val alarmJson = """{"name":"import-alarm","version":1,"title":"Alarm","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{"hour":{"type":"integer","required":true,"min":0,"max":23},"minute":{"type":"integer","required":true,"min":0,"max":59}},"steps":[{"set_alarm":"{hour}:{minute}"}],"verify":[{"manual":"alarm"}]}"""
        fun importedRecipe(json: String): Recipe {
            val result = RecipeImport.validate(json)
            assertTrue("recipe import rejected: ${(result as? RecipeImport.Validation.Rejected)?.errors}", result is RecipeImport.Validation.Accepted)
            return (result as RecipeImport.Validation.Accepted).recipe
        }
        val timer = importedRecipe(timerJson)
        val alarm = importedRecipe(alarmJson)
        val d = FakeDevice()
        val timerResult = RecipeExecutor(d, sleeper = {}, registry = listOf(timer)).run(timer.name, mapOf("seconds" to "90", "label" to "Tea"))
        assertTrue(timerResult.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals("android.intent.action.SET_TIMER", d.intents.last().first)
        assertEquals("\u00013:90", d.intentExtras.last()["android.intent.extra.alarm.LENGTH"])
        assertEquals("\u00012:false", d.intentExtras.last()["android.intent.extra.alarm.SKIP_UI"])
        assertEquals("Tea", d.intentExtras.last()["android.intent.extra.alarm.MESSAGE"])
        val alarmResult = RecipeExecutor(d, sleeper = {}, registry = listOf(alarm)).run(alarm.name, mapOf("hour" to "7", "minute" to "30"))
        assertTrue(alarmResult.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals("android.intent.action.SET_ALARM", d.intents.last().first)
        assertEquals("\u00013:7", d.intentExtras.last()["android.intent.extra.alarm.HOUR"])
        assertEquals("\u00013:30", d.intentExtras.last()["android.intent.extra.alarm.MINUTES"])
    }

    @Test fun importedTimerAndAlarmRejectOutOfRangeValues() = runBlocking {
        val timerJson = """{"name":"import-timer-range","version":1,"title":"Timer","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"set_timer":90000}],"verify":[{"manual":"timer"}]}"""
        val alarmJson = """{"name":"import-alarm-range","version":1,"title":"Alarm","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"set_alarm":"24:00"}],"verify":[{"manual":"alarm"}]}"""
        assertTrue(RecipeImport.validate(timerJson) is RecipeImport.Validation.Rejected)
        assertTrue(RecipeImport.validate(alarmJson) is RecipeImport.Validation.Rejected)
    }

    @Test fun malformedRecipeJsonIsRejectedWithoutThrowing() {
        val base = """{"name":"x","version":1,"title":"X","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[%s],"verify":[{"manual":"ok"}]}"""
        val badSteps = listOf("""{"set_alarm":{"time":{}}}""", """{"toast":"x","go_home":true,"torch":true}""",
            """{"toast":"x","go_home":true}""", """{"steps":null}""", """"oops""", """null""",
            """{"toast":null}""", """{"toast":{"text":null}}""", """{"set_alarm":{"time":"7:30","label":[]}}""",
            """{"set_alarm":{"time":"7:30","label":{}}}""")
        for (step in badSteps) {
            val result = RecipeJson.parse(base.format(step))
            assertTrue("$step should reject", result is RecipeJson.Result.Rejected)
            assertTrue(RecipeImport.validate(base.format(step)) is RecipeImport.Validation.Rejected)
        }
        for (field in listOf("\"steps\":{}", "\"steps\":\"bad\"", "\"inputs\":[]", "\"version\":{}")) {
            val altered = base.replace("\"inputs\":{}", if (field.startsWith("\"inputs")) field else "\"inputs\":{}")
                .replace("\"steps\":[%s]", if (field.startsWith("\"steps")) field else "\"steps\":[{\"toast\":\"ok\"}]")
                .replace("\"version\":1", if (field.startsWith("\"version")) field else "\"version\":1")
            assertTrue(RecipeJson.parse(altered) is RecipeJson.Result.Rejected)
        }
    }

    @Test fun canonicalAlarmAndTimerLabelsAndLegacyAlarmLabelAreAccepted() = runBlocking {
        fun json(step: String) = """{"name":"label-recipe","version":1,"title":"Label","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{"hour":{"type":"integer","required":true,"min":0,"max":23},"minute":{"type":"integer","required":true,"min":0,"max":59},"seconds":{"type":"integer","required":true,"min":1,"max":86400},"label":{"type":"string","required":true}},"steps":[$step],"verify":[{"manual":"ok"}]}"""
        val shapes = listOf("""{"set_alarm":{"time":"{hour}:{minute}","label":"{label}"}}""",
            """{"set_timer":{"seconds":"{seconds}","label":"{label}"}}""",
            """{"set_alarm":"{hour}:{minute}"}""", """{"set_timer":"{seconds}"}""",
            """{"set_alarm":"{hour}:{minute}","label":"{label}"}""",
            """{"set_timer":"{seconds}","label":"{label}"}""")
        val recipes = shapes.mapIndexed { i, shape ->
            val wrapped = json(shape).replace("label-recipe", "label-recipe-$i")
            val result = RecipeImport.validate(wrapped)
            assertTrue("$shape rejected: ${(result as? RecipeImport.Validation.Rejected)?.errors}", result is RecipeImport.Validation.Accepted)
            (result as RecipeImport.Validation.Accepted).recipe
        }
        val device = FakeDevice()
        val alarm = recipes.first()
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(alarm)).run(alarm.name,
            mapOf("hour" to "7", "minute" to "30", "seconds" to "60", "label" to "Wake"))
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals("Wake", device.intentExtras.last()["android.intent.extra.alarm.MESSAGE"])
    }

    @Test fun importedThrowingStepStopsAndExecutorCanRunAgain() = runBlocking {
        val json = """{"name":"throwing-step","version":1,"title":"Throw","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"toast":{"text":"first"}},{"go_home":true}],"verify":[{"manual":"ok"}]}"""
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice()
        val executor = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe))
        for (failure in listOf(RuntimeException(), AssertionError())) {
            device.toastFailure = failure
            val result = executor.run(recipe.name, emptyMap())
            assertTrue(result.outcome is RecipeOutcome.Failed)
            assertTrue(result.outcome.message.contains("step 0 (toast)"))
            assertTrue(result.outcome.message.contains(failure.javaClass.simpleName))
            assertTrue(result.evidence.any { it.contains("exception=${failure.javaClass.simpleName}") })
            assertTrue(device.globalActions.isEmpty())
        }
        device.toastFailure = null
        val cleanRun = executor.run(recipe.name, emptyMap()).outcome
        assertTrue(cleanRun is RecipeOutcome.Verified || cleanRun is RecipeOutcome.DispatchedUnverified)
    }

    @Test fun goHomeAndMediaControlAreHonest() = runBlocking {
        assertTrue(executor(FakeDevice()).run("go-home", emptyMap()).outcome is RecipeOutcome.Verified)
        val media = executor(FakeDevice()).run("media-control", mapOf("command" to "Play"))
        assertTrue(media.outcome is RecipeOutcome.DispatchedUnverified)
    }

    // -- play-music composite -------------------------------------------------

    @Test fun playMusicDeepLinksClicksFirstResultThenPlayPlaylistOnce() = runBlocking {
        val device = FakeDevice()
        // Search screen: field holds the query, chips sit below it, then
        // result rows. The first row must win by bounds, never the field.
        device.onIntentView = { _, _ ->
            device.nodes = listOf(
                node("lofi beats", flags = setOf("editable", "clickable"),
                    cls = "android.widget.EditText", bounds = RecipeBounds(0, 100, 900, 200)),
                node("All", flags = setOf("clickable"), bounds = RecipeBounds(0, 220, 200, 300)),
                node("Songs", flags = setOf("clickable"), bounds = RecipeBounds(220, 220, 420, 300)),
                node("Playlists", flags = setOf("clickable"), bounds = RecipeBounds(420, 220, 620, 300)),
                node("Item added", flags = setOf("clickable"), viewId = "com.spotify:id/add_to_button",
                    bounds = RecipeBounds(620, 850, 820, 930)),
                node("lofi beats radio", flags = setOf("clickable"), bounds = RecipeBounds(0, 340, 900, 460)),
                node("another playlist", flags = setOf("clickable"), bounds = RecipeBounds(0, 480, 900, 600)),
            )
        }
        device.onTapText = { text ->
            if (text == "lofi beats radio") {
                device.nodes = listOf(
                    node("lofi beats radio"),
                    node("Play playlist", flags = setOf("clickable"), bounds = RecipeBounds(700, 500, 900, 700)),
                )
            }
        }
        val result = executor(device).run("play-music", mapOf("query" to "lofi beats"))
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(listOf("com.spotify.music"), device.launched)
        assertEquals(listOf(RecipeKey.BACK), device.keys)
        assertEquals(listOf("https://open.spotify.com/search/lofi%20beats"), device.intentUris)
        assertEquals(listOf("lofi beats radio", "Play playlist"), device.tappedTexts)
        assertTrue(result.evidence.any { "text=Item added" in it && "rejected:library_control" in it })
        assertTrue(result.evidence.any { "text=Playlists" in it && "rejected:chrome" in it })
        // No trailing media Play: it would resume the old queue on a miss.
        assertTrue(device.mediaCommands.isEmpty())
    }

    @Test fun playMusicWithoutEditorUsesQueryAnchorAndRejectsPlayerBar() = runBlocking {
        val device = FakeDevice()
        device.onIntentView = { _, _ ->
            device.nodes = listOf(
                node("lofi beats", bounds = RecipeBounds(0, 80, 900, 150)),
                node("All", flags = setOf("clickable"), bounds = RecipeBounds(0, 170, 200, 230)),
                node("Songs", flags = setOf("clickable"), bounds = RecipeBounds(220, 170, 420, 230)),
                node("lofi beats radio", flags = setOf("clickable"), bounds = RecipeBounds(0, 300, 900, 420)),
                node("Connect to a device", flags = setOf("clickable"), bounds = RecipeBounds(0, 900, 900, 1000)),
                node("Now playing", flags = setOf("clickable"), viewId = "mini_player",
                    bounds = RecipeBounds(0, 820, 900, 890)),
            )
        }
        device.onTapText = { text ->
            if (text == "lofi beats radio") device.nodes = listOf(
                node("Play playlist", flags = setOf("clickable"), bounds = RecipeBounds(700, 500, 900, 700)),
            )
        }
        val result = executor(device).run("play-music", mapOf("query" to "lofi beats"))
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(listOf("lofi beats radio", "Play playlist"), device.tappedTexts)
        assertFalse("Connect to a device" in device.tappedTexts)
        assertTrue(result.evidence.any { "anchor=query" in it && "chosen=[masked len=10] radio" in it })
        assertFalse(result.evidence.joinToString("\n").contains("lofi beats"))
        assertTrue(result.evidence.any { "text=Connect to a device" in it && "rejected:player_bar" in it })
    }

    @Test fun playMusicWithoutEditorOrQueryAnchorStillFindsResult() = runBlocking {
        val device = FakeDevice()
        device.onIntentView = { _, _ ->
            device.nodes = listOf(
                node("Search", flags = setOf("clickable"), bounds = RecipeBounds(0, 50, 900, 110)),
                node("All", flags = setOf("clickable"), bounds = RecipeBounds(0, 150, 200, 210)),
                node("Connect to a device", flags = setOf("clickable"), bounds = RecipeBounds(0, 900, 900, 1000)),
                node("lofi mix", flags = setOf("clickable"), bounds = RecipeBounds(0, 300, 900, 420)),
            )
        }
        val result = executor(device).run("play-music", mapOf("query" to "lofi"))
        assertEquals(listOf("lofi mix"), device.tappedTexts)
        assertTrue(result.evidence.any { "anchor=none" in it })
    }

    @Test fun spotifyResultUsesQueryIdentityAndDuplicateRowsFailWithoutSyntheticTap() = runBlocking {
        suspend fun runWith(nodes: List<RecipeNode>): Pair<FakeDevice, RecipeRunResult> {
            val device = FakeDevice()
            device.onIntentView = { _, _ -> device.nodes = nodes }
            val result = executor(device).run("play-music", mapOf("query" to "lofi"))
            return device to result
        }

        val (anchored, anchoredResult) = runWith(listOf(
            node("lofi", bounds = RecipeBounds(0, 100, 500, 150)),
            node("Chill Mix", flags = setOf("clickable"), bounds = RecipeBounds(0, 200, 700, 326)),
            node("lofi beats radio", flags = setOf("clickable"), bounds = RecipeBounds(0, 390, 700, 516)),
            node("Add first to My Library", flags = setOf("clickable"),
                viewId = "com.spotify.music:id/add_button", bounds = RecipeBounds(842, 200, 900, 326)),
        ))
        assertEquals(listOf("lofi beats radio"), anchored.tappedTexts)
        assertTrue(anchored.pointTaps.isEmpty())
        assertTrue(anchoredResult.evidence.any { "chosen=[masked len=4] beats radio" in it })
        assertFalse(anchoredResult.evidence.joinToString("\n").contains("lofi beats"))

        val (rejected, rejectedResult) = runWith(listOf(
            node("lofi", bounds = RecipeBounds(0, 300, 500, 350)),
            node("Add above", flags = setOf("clickable"), viewId = "com.spotify.music:id/add_button",
                bounds = RecipeBounds(842, 200, 900, 260)),
            node("Add below", flags = setOf("clickable"), viewId = "com.spotify.music:id/add_button",
                bounds = RecipeBounds(842, 790, 900, 850)),
            node("Player", viewId = "com.spotify.music:id/now_playing_bar_layout",
                bounds = RecipeBounds(0, 900, 900, 1000)),
        ))
        assertTrue(rejected.pointTaps.isEmpty())
        assertTrue(rejectedResult.outcome is RecipeOutcome.Failed)

        val (ambiguous, ambiguousResult) = runWith(listOf(
            node("lofi", bounds = RecipeBounds(0, 100, 500, 150)),
            node("lofi radio", flags = setOf("clickable"), bounds = RecipeBounds(0, 200, 700, 326)),
            node("lofi radio", flags = setOf("clickable"), bounds = RecipeBounds(0, 390, 700, 516)),
            node("Add first to My Library", flags = setOf("clickable"),
                viewId = "com.spotify.music:id/add_button", bounds = RecipeBounds(842, 200, 900, 326)),
            node("Player", bounds = RecipeBounds(0, 900, 900, 1000)),
        ))
        assertTrue(ambiguous.tappedTexts.isEmpty())
        assertTrue(ambiguous.pointTaps.isEmpty())
        assertTrue(ambiguousResult.outcome is RecipeOutcome.Failed)
        assertTrue(ambiguousResult.evidence.any { "verdict=ambiguous" in it })
    }

    @Test fun importedPlayMusicShapeClicksResultAndPlaylistOnceWithoutEditor() = runBlocking {
        val json = """
            {"name":"play-music-shape","version":1,"title":"Imported Spotify search",
             "class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate",
             "approval":{"required":false,"per_action":false},
             "inputs":{"query":{"type":"string","required":true,"max_length":100}},
             "derived_inputs":{"query_urlencoded":{"from":"query","transform":"url_encode"}},
             "steps":[{"launch_app":"spotify"},
               {"intent_view":{"package":"com.spotify.music","uri":"https://open.spotify.com/search/{query_urlencoded}"}},
               {"ui_click":{"target":"spotify-first-result-row","exclude_text_prefixes":"Sponsored"}},
               {"ui_click":{"target":"spotify-playlist-play-button"}}],
             "verify":[{"manual":"Check that playback changed as requested"}]}
        """.trimIndent()
        val recipe = (RecipeImport.validate(json) as RecipeImport.Validation.Accepted).recipe
        val device = FakeDevice()
        device.onIntentView = { _, _ ->
            device.nodes = listOf(
                node("lofi beats", bounds = RecipeBounds(0, 80, 900, 150)),
                node("Sponsored track", flags = setOf("clickable"), bounds = RecipeBounds(0, 220, 900, 280)),
                node("lofi beats radio", flags = setOf("clickable"), bounds = RecipeBounds(0, 320, 900, 440)),
            )
        }
        device.onTapText = { text ->
            if (text == "lofi beats radio") device.nodes = listOf(
                node("Play playlist", flags = setOf("clickable"), bounds = RecipeBounds(700, 500, 900, 700)),
            )
        }
        val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe))
            .run(recipe.name, mapOf("query" to "lofi beats"))
        assertEquals(listOf("lofi beats radio", "Play playlist"), device.tappedTexts)
        assertTrue(result.evidence.any { "anchor=query" in it })
        assertEquals(1, device.tappedTexts.count { it == "lofi beats radio" })
        assertEquals(1, device.tappedTexts.count { it == "Play playlist" })
    }

    @Test fun playMusicFailsBeforePlayWhenResultsNeverReadable() = runBlocking {
        val device = FakeDevice()
        device.onIntentView = { _, _ -> device.nodes = emptyList() }
        val result = executor(device).run("play-music", mapOf("query" to "lofi"))
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertTrue(device.tappedTexts.isEmpty())
        assertTrue(device.mediaCommands.isEmpty())
    }

    @Test fun playMusicWithoutPlayPlaylistNeverSendsMediaPlay() = runBlocking {
        val device = FakeDevice()
        device.onIntentView = { _, _ ->
            device.nodes = listOf(
                node("lofi", flags = setOf("editable"), cls = "android.widget.EditText",
                    bounds = RecipeBounds(0, 100, 900, 200)),
                node("lofi mix", flags = setOf("clickable"), bounds = RecipeBounds(0, 300, 900, 420)),
            )
        }
        device.onTapText = { device.nodes = listOf(node("lofi mix")) }
        val result = executor(device).run("play-music", mapOf("query" to "lofi"))
        assertTrue(result.outcome is RecipeOutcome.DispatchedUnverified)
        assertEquals(listOf("lofi mix"), device.tappedTexts)
        assertTrue(device.mediaCommands.isEmpty())
    }

    // -- send-message class C ---------------------------------------------------

    private fun messengerDevice(): FakeDevice {
        val device = FakeDevice()
        device.nodes = listOf(
            node("Andrea", viewId = "title"),
            node("Message", flags = setOf("editable"), cls = "android.widget.EditText"),
            node("Send", flags = setOf("clickable")),
        )
        device.onType = {
            device.nodes = listOf(
                node("Andrea", viewId = "title"),
                node(device.editorText, flags = setOf("editable"), cls = "android.widget.EditText"),
                node("Send", flags = setOf("clickable")),
            )
        }
        device.onSend = {
            device.fingerprint = "fp2"
            device.nodes = listOf(
                node("Andrea", viewId = "title"),
                node(device.editorText, flags = emptySet()),
                node("Message", flags = setOf("editable"), cls = "android.widget.EditText"),
                node("Send", flags = setOf("clickable")),
            )
        }
        return device
    }

    private fun sendSlots(key: String = "k1") = mapOf(
        "recipient" to "Andrea", "text" to "test from the recipe engine",
        "surface" to "com.facebook.orca", "dedupe_key" to key)

    private fun rowDevice(vararg rows: RecipeNode): FakeDevice = FakeDevice().apply {
        foreground = "com.facebook.orca"
        nodes = rows.toList()
        onTapIdentity = {
            nodes = listOf(
                node("Andrea Battles", flags=setOf("clickable")),
                node("Message", flags=setOf("editable"), cls="android.widget.EditText", hintText="Message"),
            )
        }
        onType = {
            nodes = listOf(
                node("Andrea Battles", flags=setOf("clickable")),
                node(editorText, flags=setOf("editable"), cls="android.widget.EditText", hintText="Message"),
            )
        }
        onSend = {
            fingerprint = "fp2"
            nodes = listOf(
                node("Andrea Battles", flags=setOf("clickable")), node(editorText),
                node("Message", flags=setOf("editable"), cls="android.widget.EditText", hintText="Message"),
            )
        }
    }

    @Test fun sendMessageFindsIdentityByExactFullCombinedAndAlternateLabels() = runBlocking {
        val rows = listOf(
            node("Andrea", flags=setOf("clickable")),
            node("Andrea Battles", flags=setOf("clickable")),
            node("Andrea Battles.", flags=setOf("clickable")),
            node("Andrea Battles, preview 2m Open conversation.", flags=setOf("clickable")),
            node(null, flags=setOf("clickable"), contentDescription="Andrea Battles"),
            node(null, flags=setOf("clickable"), descendantLabel="Andrea Battles"),
        )
        rows.forEachIndexed { index, row ->
            val device = rowDevice(row)
            var approved = false
            val gate = RecipeApprovalGate { _, values ->
                approved = device.editorText == values["text"] && values["recipient"] == "Andrea"
                true
            }
            val result = executor(device, gate).run("send-message", sendSlots("identity-$index"))
            assertTrue("row $index: ${result.outcome.message}", result.outcome is RecipeOutcome.Verified)
            assertEquals(1, device.identityTaps.size)
            assertTrue(approved)
            assertEquals(1, device.sendTaps)
        }
    }

    @Test fun sendMessagePrefersExactAndRejectsDistinctAmbiguousRows() = runBlocking {
        val exactPreferred = rowDevice(
            node("Andrea Battles", flags=setOf("clickable"), bounds=RecipeBounds(0, 0, 80, 40)),
            node("Andrea", flags=setOf("clickable"), bounds=RecipeBounds(100, 0, 180, 40)),
        )
        assertTrue(executor(exactPreferred, RecipeApprovalGate { _, _ -> true })
            .run("send-message", sendSlots("exact-pref")).outcome is RecipeOutcome.Verified)
        assertEquals("Andrea", exactPreferred.identityTaps.single().text)

        var approvals = 0
        val ambiguous = rowDevice(
            node("Andrea Battles", flags=setOf("clickable"), bounds=RecipeBounds(0, 0, 80, 40)),
            node("Andrea B.", flags=setOf("clickable"), bounds=RecipeBounds(100, 0, 180, 40)),
        )
        val failed = executor(ambiguous, RecipeApprovalGate { _, _ -> approvals++; true })
            .run("send-message", sendSlots("ambiguous"))
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertTrue(ambiguous.identityTaps.isEmpty())
        assertNull(ambiguous.typedText)
        assertEquals(0, ambiguous.sendTaps)
        assertEquals(0, approvals)
    }

    @Test fun sendMessageRejectsLetterContinuationAndCoalescesNestedRowNodes() = runBlocking {
        val nonMatch = rowDevice(node("Andreanna", flags=setOf("clickable")))
        val failed = executor(nonMatch, RecipeApprovalGate { _, _ -> error("approval must not run") })
            .run("send-message", sendSlots("nonmatch"))
        assertTrue(failed.outcome is RecipeOutcome.Failed)
        assertTrue(nonMatch.identityTaps.isEmpty())
        assertNull(nonMatch.typedText)
        assertEquals(0, nonMatch.sendTaps)

        val parent = node("Andrea Battles", flags=setOf("clickable"), bounds=RecipeBounds(0, 0, 200, 80))
        val child = node(null, flags=setOf("clickable"), bounds=RecipeBounds(10, 10, 100, 50), contentDescription="Andrea Battles")
        val nested = rowDevice(parent, child)
        assertTrue(executor(nested, RecipeApprovalGate { _, _ -> true })
            .run("send-message", sendSlots("nested")).outcome is RecipeOutcome.Verified)
        assertEquals(1, nested.identityTaps.size)

        val tapFailed = rowDevice(node("Andrea Battles", flags=setOf("clickable"))).apply { tapTextResult = false }
        val tapResult = executor(tapFailed, RecipeApprovalGate { _, _ -> error("approval must not run") })
            .run("send-message", sendSlots("tap-failed"))
        assertTrue(tapResult.outcome is RecipeOutcome.Failed)
        assertEquals(1, tapFailed.identityTaps.size)
        assertNull(tapFailed.typedText)
        assertEquals(0, tapFailed.sendTaps)
    }

    @Test fun sendMessageDoesNotRetapRecipientWhenChatListRemainsVisible() = runBlocking {
        val device = rowDevice(node("Andrea Battles", flags=setOf("clickable"))).apply {
            onTapIdentity = { /* Tap accepted, but the app remains on the chat list. */ }
        }
        var approvals = 0
        val result = executor(device, RecipeApprovalGate { _, _ -> approvals++; true })
            .run("send-message", sendSlots("stale-chat-list"))

        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertEquals(1, device.identityTaps.size)
        assertEquals(listOf("Andrea Battles"), device.tappedTexts)
        assertNull(device.typedText)
        assertEquals(0, approvals)
        assertEquals(0, device.sendTaps)
    }

    @Test fun sendMessageRecognizesVisibleFullNameWithoutTitleAndNeedsMessageComposer() = runBlocking {
        val alreadyOpen = messengerDevice().apply {
            nodes = listOf(node("Andrea Battles"), node(null, flags=setOf("editable"), cls="android.widget.EditText", hintText="Message"))
            onType = { nodes = listOf(node("Andrea Battles"), node(editorText, flags=setOf("editable"), cls="android.widget.EditText", hintText="Message")) }
            onSend = { fingerprint="fp2"; nodes = listOf(node("Andrea Battles"), node("Message", flags=setOf("editable"), hintText="Message")) }
        }
        assertTrue(executor(alreadyOpen, RecipeApprovalGate { _, _ -> true })
            .run("send-message", sendSlots("already-full")).outcome is RecipeOutcome.Verified)
        assertTrue(alreadyOpen.identityTaps.isEmpty())

        val listSearch = rowDevice(node("Andrea Battles", flags=setOf("clickable")))
        listSearch.nodes = listOf(node("Andrea Battles", flags=setOf("clickable")), node("Search", flags=setOf("editable"), hintText="Search"))
        assertTrue(executor(listSearch, RecipeApprovalGate { _, _ -> true })
            .run("send-message", sendSlots("search-list")).outcome is RecipeOutcome.Verified)
        assertEquals(1, listSearch.identityTaps.size)

        var approvals = 0
        val wrongThread = FakeDevice().apply {
            foreground="com.facebook.orca"
            nodes=listOf(node("Someone Else", viewId="title"), node("Search", flags=setOf("editable"), hintText="Search"))
        }
        val wrong = executor(wrongThread, RecipeApprovalGate { _, _ -> approvals++; true })
            .run("send-message", sendSlots("wrong-thread"))
        assertTrue(wrong.outcome is RecipeOutcome.Failed)
        assertNull(wrongThread.typedText)
        assertEquals(0, approvals)
        assertEquals(0, wrongThread.sendTaps)
    }

    @Test fun sendMessageRetriesUnreadableObservationsAndFailsAfterBoundedNulls() = runBlocking {
        val succeeds = rowDevice(node("Andrea Battles", flags=setOf("clickable")))
        succeeds.observationOverrides = mapOf(3 to null, 4 to null, 5 to null)
        assertTrue(executor(succeeds, RecipeApprovalGate { _, _ -> true })
            .run("send-message", sendSlots("null-then-good")).outcome is RecipeOutcome.Verified)
        assertEquals(1, succeeds.identityTaps.size)

        val unreadable = FakeDevice().apply {
            foreground="com.facebook.orca"
            observationOverrides = (3..10).associateWith { null }
        }
        var approvals = 0
        val result = executor(unreadable, RecipeApprovalGate { _, _ -> approvals++; true })
            .run("send-message", sendSlots("all-null"))
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertTrue(result.outcome.message.contains("window could not be read"))
        assertEquals(10, unreadable.observeCount) // two launch reads, then all eight thread-finding reads
        assertTrue(unreadable.identityTaps.isEmpty())
        assertNull(unreadable.typedText)
        assertEquals(0, unreadable.sendTaps)
        assertEquals(0, approvals)
    }

    @Test fun sendMessageApprovedExactSendsOnceAndVerifies() = runBlocking {
        val device = messengerDevice()
        var approvedValues: Map<String, String>? = null
        val gate = RecipeApprovalGate { _, values -> approvedValues = values; true }
        device.onType = {
            device.nodes = listOf(
                node("Andrea", viewId = "title"),
                node(device.editorText, flags = setOf("editable"), cls = "android.widget.EditText"),
                node("Send", flags = setOf("clickable")),
            )
        }
        val result = executor(device, gate).run("send-message", sendSlots())
        assertTrue(result.outcome.message, result.outcome is RecipeOutcome.Verified)
        assertEquals(1, device.sendTaps)
        assertEquals("Andrea", approvedValues?.get("recipient"))
        assertEquals("test from the recipe engine", approvedValues?.get("text"))
        // Already-in-thread: no recipient row click, so no chat-settings detour.
        assertTrue(device.identityTaps.isEmpty())
    }

    @Test fun privacyEvidenceMasksApprovedSendAndRecordsSparseTiming() = runBlocking {
        val device = messengerDevice()
        var approvedValues: Map<String, String>? = null
        var now = 0L
        val evidence = mutableListOf<String>()
        val gate = RecipeApprovalGate { _, values -> approvedValues = values; now += 50; true }
        val result = RecipeExecutor(device, gate, evidenceSink = evidence::add, sleeper = {}, registry = registryView,
            clock = { now++ }).run("send-message", sendSlots())
        assertEquals("Andrea", approvedValues?.get("recipient"))
        assertEquals("test from the recipe engine", approvedValues?.get("text"))
        val allEvidence = (result.evidence + evidence).joinToString("\n")
        assertFalse(allEvidence.contains("Andrea"))
        assertFalse(allEvidence.contains("test from the recipe engine"))
        val timing = result.evidence.first { it.startsWith("stage_timing") }
        assertTrue(timing.contains("approval_wait_ms=51"))
        assertTrue(timing.contains("done_verified="))
    }

    @Test fun declinedSendHasNoDispatchTimingAndNeverTapsSend() = runBlocking {
        val device = messengerDevice()
        val result = executor(device, RecipeApprovalGate { _, _ -> false }).run("send-message", sendSlots())
        assertEquals(0, device.sendTaps)
        val timing = result.evidence.first { it.startsWith("stage_timing") }
        assertTrue(timing.contains("approval_wait_ms="))
        assertTrue(timing.contains("action_dispatched=absent"))
        assertFalse(result.evidence.joinToString("\n").contains("Andrea"))
    }

    @Test fun personalAndSensitiveRecipeInputsAreLengthOnly() {
        val recipe = RecipeRegistry.find("send-message")!!
        val rendered = RecipeInputs.redacted(recipe, sendSlots())
        assertTrue(rendered.contains("recipient=len6"))
        assertTrue(rendered.contains("text=len27"))
        assertFalse(rendered.contains("Andrea"))
        assertFalse(rendered.contains("sha256"))
        assertFalse(rendered.contains(":"))
    }

    @Test fun sendMessageDeclinedNeverTapsSend() = runBlocking {
        val device = messengerDevice()
        val result = executor(device, RecipeApprovalGate { _, _ -> false })
            .run("send-message", sendSlots())
        assertTrue(result.outcome is RecipeOutcome.Declined)
        assertEquals(0, device.sendTaps)
    }

    @Test fun sendMessageWithoutGateIsBlocked() = runBlocking {
        val device = messengerDevice()
        val result = executor(device, approvals = null).run("send-message", sendSlots())
        assertTrue(result.outcome is RecipeOutcome.Blocked)
        assertEquals(0, device.sendTaps)
        assertTrue(device.launched.isEmpty())
    }

    @Test fun sendMessageAbortsOnPostApprovalDrift() = runBlocking {
        val device = messengerDevice()
        val gate = RecipeApprovalGate { _, _ ->
            // Thread changes while the approval card is up.
            device.nodes = listOf(
                node("Someone Else", viewId = "title"),
                node(device.editorText, flags = setOf("editable"), cls = "android.widget.EditText"),
            )
            true
        }
        val result = executor(device, gate).run("send-message", sendSlots())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertEquals(0, device.sendTaps)
    }

    @Test fun sendMessageDedupePreventsDoubleSend() = runBlocking {
        val dedupe = RecipeDedupeStore()
        val gate = RecipeApprovalGate { _, _ -> true }
        val first = executor(messengerDevice(), gate, dedupe).run("send-message", sendSlots())
        assertTrue(first.outcome is RecipeOutcome.Verified)
        val secondDevice = messengerDevice()
        val second = executor(secondDevice, gate, dedupe).run("send-message", sendSlots())
        assertTrue(second.outcome is RecipeOutcome.Blocked)
        assertEquals(0, secondDevice.sendTaps)
    }

    @Test fun sendMessageRejectsNonMessagingSurface() = runBlocking {
        val device = messengerDevice()
        val slots = sendSlots() + ("surface" to "com.spotify.music")
        val result = executor(device, RecipeApprovalGate { _, _ -> true }).run("send-message", slots)
        assertTrue(result.outcome is RecipeOutcome.Failed || result.outcome is RecipeOutcome.Blocked)
        assertEquals(0, device.sendTaps)
    }

    @Test fun unknownRecipeFailsHonestly() = runBlocking {
        val result = executor(FakeDevice()).run("wipe-phone", emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Failed)
        assertTrue(result.evidence.isNotEmpty())
    }

    @Test fun profileEditRequiresClassCApprovalAndKeepsValueOutOfEvidence() = runBlocking {
        fun profileRecipe(cls: RecipeClass = RecipeClass.C, approved: Boolean = true, value: String = "Secret Profile Value") = Recipe(
            name="profile-edit-test", version=1, title="Profile edit", recipeClass=cls, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=approved, approvalPerAction=approved, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep("profile_edit", mapOf("field" to "preferred_name", "value" to value))),
            verify=listOf(RecipeVerify("manual", "done")))
        val device = FakeDevice(); var exact: Map<String, String>? = null
        val recipe = profileRecipe()
        val result = executor(device, RecipeApprovalGate { _, values -> exact = values; true }, registry=listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(result.outcome is RecipeOutcome.Verified)
        assertEquals("Secret Profile Value", device.profile["preferred_name"])
        assertEquals("preferred_name", exact!!["profile_field"])
        assertEquals("Secret Profile Value", exact!!["profile_value"])
        assertFalse(result.evidence.any { "Secret Profile Value" in it })

        val declinedDevice = FakeDevice()
        val declined = executor(declinedDevice, RecipeApprovalGate { _, _ -> false }, registry=listOf(recipe)).run(recipe.name, emptyMap())
        assertTrue(declined.outcome is RecipeOutcome.Declined)
        assertTrue(declinedDevice.profile.isEmpty())
        assertTrue(RecipeValidator.validate(profileRecipe(RecipeClass.B, false)).any { "class C per-action approval" in it })
    }

    @Test fun webCaptureAndEvaluateHonorApprovalAndKeepContentOutOfEvidence() = runBlocking {
        fun recipe(type: String, fields: Map<String, String>, cls: RecipeClass) = Recipe(
            name="web-check", version=1, title="Web check", recipeClass=cls, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=cls == RecipeClass.C, approvalPerAction=cls == RecipeClass.C, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep(type, fields)), verify=listOf(RecipeVerify("manual", "done")))
        val url = "https://example.com/path"
        val capture = recipe("web_capture", mapOf("url" to url), RecipeClass.B)
        val captured = executor(FakeDevice(), registry=listOf(capture)).run(capture.name, emptyMap())
        assertTrue(captured.outcome is RecipeOutcome.Verified)
        assertTrue(captured.evidence.any { "web_capture host=example.com" in it })
        assertFalse(captured.evidence.any { "Private page title" in it || "Private page text" in it })

        val script = "document.title + ' private'"
        val evalB = recipe("web_evaluate_js", mapOf("url" to url, "script" to script), RecipeClass.B)
        val deniedB = FakeDevice()
        assertTrue(executor(deniedB, registry=listOf(evalB)).run(evalB.name, emptyMap()).outcome is RecipeOutcome.Blocked)
        assertTrue(deniedB.webEvaluateCalls.isEmpty())

        val evalC = recipe("web_evaluate_js", mapOf("url" to url, "script" to script), RecipeClass.C)
        var exact: Map<String, String>? = null
        val device = FakeDevice()
        val approved = executor(device, RecipeApprovalGate { _, values -> exact = values; true }, registry=listOf(evalC)).run(evalC.name, emptyMap())
        assertTrue(approved.outcome is RecipeOutcome.Verified)
        assertEquals(url, exact!!["web_url"]); assertEquals(script, exact!!["web_script"])
        assertEquals(listOf(url to script), device.webEvaluateCalls)
        assertFalse(approved.evidence.any { script in it || "Private JS result" in it })
        val declinedDevice = FakeDevice()
        assertTrue(executor(declinedDevice, RecipeApprovalGate { _, _ -> false }, registry=listOf(evalC)).run(evalC.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertTrue(declinedDevice.webEvaluateCalls.isEmpty())

        fun json(type: String, fields: String, cls: String = "B", approved: Boolean = false) = """{"name":"web-check","version":1,"title":"Web check","class":"$cls","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":$approved,"per_action":$approved},"inputs":{},"steps":[{"$type":$fields}],"verify":[{"manual":"done"}]}"""
        assertTrue(RecipeImport.validate(json("web_capture", "{\"url\":\"$url\"}")) is RecipeImport.Validation.Accepted)
        assertTrue(RecipeImport.validate(json("web_evaluate_js", "{\"url\":\"$url\",\"script\":\"1+1\"}")) is RecipeImport.Validation.Rejected)
    }

    @Test fun webSiteModeGetIsClassBAndSetRequiresExactClassCApproval() = runBlocking {
        fun recipe(cls: RecipeClass, action: String, mode: String? = null) = Recipe(
            name="web-mode", version=1, title="Web mode", recipeClass=cls, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=cls == RecipeClass.C, approvalPerAction=cls == RecipeClass.C, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep("web_site_mode", buildMap { put("host", "example.com"); put("action", action); mode?.let { put("mode", it) } })),
            verify=listOf(RecipeVerify("manual", "done")))
        val getDevice = FakeDevice(); val get = recipe(RecipeClass.B, "get")
        assertTrue(executor(getDevice, registry=listOf(get)).run(get.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals("get", getDevice.webSiteModeCalls.single()["action"])

        val setB = recipe(RecipeClass.B, "set", "blocked")
        assertTrue(RecipeValidator.validate(setB).any { "class C per-action approval" in it })
        val blockedSet = FakeDevice()
        assertTrue(executor(blockedSet, registry=listOf(setB)).run(setB.name, emptyMap()).outcome is RecipeOutcome.Blocked)
        assertTrue(blockedSet.webSiteModeCalls.isEmpty())
        assertTrue(RecipeImport.validate("""{"name":"mode-check","version":1,"title":"Mode","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"web_site_mode":{"host":"example.com","action":"set","mode":"blocked"}}],"verify":[{"manual":"done"}]}""") is RecipeImport.Validation.Rejected)

        val setC = recipe(RecipeClass.C, "set", "blocked")
        var exact: Map<String, String>? = null
        val writing = FakeDevice()
        assertTrue(executor(writing, RecipeApprovalGate { _, values -> exact = values; true }, registry=listOf(setC)).run(setC.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals("example.com", exact!!["site_host"]); assertEquals("blocked", exact!!["site_mode"])
        assertEquals("blocked", writing.webModes["example.com"])
        val declined = FakeDevice()
        assertTrue(executor(declined, RecipeApprovalGate { _, _ -> false }, registry=listOf(setC)).run(setC.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertTrue(declined.webModes.isEmpty())
        assertTrue(RecipeImport.validate("""{"name":"mode-get","version":1,"title":"Mode","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"web_site_mode":{"host":"example.com","action":"get"}}],"verify":[{"manual":"done"}]}""") is RecipeImport.Validation.Accepted)
    }

    @Test fun savedWebScriptsRequireExactApprovalAndNeverExposeBodiesInEvidence() = runBlocking {
        fun recipe(action: String, fields: Map<String, String>, cls: RecipeClass = RecipeClass.C) = Recipe(
            name="saved-web-script", version=1, title="Saved web script", recipeClass=cls, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=cls == RecipeClass.C, approvalPerAction=cls == RecipeClass.C, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep("web_script", mapOf("action" to action) + fields)), verify=listOf(RecipeVerify("manual", "done")))
        fun json(action: String, fields: String, cls: String = "B", approved: Boolean = false) =
            """{"name":"saved-web-script","version":1,"title":"Saved web script","class":"$cls","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":$approved,"per_action":$approved},"inputs":{},"steps":[{"web_script":{"action":"$action"$fields}}],"verify":[{"manual":"done"}]}"""
        val body = "document.title + 'private saved body'"; val url = "https://example.com/page"
        val list = recipe("list", emptyMap(), RecipeClass.B)
        assertTrue(executor(FakeDevice(), registry=listOf(list)).run(list.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertTrue(RecipeImport.validate(json("list", "")) is RecipeImport.Validation.Accepted)

        val saveB = recipe("save", mapOf("name" to "stored", "script" to body), RecipeClass.B)
        assertTrue(executor(FakeDevice(), registry=listOf(saveB)).run(saveB.name, emptyMap()).outcome is RecipeOutcome.Blocked)
        assertTrue(RecipeImport.validate(json("save", ",\"name\":\"stored\",\"script\":\"x\"")) is RecipeImport.Validation.Rejected)
        val saveDevice = FakeDevice(); var saveValues: Map<String, String>? = null
        val saveC = recipe("save", mapOf("name" to "stored", "script" to body))
        val saved = executor(saveDevice, RecipeApprovalGate { _, values -> saveValues = values; true }, registry=listOf(saveC)).run(saveC.name, emptyMap())
        assertTrue(saved.outcome is RecipeOutcome.Verified); assertEquals("stored", saveValues!!["script_name"]); assertEquals(body, saveValues!!["web_script"])
        assertFalse(saved.evidence.any { body in it })
        val declinedSave = FakeDevice(); assertTrue(executor(declinedSave, RecipeApprovalGate { _, _ -> false }, registry=listOf(saveC)).run(saveC.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertNull(declinedSave.webScriptLoad("stored"))

        var runValues: Map<String, String>? = null
        val runDevice = saveDevice
        val run = recipe("run", mapOf("name" to "stored", "url" to url))
        val runResult = executor(runDevice, RecipeApprovalGate { _, values -> runValues = values; true }, registry=listOf(run)).run(run.name, emptyMap())
        assertTrue(runResult.outcome is RecipeOutcome.Verified); assertEquals(body, runValues!!["web_script"]); assertEquals(url, runValues!!["web_url"])
        assertEquals(listOf(url to body), runDevice.webEvaluateCalls)
        assertFalse(runResult.evidence.any { body in it || "Private JS result" in it })
        val declineRunDevice = saveDeviceForTest(body)
        assertTrue(executor(declineRunDevice, RecipeApprovalGate { _, _ -> false }, registry=listOf(run)).run(run.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertTrue(declineRunDevice.webEvaluateCalls.isEmpty())
        var asked = false
        val missingDevice = FakeDevice()
        val missing = recipe("run", mapOf("name" to "missing", "url" to url))
        assertTrue(executor(missingDevice, RecipeApprovalGate { _, _ -> asked = true; true }, registry=listOf(missing)).run(missing.name, emptyMap()).outcome is RecipeOutcome.Failed)
        assertFalse(asked)
        val refusalDevice = saveDeviceForTest(body).apply { webModeRefusals[url] = "blocked by site mode" }
        assertTrue(executor(refusalDevice, RecipeApprovalGate { _, _ -> asked = true; true }, registry=listOf(run)).run(run.name, emptyMap()).outcome is RecipeOutcome.Failed)
        assertFalse(asked)
        val delete = recipe("delete", mapOf("name" to "stored"))
        val delDevice = saveDeviceForTest(body)
        assertTrue(executor(delDevice, RecipeApprovalGate { _, values -> assertEquals("stored", values["script_name"]); true }, registry=listOf(delete)).run(delete.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertNull(delDevice.webScriptLoad("stored"))
        val declinedDelete = saveDeviceForTest(body)
        assertTrue(executor(declinedDelete, RecipeApprovalGate { _, _ -> false }, registry=listOf(delete)).run(delete.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertEquals(body, declinedDelete.webScriptLoad("stored"))
    }

    @Test fun siteCommandsArePerHostAndAlwaysApprovedBeforeTheirWebAction() = runBlocking {
        fun recipe(action: String, fields: Map<String, String>, cls: RecipeClass = RecipeClass.C) = Recipe(
            name="site-command-test", version=1, title="Site command", recipeClass=cls, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=cls == RecipeClass.C, approvalPerAction=cls == RecipeClass.C, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep("web_site_command", mapOf("action" to action) + fields)), verify=listOf(RecipeVerify("manual", "done")))
        val url = "https://example.com/path"; val script = "document.title + 'site private'"
        val list = recipe("list", emptyMap(), RecipeClass.B)
        assertTrue(executor(FakeDevice(), registry=listOf(list)).run(list.name, emptyMap()).outcome is RecipeOutcome.Verified)
        val listImport = """{"name":"site-command-list","version":1,"title":"Site command list","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"web_site_command":{"action":"list"}}],"verify":[{"manual":"done"}]}"""
        assertTrue(RecipeImport.validate(listImport) is RecipeImport.Validation.Accepted)
        val addFields = mapOf("host" to "example.com", "name" to "home", "kind" to "url", "target" to "https://example.com/")
        val addB = recipe("add", addFields, RecipeClass.B)
        assertTrue(executor(FakeDevice(), registry=listOf(addB)).run(addB.name, emptyMap()).outcome is RecipeOutcome.Blocked)
        val importJson = """{"name":"site-command-test","version":1,"title":"Site command","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"web_site_command":{"action":"add","host":"example.com","name":"home","kind":"url","target":"https://example.com/"}}],"verify":[{"manual":"done"}]}"""
        assertTrue(RecipeImport.validate(importJson) is RecipeImport.Validation.Rejected)
        val addDevice = FakeDevice(); var addApproval: Map<String, String>? = null
        val add = recipe("add", addFields)
        assertTrue(executor(addDevice, RecipeApprovalGate { _, values -> addApproval = values; true }, registry=listOf(add)).run(add.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertEquals("https://example.com/", addApproval!!["site_command_target"])
        val declinedAdd = FakeDevice(); assertTrue(executor(declinedAdd, RecipeApprovalGate { _, _ -> false }, registry=listOf(add)).run(add.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertTrue(declinedAdd.webSiteCommandCalls.isEmpty())

        val urlDevice = FakeDevice().apply { WebScripts.addSiteCommand(webRoot, "example.com", "home", "url", "https://example.com/") }
        var exact: Map<String, String>? = null
        val runUrl = recipe("run", mapOf("host" to "example.com", "name" to "home"))
        val urlResult = executor(urlDevice, RecipeApprovalGate { _, values -> exact = values; true }, registry=listOf(runUrl)).run(runUrl.name, emptyMap())
        assertTrue(urlResult.outcome is RecipeOutcome.Verified); assertEquals(listOf("https://example.com/"), urlDevice.webCaptureCalls)
        assertEquals("url", exact!!["site_command_kind"]); assertFalse(exact!!.containsKey("web_script"))
        val scriptDevice = FakeDevice().apply { WebScripts.saveScript(webRoot, "saved", script); WebScripts.addSiteCommand(webRoot, "example.com", "page", "script", "saved") }
        val runScript = recipe("run", mapOf("host" to "example.com", "name" to "page", "url" to url))
        val scriptResult = executor(scriptDevice, RecipeApprovalGate { _, values -> exact = values; true }, registry=listOf(runScript)).run(runScript.name, emptyMap())
        assertTrue(scriptResult.outcome is RecipeOutcome.Verified); assertEquals(listOf(url to script), scriptDevice.webEvaluateCalls)
        assertEquals(script, exact!!["web_script"]); assertEquals(url, exact!!["web_url"])
        assertEquals("example.com", exact!!["site_host"]); assertEquals("page", exact!!["site_command"])
        assertFalse(scriptResult.evidence.any { script in it || "Private JS result" in it })
        var asked = false
        val missingScriptDevice = FakeDevice().apply { WebScripts.addSiteCommand(webRoot, "example.com", "page", "script", "missing") }
        assertTrue(executor(missingScriptDevice, RecipeApprovalGate { _, _ -> asked = true; true }, registry=listOf(runScript)).run(runScript.name, emptyMap()).outcome is RecipeOutcome.Failed)
        assertFalse(asked)
        val declineDevice = FakeDevice().apply { WebScripts.addSiteCommand(webRoot, "example.com", "home", "url", "https://example.com/") }
        assertTrue(executor(declineDevice, RecipeApprovalGate { _, _ -> false }, registry=listOf(runUrl)).run(runUrl.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertTrue(declineDevice.webCaptureCalls.isEmpty())
        asked = false
        val missingDevice = FakeDevice()
        assertTrue(executor(missingDevice, RecipeApprovalGate { _, _ -> asked = true; true }, registry=listOf(runUrl)).run(runUrl.name, emptyMap()).outcome is RecipeOutcome.Failed)
        assertFalse(asked)
        val refused = FakeDevice().apply { WebScripts.addSiteCommand(webRoot, "example.com", "home", "url", "https://example.com/"); webModeRefusals["https://example.com/"] = "blocked" }
        assertTrue(executor(refused, RecipeApprovalGate { _, _ -> asked = true; true }, registry=listOf(runUrl)).run(runUrl.name, emptyMap()).outcome is RecipeOutcome.Failed)
        assertFalse(asked)
        val remove = recipe("remove", mapOf("host" to "example.com", "name" to "home"))
        val removeDevice = FakeDevice().apply { WebScripts.addSiteCommand(webRoot, "example.com", "home", "url", "https://example.com/") }
        assertTrue(executor(removeDevice, RecipeApprovalGate { _, _ -> true }, registry=listOf(remove)).run(remove.name, emptyMap()).outcome is RecipeOutcome.Verified)
        assertNull(removeDevice.webSiteCommandLookup("example.com", "home"))
        val declineRemove = FakeDevice().apply { WebScripts.addSiteCommand(webRoot, "example.com", "home", "url", "https://example.com/") }
        assertTrue(executor(declineRemove, RecipeApprovalGate { _, _ -> false }, registry=listOf(remove)).run(remove.name, emptyMap()).outcome is RecipeOutcome.Declined)
        assertTrue(declineRemove.webSiteCommandLookup("example.com", "home") != null)
    }

    private fun saveDeviceForTest(script: String): FakeDevice = FakeDevice().also {
        it.webScript(mapOf("action" to "save", "name" to "stored", "script" to script))
    }

    @Test fun bundledScriptStepsVerifyAndDoNotLogInput() = runBlocking {
        fun scriptRecipe(script: String, input: String?) = Recipe(
            name="bundled-script-test", version=1, title="Bundled script", recipeClass=RecipeClass.B, status=RecipeStatus.DRAFT,
            idempotency=RecipeIdempotency.SAFE_TO_REPEAT, onFailure=RecipeOnFailure.ESCALATE,
            approvalRequired=false, approvalPerAction=false, inputs=emptyList(), source="imported",
            steps=listOf(RecipeStep("run_bundled_script", buildMap { put("script", script); if (input != null) put("input", input) })),
            verify=listOf(RecipeVerify("manual", "done")))
        val input = "private script input"
        val echo = scriptRecipe("echo_input", input)
        val echoResult = executor(FakeDevice(), registry=listOf(echo)).run(echo.name, emptyMap())
        assertTrue(echoResult.outcome is RecipeOutcome.Verified)
        assertTrue(echoResult.outcome.message.contains(input))
        assertFalse(echoResult.evidence.any { input in it })
        val sum = scriptRecipe("sum_to", "10")
        assertTrue(executor(FakeDevice(), registry=listOf(sum)).run(sum.name, emptyMap()).outcome.message.contains("55"))

        fun importJson(type: String, fields: String, cls: String = "B", approved: Boolean = false) = """{"name":"bundle-check","version":1,"title":"Bundle","class":"$cls","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":$approved,"per_action":$approved},"inputs":{},"steps":[{"$type":$fields}],"verify":[{"manual":"done"}]}"""
        assertTrue(RecipeImport.validate(importJson("run_bundled_script", "{\"script\":\"unknown\"}")) is RecipeImport.Validation.Rejected)
        val badProfileImport = RecipeImport.validate(importJson("profile_edit", "{\"field\":\"unknown\",\"value\":\"x\"}", "C", true))
        assertTrue(badProfileImport is RecipeImport.Validation.Rejected)
        assertTrue((badProfileImport as RecipeImport.Validation.Rejected).errors.any { "profile_edit field is not allowlisted" in it })
    }

    @Test fun recipeCoordinateActionsAreRejectedByValidatorImportAndExecutor() = runBlocking {
        fun recipe(step: RecipeStep) = Recipe(
            name = "coordinate-block", version = 1, title = "Coordinate block", recipeClass = RecipeClass.B,
            status = RecipeStatus.DRAFT, idempotency = RecipeIdempotency.SAFE_TO_REPEAT,
            onFailure = RecipeOnFailure.ESCALATE, approvalRequired = false, approvalPerAction = false,
            inputs = emptyList(), steps = listOf(step), verify = listOf(RecipeVerify("manual", "done")))

        val coordinateSteps = listOf(
            RecipeStep("ui_click_xy_percent", mapOf("x_percent" to "50", "y_percent" to "50")),
            RecipeStep("gesture", mapOf("path" to "10,10>90,90")),
            RecipeStep("double_tap", mapOf("x_percent" to "50", "y_percent" to "50")),
            RecipeStep("scroll", mapOf("direction" to "up", "start_y_percent" to "80")),
            RecipeStep("ui_click_fab", mapOf("surface" to "com.example.app", "x_percent" to "90")))
        coordinateSteps.forEach { step ->
            assertTrue("${step.type} validator", RecipeValidator.validate(recipe(step)).isNotEmpty())
            val executor = RecipeExecutor(FakeDevice(), registry = listOf(recipe(step)))
            val result = executor.run("coordinate-block", emptyMap())
            assertTrue("${step.type} executor", result.outcome is RecipeOutcome.Blocked)
            assertTrue("${step.type} import", RecipeImport.validate(
                """{"name":"coordinate-block","version":1,"title":"Coordinate block","class":"B","status":"draft","idempotency":"safe_to_repeat","on_failure":"escalate","approval":{"required":false,"per_action":false},"inputs":{},"steps":[{"${step.type}":${org.json.JSONObject(step.fields).toString()}}],"verify":[{"manual":"done"}]}""") is RecipeImport.Validation.Rejected)
        }
        assertFalse(RecipeExecutor.HANDLED_STEP_TYPES.any { it == "visual_last_resort_tap" })
        assertFalse(RecipeImport.executableSteps.contains("visual_last_resort_tap"))
        assertFalse(RecipeValidator.STEP_TYPES.contains("visual_last_resort_tap"))
    }
}
