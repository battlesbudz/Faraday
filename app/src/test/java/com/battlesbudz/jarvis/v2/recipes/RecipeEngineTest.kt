package com.battlesbudz.jarvis.v2.recipes

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scriptable fake device: UI-tree observations plus phone-local readbacks. */
private class FakeDevice : RecipeDevice {
    var foreground: String = ""
    var nodes: List<RecipeNode> = emptyList()
    var fingerprint: String = "fp1"
    val launched = mutableListOf<String>()
    val tappedTexts = mutableListOf<String>()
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
    val globalActions = mutableListOf<String>()
    val gestures = mutableListOf<Pair<String,Long>>()
    val pressedKeys = mutableListOf<String>()
    var apps: List<Pair<String,String>> = listOf("Demo" to "demo.app")
    var screenshots = 0
    var pasteClipboard = 0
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
    var onSend: (() -> Unit)? = null
    var onType: (() -> Unit)? = null
    var onKey: ((RecipeKey) -> Unit)? = null
    var prepareTyping = true
    var prepareTypingCount = 0
    var observeCount = 0
    var onObserve: (() -> Unit)? = null
    var toastFailure: Throwable? = null
    var observationForegrounds: List<String> = emptyList()

    override suspend fun launch(packageName: String): Boolean {
        launched += packageName; foreground = packageName; return true
    }
    override suspend fun observe(): RecipeObservation? {
        observeCount++
        onObserve?.invoke()
        val observed=observationForegrounds.getOrNull(observeCount-1) ?: foreground
        return if (observed.isBlank()) null else RecipeObservation(observed, nodes, fingerprint)
    }
    override suspend fun tapText(text: String): Boolean {
        tappedTexts += text; onTapText?.invoke(text); return tapTextResult
    }
    override suspend fun tapPercent(xPercent: Double, yPercent: Double): Boolean { percentTaps += xPercent to yPercent; return true }
    override suspend fun tapPoint(x: Int, y: Int): Boolean { pointTaps += x to y; return true }
    override suspend fun longPressText(text: String): Boolean { longPressed += text; return true }
    override suspend fun toast(message: String): Boolean { toastFailure?.let { throw it }; toasts += message; return true }
    override suspend fun notification(title: String, text: String): Boolean { notifications += title to text; return true }
    override suspend fun screenshot(): Boolean { screenshots++; return true }
    override suspend fun clipboardWrite(text: String): Boolean { clipboard += text; return true }
    override suspend fun pasteFromClipboard(): Boolean { pasteClipboard++; return true }
    override suspend fun sendIntent(action: String, data: String?, packageName: String?, extras: Map<String,String>, flags: Int): Boolean { intents += Triple(action,data,packageName); intentExtras += extras; return true }
    override suspend fun swipePercent(startX: Double, startY: Double, endX: Double, endY: Double, durationMs: Long): Boolean { swipes += listOf(startX,startY,endX,endY,durationMs); return true }
    override suspend fun dragElement(bounds: RecipeBounds, direction: String): Boolean { elementDrags += bounds to direction; return elementDragSucceeds }
    override suspend fun nodeAction(action:String,text:String?,viewId:String?,args:Map<String,String>):Boolean { nodeActions += Triple(action,text,viewId); return true }
    override suspend fun globalAction(action:String):Boolean { globalActions += action; return true }
    override suspend fun gesturePercent(paths:String,durationMs:Long):Boolean { gestures += paths to durationMs; return true }
    override suspend fun clearFocusedText():Boolean = true
    override suspend fun pressKey(key:String):Boolean { pressedKeys += key; return key=="enter" }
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
}

private fun node(
    text: String?, flags: Set<String> = emptySet(), viewId: String? = null,
    cls: String = "android.widget.TextView", bounds: RecipeBounds? = null,
    actions: Set<String> = setOf("click","set_text","scroll_up","ime_enter"),
) = RecipeNode(text, viewId, cls, flags, bounds, actions)

class RecipeEngineTest {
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

    private val exactSetAlarmV3 = """{"app":"com.sec.android.app.clockpackage","approval":{"per_action":false,"required":false},"class":"B","exec":{"extra1_name":"android.intent.extra.alarm.HOUR","extra1_value":"{hour}","extra2_name":"android.intent.extra.alarm.MINUTES","extra2_value":"{minute}","intent_action":"android.intent.action.SET_ALARM","intent_data":"","message":"{label}","op":"intent","package":"com.sec.android.app.clockpackage","verify_package":"com.sec.android.app.clockpackage"},"idempotency":"safe_to_repeat","inputs":{"hour":{"max":23,"min":0,"required":true,"type":"integer"},"label":{"default":"","max_length":60,"required":false,"type":"string"},"minute":{"max":59,"min":0,"required":true,"type":"integer"}},"name":"set-alarm","notes":"Router v7 typed-extra branch: HOUR/MINUTES int extras (EXTRA_TYPE_INT=3), SKIP_UI boolean false, MESSAGE string. Android AlarmClock docs: HOUR Integer 0-23, MINUTES 0-59, requires SET_ALARM permission held by MacroDroid - unverified until proof. Clock foreground verify in v7; foreground does not prove alarm saved, manual confirm decides proven. Draft pending proof. v7 proof 2026-12-16: verified ok (Clock foreground, 07:00). Draft until Battles confirms alarm saved.","on_failure":"escalate","status":"draft","steps":[{"set_alarm":"{hour}:{minute}"},{"wait_seconds":3},{"write_audit":true}],"title":"Set an alarm in the Clock app","verify":[{"foreground_package":"com.sec.android.app.clockpackage"},{"manual":"Battles sees the alarm set in Clock"}],"version":3}"""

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
        assertTrue("ui_click_identity xy_point object rejected: ${(point as? RecipeImport.Validation.Rejected)?.errors}", point is RecipeImport.Validation.Accepted)
        assertEquals("{\"x\":40,\"y\":19}", (point as RecipeImport.Validation.Accepted).recipe.steps.single().fields["xy_point"])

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
    ) = RecipeExecutor(device, approvals, dedupe, sleeper = {})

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

    @Test fun everyValidatorTypeIsImportableAndHandledByExecutor() = runBlocking {
        val samples = linkedMapOf(
            "toast" to """{"toast":"hello"}""",
            "notification" to """{"notification":{"title":"Hi","text":"There"}}""",
            "media_play_from_search" to """{"media_play_from_search":{"package":"com.spotify.music","query":"jazz"}}""",
            "open_url" to """{"open_url":"https://example.com"}""",
            "take_picture" to """{"take_picture":true}""",
            "swipe" to """{"swipe":{"direction":"up"}}""",
            "screenshot" to """{"screenshot":true}""",
            "long_press_text" to """{"long_press_text":{"text":"Target"}}""",
            "clipboard_write" to """{"clipboard_write":{"text":"copied"}}""",
            "paste_clipboard" to """{"paste_clipboard":{"surface":"com.example.app"}}""",
            "dismiss_overlay" to """{"dismiss_overlay":{"surface":"com.example.app"}}""",
            "probe_state" to """{"probe_state":{"surface":"com.example.app"}}""",
            "node_action" to """{"node_action":{"action":"click","text":"Dismiss"}}""",
            "global_action" to """{"global_action":{"action":"back"}}""",
            "gesture" to """{"gesture":{"paths":"10,10>20,20;30,30>40,40","duration_ms":300}}""",
            "double_tap" to """{"double_tap":{"text":"Dismiss"}}""",
            "clear_text" to """{"clear_text":true}""",
            "scroll" to """{"scroll":{"direction":"up"}}""",
            "press_key" to """{"press_key":{"key":"enter"}}""",
            "wait_for" to """{"wait_for":{"text":"Dismiss","timeout_ms":500}}""",
            "click_if_present" to """{"click_if_present":{"surface":"com.example.app","text":"Maybe later"}}""",
            "repeat_until" to """{"repeat_until":{"action":{"wait_seconds":{"value":0}},"verify_text":"Dismiss","surface":"com.example.app","max_attempts":3}}""",
            "read_screen" to """{"read_screen":true}""",
            "list_apps" to """{"list_apps":true}""",
            "share_text" to """{"share_text":{"text":"hello"}}""",
            "calendar_event" to """{"calendar_event":{"title":"Meet","begin_ms":"1000"}}""",
            "show_alarms" to """{"show_alarms":true}""",
            "dial" to """{"dial":{"number":"+123"}}""",
            "compose_email" to """{"compose_email":{"to":"a@example.com"}}""",
            "create_note" to """{"create_note":{"text":"note"}}""",
            "reminder" to """{"reminder":{"text":"call","due_ms":"1000"}}""",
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
                nodes = listOf(node("Dismiss", flags=setOf("clickable")))
            }
            val result = RecipeExecutor(device, sleeper = {}, registry = listOf(recipe)).run(recipe.name, emptyMap())
            assertFalse("$type returned blocked: ${result.outcome.message}", result.outcome is RecipeOutcome.Blocked)
            when (type) {
                "toast" -> assertEquals(listOf("hello"), device.toasts)
                "notification" -> assertEquals(listOf("Hi" to "There"), device.notifications)
                "media_play_from_search" -> assertEquals(listOf("android.media.action.MEDIA_PLAY_FROM_SEARCH"), device.intents.map { it.first })
                "open_url" -> assertEquals(listOf("https://example.com"), device.intents.mapNotNull { it.second })
                "take_picture" -> assertEquals(listOf("android.media.action.IMAGE_CAPTURE"), device.intents.map { it.first })
                "swipe" -> assertEquals(listOf(listOf(50.0,75.0,50.0,25.0,300L)), device.swipes)
                "screenshot" -> assertEquals(1, device.screenshots)
                "long_press_text" -> assertEquals(listOf("Target"), device.longPressed)
                "clipboard_write" -> assertEquals(listOf("copied"), device.clipboard)
                "paste_clipboard" -> assertEquals(1, device.pasteClipboard)
                "dismiss_overlay" -> assertEquals(listOf("Dismiss"), device.tappedTexts)
                "probe_state" -> assertTrue(result.outcome is RecipeOutcome.Verified)
                "node_action" -> assertEquals(listOf("click"), device.nodeActions.map { it.first })
                "global_action" -> assertEquals(listOf("back"), device.globalActions)
                "gesture" -> assertEquals(listOf(2), device.gestures.map { it.first.split(';').size })
                "press_key" -> assertEquals(listOf("enter"), device.pressedKeys)
                "wait_for", "read_screen", "list_apps" -> assertTrue(result.outcome is RecipeOutcome.Verified)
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
            """{"share_text":{"text":" "}}""",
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

    // -- registry + schema validation ---------------------------------------

    @Test fun bundledRegistryIsValidAndOffersNineRecipes() {
        assertEquals(9, RecipeRegistry.all.size)
        RecipeRegistry.all.forEach { assertTrue(it.name, RecipeValidator.validate(it).isEmpty()) }
        assertEquals(
            setOf("open-app", "youtube-search", "flashlight", "volume-step", "brightness",
                "go-home", "media-control", "play-music", "send-message"),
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
             "verify":[{"manual":"Battles sees it"}]}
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
             "verify":[{"manual":"Battles confirms playback"}]}
        """.trimIndent()
        assertTrue(RecipeImport.validate(playMusic) is RecipeImport.Validation.Accepted)
        val classBMessage = playMusic.replace("\"steps\":[", "\"steps\":[{\"send_message\":true},")
        assertTrue(RecipeImport.validate(classBMessage) is RecipeImport.Validation.Rejected)
        val badTarget = playMusic.replace("spotify-first-result-row", "arbitrary-screen-node")
        assertTrue(RecipeImport.validate(badTarget) is RecipeImport.Validation.Rejected)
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
        assertTrue(result.evidence.any { "anchor=query" in it && "chosen=lofi beats radio" in it })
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

    @Test fun spotifyResultAnchorUsesFirstEligibleAddButtonRowBodyPoint() = runBlocking {
        suspend fun runWith(nodes: List<RecipeNode>): Pair<FakeDevice, RecipeRunResult> {
            val device = FakeDevice()
            device.onIntentView = { _, _ -> device.nodes = nodes }
            val result = executor(device).run("play-music", mapOf("query" to "lofi"))
            return device to result
        }

        val (anchored, anchoredResult) = runWith(listOf(
            node("lofi", bounds = RecipeBounds(0, 100, 500, 150)),
            node("Add first to My Library", flags = setOf("clickable"),
                viewId = "com.spotify.music:id/add_button", bounds = RecipeBounds(842, 200, 900, 326)),
            node("Add second to My Library", flags = setOf("clickable"),
                viewId = "com.spotify.music:id/add_button", bounds = RecipeBounds(842, 390, 900, 516)),
            node("Add item", flags = setOf("clickable"), viewId = "com.spotify.music:id/add_to_button",
                bounds = RecipeBounds(842, 900, 900, 970)),
        ))
        assertEquals(listOf(421 to 263), anchored.pointTaps)
        assertTrue(anchoredResult.evidence.any { "first_result_row anchor_button top=200 left=842 tap_x=421 tap_y=263" in it })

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

        val (rowWins, _) = runWith(listOf(
            node("lofi", bounds = RecipeBounds(0, 100, 500, 150)),
            node("lofi radio", flags = setOf("clickable"), bounds = RecipeBounds(0, 200, 700, 326)),
            node("Add first to My Library", flags = setOf("clickable"),
                viewId = "com.spotify.music:id/add_button", bounds = RecipeBounds(842, 200, 900, 326)),
            node("Player", bounds = RecipeBounds(0, 900, 900, 1000)),
        ))
        assertEquals(listOf("lofi radio"), rowWins.tappedTexts)
        assertTrue(rowWins.pointTaps.isEmpty())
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
             "verify":[{"manual":"Battles confirms playback"}]}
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

    @Test fun sendMessageApprovedExactSendsOnceAndVerifies() = runBlocking {
        val device = messengerDevice()
        var approvedValues: Map<String, String>? = null
        val gate = RecipeApprovalGate { _, values -> approvedValues = values; true }
        val result = executor(device, gate).run("send-message", sendSlots())
        assertTrue(result.outcome.message, result.outcome is RecipeOutcome.Verified)
        assertEquals(1, device.sendTaps)
        assertEquals("Andrea", approvedValues?.get("recipient"))
        assertEquals("test from the recipe engine", approvedValues?.get("text"))
        // Already-in-thread: no recipient row click, so no chat-settings detour.
        assertTrue(device.tappedTexts.isEmpty())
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
}
