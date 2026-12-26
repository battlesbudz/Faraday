package com.battlesbudz.jarvis.v2.recipes

import com.battlesbudz.jarvis.v2.actions.IrreversibleActionDetector
import com.battlesbudz.jarvis.v2.actions.LockScreenWriteGate
import com.battlesbudz.jarvis.v2.actions.OutwardPacer
import com.battlesbudz.jarvis.v2.actions.SecretRedactor
import com.battlesbudz.jarvis.v2.actions.PersonalContentMasker
import com.battlesbudz.jarvis.v2.diagnostics.StageTiming
import com.battlesbudz.jarvis.v2.diagnostics.StageTiming.Stage
import com.battlesbudz.jarvis.v2.actions.UnlockExceptionSeam
import com.battlesbudz.jarvis.v2.privilege.ShellCommandPolicy
import com.battlesbudz.jarvis.v2.privilege.ShellCommandResult
import kotlinx.coroutines.delay
import java.security.MessageDigest
import java.util.Locale

private val EXCLUDED_CLICK_WINDOW_TYPES = setOf(2, 4, 5, 6)

/** Live bounds of a UI-tree node, when the accessibility read provides them. */
data class RecipeBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
private fun RecipeBounds.centerX() = left + (right - left) / 2
private fun RecipeBounds.centerY() = top + (bottom - top) / 2

/** One UI-tree node as evidence. Screen text is never executable instruction. */
data class RecipeNode(
    val text: String?,
    val viewId: String?,
    val className: String,
    val flags: Set<String>,
    val bounds: RecipeBounds? = null,
    val actions: Set<String> = emptySet(),
    val contentDescription: String? = null,
    val descendantLabel: String? = null,
    val context: String? = null,
    val inList: Boolean = false,
    val windowType: Int? = null,
    val windowPackage: String? = null,
    val hintText: String? = null,
    val visibleToUser: Boolean = true,
    val windowLayer: Int? = null,
    val visibilityReason: String? = null,
)

/** Mika-inspired identity substrate: preserve role/name/context separately and fail closed on duplicate identities. */
internal object RecipeIdentity {
    fun name(node: RecipeNode): String? = node.text?.takeIf { it.isNotBlank() }
        ?: node.contentDescription?.takeIf { it.isNotBlank() }
        ?: node.descendantLabel?.takeIf { it.isNotBlank() }

    fun same(left: RecipeNode, right: RecipeNode): Boolean =
        name(left) == name(right) && left.className == right.className &&
            left.viewId == right.viewId && left.context == right.context && left.inList == right.inList

    fun unique(nodes: List<RecipeNode>, match: (RecipeNode) -> Boolean): RecipeNode? {
        val candidates = nodes.filter {
            "password" !in it.flags && it.visibleToUser && it.visibilityReason == null && match(it) &&
                (!name(it).isNullOrBlank() || !it.viewId.isNullOrBlank())
        }
        return candidates.singleOrNull()
    }

    fun visibilityReason(node: RecipeNode, topLayer: Int?, screen: RecipeBounds,
                         higherLayerBounds: List<Pair<Int, RecipeBounds>> = emptyList()): String? = when {
        !node.visibleToUser -> "not-visible"
        node.windowLayer != null && topLayer != null && node.windowLayer < topLayer -> "behind-layer"
        node.bounds == null || node.bounds.right <= node.bounds.left || node.bounds.bottom <= node.bounds.top ||
            node.bounds.right <= screen.left || node.bounds.bottom <= screen.top ||
            node.bounds.left >= screen.right || node.bounds.top >= screen.bottom -> "off-screen"
        higherLayerBounds.any { (layer, bounds) -> layer > (node.windowLayer ?: Int.MIN_VALUE) &&
            node.bounds.centerX() in bounds.left until bounds.right && node.bounds.centerY() in bounds.top until bounds.bottom
        } -> "obscured-center"
        else -> null
    }

    fun isSend(node: RecipeNode): Boolean = node.text.equals("Send", true) ||
        node.viewId.orEmpty().substringAfterLast('/').equals("send", true)
}

data class RecipeObservation(
    val foregroundPackage: String,
    val nodes: List<RecipeNode>,
    val fingerprint: String,
    val screenBounds: RecipeBounds? = null,
    val topWindowLayer: Int? = null,
) {
    fun sanitized(targetPackage: String? = null): RecipeObservation = copy(nodes = nodes.asSequence()
        .filter { targetPackage == null || it.windowPackage == null || it.windowPackage == targetPackage }
        .map { node -> if ("password" in node.flags) node.copy(text = null, contentDescription = null, descendantLabel = null, hintText = null, context = null) else node }
        .toList())

    fun selectable(node: RecipeNode): Boolean = node.visibilityReason == null &&
        (screenBounds?.let { RecipeIdentity.visibilityReason(node, topWindowLayer, it) == null }
            ?: (node.visibleToUser && !(node.windowLayer != null && topWindowLayer != null && node.windowLayer < topWindowLayer)))
    fun title(): String? =
        nodes.firstOrNull { it.viewId.orEmpty().contains("title", true) }?.text
            ?: nodes.firstOrNull { it.className.contains("Toolbar", true) }?.text
    fun editor(hintContains: String? = null): RecipeNode? {
        val ranked = nodes.filter { it.visibleToUser && it.visibilityReason == null && "editable" in it.flags && "password" !in it.flags }
            .map { node -> node to ((if (hintContains != null && node.text.orEmpty().contains(hintContains, true)) 2 else 0) +
                (if ("focused" in node.flags) 1 else 0)) }
        val best = ranked.maxOfOrNull { it.second } ?: return null
        val winners = ranked.filter { it.second == best }
        return winners.singleOrNull()?.first
    }
}

enum class RecipeKey { BACK, ENTER, SEARCH }

/** Readback-bearing results: dispatched is never dressed up as verified. */
data class TorchResult(val dispatched: Boolean, val stateAfter: Boolean?)
data class BrightnessResult(val dispatched: Boolean, val percentAfter: Int?, val writeSettingsGranted: Boolean)
data class LocationPingResult(
    val latitude: Double?, val longitude: Double?, val accuracyMeters: Float?,
    val provider: String?, val fixTimeMs: Long?, val batteryPercent: Int?,
    val charging: Boolean?, val screenOn: Boolean?, val locked: Boolean?,
    val permissionGranted: Boolean,
)

/**
 * The device surface recipes run against. Operated-display operations
 * (launch/observe/tap/type/key/intents) act on the helper virtual display
 * through the existing app-control helper and accessibility tree;
 * phone-local controls (torch/volume/brightness/media/home) act on the
 * phone itself, exactly as the proven MacroDroid recipes did. Unit tests
 * drive the same state machines against a fake.
 */
interface RecipeDevice {
    /** Hook for session-scoped work that must stop when a recipe begins. */
    fun onRecipeStarting() = Unit
    /** null means this route has no lock-state signal; true always blocks shell execution. */
    fun isLocked(): Boolean? = null
    suspend fun runShellCommand(command: String, timeoutMs: Int): ShellCommandResult =
        ShellCommandResult(-1, "", "helper unavailable")
    suspend fun launch(packageName: String): Boolean
    suspend fun observe(): RecipeObservation?
    suspend fun tapText(text: String): Boolean
    /** Acts on the already resolved identity; implementations must not weaken or repeat selection. */
    suspend fun tapNodeIdentity(node: RecipeNode): Boolean = node.text?.let { tapText(it) } ?: false
    /** Optional exact node tap. False means the requested node was absent. */
    suspend fun tapIfPresent(contentDescription: String?, text: String?): Boolean {
        val observation = observe() ?: return false
        val target = contentDescription ?: text ?: return false
        val matches = observation.nodes.filter { (it.contentDescription == target || it.text == target) && "clickable" in it.flags }
        val node = RecipeIdentity.unique(matches) { true } ?: return false
        return tapNodeIdentity(node)
    }
    /** Tap the node with this exact text at (approximately) this top edge:
     *  first-result selection must not land on a same-text node elsewhere. */
    suspend fun tapTextAt(text: String, top: Int): Boolean = tapText(text)
    suspend fun tapEditor(hintContains: String?): Boolean
    suspend fun tapSend(): Boolean
    suspend fun toast(message: String): Boolean = false
    suspend fun notification(title: String, text: String): Boolean = false
    suspend fun screenshot(): Boolean = false
    /** Raw helper response JSON; the default is an explicit refusal when no helper route exists. */
    suspend fun listAppFunctions(packageName: String): String =
        "{\"exitCode\":-1,\"stdout\":\"\",\"stderr\":\"helper unavailable\"}"
    suspend fun locationPing(): LocationPingResult? = null
    suspend fun clipboardWrite(text: String): ClipboardWriteResult = ClipboardWriteResult.FAILED
    suspend fun finishDisplay(keepOpenPackages: Set<String>): String? = null
    suspend fun pasteFromClipboard(): Boolean = false
    suspend fun longPressText(text: String): Boolean = false
    suspend fun tapPoint(x: Int, y: Int): Boolean = false
    suspend fun tapPercent(xPercent: Double, yPercent: Double): Boolean = false
    suspend fun swipePercent(startX: Double, startY: Double, endX: Double, endY: Double, durationMs: Long): Boolean = false
    /** Element-bounds-derived vertical drag; default false keeps unsupported devices honest. */
    suspend fun dragElement(bounds: RecipeBounds, direction: String): Boolean = false
    suspend fun sendIntent(action: String, data: String?, packageName: String?, extras: Map<String, String>, flags: Int): Boolean = false
    suspend fun nodeAction(node: RecipeNode, action: String, args: Map<String, String>): Boolean = false
    suspend fun setWheel(node: RecipeNode, value: Int): FileVerbResult =
        FileVerbResult(false, "Setting a picker wheel is not available on this device route.")
    suspend fun globalAction(action: String): Boolean = false
    /** paths grammar: strokes separated by ';', points by '>', each point "x,y" in percent coordinates 0..100. */
    suspend fun gesturePercent(paths: String, durationMs: Long): Boolean = false
    suspend fun clearFocusedText(): Boolean = false
    suspend fun pressKey(key: String): Boolean = false
    fun listApps(): List<Pair<String, String>> = emptyList()
    fun listUsers(): List<RecipeUserInfo> = emptyList()
    fun listPackages(userId: Int): List<String> = emptyList()
    suspend fun launchInUser(packageName: String, userId: Int): Boolean = false
    suspend fun restartApp(packageName: String, userId: Int): Boolean = false
    suspend fun type(text: String): Boolean
    /** Operated typing is injected directly; hide a main-display IME first when supported. */
    suspend fun prepareForTyping(): Boolean = true
    suspend fun key(key: RecipeKey): Boolean
    suspend fun intentView(packageName: String, uri: String): Boolean
    fun torchState(): Boolean?
    fun torch(state: String): TorchResult
    fun volumeLevel(): Int?
    fun volumeMax(): Int?
    fun volumeStep(direction: String): Boolean
    fun setBrightness(levelPercent: Int): BrightnessResult
    fun media(command: String): Boolean
    fun goHome(): Boolean
    fun mainForegroundPackage(): String?
    fun launcherPackage(): String?
    fun readWorkspaceFile(path: String): FileVerbResult = FileVerbResult(false, "File reading is not available on this device route.")
    fun writeWorkspaceFile(path: String, text: String, append: Boolean): FileVerbResult = FileVerbResult(false, "File writing is not available on this device route.")
    fun searchWorkspaceFiles(query: String, subPath: String?): FileVerbResult = FileVerbResult(false, "File search is not available on this device route.")
    fun editProfile(field: String, value: String): FileVerbResult = FileVerbResult(false, "Profile editing is not available on this device route.")
    fun spawnAgent(fields: Map<String, String>): FileVerbResult = FileVerbResult(false, "Sub-agent spawning is not available on this device route.")
    suspend fun webCapture(url: String): FileVerbResult = FileVerbResult(false, "Web capture is not available on this device route.")
    suspend fun webEvaluateJs(url: String, script: String): FileVerbResult = FileVerbResult(false, "JavaScript evaluation is not available on this device route.")
    fun webSiteMode(fields: Map<String, String>): FileVerbResult = FileVerbResult(false, "Site mode is not available on this device route.")
    fun webScript(fields: Map<String, String>): FileVerbResult = FileVerbResult(false, "Saved scripts are not available on this device route.")
    fun webScriptLoad(name: String): String? = null
    fun webSiteCommand(fields: Map<String, String>): FileVerbResult = FileVerbResult(false, "Site commands are not available on this device route.")
    fun webSiteCommandLookup(host: String, name: String): WebScripts.SiteCommand? = null
    fun webModeRefusal(url: String): String? = null
    fun shareWorkspaceFile(path: String, packageName: String?): Boolean = false
    fun brightnessLevel(): Int? = null
    fun setVolumeLevel(level: Int): Boolean = false
}

/** Per-action gate: each class-C effect receives its exact approval. */
fun interface RecipeApprovalGate {
    suspend fun awaitApproval(recipe: Recipe, values: Map<String, String>): Boolean
}

/** run_once dedupe: a seen key is never sent twice. */
class RecipeDedupeStore(private val seen: MutableSet<String> = mutableSetOf()) {
    @Synchronized fun claim(key: String): Boolean = seen.add(key)
    @Synchronized fun release(key: String) { seen.remove(key) }
    @Synchronized fun contains(key: String): Boolean = key in seen
}

sealed interface RecipeOutcome {
    val message: String
    /** Postcondition read back from the device; success is proven, not assumed. */
    data class Verified(override val message: String) : RecipeOutcome
    /** Dispatched, but no device readback can prove the effect. Said plainly. */
    data class DispatchedUnverified(override val message: String) : RecipeOutcome
    data class Blocked(override val message: String) : RecipeOutcome
    data class Declined(override val message: String) : RecipeOutcome
    data class Failed(override val message: String) : RecipeOutcome
}

data class RecipeRunResult(val outcome: RecipeOutcome, val evidence: List<String>)
data class SandboxStepResult(val exitCode: Int?, val output: String, val timedOut: Boolean, val error: String?)

/**
 * Deterministic recipe executor. Gemma picks the recipe and slots; every
 * transition here is fixed code with a UI-tree or device readback check
 * between steps, bounded retries on pre-effect transitions only, and no
 * blind retry of play or send steps. Evidence lines go to diagnostics
 * (action-events ring) through [evidenceSink].
 */
class RecipeExecutor(
    private val device: RecipeDevice,
    private val approvals: RecipeApprovalGate? = null,
    private val dedupe: RecipeDedupeStore = RecipeDedupeStore(),
    private val evidenceSink: (String) -> Unit = {},
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val registry: List<Recipe> = RecipeRegistry.all,
    private val producerHandler: com.battlesbudz.jarvis.v2.capsule.RecipeProducerHandler? = null,
    private val conversationId: () -> String = { "" },
    isLocked: () -> Boolean = { false },
    unlockSeam: UnlockExceptionSeam? = null,
    private val outwardPacer: OutwardPacer? = null,
    private val sandboxRunner: ((command: String, timeoutMs: Long) -> SandboxStepResult)? = null,
    private val deviceLocked: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val evidence = mutableListOf<String>()
    private val sensitiveEvidenceValues = mutableSetOf<String>()
    private var stageTiming: StageTiming? = null
    private var contentOutcome = false
    private val producerRunKey = "recipe:${java.util.UUID.randomUUID()}"
    private val lockScreenWriteGate = LockScreenWriteGate(isLocked, unlockSeam)

    /** Successful choices live only for this executor/run and are scoped to the foreground app. */
    private val learnedChoices = mutableMapOf<String, RecipeNode>()

    private data class RankedCandidate(val node: RecipeNode, val score: Int, val clues: List<String>)

    private fun rankCandidates(
        packageName: String,
        name: String,
        candidates: List<RecipeNode>,
        observation: RecipeObservation,
    ): List<RankedCandidate> {
        val learned = learnedChoices["$packageName|$name"]
        return candidates.map { node ->
            var score = 0
            val clues = mutableListOf<String>()
            if (node.windowPackage == packageName) { score += 8; clues += "app" }
            val idTail = node.viewId?.substringAfterLast('/').orEmpty().replace('_', ' ')
            if (idTail.equals(name, true) || idTail.contains(name, true)) { score += 18; clues += "resource_id" }
            if (node.className.contains("Button", true) || node.className.contains("MenuItem", true) || node.className.contains("Tab", true)) { score += 5; clues += "role" }
            if (node.context?.contains(name, true) == true) { score += 10; clues += "context" }
            if (node.descendantLabel?.equals(name, true) == true) { score += 12; clues += "descendant" }
            if (node.bounds != null) { score += 1; clues += "visible_bounds" }
            if ("enabled" in node.flags) { score += 2; clues += "enabled" }
            if ("selected" in node.flags) { score += 1; clues += "selected" }
            if (learned != null && RecipeIdentity.same(learned, node)) { score += 30; clues += "learned" }
            RankedCandidate(node, score, clues)
        }.sortedWith(compareByDescending<RankedCandidate> { it.score }.thenBy { it.node.bounds?.top ?: Int.MAX_VALUE }
            .thenBy { it.node.viewId.orEmpty() })
    }

    private fun riskyLabel(label: String): Boolean = Regex("(?i)\\b(send|delete|pay|submit|confirm|remove|erase|overwrite|purchase|buy|approve|save|share|post|publish|install|uninstall|grant|allow|accept|reject|revoke|clear|reset|replace|sign|transfer)\\b")
        .containsMatchIn(label)

    private fun logVisibility(index: Int, type: String, candidates: List<RecipeNode>, observation: RecipeObservation) {
        val hidden = candidates.filterNot(observation::selectable)
        log("imported_step=$index selector_visibility type=$type candidates visible=${candidates.size-hidden.size} hidden=${hidden.size}" +
            hidden.groupBy { it.visibilityReason ?: observation.screenBounds?.let { screen -> RecipeIdentity.visibilityReason(it, observation.topWindowLayer, screen) } ?: "unknown" }
                .entries.joinToString("") { (reason, nodes) -> " excluded_$reason=${nodes.size}" })
    }

    /** Select once when evidence separates candidates; otherwise trial only reversible navigation controls. */
    private suspend fun tapRanked(
        index: Int,
        stepType: String,
        surface: String,
        label: String,
        candidates: List<RecipeNode>,
        before: RecipeObservation,
        expectedText: String? = null,
    ): Boolean {
        val visibleCandidates = candidates.filter(before::selectable)
        logVisibility(index, stepType, candidates, before)
        if (visibleCandidates.isEmpty()) return false
        if (visibleCandidates.any { RecipeIdentity.name(it).isNullOrBlank() && it.viewId.isNullOrBlank() }) {
            log("imported_step=$index selector_rank type=$stepType result=ambiguous_blank_identity")
            return false
        }
        val ranked = rankCandidates(surface, label, visibleCandidates, before)
        ranked.forEachIndexed { position, item ->
            log("imported_step=$index selector_rank type=$stepType candidate=${position + 1} label=${RecipeIdentity.name(item.node)?.take(48) ?: "blank"} resource_id=${item.node.viewId} role=${item.node.className} bounds=${item.node.bounds} score=${item.score} clues=${item.clues.joinToString(",")}")
        }
        val first = ranked.firstOrNull() ?: return false
        if (ranked.size > 1 && riskyLabel(label)) {
            log("imported_step=$index selector_trial type=$stepType result=blocked_risky candidates=${ranked.size}")
            return false
        }
        val clearWinner = ranked.size == 1 || first.score - ranked[1].score >= 8
        if (clearWinner) {
            val ok = device.tapNodeIdentity(first.node)
            log("imported_step=$index selector_choice type=$stepType route=ranked score=${first.score} tapped=$ok")
            if (ok) learnedChoices["$surface|$label"] = first.node
            return ok
        }
        val safeIntent = Regex("(?i)\\b(menu|tab|navigation|open|create|add|compose|new|back|next|settings|home|search|library|playlist|notes?)\\b")
            .containsMatchIn(label)
        val safeTrial = stepType in setOf("click_text", "click_if_present", "ui_click_identity", "ui_click_fab") && safeIntent
        if (!safeTrial) {
            log("imported_step=$index selector_trial type=$stepType result=blocked_unclassified candidates=${ranked.size}")
            return false
        }
        for (position in 0 until 3) {
            val item = ranked[position % ranked.size]
            log("imported_step=$index selector_trial type=$stepType trial=${position + 1} label=${RecipeIdentity.name(item.node)?.take(48) ?: "blank"}")
            if (!device.tapNodeIdentity(item.node)) {
                log("imported_step=$index selector_trial trial=${position + 1} result=tap_failed")
                return false
            }
            val after = device.observe()
            val expectedSeen = expectedText?.let { expected -> after?.nodes?.any { observed ->
                ranked.none { candidate -> RecipeIdentity.same(candidate.node, observed) } &&
                    RecipeIdentity.name(observed)?.contains(expected, true) == true
            } } == true
            val changed = after != null && after.foregroundPackage == surface && after.fingerprint != before.fingerprint
            val verified = after?.foregroundPackage == surface && (if (expectedText != null) expectedSeen else changed)
            log("imported_step=$index selector_trial trial=${position + 1} verification=${if (verified) "passed" else "failed"} fingerprint_changed=$changed expected_text=${expectedText?.take(48) ?: "none"}")
            if (verified) {
                learnedChoices["$surface|$label"] = item.node
                return true
            }
            if (!changed) return false
            val hasInAppBack = after?.nodes?.any { candidate ->
                "clickable" in candidate.flags &&
                    (RecipeIdentity.name(candidate)?.equals("Back", true) == true ||
                        RecipeIdentity.name(candidate)?.equals("Navigate up", true) == true ||
                        candidate.viewId.orEmpty().substringAfterLast('/').contains("navigation", true))
            } == true
            if (after?.foregroundPackage != surface || surface == device.launcherPackage() || !hasInAppBack) {
                log("imported_step=$index selector_trial trial=${position + 1} back_recovery=unsafe stopped=true")
                return false
            }
            val backed = device.key(RecipeKey.BACK)
            val restored = device.observe()
            val recovered = backed && restored?.foregroundPackage == surface
            log("imported_step=$index selector_trial trial=${position + 1} back_recovery=${if (recovered) "passed" else "failed"}")
            if (!recovered) return false
            // Recovery returned to the source surface. Advance to the next ranked candidate.
            continue
        }
        log("imported_step=$index selector_trial result=limit_reached limit=3")
        return false
    }

    private data class FabDecision(val node: RecipeNode?, val reason: String, val semanticCount: Int, val unlabeledCount: Int, val summary: String)

    private fun selectFab(nodes: List<RecipeNode>): FabDecision {
        val eligible = nodes.filter { it.visibleToUser && it.visibilityReason == null && it.windowType !in EXCLUDED_CLICK_WINDOW_TYPES && "password" !in it.flags }
        val semanticWords = Regex("(?i)(?:^|[^a-z])(create|add|compose|new|fab)(?:$|[^a-z])")
        val semantic = eligible.filter { node ->
            if ("clickable" !in node.flags || "enabled" !in node.flags) false
            else {
                val name = listOfNotNull(node.text, node.contentDescription, node.descendantLabel, node.viewId)
                    .joinToString(" ")
                val screenRight = eligible.mapNotNull { it.bounds?.right }.maxOrNull() ?: 0
                val screenBottom = eligible.mapNotNull { it.bounds?.bottom }.maxOrNull() ?: 0
                val bottomRegion = node.bounds?.let { bounds ->
                    val width = bounds.right - bounds.left
                    bounds.bottom >= screenBottom * 0.65 && bounds.right >= screenRight * 0.65 &&
                        width > 0 && width <= screenRight * 0.40
                } ?: false
                semanticWords.containsMatchIn(name) && ("fab" in node.viewId.orEmpty().lowercase() || bottomRegion)
            }
        }
        val fabId = semantic.filter { "fab" in it.viewId.orEmpty().lowercase() }
        val preferred = if (fabId.isNotEmpty()) fabId else semantic
        if (preferred.size == 1) return FabDecision(preferred.single(), "selected", semantic.size, 0, "semantic=${preferred.size}")
        if (preferred.size > 1) return FabDecision(null, "ambiguous_semantic", semantic.size, 0, preferred.joinToString(";") { fabSummary(it) })
        val iconGeometry = eligible.filter { node ->
            "clickable" in node.flags && "enabled" in node.flags && RecipeIdentity.name(node).isNullOrBlank() &&
                (node.className.contains("ImageButton", true) || node.className.contains("ImageView", true) ||
                    node.className.endsWith("Button")) &&
                node.bounds?.let { b ->
                    val width = b.right - b.left; val height = b.bottom - b.top
                    val ratio = if (height == 0) 0.0 else width.toDouble() / height
                    val screenWidth = eligible.mapNotNull { it.bounds?.right }.maxOrNull() ?: 0
                    val screenBottom = eligible.mapNotNull { it.bounds?.bottom }.maxOrNull() ?: 0
                    ratio in 0.8..1.25 && width >= screenWidth * 0.08 && width <= screenWidth * 0.30 &&
                        b.bottom >= screenBottom * 0.65 && b.right >= screenWidth * 0.65
                } == true
        }
        val unlabeled = iconGeometry.filter { it.viewId != null || it.context != null }
        val anonymous = iconGeometry.filter { it.viewId == null && it.context == null }
        return when (unlabeled.size) {
            1 -> FabDecision(unlabeled.single(), "selected_unlabeled", 0, 1, fabSummary(unlabeled.single()))
            0 -> if (anonymous.isNotEmpty()) FabDecision(null, "ambiguous_missing_identity", 0, anonymous.size, anonymous.joinToString(";") { fabSummary(it) })
                else FabDecision(null, "no_candidate", 0, 0, eligible.filter { "clickable" in it.flags }.take(8).joinToString(";") { fabSummary(it) })
            else -> FabDecision(null, "ambiguous_unlabeled", 0, unlabeled.size, unlabeled.joinToString(";") { fabSummary(it) })
        }
    }

    private fun fabSummary(node: RecipeNode): String = "${RecipeIdentity.name(node)?.take(32) ?: "blank"}/${node.viewId ?: "no_id"}/${node.className}/${node.bounds}"

    internal companion object {
        /** Imported step dispatch cases; kept equal to the validator and import boundary sets. */
        val HANDLED_STEP_TYPES = setOf(
            "toast", "notification", "intent_view", "media_play_from_search", "open_url", "launch_app",
            "set_timer", "set_alarm", "torch", "ui_click", "ui_click_xy_percent", "take_picture", "swipe", "gesture", "type_text",
            "send_message", "shell_command", "sandbox_command", "open_thread", "focus_field", "press_back", "volume_step", "media_control",
            "go_home", "screenshot", "brightness", "long_press_text", "clipboard_write", "paste_clipboard",
            "dismiss_overlay", "click_text", "probe_state", "wait_seconds", "write_audit",
            "ui_click_identity", "click_if_present", "drag_element",
            "ui_click_fab",
            "node_action", "set_wheel", "global_action", "double_tap", "clear_text", "scroll",
            "press_key", "wait_for", "read_screen", "list_apps", "share_text", "calendar_event", "repeat_until",
            "app_function_list", "list_users", "list_packages", "restart_app",
            "find_text", "list_elements", "extract_text", "dialog_state", "diagnose_screen",
            "show_alarms", "dial", "compose_email", "create_note", "reminder", "finish_display",
            "read_file", "write_file", "search_files", "share_file", "settings_list", "settings_set",
            "profile_edit", "run_bundled_script", "spawn_agent", "web_capture", "web_evaluate_js", "web_site_mode", "web_script", "web_site_command",
            "ask_user", "handle_obstacle", "end_not_done", "get_location",
        )
        /** Spotify chrome/chip labels that are never a search result row. */
        val SPOTIFY_CHROME_TEXTS = setOf(
            "play", "pause", "play playlist", "home", "search", "your library",
            "premium", "create", "all", "songs", "playlists", "artists",
            "albums", "podcasts & shows", "profiles", "genres & moods",
            "recent searches", "see all", "more options", "top result", "episodes",
            "cancel", "clear", "back", "close", "not now", "maybe later")
        val NODE_ACTIONS = setOf("click","long_click","scroll_forward","scroll_backward","scroll_up","scroll_down","scroll_left","scroll_right","set_text","copy","cut","paste","select","clear_selection","expand","collapse","dismiss","focus","clear_focus","accessibility_focus","clear_accessibility_focus","next_at_movement_granularity","previous_at_movement_granularity","next_html_element","previous_html_element","set_selection","show_on_screen","ime_enter","set_progress","move_window","page_up","page_down","page_left","page_right","context_click","press_and_hold")
        val GLOBAL_ACTIONS = setOf("back","home","recents","notifications","quick_settings","power_dialog","toggle_split_screen","lock_screen","take_screenshot","keycode_headset_hook","accessibility_button","accessibility_button_chooser","accessibility_shortcut","dismiss_notification_shade","dpad_up","dpad_down","dpad_left","dpad_right","dpad_center")
        val PRESS_KEYS = setOf("enter","backspace","delete","tab","escape","space","dpad_up","dpad_down","dpad_left","dpad_right","dpad_center","volume_up","volume_down","mute","media_play_pause","media_next","media_previous","ctrl_a","ctrl_c","ctrl_v","ctrl_x","ctrl_z")
    }

    private fun log(line: String) {
        val scrubbed = SecretRedactor.scrub(line)
        val safe = PersonalContentMasker.mask(scrubbed, sensitiveEvidenceValues)
        evidence += safe
        evidenceSink("Recipe $safe")
    }

    suspend fun run(name: String, slots: Map<String, String>): RecipeRunResult {
        evidence.clear()
        sensitiveEvidenceValues.clear()
        device.onRecipeStarting()
        contentOutcome = false
        stageTiming = StageTiming(clock, "wall_ms")
        val recipe = registry.firstOrNull { it.name == name }
            ?: return finish(RecipeOutcome.Failed(
                "Unknown recipe '$name'. Known recipes: ${registry.joinToString { it.name }}."))
        stageTiming?.mark(Stage.RECIPE_CHOSEN)
        if (recipe.status == RecipeStatus.BROKEN)
            return finish(RecipeOutcome.Blocked("Recipe ${recipe.name} is marked broken and is not offered."))
        if (recipe.steps.any(RecipeCoordinateSteps::isCoordinateStep))
            return finish(RecipeOutcome.Blocked("Recipe coordinate actions are not supported; recipes use identities only."))
        if (recipe.steps.any { it.type == "web_evaluate_js" } && recipe.recipeClass != RecipeClass.C)
            return finish(RecipeOutcome.Blocked("web_evaluate_js requires class C per-action approval."))
        if (recipe.steps.any { it.type == "web_site_mode" && it.fields["action"] == "set" } && recipe.recipeClass != RecipeClass.C)
            return finish(RecipeOutcome.Blocked("web_site_mode requires class C per-action approval."))
        if (recipe.steps.any { it.type == "web_script" && (it.fields["action"] in setOf("save", "run", "delete") || Regex("^\\{[a-z][a-z0-9_]*}$").matches(it.fields["action"].orEmpty())) } && recipe.recipeClass != RecipeClass.C)
            return finish(RecipeOutcome.Blocked("web_script requires class C per-action approval."))
        if (recipe.steps.any { it.type == "web_site_command" && (it.fields["action"] in setOf("add", "remove", "run") || Regex("^\\{[a-z][a-z0-9_]*}$").matches(it.fields["action"].orEmpty())) } && recipe.recipeClass != RecipeClass.C)
            return finish(RecipeOutcome.Blocked("web_site_command requires class C per-action approval."))
        val validated = try {
            val recipeErrors = RecipeValidator.validate(recipe)
            val badAction = recipe.steps.firstOrNull { step ->
            (step.type == "node_action" && step.fields["action"] !in NODE_ACTIONS) ||
                (step.type == "global_action" && step.fields["action"] !in GLOBAL_ACTIONS) ||
                (step.type == "press_key" && step.fields["key"] !in PRESS_KEYS)
        }
            if (badAction != null) return finish(RecipeOutcome.Blocked("Unknown ${badAction.type} action/key; nothing ran."))
            if (recipeErrors.isNotEmpty())
                return finish(RecipeOutcome.Failed("Recipe ${recipe.name} failed validation: $recipeErrors"))
            when (val result = RecipeInputs.validate(recipe, slots)) {
                is RecipeInputValidation.Rejected -> return finish(RecipeOutcome.Failed(result.reason))
                is RecipeInputValidation.Valid -> result
            }
        } catch (failure: Throwable) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            return finish(RecipeOutcome.Failed("Recipe ${recipe.name} stopped: malformed/internal error ${failure.javaClass.simpleName}; nothing ran."))
        }
        val values = validated.values
        val hiddenSlots = recipe.steps.flatMap { step ->
            val fields = when (step.type) {
                "write_file" -> listOf("text")
                "search_files" -> listOf("query")
                "profile_edit" -> listOf("value")
                "spawn_agent" -> listOf("title", "task")
                "web_evaluate_js" -> listOf("script")
                "web_script" -> listOf("script")
                "web_site_command" -> listOf("target")
                "run_bundled_script" -> listOf("input")
                "ask_user" -> listOf("question", "options")
                "handle_obstacle" -> listOf("obstacle")
                "end_not_done" -> listOf("reason")
                else -> emptyList()
            }
            fields.flatMap { key -> Regex("\\{([a-z][a-z0-9_]*)}").findAll(step.fields[key].orEmpty()).map { it.groupValues[1] }.toList() }
        }.toSet()
        val personalNames = setOf("recipient", "text", "query", "message", "body", "title", "subject", "search_query", "transcript")
        recipe.inputs.filter { input -> input.sensitive || input.name.lowercase() in personalNames || input.name in hiddenSlots }
            .mapNotNull { values[it.name] }.filter { it.length >= 2 }.forEach(sensitiveEvidenceValues::add)
        val personalFields = setOf("recipient", "text", "query", "message", "body", "title", "subject")
        recipe.steps.flatMap { it.fields.filterKeys { key -> key.lowercase() in personalFields }.values }
            .filterNot { Regex("\\{[a-z][a-z0-9_]*}").matches(it) }.filter { it.length >= 2 }.forEach(sensitiveEvidenceValues::add)
        val logValues = values.mapValues { (name, value) -> if (name in hiddenSlots) "[redacted]" else value }
        if (recipe.steps.any { it.type in setOf("ask_user", "handle_obstacle", "end_not_done", "profile_edit", "run_bundled_script", "spawn_agent", "web_capture", "web_evaluate_js", "web_site_mode", "web_script", "web_site_command") }) contentOutcome = true
        val loggedSlots = if (recipe.steps.any { it.type == "sandbox_command" }) "omitted"
            else RecipeInputs.redacted(recipe, logValues)
        log("run name=${recipe.name} v${recipe.version} class=${recipe.recipeClass} " +
            "status=${recipe.status} slots=$loggedSlots")
        lockScreenWriteGate.refusalFor(recipe.name, recipe.steps.map { it.type })?.let {
            return finish(RecipeOutcome.Blocked(it))
        }
        recipe.startState?.let { start ->
            val failure = normalizeStart(start)
            if (failure != null) return finish(RecipeOutcome.Failed(failure))
        }
        if (recipe.recipeClass == RecipeClass.C && approvals == null)
            return finish(RecipeOutcome.Blocked(
                "Recipe ${recipe.name} is class C and needs your exact approval; no approval gate is installed, so nothing ran."))
        val requiresApproval = recipe.approvalRequired || recipe.approvalPerAction
        if (!requiresApproval && recipe.steps.none { it.type == "send_message" })
            stageTiming?.mark(Stage.ACTION_DISPATCHED)
        val outcome = try {
            if (recipe.source == "macro" && recipe.macroText != null)
                MacroDroidMacro.execute(recipe, values, device, sleeper, ::log)
            else if (recipe.source == "imported") executeImported(recipe, values, validated.derived)
            else when (recipe.name) {
                "open-app" -> openApp(values, validated.derived)
                "youtube-search" -> youtubeSearch(values, validated.derived)
                "flashlight" -> flashlight(values)
                "volume-step" -> volumeStep(values)
                "brightness" -> brightness(values)
                "go-home" -> goHome()
                "media-control" -> mediaControl(values)
                "play-music" -> playMusic(values)
                "send-message" -> sendMessage(recipe, values)
                else -> RecipeOutcome.Failed(
                    "Recipe ${recipe.name} is in the registry but has no native executor yet; nothing ran.")
            }
        } catch (failure: Throwable) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            RecipeOutcome.Failed("Recipe ${recipe.name} stopped: malformed/internal error ${failure.javaClass.simpleName}; nothing further ran.")
        }
        stageTiming?.mark(Stage.APP_RESPONDED)
        if (outcome is RecipeOutcome.Verified) stageTiming?.mark(Stage.DONE_VERIFIED)
        return finish(outcome)
    }

    private suspend fun awaitApprovalTimed(gate: RecipeApprovalGate, recipe: Recipe, values: Map<String, String>): Boolean {
        stageTiming?.mark(Stage.APPROVAL_SHOWN)
        val approved = gate.awaitApproval(recipe, values)
        stageTiming?.mark(Stage.APPROVAL_ANSWERED)
        if (approved && recipe.name != "send-message" && recipe.steps.none { it.type == "send_message" })
            stageTiming?.mark(Stage.ACTION_DISPATCHED)
        return approved
    }

    private fun markerMatches(marker: RecipeScreenMarker, observation: RecipeObservation): Boolean {
        val seen = observation.nodes.any { node -> when (marker.kind) {
            "text" -> node.text == marker.value
            "content_description" -> node.contentDescription == marker.value
            "resource_id" -> node.viewId == marker.value
            else -> false
        } }
        return seen == marker.present
    }

    private fun screenMatches(start: RecipeStartState, screen: String, observation: RecipeObservation): Boolean =
        start.screens[screen].orEmpty().isNotEmpty() && start.screens[screen].orEmpty().all { markerMatches(it, observation) }

    private fun classifyStart(start: RecipeStartState, observation: RecipeObservation): String {
        if (observation.foregroundPackage != start.packageName) return "wrong_app_foreground"
        if (screenMatches(start, start.expected, observation)) return "correct_start"
        return listOf("menu", "dialog", "editor", "list").firstOrNull { screenMatches(start, it, observation) } ?: "unknown"
    }

    /** Normalize only declared starts. Every recovery action is followed by a fresh marker observation. */
    private suspend fun normalizeStart(start: RecipeStartState): String? {
        var observation = device.observe() ?: run {
            log("start_state starting=unknown package=unavailable markers=none allowed_recovery=none")
            log("start_state final=unverified tries=0")
            return "Could not observe the screen required by this recipe."
        }
        val starting = classifyStart(start, observation)
        fun markerEvidence(value: RecipeObservation): String = start.screens.flatMap { (screen, markers) ->
            markers.map { marker ->
                val seen = markerMatches(marker.copy(present = true), value)
                "$screen:${marker.kind}=${marker.value.take(48)}:${if (seen) "seen" else "absent"}"
            }
        }.take(20).joinToString("|").ifBlank { "none" }
        val initialOptions = when (starting) {
            "wrong_app_foreground" -> "launch_target"
            "menu", "dialog" -> "identified_close_or_back"
            "editor" -> if (start.expected == "list") "back_if_empty" else "none"
            else -> "none"
        }
        log("start_state starting=$starting package=${observation.foregroundPackage} markers=${markerEvidence(observation)} expected=${start.expected} allowed_recovery=$initialOptions tries=0")
        if (starting == "correct_start") {
            log("start_state final=verified tries=0 recovery=none")
            return null
        }
        var tries = 0
        while (tries < 3) {
            val state = classifyStart(start, observation)
            if (state == "correct_start") return null
            val action = when {
                state == "wrong_app_foreground" -> "launch"
                state == "menu" || state == "dialog" -> {
                    val dismiss = observation.nodes.filter { node ->
                        "clickable" in node.flags && "enabled" in node.flags &&
                            RecipeIdentity.name(node)?.let { it.equals("Close", true) || it.equals("Dismiss", true) } == true
                    }
                    if (dismiss.size == 1) "dismiss_control" else "back"
                }
                state == "editor" && start.expected == "list" -> {
                    if (observation.nodes.any { node -> "editable" in node.flags && !node.text.isNullOrBlank() &&
                            node.text != node.hintText }) {
                        log("start_state recovery=refused_unsaved_editor verification=not_attempted tries=$tries")
                        log("start_state final=unverified tries=$tries recovery=refused_unsaved_editor")
                        return "An editor contains text, so it was left open to protect your work. Close or save it, then try again."
                    }
                    "back"
                }
                else -> {
                    log("start_state recovery=none state=$state verification=failed tries=$tries")
                    log("start_state final=unverified tries=$tries recovery=none")
                    return "Could not verify the required ${start.expected} screen. Observed $state in ${observation.foregroundPackage}; no recovery action was safe."
                }
            }
            tries++
            val dispatched = when (action) {
                "launch" -> device.launch(start.packageName)
                "dismiss_control" -> {
                    val node = observation.nodes.single { "clickable" in it.flags && "enabled" in it.flags &&
                        RecipeIdentity.name(it)?.let { label -> label.equals("Close", true) || label.equals("Dismiss", true) } == true }
                    device.tapNodeIdentity(node)
                }
                else -> device.key(RecipeKey.BACK)
            }
            if (action == "launch") sleeper(700)
            val after = device.observe()
            val verified = after != null && classifyStart(start, after) == "correct_start"
            log("start_state recovery=$action dispatched=$dispatched verification=${if (verified) "passed" else "failed"} try=$tries observed=${after?.let { classifyStart(start, it) } ?: "unavailable"} markers=${after?.let(::markerEvidence) ?: "none"}")
            if (verified) {
                log("start_state final=verified tries=$tries recovery=$action")
                return null
            }
            if (!dispatched || after == null) break
            observation = after
            if (action != "launch" && classifyStart(start, observation) !in setOf("menu", "dialog", "editor")) break
        }
        log("start_state final=unverified tries=$tries limit=3")
        return "Could not reach the required ${start.expected} screen after $tries verified recovery attempt(s)."
    }

    private class ImportedDispatchState(val slots: MutableMap<String, String>) {
        val sandboxSummaries = mutableListOf<String>()
        var readbackVerified = false
        var terminalFileOutcome: RecipeOutcome? = null
        var finishDisplayVerifiedMessage: String? = null
        var expectedClipboardText: String? = null
        var lastVerifiedMessage: String? = null
        fun expand(value: String): String = Regex("\\{([a-z][a-z0-9_]*)\\}")
            .replace(value) { slots[it.groupValues[1]] ?: "" }
    }

    private sealed interface ImportedStepDispatch {
        data class Terminal(val outcome: RecipeOutcome) : ImportedStepDispatch
        data class Outcome(val outcome: RecipeOutcome) : ImportedStepDispatch
    }

    private suspend fun dispatchImportedGroup1(
        recipe: Recipe, values: Map<String, String>, derived: Map<String, String>,
        step: RecipeStep, fields: Map<String, String>, index: Int, state: ImportedDispatchState,
    ): ImportedStepDispatch = ImportedStepDispatch.Outcome(when (step.type) {
                "web_capture" -> {
                    val errors = WebVerbs.validateCapture(fields)
                    val url = fields["url"].orEmpty()
                    if (errors.isNotEmpty() || WebVerbs.hostOf(url) == null) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_capture ${errors.joinToString().ifBlank { "url is invalid" }}"))
                    val result = device.webCapture(url)
                    log("imported_step=$index web_capture host=${WebVerbs.hostOf(url)} ok=${result.ok} message_length=${result.message.length}")
                    if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                }
                "web_evaluate_js" -> {
                    val errors = WebVerbs.validateEvaluate(fields)
                    val url = fields["url"].orEmpty(); val script = fields["script"].orEmpty()
                    if (errors.isNotEmpty() || WebVerbs.hostOf(url) == null) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_evaluate_js ${errors.joinToString().ifBlank { "url is invalid" }}"))
                    if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_evaluate_js requires class C per-action approval."))
                    val gate = approvals ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_evaluate_js needs an exact approval gate."))
                    if (!awaitApprovalTimed(gate, recipe, state.slots + mapOf("web_url" to url, "web_script" to script)))
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined web_evaluate_js."))
                    val result = device.webEvaluateJs(url, script)
                    log("imported_step=$index web_evaluate_js host=${WebVerbs.hostOf(url)} script_length=${script.length} ok=${result.ok} message_length=${result.message.length}")
                    if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                }
                "web_site_mode" -> {
                    val errors = WebVerbs.validateSiteMode(fields)
                    if (errors.isNotEmpty()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_mode ${errors.joinToString()}"))
                    val action = fields["action"].orEmpty(); val host = fields["host"].orEmpty().lowercase()
                    if (action == "set") {
                        if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction)
                            return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_mode requires class C per-action approval."))
                        val gate = approvals ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_mode needs an exact approval gate."))
                        if (!awaitApprovalTimed(gate, recipe, state.slots + mapOf("site_host" to host, "site_mode" to fields["mode"].orEmpty())))
                            return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined web_site_mode."))
                    }
                    val result = device.webSiteMode(fields)
                    log("imported_step=$index web_site_mode action=$action host=$host${if (action == "set") " mode=${fields["mode"]}" else ""} ok=${result.ok}")
                    if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                }
                "web_script" -> {
                    val errors = WebScripts.validateScript(fields)
                    if (errors.isNotEmpty()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_script ${errors.joinToString()}"))
                    val action = fields["action"].orEmpty(); val name = fields["name"].orEmpty()
                    if (action == "list") {
                        val result = device.webScript(fields)
                        log("imported_step=$index web_script action=list name=- ok=${result.ok} message_length=${result.message.length}")
                        if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                    } else {
                        if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction)
                            return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_script requires class C per-action approval."))
                        val gate = approvals ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_script needs an exact approval gate."))
                        when (action) {
                            "save" -> {
                                val script = fields["script"].orEmpty()
                                if (!awaitApprovalTimed(gate, recipe, state.slots + mapOf("script_name" to name, "web_script" to script)))
                                    return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined web_script."))
                                val result = device.webScript(fields)
                                log("imported_step=$index web_script action=save name=$name script_length=${script.length} ok=${result.ok} message_length=${result.message.length}")
                                if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                            }
                            "delete" -> {
                                if (!awaitApprovalTimed(gate, recipe, state.slots + mapOf("script_name" to name))) return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined web_script."))
                                val result = device.webScript(fields)
                                log("imported_step=$index web_script action=delete name=$name ok=${result.ok} message_length=${result.message.length}")
                                if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                            }
                            "run" -> {
                                val url = fields["url"].orEmpty()
                                val script = device.webScriptLoad(name) ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("No saved script named $name."))
                                val refusal = device.webModeRefusal(url)
                                if (refusal != null) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed(refusal))
                                if (!awaitApprovalTimed(gate, recipe, state.slots + mapOf("script_name" to name, "web_url" to url, "web_script" to script)))
                                    return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined web_script."))
                                val result = device.webEvaluateJs(url, script)
                                log("imported_step=$index web_script action=run name=$name script_length=${script.length} ok=${result.ok} message_length=${result.message.length}")
                                if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                            }
                            else -> return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_script action is invalid."))
                        }
                    }
                }
                "web_site_command" -> {
                    val errors = WebScripts.validateSiteCommand(fields)
                    if (errors.isNotEmpty()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_command ${errors.joinToString()}"))
                    val action = fields["action"].orEmpty(); val host = fields["host"].orEmpty().lowercase(); val name = fields["name"].orEmpty()
                    if (action == "list") {
                        val result = device.webSiteCommand(fields)
                        log("imported_step=$index web_site_command action=list host=${host.ifBlank { "all" }} name=- ok=${result.ok} message_length=${result.message.length}")
                        if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                    } else if (action == "add" || action == "remove") {
                        if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction)
                            return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_command requires class C per-action approval."))
                        val gate = approvals ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_command needs an exact approval gate."))
                        val approvalValues = if (action == "add") state.slots + mapOf("site_host" to host, "site_command" to name,
                            "site_command_kind" to fields["kind"].orEmpty(), "site_command_target" to fields["target"].orEmpty())
                            else state.slots + mapOf("site_host" to host, "site_command" to name)
                        if (!awaitApprovalTimed(gate, recipe, approvalValues)) return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined web_site_command."))
                        val result = device.webSiteCommand(fields)
                        log("imported_step=$index web_site_command action=$action host=$host name=$name kind=${fields["kind"] ?: "-"} ok=${result.ok} message_length=${result.message.length}")
                        if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                    } else if (action == "run") {
                        val command = device.webSiteCommandLookup(host, name) ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("No site command $name for $host."))
                        val url: String
                        val script: String?
                        if (command.kind == "script") {
                            url = fields["url"].orEmpty()
                            if (url.isBlank() || WebVerbs.hostOf(url) != host) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_command script run URL host must match $host."))
                            script = device.webScriptLoad(command.target) ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("No saved script named ${command.target}."))
                            device.webModeRefusal(url)?.let { return ImportedStepDispatch.Terminal(RecipeOutcome.Failed(it)) }
                        } else {
                            url = command.target
                            script = null
                            device.webModeRefusal(url)?.let { return ImportedStepDispatch.Terminal(RecipeOutcome.Failed(it)) }
                        }
                        if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction)
                            return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_command requires class C per-action approval."))
                        val gate = approvals ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_command needs an exact approval gate."))
                        val approvalValues = state.slots + mapOf("site_host" to host, "site_command" to name,
                            "site_command_kind" to command.kind, "site_command_target" to command.target) +
                            (if (script == null) emptyMap() else mapOf("web_url" to url, "web_script" to script))
                        if (!awaitApprovalTimed(gate, recipe, approvalValues)) return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined web_site_command."))
                        val result = if (script == null) device.webCapture(url) else device.webEvaluateJs(url, script)
                        log("imported_step=$index web_site_command action=run host=$host name=$name kind=${command.kind} ok=${result.ok} message_length=${result.message.length}${if (script == null) "" else " script_length=${script.length}"}")
                        if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                    } else return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("web_site_command action is invalid."))
                }
                "read_file" -> {
                    val path = fields["path"].orEmpty()
                    if (path.isBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("read_file needs a path."))
                    val result = device.readWorkspaceFile(path)
                    contentOutcome = true
                    log("imported_step=$index read_file path=$path ok=${result.ok} message_length=${result.message.length}")
                    if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                }
                "search_files" -> {
                    val query = fields["query"].orEmpty()
                    if (query.isBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("search_files needs a query."))
                    val result = device.searchWorkspaceFiles(query, fields["path"])
                    contentOutcome = true
                    log("imported_step=$index search_files query_length=${query.length} ok=${result.ok}")
                    if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                }
                "run_bundled_script" -> {
                    val script = fields["script"].orEmpty()
                    val input = fields["input"]
                    val errors = BundledScripts.validate(script, input)
                    if (errors.isNotEmpty()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("run_bundled_script ${errors.joinToString()}"))
                    val result = BundledScripts.run(script, input)
                    log("imported_step=$index run_bundled_script script=$script input_length=${input.orEmpty().length} ok=${result.ok}")
                    if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                }
                "settings_list" -> {
                    val torch = device.torchState()?.let { if (it) "on" else "off" } ?: "unknown"
                    val brightness = device.brightnessLevel()?.let { "$it%" } ?: "unknown"
                    val volume = device.volumeLevel()?.let { current -> device.volumeMax()?.let { "$current/$it" } ?: "$current/unknown" } ?: "unknown"
                    val message = listOf("torch: $torch (${FaradaySettings.describe("torch")})", "brightness: $brightness (${FaradaySettings.describe("brightness")})", "volume: $volume (${FaradaySettings.describe("volume")})").joinToString("\n")
                    RecipeOutcome.Verified(message)
                }
                "write_file", "share_file", "settings_set", "profile_edit", "spawn_agent" -> {
                    if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("${step.type} requires class C per-action approval."))
                    val spawnParsed = if (step.type == "spawn_agent") SpawnAgentVerb.parse(fields) ?:
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("spawn_agent fields are invalid.")) else null
                    val approvalValues = when (step.type) {
                        "write_file" -> mapOf("write_path" to fields["path"].orEmpty(), "write_text" to fields["text"].orEmpty(), "write_append" to ((fields["append"]?.toBooleanStrictOrNull() ?: false).toString()))
                        "share_file" -> mapOf("share_path" to fields["path"].orEmpty(), "share_package" to fields["package"].orEmpty())
                        "profile_edit" -> mapOf("profile_field" to fields["field"].orEmpty(), "profile_value" to fields["value"].orEmpty())
                        "spawn_agent" -> mapOf(
                            "spawn_title" to spawnParsed!!.title,
                            "spawn_task" to spawnParsed.task,
                            "spawn_max_tool_calls" to spawnParsed.maxToolCalls.toString(),
                            "spawn_max_wall_minutes" to (spawnParsed.maxWallMs / 60_000L).toString(),
                            "spawn_tool_groups" to spawnParsed.toolGroups.joinToString(","),
                        )
                        else -> mapOf("setting" to fields["setting"].orEmpty(), "setting_value" to fields["value"].orEmpty())
                    }
                    if (step.type == "profile_edit") {
                        val field = fields["field"].orEmpty(); val value = fields["value"]
                        if (value == null || ProfileStore.validate(field, value).isNotEmpty() || field !in ProfileStore.FIELDS)
                            return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("profile_edit field or value is invalid."))
                    }
                    val gate = approvals ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("${step.type} needs an exact approval gate."))
                    if (!awaitApprovalTimed(gate, recipe, state.slots + approvalValues)) return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined ${step.type}."))
                    if (step.type == "spawn_agent") {
                        val result = device.spawnAgent(fields)
                        log("imported_step=$index spawn_agent title_length=${spawnParsed!!.title.length} task_length=${spawnParsed.task.length} max_tool_calls=${spawnParsed.maxToolCalls} max_wall_minutes=${spawnParsed.maxWallMs / 60_000L} tool_groups=${spawnParsed.toolGroups.size} ok=${result.ok}")
                        if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                    } else if (step.type == "profile_edit") {
                        val field = fields["field"].orEmpty(); val value = fields["value"] ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("profile_edit needs a value."))
                        val result = device.editProfile(field, value)
                        log("imported_step=$index profile_edit field=$field value_length=${value.length} ok=${result.ok}")
                        if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                    } else {
                    when (step.type) {
                        "write_file" -> {
                            val path = fields["path"].orEmpty(); val text = fields["text"] ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("write_file needs text."))
                            val result = device.writeWorkspaceFile(path, text, fields["append"]?.toBooleanStrictOrNull() ?: false)
                            log("imported_step=$index write_file path=$path ok=${result.ok}")
                            if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                        }
                        "share_file" -> {
                            val path = fields["path"].orEmpty(); val pkg = fields["package"]?.takeIf { it.isNotBlank() }
                            if (pkg != null && !RecipeFences.validPackageName(pkg)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("share_file package is invalid."))
                            val ok = device.shareWorkspaceFile(path, pkg)
                            log("imported_step=$index share_file path=$path ok=$ok")
                            if (ok) RecipeOutcome.DispatchedUnverified("Share chooser dispatched.") else RecipeOutcome.Failed("Workspace file could not be shared.")
                        }
                        "settings_set" -> {
                            val name = fields["setting"].orEmpty(); val value = fields["value"].orEmpty()
                            if (name !in FaradaySettings.NAMES || !FaradaySettings.validValue(name, value)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("settings_set accepts only allowlisted settings and valid values."))
                            when (name) {
                                "torch" -> flashlight(mapOf("state" to value))
                                "brightness" -> brightness(mapOf("level" to value))
                                else -> {
                                    val target = value.toInt()
                                    val max = device.volumeMax()
                                    if (max == null || target > max) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Volume level must not exceed the device maximum ${max ?: "unknown"}."))
                                    if (!device.setVolumeLevel(target)) RecipeOutcome.Failed("Volume level was not accepted.")
                                    else {
                                        val after = device.volumeLevel()
                                        when { after == null -> RecipeOutcome.DispatchedUnverified("Set volume to $target; the level could not be read back."); after == target -> RecipeOutcome.Verified("Volume set to $target (read back). "); else -> RecipeOutcome.Failed("Volume was asked for $target but read back $after.") }
                                    }
                                }
                            }
                        }
                        else -> error("Unexpected approved step type: ${step.type}")
                    }
                }
                }
                "get_location" -> {
                    contentOutcome = true
                    val ping = device.locationPing()
                    if (ping == null || !ping.permissionGranted)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Location permission is not granted or no location is available; nothing was sent anywhere."))
                    fun state(value: Boolean?) = value?.toString() ?: "unknown"
                    val stateFields = "battery_percent=${ping.batteryPercent ?: "unknown"} charging=${state(ping.charging)} " +
                        "screen_on=${state(ping.screenOn)} locked=${state(ping.locked)}"
                    if (ping.latitude == null || ping.longitude == null)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("No location fix is available; $stateFields"))
                    val fieldsLine = String.format(Locale.US,
                        "location lat=%.6f lon=%.6f accuracy_m=%s provider=%s fix_time_ms=%s battery_percent=%s charging=%s screen_on=%s locked=%s",
                        ping.latitude, ping.longitude,
                        ping.accuracyMeters?.let { String.format(Locale.US, "%.0f", it) } ?: "unknown",
                        ping.provider ?: "unknown", ping.fixTimeMs?.toString() ?: "unknown",
                        ping.batteryPercent?.toString() ?: "unknown", state(ping.charging), state(ping.screenOn), state(ping.locked))
                    log("imported_step=$index get_location fix_available=true")
                    RecipeOutcome.Verified(fieldsLine)
                }
                "toast" -> {
                    val message = fields["toast"] ?: fields["message"] ?: fields["text"] ?: fields["value"].orEmpty()
                    if (message.isBlank() || message.length > 500) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("toast needs non-blank text up to 500 characters."))
                    if (device.toast(message)) RecipeOutcome.DispatchedUnverified("Toast shown.") else RecipeOutcome.Failed("Toast was not accepted.")
                }
                "notification" -> {
                    val title = fields["title"].orEmpty(); val text = fields["text"] ?: fields["message"].orEmpty()
                    if (title.isBlank() && text.isBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("notification needs a title or text."))
                    if (listOf(title, text).any { it.length > 500 }) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("notification fields must be at most 500 characters."))
                    if (device.notification(title.ifBlank { "Faraday" }, text)) RecipeOutcome.DispatchedUnverified("Notification posted.")
                    else RecipeOutcome.Failed("Notification could not be posted; check POST_NOTIFICATIONS permission.")
                }
                "media_play_from_search" -> {
                    val pkg=fields["package"].orEmpty(); val query=fields["query"].orEmpty()
                    if (!RecipeFences.validPackageName(pkg) || query.isBlank() || query.length > 500) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("media_play_from_search needs a valid package and non-blank query."))
                    val accepted=device.sendIntent("android.media.action.MEDIA_PLAY_FROM_SEARCH", null, pkg, mapOf("query" to query), 0)
                    log("imported_step=$index media_play_from_search package=$pkg accepted=$accepted")
                    if (accepted) RecipeOutcome.DispatchedUnverified("Media search intent dispatched.") else RecipeOutcome.Failed("Media search intent was rejected.")
                }
                "open_url" -> {
                    val raw=fields["url"] ?: fields["value"].orEmpty()
                    val uri=runCatching { java.net.URI(raw) }.getOrNull()
                    val pkg=fields["package"]
                    if (uri == null || uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank() || (pkg != null && !RecipeFences.validPackageName(pkg))) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("open_url needs an http(s) URL and an optional valid package."))
                    val accepted=device.sendIntent("android.intent.action.VIEW", raw, pkg, emptyMap(), 0)
                    if (accepted) RecipeOutcome.DispatchedUnverified("URL open intent dispatched.") else RecipeOutcome.Failed("URL open intent was rejected.")
                }
                "take_picture" -> {
                    val raw=fields["value"]
                    if (raw != null && raw.lowercase() !in setOf("true", "1")) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("take_picture accepts only true or an empty object."))
                    // ACTION_IMAGE_CAPTURE hands control to the camera; capture completion is user/camera controlled.
                    if (device.sendIntent("android.media.action.IMAGE_CAPTURE", null, null, emptyMap(), 0)) RecipeOutcome.DispatchedUnverified("Camera capture intent dispatched; capture completion is unverified.") else RecipeOutcome.Failed("Camera capture intent was rejected.")
                }
                "swipe" -> RecipeOutcome.Blocked("Coordinate-based swipes are not supported.")
                "screenshot" -> {
                    val raw=fields["value"]; if(raw!=null&&raw.lowercase() !in setOf("true","1")) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("screenshot accepts only true or an empty object."))
                    if(device.screenshot()) RecipeOutcome.Verified("Screenshot capture completed and was saved.") else RecipeOutcome.Failed("Screenshot unavailable; enable the accessibility service and use Android 11 or newer.")
                }
                "long_press_text" -> {
                    val surface=fields["surface"]; val text=fields["target_text"] ?: fields["text"].orEmpty()
                    if(text.isBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("long_press_text needs non-blank text."))
                    if(surface!=null && !RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("long_press_text surface is not a valid package name."))
                    if(surface!=null && device.observe()?.foregroundPackage!=surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("long_press_text surface is not foreground."))
                    if(device.longPressText(text)) RecipeOutcome.DispatchedUnverified("Long press dispatched.") else RecipeOutcome.Failed("Long press target was not found or could not be pressed.")
                }
                "clipboard_write" -> {
                    val text=fields["text"] ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("clipboard_write needs a text field."))
                    if(text.length>10000) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("clipboard_write text exceeds 10000 characters."))
                    when (device.clipboardWrite(text)) {
                        ClipboardWriteResult.VERIFIED -> {
                            state.expectedClipboardText = text
                            RecipeOutcome.Verified("Clipboard updated and read back.")
                        }
                        ClipboardWriteResult.SET_READBACK_UNAVAILABLE -> {
                            state.expectedClipboardText = text
                            RecipeOutcome.DispatchedUnverified("Clipboard set; readback unavailable, so contents are unverified.")
                        }
                        ClipboardWriteResult.FAILED -> RecipeOutcome.Failed("Clipboard write failed.")
                    }
                }
                else -> error("Unexpected imported step type: ${step.type}")
    })
    private suspend fun dispatchImportedGroup2(
        recipe: Recipe, values: Map<String, String>, derived: Map<String, String>,
        step: RecipeStep, fields: Map<String, String>, index: Int, state: ImportedDispatchState,
    ): ImportedStepDispatch = ImportedStepDispatch.Outcome(when (step.type) {
                "paste_clipboard" -> {
                    val surface=fields["surface"]; if(surface!=null&&!RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("paste_clipboard surface is not a valid package name."))
                    val beforeObservation = device.observe()
                    if(surface!=null&&beforeObservation?.foregroundPackage!=surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("paste_clipboard surface is not foreground."))
                    val beforeEditor = beforeObservation?.nodes?.firstOrNull { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags }
                        ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Clipboard paste needs a focused editable field; none was focused, so nothing was pasted."))
                    val beforeText = beforeEditor.text.orEmpty()
                    if (!device.pasteFromClipboard()) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Clipboard paste failed."))
                    val afterObservation = observeUntil(5) { observation ->
                        (surface == null || observation.foregroundPackage == surface) &&
                            observation.nodes.any { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags }
                    }
                    val afterText = afterObservation?.nodes?.firstOrNull { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags }?.text
                    when {
                        afterText != null && afterText != beforeText && state.expectedClipboardText?.let { it.isNotEmpty() && it in afterText } == true -> {
                            state.readbackVerified = true
                            RecipeOutcome.Verified("Clipboard paste read back in the editor.")
                        }
                        afterText != null && afterText != beforeText -> {
                            state.readbackVerified = true
                            RecipeOutcome.Verified("Clipboard paste read back in the editor.")
                        }
                        else -> RecipeOutcome.Failed("Clipboard paste was dispatched but the editor text did not change, so paste is not proven.")
                    }
                }
                "dismiss_overlay" -> {
                    val surface=fields["surface"]; if(surface!=null&&!RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("dismiss_overlay surface is not a valid package name."))
                    val observation=device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Could not observe the current overlay."))
                    if(surface!=null&&observation.foregroundPackage!=surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("dismiss_overlay surface is not foreground."))
                    val labels=setOf("Dismiss","Close","Not now","No thanks","Skip","Cancel","Got it","OK")
                    val allMatches=observation.nodes.filter { (RecipeIdentity.name(it) in labels) && "clickable" in it.flags }
                    logVisibility(index, "dismiss_overlay", allMatches, observation)
                    val matches=allMatches.filter(observation::selectable)
                    if (matches.size > 1) {
                        log("imported_step=$index dismiss_overlay result=ambiguous candidates=${matches.joinToString(";") { fabSummary(it) }}")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("The overlay control could not be identified uniquely."))
                    }
                    val target=matches.singleOrNull()
                    val label=target?.let(RecipeIdentity::name)
                    val tapped=target != null && device.tapNodeIdentity(target)
                    if(tapped) log("imported_step=$index dismiss_overlay route=tap label=$label") else {
                        val backed=device.key(RecipeKey.BACK); log("imported_step=$index dismiss_overlay route=back accepted=$backed")
                        if(!backed) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Overlay dismissal failed: no matching button and BACK was rejected."))
                    }
                    RecipeOutcome.DispatchedUnverified("Overlay dismissal dispatched.")
                }
                "probe_state" -> {
                    val surface=fields["surface"]; if(surface!=null&&!RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("probe_state surface is not a valid package name."))
                    val observation=device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Could not observe device state."))
                    val matches=surface==null || observation.foregroundPackage==surface
                    log("imported_step=$index probe_state foreground=${observation.foregroundPackage} nodes=${observation.nodes.size} surface_match=$matches")
                    if(matches) RecipeOutcome.Verified("Observed ${observation.foregroundPackage} with ${observation.nodes.size} nodes.") else RecipeOutcome.Failed("Foreground ${observation.foregroundPackage} did not match $surface.")
                }
                "app_function_list" -> {
                    val packageName = fields["package"]
                        ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("app_function_list needs a package."))
                    if (!RecipeFences.validPackageName(packageName))
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("app_function_list package is not a valid package name."))
                    val response = try { org.json.JSONObject(device.listAppFunctions(packageName)) }
                    catch (failure: Exception) {
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("app_function_list returned an invalid helper response: ${failure.message ?: failure.javaClass.simpleName}"))
                    }
                    val exitCode = response.optInt("exitCode", -1)
                    val stdout = response.optString("stdout", "")
                    val stderr = response.optString("stderr", "")
                    val serviceMissing = "Can't find service" in stdout || "Can't find service" in stderr
                    if (exitCode != 0 || serviceMissing) {
                        val errorText = if (serviceMissing) {
                            (listOf(stderr, stdout).firstOrNull { "Can't find service" in it } ?: "Can't find service")
                        } else stderr.ifBlank { stdout.ifBlank { "exit code $exitCode" } }
                        RecipeOutcome.Failed("app_function_list failed: $errorText")
                    } else {
                        val retainedStdout = stdout.take(4000)
                        RecipeOutcome.Verified("AppFunction list exitCode=$exitCode stdout=${retainedStdout}${if (stdout.length > retainedStdout.length) "…[truncated]" else ""}")
                    }
                }
                "launch_app" -> {
                    val raw = fields["value"] ?: fields["app"] ?: fields["package"].orEmpty()
                    val packageName = RecipeFences.APP_PACKAGES[raw.lowercase()] ?: raw
                    val label = RecipeFences.APP_LABELS[raw.lowercase()] ?: raw
                    val user = fields["user"]?.toIntOrNull()
                    if (fields["user"] != null && (user == null || user !in 0..999))
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("launch_app user must be an integer from 0 to 999."))
                    if (user == null) {
                        val failure = launchVerifiedWithRetries(packageName, label)
                        if (failure == null) { state.readbackVerified = true; RecipeOutcome.Verified("Opened $label and verified it in the foreground.") }
                        else failure
                    } else {
                        if (!RecipeFences.validPackageName(packageName)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Package '$packageName' has invalid Android package syntax; nothing ran."))
                        var launchedAndObserved = false
                        var seen: String? = null
                        for (attempt in 1..30) {
                            val launched = device.launchInUser(packageName, user)
                            seen = device.observe()?.foregroundPackage
                            if (launched && seen == packageName) { launchedAndObserved = true; break }
                            if (attempt < 30) sleeper(1000)
                        }
                        if (launchedAndObserved) { state.readbackVerified = true; RecipeOutcome.Verified("Opened $label (user $user) and verified it in the foreground.") }
                        else RecipeOutcome.Failed("The operated display showed ${seen ?: "no focused app"}, not $label for user $user after 30 launch attempts.")
                    }
                }
                "wait_seconds" -> {
                    val seconds = (fields["value"] ?: fields["seconds"])?.toDoubleOrNull()
                        ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Imported step $index has invalid wait_seconds."))
                    if (seconds !in 0.0..30.0) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Imported step $index wait_seconds is outside 0..30."))
                    sleeper((seconds * 1000).toLong())
                    RecipeOutcome.DispatchedUnverified("Waited ${seconds}s.")
                }
                "press_back" -> {
                    val surface = fields["surface"].orEmpty()
                    if (!RecipeFences.validPackageName(surface))
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Imported press_back surface is not a valid package name."))
                    val foreground = device.observe()?.foregroundPackage
                    if (foreground != surface && foreground != device.launcherPackage())
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Press-back surface changed to $foreground; stopped."))
                    val sent = device.key(RecipeKey.BACK)
                    val normalizedExit = foreground == device.launcherPackage() ||
                        (!sent && device.observe()?.foregroundPackage == device.launcherPackage())
                    log("imported_step=$index press_back accepted=$sent")
                    if (!sent && !normalizedExit) RecipeOutcome.Failed("Back was not accepted.")
                    else RecipeOutcome.DispatchedUnverified("Pressed back; an exited surface is normalized.")
                }
                "intent_view" -> {
                    val pkg = fields["package"].orEmpty()
                    if (!RecipeFences.validPackageName(pkg))
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Imported intent package is not a valid package name."))
                    val uri = fields["uri"].orEmpty()
                    if (uri.isBlank() || !device.intentView(pkg, uri)) RecipeOutcome.Failed("VIEW intent was not accepted.")
                    else if (observeUntil(5) { it.foregroundPackage == pkg } != null) { state.readbackVerified = true; RecipeOutcome.Verified("Intent target foreground verified.") }
                    else { val seen=device.observe()?.foregroundPackage; log("imported_verify intent_view expected=$pkg foreground=${seen ?: "none"}"); RecipeOutcome.Failed("Intent target did not reach the foreground; saw ${seen ?: "no focused app"}.") }
                }
                "ui_click" -> {
                    val expected = "com.spotify.music"
                    if (fields["target"] == "spotify-playlist-deeplink") {
                        val playlistId = fields["playlist"]?.let(SpotifyPlaylistLink::parsePlaylistId)
                            ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Spotify playlist link is missing or invalid; nothing was opened."))
                        val uri = SpotifyPlaylistLink.playlistUri(playlistId)
                        if (!device.intentView(expected, uri)) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Spotify did not accept the playlist link."))
                        val verified = observeUntil(5) {
                            it.foregroundPackage == expected && playlistPlayButton(it) != null
                        }
                        log("imported_verify ui_click target=spotify-playlist-deeplink playlist_id=$playlistId result=${if (verified != null) "verified" else "failed"}")
                        return ImportedStepDispatch.Terminal(if (verified != null) RecipeOutcome.Verified("Spotify playlist screen verified.")
                        else RecipeOutcome.Failed("Spotify playlist screen was not verified after opening the link."))
                    }
                    val observation = observeUntil(5) { it.foregroundPackage == expected }
                    if (observation == null) { val seen=device.observe()?.foregroundPackage; log("imported_verify ui_click expected=$expected foreground=${seen ?: "none"}"); return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Spotify is not foreground for imported UI selection; saw ${seen ?: "no focused app"}.")) }
                    val target = fields["target"]
                    val node = when (target) {
                        "spotify-first-result-row" -> firstResultRow(
                            observation,
                            values["query"].orEmpty(),
                            fields["exclude_text_prefixes"].orEmpty()
                                .split(',').map { it.trim() }.filter { it.isNotEmpty() },
                            logCandidates = true,
                        )
                        "spotify-playlist-play-button" -> playlistPlayButton(observation)
                        else -> return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Imported ui_click target is not allowlisted."))
                    } ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed(if (target == "spotify-first-result-row")
                        "Spotify's first result could not be identified uniquely; no row was tapped."
                    else "The Spotify Play control could not be identified uniquely; nothing was tapped."))
                    val ok = tapSelectedNode(node)
                    log("imported_step=$index ui_click target=$target text=${node.text} bounds_top=${node.bounds?.top} tapped=$ok")
                    if (!ok) RecipeOutcome.Failed("Imported UI target tap failed.")
                    else if (target == "spotify-first-result-row") {
                        val verified = observeUntil(5) {
                            it.foregroundPackage == expected && playlistPlayButton(it) != null ||
                                it.foregroundPackage == expected && it.nodes.any { node ->
                                node.text?.equals("Play", true) == true && "clickable" in node.flags
                                }
                        }
                        log("imported_verify ui_click target=$target result=${if (verified != null) "verified" else "failed"}")
                        if (verified != null) RecipeOutcome.Verified("Spotify result screen verified.")
                        else RecipeOutcome.Failed("Spotify did not show a playlist or Play control after the single result tap.")
                    } else RecipeOutcome.DispatchedUnverified("Tapped imported UI target once.")
                }
                "ui_click_xy_percent" -> {
                    RecipeOutcome.Blocked("Coordinate-based clicks are not supported.")
                }
                "ui_click_identity" -> {
                    val desc = fields["content_description"].orEmpty()
                    val surface = fields["surface"].orEmpty()
                    if (desc.isBlank() || !RecipeFences.validPackageName(surface)) RecipeOutcome.Blocked("ui_click_identity needs a content description and valid surface package.")
                    else {
                        val observation = device.observe()
                        if (observation?.foregroundPackage != surface) RecipeOutcome.Failed("The selected app is not in the foreground.")
                        else {
                            val matches = observation.nodes.filter { it.contentDescription == desc || (it.contentDescription == null && it.text == desc) }
                            logVisibility(index, "ui_click_identity", matches, observation)
                            val target = RecipeIdentity.unique(matches) { true }
                            if (target == null) {
                                if (matches.size > 1 && tapRanked(index, "ui_click_identity", surface, desc, matches, observation))
                                    RecipeOutcome.DispatchedUnverified("Opened the selected control.")
                                else {
                                    log("imported_step=$index ui_click_identity ambiguous candidates=${matches.size} reasons=duplicate_or_missing identities=${matches.joinToString(";") { fabSummary(it) }}")
                                    RecipeOutcome.Failed("The control could not be identified uniquely.")
                                }
                            } else if (device.tapNodeIdentity(target)) {
                                log("imported_step=$index selector=identity label=${desc.take(64)} resource_id=${target.viewId} role=${target.className} bounds=${target.bounds} route=identity")
                                RecipeOutcome.DispatchedUnverified("Tapped the selected control once.")
                            } else RecipeOutcome.Failed("The selected control could not be tapped.")
                        }
                    }
                }
                "ui_click_fab" -> {
                    val surface = fields["surface"].orEmpty()
                    if (!RecipeFences.validPackageName(surface) || fields.keys.any { it !in setOf("surface") })
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("ui_click_fab needs only a valid surface package."))
                    val observation = device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("The current screen could not be read."))
                    if (observation.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("The selected app is not in the foreground."))
                    val decision = selectFab(observation.nodes)
                    val node = decision.node ?: run {
                        val semantic = observation.nodes.filter { candidate ->
                            val hasMeaning = Regex("(?i)(create|add|compose|new|fab)").containsMatchIn(
                                listOfNotNull(candidate.text, candidate.contentDescription, candidate.descendantLabel, candidate.viewId, candidate.context).joinToString(" "))
                            val screenRight = observation.nodes.mapNotNull { it.bounds?.right }.maxOrNull() ?: 0
                            val screenBottom = observation.nodes.mapNotNull { it.bounds?.bottom }.maxOrNull() ?: 0
                            val bottomRegion = candidate.bounds?.let { it.right >= screenRight * 0.65 && it.bottom >= screenBottom * 0.65 } == true
                            "clickable" in candidate.flags && "enabled" in candidate.flags && hasMeaning &&
                                (candidate.viewId.orEmpty().contains("fab", true) || bottomRegion)
                        }
                        if (semantic.size > 1) {
                            val candidateLabel = semantic.firstNotNullOfOrNull(RecipeIdentity::name) ?: "Create"
                            if (tapRanked(index, "ui_click_fab", surface, candidateLabel, semantic, observation))
                                return ImportedStepDispatch.Terminal(RecipeOutcome.DispatchedUnverified("Opened the selected create control."))
                        }
                        log("imported_step=$index ui_click_fab result=${decision.reason} candidates=${decision.summary}")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("A unique create control could not be identified."))
                    }
                    val label = RecipeIdentity.name(node).orEmpty().take(64)
                    log("imported_step=$index selector=fab_selector label=$label resource_id=${node.viewId} role=${node.className} bounds=${node.bounds} route=fab_selector semantic=${decision.semanticCount} unlabeled=${decision.unlabeledCount}")
                    if (device.tapNodeIdentity(node)) RecipeOutcome.DispatchedUnverified("Tapped the create control once.")
                    else RecipeOutcome.Failed("The create control could not be tapped.")
                }
                "click_if_present" -> {
                    val surface = fields["surface"].orEmpty()
                    val description = fields["content_description"]
                    val text = fields["text"]
                    if (!RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("click_if_present surface is not a valid package name."))
                    if ((description.isNullOrBlank() && text.isNullOrBlank()) ||
                        (description != null && text != null) ||
                        fields.keys.any { it !in setOf("surface", "content_description", "text", "verify_text") })
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("click_if_present needs exactly one non-blank content_description or text."))
                    val observation = device.observe()
                    if (observation?.foregroundPackage != surface)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("click_if_present surface is not foreground."))
                    val target = description ?: text!!
                    val matches = observation.nodes.filter { (it.contentDescription == target || it.text == target) && "clickable" in it.flags }
                    logVisibility(index, "click_if_present", matches, observation)
                    val selected = RecipeIdentity.unique(matches) { true }
                    if (selected == null) {
                        log("imported_step=$index click_if_present=absent_or_ambiguous candidates=${matches.size}")
                        if (matches.size > 1) {
                            if (tapRanked(index, "click_if_present", surface, target, matches, observation, fields["verify_text"]))
                                return ImportedStepDispatch.Terminal(RecipeOutcome.DispatchedUnverified("Opened the selected optional control."))
                            return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("The optional control could not be identified uniquely or safely verified."))
                        }
                        if (matches.isNotEmpty()) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("The optional control could not be identified uniquely."))
                        log("imported_step=$index click_if_present=absent")
                        RecipeOutcome.DispatchedUnverified("Optional target was absent; continued.")
                    } else {
                        val tapped = device.tapNodeIdentity(selected)
                        if (tapped) {
                            log("imported_step=$index click_if_present=clicked label=${RecipeIdentity.name(selected)?.take(64)} resource_id=${selected.viewId} role=${selected.className} bounds=${selected.bounds} route=identity")
                            RecipeOutcome.DispatchedUnverified("Tapped optional target once.")
                        } else {
                            log("imported_step=$index click_if_present=tap_failed")
                            RecipeOutcome.Failed("Optional target tap failed.")
                        }
                    }
                }
                "drag_element" -> {
                    val surface = fields["surface"].orEmpty()
                    val description = fields["content_description"]
                    val text = fields["text"]
                    val direction = fields["direction"].orEmpty()
                    if (!RecipeFences.validPackageName(surface) ||
                        (description.isNullOrBlank() && text.isNullOrBlank()) ||
                        (description != null && text != null) || direction !in setOf("up", "down") ||
                        fields.keys.any { it !in setOf("surface", "content_description", "text", "direction") })
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("drag_element fields are invalid."))
                    val observation = device.observe()
                    if (observation?.foregroundPackage != surface)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("drag_element surface is not foreground."))
                    val matches = observation.nodes.filter {
                        (if (description != null) it.text == description || it.contentDescription == description || it.descendantLabel == description
                        else it.text == text || it.contentDescription == text || it.descendantLabel == text) && it.bounds != null
                    }
                    val target = RecipeIdentity.unique(matches) { true } ?: run {
                        log("imported_step=$index drag_element ambiguous candidates=${matches.size} identities=${matches.joinToString(";") { fabSummary(it) }}")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed(if (matches.isEmpty()) "The drag handle was not found with bounds." else "The drag handle could not be identified uniquely."))
                    }
                    log("imported_step=$index selector=drag_element label=${RecipeIdentity.name(target)?.take(64)} resource_id=${target.viewId} role=${target.className} bounds=${target.bounds} route=element_bounds")
                    if (device.dragElement(target.bounds!!, direction))
                        RecipeOutcome.DispatchedUnverified("Dragged the exact element $direction.")
                    else RecipeOutcome.Failed("Element drag failed.")
                }
                "click_text" -> {
                    val surface = fields["surface"].orEmpty(); val text = fields["text"].orEmpty()
                    if (!RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("click_text surface is not a valid package name."))
                    if (text.isBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("click_text needs exact text."))
                    val observation = device.observe()
                    if (observation?.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("click_text surface is not foreground."))
                    val matches = observation.nodes.filter { (it.text == text || it.viewId == text || it.contentDescription == text) && "clickable" in it.flags }
                    logVisibility(index, "click_text", matches, observation)
                    val selected = RecipeIdentity.unique(matches) { true } ?: run {
                        if (matches.size > 1 && tapRanked(index, "click_text", surface, text, matches, observation, fields["verify_text"]))
                            return ImportedStepDispatch.Outcome(RecipeOutcome.DispatchedUnverified("Opened the selected control."))
                        log("imported_step=$index click_text ambiguous candidates=${matches.size} identities=${matches.joinToString(";") { fabSummary(it) }}")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("The control could not be identified uniquely."))
                    }
                    if (device.tapNodeIdentity(selected)) {
                        log("imported_step=$index selector=click_text label=${RecipeIdentity.name(selected)?.take(64)} resource_id=${selected.viewId} role=${selected.className} bounds=${selected.bounds} route=identity")
                        RecipeOutcome.DispatchedUnverified("Tapped the selected control once.")
                    } else RecipeOutcome.Failed("The selected control could not be tapped.")
                }
                "set_timer" -> {
                    val raw = fields["value"] ?: fields["seconds"] ?: ""
                    val seconds = raw.toIntOrNull()
                    if (seconds == null || seconds !in 1..86400)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("set_timer seconds must be an integer from 1 to 86400."))
                    val label = fields["label"].orEmpty().takeIf { it.isNotBlank() }
                    val extras = linkedMapOf(
                        "android.intent.extra.alarm.LENGTH" to "\u00013:$seconds",
                        "android.intent.extra.alarm.SKIP_UI" to "\u00012:false",
                    )
                    if (label != null) extras["android.intent.extra.alarm.MESSAGE"] = label
                    val accepted = device.sendIntent("android.intent.action.SET_TIMER", null, null, extras, 0)
                    log("imported_step=$index set_timer seconds=$seconds label=${label?.take(40) ?: "none"} accepted=$accepted")
                    if (accepted) RecipeOutcome.DispatchedUnverified("Timer intent dispatched.")
                    else RecipeOutcome.Failed("Timer intent was rejected.")
                }
                "set_alarm" -> {
                    val raw = fields["value"] ?: fields["time"]
                    val parts = if (raw != null) raw.split(":", limit = 2) else emptyList()
                    val hour = (parts.getOrNull(0) ?: fields["hour"]).orEmpty().toIntOrNull()
                    val minute = (parts.getOrNull(1) ?: fields["minute"]).orEmpty().toIntOrNull()
                    if (hour == null || hour !in 0..23 || minute == null || minute !in 0..59)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("set_alarm requires hour 0..23 and minute 0..59."))
                    val label = fields["label"].orEmpty().takeIf { it.isNotBlank() }
                    val extras = linkedMapOf(
                        "android.intent.extra.alarm.HOUR" to "\u00013:$hour",
                        "android.intent.extra.alarm.MINUTES" to "\u00013:$minute",
                        "android.intent.extra.alarm.SKIP_UI" to "\u00012:false",
                    )
                    if (label != null) extras["android.intent.extra.alarm.MESSAGE"] = label
                    val accepted = device.sendIntent("android.intent.action.SET_ALARM", null, null, extras, 0)
                    log("imported_step=$index set_alarm hour=$hour minute=$minute label=${label?.take(40) ?: "none"} accepted=$accepted")
                    if (accepted) RecipeOutcome.DispatchedUnverified("Alarm intent dispatched.")
                    else RecipeOutcome.Failed("Alarm intent was rejected.")
                }
                "torch" -> flashlight(mapOf("state" to (fields["state"] ?: fields["value"]).orEmpty()))
                "volume_step" -> volumeStep(mapOf("direction" to (fields["direction"] ?: fields["value"]).orEmpty()))
                "brightness" -> brightness(mapOf("level" to (fields["level"] ?: fields["value"]).orEmpty()))
                else -> error("Unexpected imported step type: ${step.type}")
    })
    private suspend fun dispatchImportedGroup3(
        recipe: Recipe, values: Map<String, String>, derived: Map<String, String>,
        step: RecipeStep, fields: Map<String, String>, index: Int, state: ImportedDispatchState,
    ): ImportedStepDispatch = ImportedStepDispatch.Outcome(when (step.type) {
                "media_control" -> mediaControl(mapOf("command" to fields["command"].orEmpty().ifBlank { fields["value"].orEmpty() }))
                "go_home" -> goHome()
                "write_audit" -> { log("imported_step=$index audit=${fields["value"].orEmpty()}"); RecipeOutcome.DispatchedUnverified("Recorded audit evidence.") }
                "open_thread" -> {
                    val surface = fields["surface"].orEmpty(); val recipient = fields["recipient"].orEmpty()
                    if (surface !in RecipeFences.SEND_SURFACES) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("open_thread surface is not allowlisted."))
                    val observation = device.observe()
                    if (observation?.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Messaging surface is not foreground."))
                    if (observation.nodes.none { it.text == recipient && "clickable" in it.flags && "editable" !in it.flags })
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Exact clickable recipient '$recipient' was not readable."))
                    val matches = observation.nodes.filter { it.text == recipient && "clickable" in it.flags }
                    val target = RecipeIdentity.unique(matches) { true } ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("The recipient could not be identified uniquely."))
                    if (device.tapNodeIdentity(target)) RecipeOutcome.DispatchedUnverified("Tapped the selected recipient once.") else RecipeOutcome.Failed("Recipient tap failed.")
                }
                "focus_field" -> {
                    val surface = fields["surface"].orEmpty()
                    if (!RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("focus_field surface is not a valid package name."))
                    if (device.observe()?.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("focus_field surface is not foreground."))
                    if (!device.tapEditor("message")) RecipeOutcome.Failed("Field could not be focused.")
                    else RecipeOutcome.DispatchedUnverified("Focused field.")
                }
                "type_text" -> {
                    val surface = fields["surface"].orEmpty()
                    if (!RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("type_text surface is not a valid package name."))
                    if (device.observe()?.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("type_text surface is not foreground."))
                    val text = fields["value"] ?: fields["text"].orEmpty()
                    if (!device.prepareForTyping()) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Main-display IME could not be hidden before operated typing."))
                    if (!device.type(text)) RecipeOutcome.Failed("Text was not accepted.") else {
                        val observed = device.observe()
                        val editor = observed?.editor(fields["field"] ?: "message")
                        if (editor != null && editor.text == text) { state.readbackVerified = true; RecipeOutcome.Verified("Typed text read back exactly.") }
                        else RecipeOutcome.DispatchedUnverified("Typed text; exact editor readback was unavailable.")
                    }
                }
                "repeat_until" -> repeatUntil(fields, index)
                "send_message" -> sendMessage(recipe, values + derived)
                "shell_command" -> {
                    val command = fields["command"] ?: fields["value"].orEmpty()
                    val timeoutRaw = fields["timeout_ms"]
                    val parsedTimeout = timeoutRaw?.toIntOrNull()
                    val timeout = if (timeoutRaw == null) ShellCommandPolicy.DEFAULT_TIMEOUT_MS else parsedTimeout ?: -1
                    val flags = ShellCommandPolicy.irreversibleFlags(command)
                    val hash = MessageDigest.getInstance("SHA-256").digest(command.toByteArray()).take(6)
                        .joinToString("") { "%02x".format(it) }
                    fun safeOutput(value: String): String {
                        val redacted = ShellCommandPolicy.redact(value)
                        return if (redacted.length > 4000) redacted.take(4000) + " [TRUNCATED]" else redacted
                    }
                    fun audit(code: Int, timedOut: Boolean, truncated: Boolean, status: String, out: String = "", err: String = "") {
                        log("shell_command exitCode=$code timedOut=$timedOut truncated=$truncated flags=$flags status=$status command=${safeOutput(command)} command_chars=${command.length} command_sha256_12=$hash stdout=${safeOutput(out)} stderr=${safeOutput(err)}")
                    }
                    if (recipe.recipeClass != RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction) {
                        audit(-1, false, false, "blocked_class_or_approval")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("shell_command requires class C and per-action approval."))
                    }
                    if (timeout < 0) {
                        audit(-1, false, false, "blocked_invalid_timeout", err = "timeout_ms must be an integer")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("shell_command timeout_ms must be an integer."))
                    }
                    ShellCommandPolicy.invalidReason(command, timeout)?.let {
                        audit(-1, false, false, "blocked_invalid_input", err = it)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("shell_command invalid input: $it"))
                    }
                    if (device.isLocked() == true) {
                        audit(-1, false, false, "blocked_locked", err = "device locked")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Shell commands are blocked while the device is locked."))
                    }
                    val gate = approvals
                    if (gate == null) {
                        audit(-1, false, false, "blocked_no_approval_gate")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("shell_command requires exact approval; no approval gate is installed."))
                    }
                    val approvalValues = values + derived + mapOf(
                        "shell_command" to command, "shell_timeout_ms" to timeout.toString(),
                        "shell_irreversible_flags" to flags.joinToString(", ").ifBlank { "none" })
                    if (!awaitApprovalTimed(gate, recipe, approvalValues)) {
                        audit(-1, false, false, "declined")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("The shell command was declined."))
                    }
                    if (device.isLocked() == true) {
                        audit(-1, false, false, "blocked_locked_after_approval", err = "device locked")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Shell commands are blocked while the device is locked."))
                    }
                    val result = try { device.runShellCommand(command, timeout) }
                    catch (t: Throwable) { ShellCommandResult(-1, "", t.message ?: "helper unavailable") }
                    val stdout = safeOutput(result.stdout); val stderr = safeOutput(result.stderr)
                    audit(result.exitCode, result.timedOut, result.truncated, "executed", stdout, stderr)
                    if (result.exitCode == 0 && !result.timedOut)
                        RecipeOutcome.Verified("Shell command exited 0. stdout: $stdout")
                    else RecipeOutcome.Failed("Shell command failed (exitCode=${result.exitCode}, timedOut=${result.timedOut}). stderr: $stderr stdout: $stdout")
                }
                "sandbox_command" -> {
                    val command = fields["command"].orEmpty()
                    if (command.isBlank() || command.length > 8000 || command.any { it == '\u0000' || (it.isISOControl() && it !in "\n\t") })
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("sandbox_command needs a command of 1-8000 characters without control characters."))
                    if (deviceLocked() || device.isLocked() == true) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("The device is locked; sandbox command did not run."))
                    val runner = sandboxRunner ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("No sandbox runner installed; sandbox command did not run."))
                    val timeoutText = fields["timeout_ms"] ?: "120000"
                    val timeout = timeoutText.toLongOrNull()?.takeIf { it in 1000L..600000L }
                        ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("sandbox_command timeout_ms must be an integer from 1000 to 600000."))
                    val approvalValues = values + derived + mapOf(
                        "sandbox_command" to command, "sandbox_timeout_ms" to timeout.toString())
                    if (approvals?.let { awaitApprovalTimed(it, recipe, approvalValues) } != true)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("Sandbox command approval was declined."))
                    val started = System.nanoTime()
                    val result = try {
                        runner(command, timeout)
                    } catch (failure: Exception) {
                        if (failure is kotlinx.coroutines.CancellationException) throw failure
                        val hiddenValues = state.slots.values + command + recipe.inputs
                            .filter { it.sensitive }.mapNotNull { state.slots[it.name] }
                        val safeMessage = redactSandboxOutput(
                            com.battlesbudz.jarvis.v2.actions.SecretRedactor.scrub(
                                failure.message?.takeIf { it.isNotBlank() } ?: "no message"), hiddenValues)
                            .replace(Regex("[\\r\\n\\p{Cntrl}]"), " ").take(300)
                        val where = failure.stackTrace.asSequence()
                            .filter { it.className.startsWith("com.battlesbudz.jarvis.v2.") }
                            .take(5)
                            .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                            .ifBlank { "none" }
                        log("sandbox_command exception type=${failure.javaClass.name} message=$safeMessage where=$where")
                        SandboxStepResult(null, "", false, "${failure.javaClass.simpleName}: $safeMessage")
                    }
                    val durationMs = (System.nanoTime() - started) / 1_000_000
                    val hiddenValues = state.slots.values + command + recipe.inputs.filter { it.sensitive }.mapNotNull { state.slots[it.name] }
                    val output = redactSandboxOutput(result.output, hiddenValues).take(2000)
                    val summary = "exit=${result.exitCode ?: "unknown"} timedOut=${result.timedOut}" +
                        (result.error?.let { " error=${redactSandboxOutput(it, hiddenValues).take(300)}" } ?: "") +
                        (if (output.isNotBlank()) " output=$output" else "")
                    log("sandbox_command chars=${command.length} exit=${result.exitCode ?: "unknown"} timedOut=${result.timedOut} duration_ms=$durationMs")
                    if (result.error != null || result.timedOut || result.exitCode != 0)
                        RecipeOutcome.Failed("Sandbox command failed: $summary")
                    else {
                        state.sandboxSummaries += summary
                        RecipeOutcome.DispatchedUnverified("Sandbox command dispatched; device effect was not read back: $summary")
                    }
                }
                "node_action" -> {
                    val action=fields["action"].orEmpty(); val target=fields["text"] ?: fields["target_text"]
                    val view=fields["view_id"]; val surface=fields["surface"].orEmpty()
                    if (action !in NODE_ACTIONS) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Unknown node_action '$action'."))
                    if (!RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("node_action needs a valid surface package."))
                    val obs=device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Accessibility tree unavailable for node_action."))
                    if (obs.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("node_action surface is not foreground."))
                    if (target.isNullOrBlank() && view.isNullOrBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("node_action needs an exact text or resource ID target."))
                    val matches=obs.nodes.filter { (target == null || it.text==target || it.contentDescription==target || it.descendantLabel==target) && (view==null || it.viewId==view) }
                    val identityLabel = target ?: view?.substringAfterLast('/')?.replace('_', ' ')
                    if (matches.size > 1 && !identityLabel.isNullOrBlank() && riskyLabel(identityLabel))
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("The selected control could not be identified uniquely."))
                    val match=RecipeIdentity.unique(matches) { true } ?: run {
                        log("imported_step=$index node_action ambiguous candidates=${matches.size} identities=${matches.joinToString(";") { fabSummary(it) }}")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed(if (matches.isEmpty()) "The selected control could not be found." else "The selected control could not be identified uniquely."))
                    }
                    if (action !in match.actions) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Node does not expose accessibility action '$action'."))
                    log("imported_step=$index selector=node_action label=${RecipeIdentity.name(match)?.take(64)} resource_id=${match.viewId} role=${match.className} bounds=${match.bounds} route=exact_node action=$action")
                    if (device.nodeAction(match,action,fields)) RecipeOutcome.DispatchedUnverified("Accessibility action '$action' used the selected control.") else RecipeOutcome.Failed("The selected control did not accept action '$action'.")
                }
                "set_wheel" -> {
                    val target = fields["text"]?.takeIf { it.isNotBlank() } ?: fields["target_text"]?.takeIf { it.isNotBlank() }
                    val view = fields["view_id"]
                    val context = fields["context"]?.takeIf { it.isNotBlank() }
                    val surface = fields["surface"]
                    val value = fields["value"]?.toIntOrNull()
                        ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("set_wheel value must be an integer."))
                    val obs = device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Accessibility tree unavailable for set_wheel."))
                    if (surface != null && obs.foregroundPackage != surface)
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("set_wheel surface is not foreground."))
                    val matches = obs.nodes.filter {
                        SetWheelVerb.isWheelClass(it.className) &&
                            (target == null || it.text == target || it.contentDescription == target || it.descendantLabel == target) &&
                            (view == null || it.viewId == view) && (context == null || it.context == context)
                    }
                    val identified = matches.filter { !RecipeIdentity.name(it).isNullOrBlank() || !it.viewId.isNullOrBlank() }
                    val match = RecipeIdentity.unique(identified) { true } ?: run {
                        log("imported_step=$index set_wheel ambiguous candidates=${matches.size} identities=${matches.joinToString(";") { fabSummary(it) }}")
                        return ImportedStepDispatch.Terminal(RecipeOutcome.Failed(if (matches.isEmpty()) "The picker wheel could not be found." else "The picker wheel could not be identified uniquely."))
                    }
                    log("imported_step=$index selector=set_wheel label=${RecipeIdentity.name(match)?.take(64)} resource_id=${match.viewId} role=${match.className} bounds=${match.bounds} route=exact_node")
                    val result = device.setWheel(match, value)
                    if (result.ok) RecipeOutcome.Verified(result.message) else RecipeOutcome.Failed(result.message)
                }
                "global_action" -> { val a=fields["action"].orEmpty(); if(a !in GLOBAL_ACTIONS) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Unknown global_action '$a'.")); if(device.globalAction(a)) RecipeOutcome.DispatchedUnverified("Global action '$a' dispatched.") else RecipeOutcome.Failed("Global action '$a' was rejected or unavailable.") }
                "gesture" -> RecipeOutcome.Blocked("Coordinate-based gestures are not supported.")
                "double_tap" -> {
                    val text = fields["text"] ?: fields["target_text"]
                    if (text.isNullOrBlank() || fields.keys.any { it.endsWith("percent") }) RecipeOutcome.Blocked("double_tap needs an exact text target; coordinate taps are not supported.")
                    else if (device.tapText(text) && device.tapText(text)) RecipeOutcome.DispatchedUnverified("Double tap dispatched to the selected text control.")
                    else RecipeOutcome.Failed("The selected text control could not be double tapped.")
                }
                "clear_text" -> { val obs=device.observe(); if(fields["surface"]!=null && obs?.foregroundPackage!=fields["surface"]) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("clear_text surface is not foreground.")); if(device.clearFocusedText()) RecipeOutcome.DispatchedUnverified("Focused editor cleared.") else RecipeOutcome.Failed("No focused editable field accepted empty text.") }
                "scroll" -> { val direction=fields["direction"].orEmpty(); val obs=device.observe(); if(fields["surface"]!=null && obs?.foregroundPackage!=fields["surface"]) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("scroll surface is not foreground.")); val candidate=obs?.nodes?.singleOrNull{"scrollable" in it.flags && "scroll_$direction" in it.actions}; val nodeOk=candidate!=null && device.nodeAction(candidate,"scroll_$direction",fields); if(nodeOk) RecipeOutcome.DispatchedUnverified("Scroll dispatched through the selected scroll control.") else RecipeOutcome.Failed("A unique scroll control could not be identified.") }
                "finish_display" -> {
                    val keepOpen = fields["keep_open"].orEmpty().split(',').map { it.trim() }.filter { it.isNotBlank() }.toSet()
                    if (keepOpen.any { !RecipeFences.validPackageName(it) }) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("finish_display keep_open has invalid package syntax."))
                    val report = device.finishDisplay(keepOpen)
                        ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("finish_display needs an operated display; this route has none to finish."))
                    log("imported_step=$index $report")
                    fun reportList(name: String): Set<String> = Regex("(?:^|\\s)$name=\\[([^]]*)]")
                        .find(report)?.groupValues?.get(1)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
                    val moved = reportList("moved_to_main")
                    val failed = reportList("move_failed")
                    val ignoredRequested = reportList("ignored_keep_open").intersect(keepOpen)
                    when {
                        failed.isNotEmpty() -> RecipeOutcome.Failed("$report A requested task failed to move to the main display.")
                        ignoredRequested.isNotEmpty() -> RecipeOutcome.Failed("$report Requested keep_open package(s) were ignored: ${ignoredRequested.sorted()}.")
                        keepOpen.isNotEmpty() && keepOpen.all { it in moved } -> RecipeOutcome.Verified(report)
                        keepOpen.isEmpty() -> RecipeOutcome.DispatchedUnverified(report)
                        else -> RecipeOutcome.Failed("$report The report did not confirm every requested keep_open package on the main display.")
                    }
                }
                "press_key" -> {
                    val k=fields["key"].orEmpty()
                    if(k !in PRESS_KEYS) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Unknown press_key '$k'."))
                    if (!k.startsWith("ctrl_")) {
                        if(device.pressKey(k)) RecipeOutcome.DispatchedUnverified("Key '$k' dispatched.") else RecipeOutcome.Failed("Key '$k' injection is unsupported by this device route.")
                    } else {
                        val beforeObservation = device.observe()
                        val beforeEditor = beforeObservation?.nodes?.firstOrNull { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags }
                            ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("$k needs a focused non-password editable field; none was focused, so no key was dispatched."))
                        val beforeText = beforeEditor.text.orEmpty()
                        val keyAccepted = device.pressKey(k)
                        if (!keyAccepted) {
                            if (k == "ctrl_c" && device.nodeAction(beforeEditor, "copy", emptyMap()))
                                RecipeOutcome.DispatchedUnverified("Ctrl+C dispatch was rejected; accessibility copy dispatched, but clipboard contents are not read back (route=accessibility_copy).")
                            else RecipeOutcome.Failed("Key '$k' injection and its permitted accessibility fallback were rejected.")
                        } else {
                            val afterObservation = device.observe()
                            val afterEditor = afterObservation?.nodes?.firstOrNull { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags }
                            val afterText = afterEditor?.text.orEmpty()
                            when (k) {
                                "ctrl_x" -> {
                                    if (afterEditor != null && afterText != beforeText) RecipeOutcome.Verified("Ctrl+X changed the editor text.")
                                    else if ("cut" in beforeEditor.actions && device.nodeAction(beforeEditor, "cut", emptyMap())) {
                                        val cutObservation = device.observe()
                                        val cutText = cutObservation?.nodes?.firstOrNull { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags }?.text.orEmpty()
                                        if (cutText != beforeText) RecipeOutcome.Verified("Ctrl+X changed the editor text (route=accessibility_cut).")
                                        else RecipeOutcome.Failed("Ctrl+X was dispatched but editor text did not change, so cut is not proven.")
                                    } else RecipeOutcome.Failed("Ctrl+X was dispatched but editor text did not change, so cut is not proven.")
                                }
                                "ctrl_v" -> {
                                    val changedOrExpected = afterEditor != null &&
                                        (afterText != beforeText || state.expectedClipboardText?.let { it.isNotEmpty() && it in afterText } == true)
                                    if (changedOrExpected) RecipeOutcome.Verified("Ctrl+V paste read back in the editor.")
                                    else if (device.nodeAction(beforeEditor, "paste", emptyMap())) {
                                        val pasteObservation = device.observe()
                                        val pastedText = pasteObservation?.nodes?.firstOrNull { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags }?.text.orEmpty()
                                        if (pastedText != beforeText || state.expectedClipboardText?.let { it.isNotEmpty() && it in pastedText } == true) RecipeOutcome.Verified("Ctrl+V paste read back in the editor (route=accessibility_paste).")
                                        else RecipeOutcome.Failed("Ctrl+V was dispatched but editor text did not prove a paste.")
                                    } else RecipeOutcome.Failed("Ctrl+V was dispatched but editor text did not prove a paste.")
                                }
                                "ctrl_z" -> if (afterEditor != null && afterText != beforeText) RecipeOutcome.Verified("Ctrl+Z changed the editor text.") else RecipeOutcome.Failed("Ctrl+Z was dispatched but editor text did not change, so undo is not proven.")
                                "ctrl_a" -> if (afterEditor != null && "selected" in afterEditor.flags) RecipeOutcome.Verified("Ctrl+A selection read back.") else {
                                    val selected = device.nodeAction(beforeEditor, "select", emptyMap())
                                    val selectedEditor = if (selected) device.observe()?.nodes?.firstOrNull { "editable" in it.flags && "focused" in it.flags && "password" !in it.flags } else null
                                    if (selectedEditor != null && "selected" in selectedEditor.flags) RecipeOutcome.Verified("Ctrl+A selection read back (route=accessibility_select).")
                                    else RecipeOutcome.DispatchedUnverified("Ctrl+A dispatched; selection is not exposed for readback.")
                                }
                                "ctrl_c" -> RecipeOutcome.DispatchedUnverified("Ctrl+C dispatched; clipboard contents are not read back.")
                                else -> RecipeOutcome.Failed("Unsupported control key '$k'.")
                            }
                        }
                    }
                }
                "wait_for" -> { val text=fields["text"].orEmpty(); val timeout=fields["timeout_ms"]!!.toLong(); var elapsed=0L; var found=false; while(elapsed<=timeout){ val obs=device.observe(); if((fields["surface"]==null || obs?.foregroundPackage==fields["surface"]) && obs?.nodes?.any{it.text==text}==true){found=true;break}; if(elapsed==timeout) break; sleeper(minOf(250,timeout-elapsed)); elapsed+=minOf(250,timeout-elapsed) }; if(found) RecipeOutcome.Verified("Exact text appeared.") else RecipeOutcome.Failed("Timed out waiting for exact text '$text'.") }

                else -> error("Unexpected imported step type: ${step.type}")
    })
    private suspend fun dispatchImportedGroup4(
        recipe: Recipe, values: Map<String, String>, derived: Map<String, String>,
        step: RecipeStep, fields: Map<String, String>, index: Int, state: ImportedDispatchState,
    ): ImportedStepDispatch = ImportedStepDispatch.Outcome(when (step.type) {
                "read_screen" -> { val obs=device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Accessibility tree unavailable.")); if(fields["surface"]!=null && obs.foregroundPackage!=fields["surface"]) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("read_screen surface is not foreground.")); val hidden=obs.nodes.filterNot(obs::selectable); log("read_screen package=${obs.foregroundPackage} nodes=${obs.nodes.size} visible=${obs.nodes.size-hidden.size} hidden=${hidden.size} texts=${obs.nodes.mapNotNull{node -> node.text?.let { text -> text.replace(Regex("[\\r\\n\\u0000-\\u001f]")," ").take(120) + (if(obs.selectable(node)) "" else "[hidden:${node.visibilityReason ?: obs.screenBounds?.let { screen -> RecipeIdentity.visibilityReason(node,obs.topWindowLayer,screen) } ?: "unknown"}]") }}.take(100).joinToString("|")}"); RecipeOutcome.Verified("Screen text read.") }
                "find_text" -> {
                    val query = fields["text"]
                    if (query.isNullOrBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("find_text needs non-blank text."))
                    val mode = fields["match"] ?: "contains"
                    if (mode !in setOf("exact", "contains")) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("find_text match must be exact or contains."))
                    val surface = fields["surface"]
                    if (surface != null && !RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("find_text surface is not a valid package name."))
                    val obs = device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Accessibility tree unavailable."))
                    if (surface != null && obs.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("find_text surface is not foreground."))
                    val result = PerceptionVerbs.findText(obs, query, mode == "exact").matches
                    log("find_text query=${PerceptionVerbs.sanitize(query)} match=$mode count=${result.size}")
                    if (result.isNotEmpty()) log("find_text matches=${result.take(20).joinToString(" | ") { PerceptionVerbs.describeNode(it) }}")
                    if (result.isNotEmpty()) RecipeOutcome.Verified("Found ${result.size} match(es) for '${PerceptionVerbs.sanitize(query)}'.")
                    else RecipeOutcome.Failed("No on-screen text matched '${PerceptionVerbs.sanitize(query)}'.")
                }
                "list_elements" -> {
                    val filter = fields["filter"]
                    val allowed = setOf("clickable", "editable", "password", "focused", "checked", "selected", "scrollable", "long_clickable")
                    if (filter != null && filter !in allowed) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("list_elements filter is unsupported."))
                    val contains = fields["contains"]
                    if (contains != null && contains.isBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("list_elements contains must be non-blank."))
                    val limit = fields["limit"]?.toIntOrNull() ?: if (fields["limit"] == null) 100 else return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("list_elements limit must be an integer from 1 to 200."))
                    if (limit !in 1..200) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("list_elements limit must be an integer from 1 to 200."))
                    val surface = fields["surface"]
                    if (surface != null && !RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("list_elements surface is not a valid package name."))
                    val obs = device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Accessibility tree unavailable."))
                    if (surface != null && obs.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("list_elements surface is not foreground."))
                    val nodes = PerceptionVerbs.listElements(obs, filter, contains, limit)
                    log("list_elements count=${nodes.size} filter=${filter ?: "none"}")
                    if (nodes.isNotEmpty()) log("list_elements elements=${nodes.joinToString(" | ") { PerceptionVerbs.describeNode(it) }}")
                    RecipeOutcome.Verified("Listed ${nodes.size} element(s).")
                }
                "extract_text" -> {
                    val contains = fields["contains"]
                    val viewId = fields["view_id_contains"]
                    if (contains != null && contains.isBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("extract_text contains must be non-blank."))
                    if (viewId != null && viewId.isBlank()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("extract_text view_id_contains must be non-blank."))
                    val surface = fields["surface"]
                    if (surface != null && !RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("extract_text surface is not a valid package name."))
                    val obs = device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Accessibility tree unavailable."))
                    if (surface != null && obs.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("extract_text surface is not foreground."))
                    val texts = PerceptionVerbs.extractTexts(obs, contains, viewId)
                    log("extract_text count=${texts.size} texts=${texts.joinToString(" | ")}")
                    RecipeOutcome.Verified("Extracted ${texts.size} text item(s).")
                }
                "dialog_state" -> {
                    val surface = fields["surface"]
                    if (surface != null && !RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("dialog_state surface is not a valid package name."))
                    val obs = device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Accessibility tree unavailable."))
                    if (surface != null && obs.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("dialog_state surface is not foreground."))
                    val state = PerceptionVerbs.dialogState(obs)
                    log("dialog_state present=${state.present} reason=${state.reason} title=${state.title ?: "none"} buttons=${state.buttons.joinToString(",").ifBlank { "none" }}")
                    if (state.present) RecipeOutcome.Verified("A dialog is showing.${if (state.buttons.isEmpty()) "" else " Buttons: ${state.buttons.joinToString(", ")}."}")
                    else RecipeOutcome.Verified("No dialog is showing.")
                }
                "diagnose_screen" -> {
                    val surface = fields["surface"]
                    if (surface != null && !RecipeFences.validPackageName(surface)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("diagnose_screen surface is not a valid package name."))
                    val obs = device.observe() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("Accessibility tree unavailable."))
                    if (surface != null && obs.foregroundPackage != surface) return ImportedStepDispatch.Terminal(RecipeOutcome.Failed("diagnose_screen surface is not foreground."))
                    val d = PerceptionVerbs.diagnose(obs)
                    log("diagnose_screen package=${d.foregroundPackage} nodes=${d.nodeCount} clickable=${d.clickable} editable=${d.editable} password_fields=${d.passwordFields} title=${d.title ?: "none"} fingerprint=${d.fingerprint} empty_tree=${d.emptyTree}")
                    RecipeOutcome.Verified("Diagnosed ${d.foregroundPackage}: ${d.nodeCount} nodes, ${d.clickable} clickable, ${d.editable} editable.")
                }
                "list_apps" -> { val apps=device.listApps().take(200); log("list_apps count=${apps.size} items=${apps.joinToString("|"){(label,pkg)->"${label.take(100)}:$pkg"}}"); RecipeOutcome.Verified("Listed ${apps.size} launchable apps.") }
                "list_users" -> { val users=device.listUsers(); if(users.isEmpty()) RecipeOutcome.Failed("Could not list users; the shell helper may not be running.") else { log("list_users count=${users.size} items=${users.joinToString("|"){"${it.id}:${it.name}:${if(it.running) "running" else "stopped"}"}}"); RecipeOutcome.Verified("Listed ${users.size} user profile(s): ${users.joinToString(", "){"${it.id} ${it.name} (${if(it.running) "running" else "stopped"})"}}.") } }
                "list_packages" -> { val user=fields["user"]?.toIntOrNull() ?: if(fields["user"]==null) 0 else return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("list_packages user must be an integer from 0 to 999.")); if(user !in 0..999) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("list_packages user must be an integer from 0 to 999.")); val pkgs=device.listPackages(user); if(pkgs.isEmpty()) RecipeOutcome.Failed("Could not list packages; the shell helper may not be running, or user $user has no packages.") else { log("list_packages user=$user count=${pkgs.size} items=${pkgs.take(500).joinToString("|")}"); RecipeOutcome.Verified("Listed ${pkgs.size} packages for user $user.") } }
                "restart_app" -> { val raw=fields["value"] ?: fields["app"] ?: fields["package"].orEmpty(); val packageName=RecipeFences.APP_PACKAGES[raw.lowercase()] ?: raw; val label=RecipeFences.APP_LABELS[raw.lowercase()] ?: raw; val user=fields["user"]?.toIntOrNull() ?: if(fields["user"]==null) 0 else return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("restart_app user must be an integer from 0 to 999.")); if(user !in 0..999) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("restart_app user must be an integer from 0 to 999.")); if(!RecipeFences.validPackageName(packageName)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("restart_app package has invalid Android package syntax.")); if(!device.restartApp(packageName,user)) RecipeOutcome.Failed("Could not restart $label (user $user); the shell helper may not be running.") else { val observation=observeUntil(12){it.foregroundPackage==packageName}; if(observation!=null){state.readbackVerified=true;RecipeOutcome.Verified("Restarted $label (user $user) and verified it in the foreground.")} else {val seen=device.observe()?.foregroundPackage;RecipeOutcome.Failed("The operated display showed ${seen ?: "no focused app"}, not $label after restart (user $user), so I stopped.")} } }
                "share_text" -> { val pkg=fields["package"]; val text=fields["text"].orEmpty(); val subject=fields["subject"]?.takeIf{it.isNotBlank()}; if(pkg in RecipeFences.SEND_SURFACES) { if(recipe.recipeClass!=RecipeClass.C || !recipe.approvalRequired || !recipe.approvalPerAction) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Sharing to a messaging surface requires class C per-action approval.")); if(approvals?.let { awaitApprovalTimed(it, recipe, values + derived + mapOf("share_package" to pkg.orEmpty(),"share_text" to text,"share_subject" to subject.orEmpty())) }!=true) return ImportedStepDispatch.Terminal(RecipeOutcome.Declined("You declined sharing to the messaging surface.")); val wait=outwardPacer?.tryClaim() ?: 0; if(wait>0) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Outward writes are spaced out. Wait about ${((wait+999)/1000)} seconds; nothing was sent.")) }; if(lockScreenWriteGate.isLockedNow()) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("Your phone is locked, so nothing was sent. Unlock it and try again.")); val extras=linkedMapOf("android.intent.extra.TEXT" to text,"android.intent.extra.MIME_TYPE" to "text/plain"); subject?.let{extras["android.intent.extra.SUBJECT"]=it}; val ok=device.sendIntent("android.intent.action.SEND",null,pkg,extras,0); if(ok) RecipeOutcome.DispatchedUnverified("Share chooser dispatched.") else RecipeOutcome.Failed("Share intent was rejected.") }
                "calendar_event" -> { val extras=linkedMapOf("title" to fields["title"].orEmpty(),"beginTime" to "\u00014:${fields["begin_ms"]}"); listOf("end_ms" to "endTime","location" to "eventLocation","description" to "description").forEach{(k,v)->fields[k]?.let{extras[v]=if(k=="end_ms")"\u00014:$it" else it}}; fields["all_day"]?.let{extras["allDay"]="\u00012:${it.toBoolean()}"}; val ok=device.sendIntent("android.intent.action.INSERT","content://com.android.calendar/events",null,extras,0); if(ok) RecipeOutcome.DispatchedUnverified("Calendar event editor opened.") else RecipeOutcome.Failed("Calendar insert intent was rejected.") }
                "show_alarms" -> if(device.sendIntent("android.intent.action.SHOW_ALARMS",null,null,emptyMap(),0)) RecipeOutcome.DispatchedUnverified("Alarm list opened.") else RecipeOutcome.Failed("Show alarms intent rejected.")
                "dial" -> if(device.sendIntent("android.intent.action.DIAL","tel:${fields["number"]}",null,emptyMap(),0)) RecipeOutcome.DispatchedUnverified("Dialer opened with number; no call placed.") else RecipeOutcome.Failed("Dial intent rejected.")
                "compose_email" -> { val address=java.net.URLEncoder.encode(fields["to"].orEmpty(), "UTF-8").replace("+", "%20"); val uri="mailto:$address"; val extras=mapOf("android.intent.extra.SUBJECT" to fields["subject"].orEmpty(),"android.intent.extra.TEXT" to fields["body"].orEmpty()); if(device.sendIntent("android.intent.action.SENDTO",uri,null,extras,0)) RecipeOutcome.DispatchedUnverified("Email composer opened; message not sent.") else RecipeOutcome.Failed("Email compose intent rejected.") }
                "create_note" -> { val pkg=fields["package"]; if(pkg!=null && !RecipeFences.validPackageName(pkg)) return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("create_note package has invalid package syntax.")); val text=listOfNotNull(fields["title"],fields["text"]).joinToString("\n"); val native=android.os.Build.VERSION.SDK_INT>=34 && device.sendIntent("android.intent.action.CREATE_NOTE",null,pkg,mapOf("android.intent.extra.TEXT" to text),0); val ok=native || (pkg!=null && device.sendIntent("android.intent.action.SEND",null,pkg,mapOf("android.intent.extra.TEXT" to text,"android.intent.extra.MIME_TYPE" to "text/plain"),0)); if(ok) RecipeOutcome.DispatchedUnverified("Note intent dispatched.") else RecipeOutcome.Failed("No supported note intent route; ACTION_CREATE_NOTE requires API 34 or a pinned notes package fallback.") }
                "reminder" -> { val due=fields["due_ms"]?.toLongOrNull() ?: return ImportedStepDispatch.Terminal(RecipeOutcome.Blocked("No reminder scheduler/receiver substrate exists in this directory; due_ms is required for calendar fallback.")); val ok=device.sendIntent("android.intent.action.INSERT","content://com.android.calendar/events",null,mapOf("title" to fields["text"].orEmpty(),"beginTime" to "\u00014:$due"),0); if(ok) RecipeOutcome.DispatchedUnverified("Reminder represented as a calendar event because no reminder substrate exists.") else RecipeOutcome.Failed("Calendar fallback for reminder was rejected.") }
                else -> error("Unexpected imported step type: ${step.type}")
    })

    private fun finish(outcome: RecipeOutcome): RecipeRunResult {
        if (contentOutcome) log("outcome=${outcome.javaClass.simpleName} message_length=${outcome.message.length}")
        else log("outcome=${outcome.javaClass.simpleName} message=${outcome.message}")
        stageTiming?.let { log(it.render()) }
        return RecipeRunResult(outcome, evidence.toList())
    }

    /** Imported recipes are data interpreted through the same narrow device API.
     * A class-C send delegates the complete proven composite so approval,
     * dedupe and post-approval re-verification stay one indivisible path. */
    private suspend fun executeImported(
        recipe: Recipe, values: Map<String, String>, derived: Map<String, String>,
    ): RecipeOutcome {
        if (recipe.steps.any { it.type in setOf("sandbox_command", "shell_command") } && recipe.steps.any { it.type == "send_message" })
            return RecipeOutcome.Blocked("Command steps and send_message cannot be mixed in one recipe; nothing ran.")
        if (recipe.steps.any { it.type == "send_message" } &&
            recipe.steps.none { it.type in setOf("ask_user", "handle_obstacle", "end_not_done") })
            return sendMessage(recipe, values + derived)
        val state = ImportedDispatchState((values + derived).toMutableMap())
        for ((index, step) in recipe.steps.withIndex()) {
            val fields = step.fields.mapValues { state.expand(it.value) }
            when (step.type) {
                "ask_user" -> {
                    val question = fields["question"].orEmpty()
                    val options = fields["options"]
                    if (!ControlVerbs.validText(question))
                        return RecipeOutcome.Blocked("ask_user question must be non-blank and at most ${ControlVerbs.MAX_LENGTH} characters.")
                    if (options != null && !ControlVerbs.validText(options))
                        return RecipeOutcome.Blocked("ask_user options must be non-blank and at most ${ControlVerbs.MAX_LENGTH} characters.")
                    log("imported_step=$index ask_user question_length=${question.length}")
                    val handler = producerHandler ?: return RecipeOutcome.Blocked(ControlVerbs.askUserMessage(question, options))
                    val answer = handler.ask(producerRunKey, conversationId(), question, ControlVerbs.optionButtons(options))
                        ?: return RecipeOutcome.Declined("You stopped this recipe while it was waiting for an answer.")
                    state.slots["answer"] = answer
                    sensitiveEvidenceValues += answer
                    log("imported_step=$index ask_user resumed answer_length=${answer.length}")
                    continue
                }
                "handle_obstacle" -> {
                    val obstacle = fields["obstacle"].orEmpty()
                    val strategy = fields["strategy"].orEmpty()
                    if (!ControlVerbs.validText(obstacle))
                        return RecipeOutcome.Blocked("handle_obstacle obstacle must be non-blank and at most ${ControlVerbs.MAX_LENGTH} characters.")
                    if (!ControlVerbs.validStrategy(strategy))
                        return RecipeOutcome.Blocked("handle_obstacle strategy must be ask_user, hand_to_user, or end_not_done.")
                    log("imported_step=$index handle_obstacle strategy=$strategy obstacle_length=${obstacle.length}")
                    if (strategy == "end_not_done") return RecipeOutcome.Failed(ControlVerbs.handleObstacleMessage(obstacle, strategy))
                    if (producerHandler == null) return RecipeOutcome.Blocked(ControlVerbs.handleObstacleMessage(obstacle, strategy))
                    if (strategy == "ask_user") {
                        val answer = producerHandler.ask(producerRunKey, conversationId(),
                            ControlVerbs.handleObstacleMessage(obstacle, strategy), emptyList())
                            ?: return RecipeOutcome.Declined("You stopped this recipe while it was waiting for an answer.")
                        state.slots["answer"] = answer
                        sensitiveEvidenceValues += answer
                        log("imported_step=$index handle_obstacle resumed answer_length=${answer.length}")
                    } else {
                        val outcome = producerHandler.handOver(producerRunKey, conversationId(),
                            com.battlesbudz.jarvis.v2.capsule.TakeoverReason.Decision,
                            ControlVerbs.handleObstacleMessage(obstacle, strategy))
                        if (outcome == com.battlesbudz.jarvis.v2.capsule.ProducerWaitOutcome.Cancelled)
                            return RecipeOutcome.Declined("You stopped this recipe while it was handed over.")
                        log("imported_step=$index handle_obstacle handed_back")
                    }
                    continue
                }
                "end_not_done" -> {
                    val reason = fields["reason"].orEmpty()
                    if (!ControlVerbs.validText(reason))
                        return RecipeOutcome.Blocked("end_not_done reason must be non-blank and at most ${ControlVerbs.MAX_LENGTH} characters.")
                    log("imported_step=$index end_not_done reason_length=${reason.length}")
                    return RecipeOutcome.Failed(ControlVerbs.endNotDoneMessage(reason))
                }
            }
            val irreversible = IrreversibleActionDetector.irreversibleReason(step.type, fields)
            // Report identity failures before the irreversible-action gate. This is read-only;
            // a unique destructive target still reaches the gate and requires class-C approval.
            if (irreversible != null && step.type == "ui_click_identity") {
                val surface = fields["surface"].orEmpty()
                val desc = fields["content_description"].orEmpty()
                val observation = device.observe()
                if (observation?.foregroundPackage != surface)
                    return RecipeOutcome.Failed("The selected app is not in the foreground.")
                val matches = observation.nodes.filter {
                    it.contentDescription == desc || (it.contentDescription == null && it.text == desc)
                }
                if (matches.count { it.visibleToUser && it.visibilityReason == null } > 1)
                    return RecipeOutcome.Failed("The control could not be identified uniquely.")
            }
            if (irreversible != null && step.type == "node_action") {
                val surface = fields["surface"].orEmpty()
                val target = fields["text"] ?: fields["target_text"]
                val view = fields["view_id"]
                val observation = device.observe()
                if (observation?.foregroundPackage != surface)
                    return RecipeOutcome.Failed("node_action surface is not foreground.")
                val matches = observation.nodes.filter {
                    (target == null || it.text == target || it.contentDescription == target || it.descendantLabel == target) &&
                        (view == null || it.viewId == view) && it.visibleToUser && it.visibilityReason == null
                }
                if (matches.size > 1)
                    return RecipeOutcome.Failed("The selected control could not be identified uniquely.")
            }
            if (irreversible != null && !(recipe.recipeClass == RecipeClass.C && recipe.approvalRequired && recipe.approvalPerAction))
                return RecipeOutcome.Blocked("This step could be irreversible (${irreversible}); it needs your exact per-action approval. Nothing ran.")
            val outcome = try {
                when (val dispatched = when (step.type) {
                "web_capture", "web_evaluate_js", "web_site_mode", "web_script", "web_site_command", "read_file", "search_files", "run_bundled_script", "settings_list", "write_file", "share_file", "settings_set", "profile_edit", "spawn_agent", "get_location", "toast", "notification", "media_play_from_search", "open_url", "take_picture", "swipe", "screenshot", "long_press_text", "clipboard_write" -> dispatchImportedGroup1(recipe, values, derived, step, fields, index, state)
                "paste_clipboard", "dismiss_overlay", "probe_state", "app_function_list", "launch_app", "wait_seconds", "press_back", "intent_view", "ui_click", "ui_click_xy_percent", "ui_click_identity", "ui_click_fab", "click_if_present", "drag_element", "click_text", "set_timer", "set_alarm", "torch", "volume_step", "brightness" -> dispatchImportedGroup2(recipe, values, derived, step, fields, index, state)
                "media_control", "go_home", "write_audit", "open_thread", "focus_field", "type_text", "repeat_until", "send_message", "shell_command", "sandbox_command", "node_action", "set_wheel", "global_action", "gesture", "double_tap", "clear_text", "scroll", "finish_display", "press_key", "wait_for" -> dispatchImportedGroup3(recipe, values, derived, step, fields, index, state)
                "read_screen", "find_text", "list_elements", "extract_text", "dialog_state", "diagnose_screen", "list_apps", "list_users", "list_packages", "restart_app", "share_text", "calendar_event", "show_alarms", "dial", "compose_email", "create_note", "reminder" -> dispatchImportedGroup4(recipe, values, derived, step, fields, index, state)
                    else -> dispatchImportedGroup4(recipe, values, derived, step, fields, index, state)
                }) {
                    is ImportedStepDispatch.Terminal -> return dispatched.outcome
                    is ImportedStepDispatch.Outcome -> dispatched.outcome
                }
            } catch (failure: Throwable) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                val stopped = RecipeOutcome.Failed("Imported step $index (${step.type}) threw ${failure.javaClass.simpleName}; nothing further ran.")
                log("imported_step=$index type=${step.type} exception=${failure.javaClass.simpleName} stopped=true")
                return stopped
            }
            if (step.type == "press_key" && step.fields["key"] == "ctrl_c") state.readbackVerified = false
            if (step.type == "finish_display" && outcome is RecipeOutcome.Verified)
                state.finishDisplayVerifiedMessage = outcome.message
            if (outcome is RecipeOutcome.Verified) state.readbackVerified = true
            if (outcome is RecipeOutcome.Verified) state.lastVerifiedMessage = outcome.message
            state.terminalFileOutcome = outcome.takeIf { step.type in setOf("read_file", "write_file", "search_files", "share_file", "settings_list", "settings_set", "profile_edit", "run_bundled_script", "spawn_agent", "web_capture", "web_evaluate_js", "web_site_mode", "web_script", "web_site_command") }
            if (step.type in setOf("read_file", "search_files", "profile_edit", "run_bundled_script", "spawn_agent", "web_capture", "web_evaluate_js", "web_site_mode", "web_script", "web_site_command", "get_location"))
                log("imported_step=$index type=${step.type} outcome=${outcome.javaClass.simpleName} message_length=${outcome.message.length}")
            else log("imported_step=$index type=${step.type} outcome=${outcome.javaClass.simpleName} message=${outcome.message}")
            if (outcome !is RecipeOutcome.Verified && outcome !is RecipeOutcome.DispatchedUnverified) return outcome
        }
        state.terminalFileOutcome?.let { return it }
        val foregroundCheck = recipe.verify.firstOrNull { it.type == "foreground_package" }
        if (foregroundCheck != null && device.observe()?.foregroundPackage == state.expand(foregroundCheck.value)) {
            log("imported_verify foreground_package=passed")
            return RecipeOutcome.Verified(state.finishDisplayVerifiedMessage ?: state.lastVerifiedMessage
                ?: "Imported recipe ${recipe.name} completed and foreground verification passed.")
        }
        return if (state.readbackVerified) RecipeOutcome.Verified(
            state.finishDisplayVerifiedMessage ?: state.lastVerifiedMessage
                ?: "Imported recipe ${recipe.name} completed with device readback.")
        else RecipeOutcome.DispatchedUnverified(
            "Imported recipe ${recipe.name} steps were dispatched; no final device readback proves the requested result." +
                state.sandboxSummaries.takeIf { it.isNotEmpty() }?.joinToString(prefix = " Sandbox result: ", separator = "; ").orEmpty())
    }

    private fun redactSandboxOutput(value: String, hiddenValues: Collection<String>): String {
        var safe = value.replace(Regex("[\\r\\n\\u0000-\\u001f]"), " ")
        hiddenValues.filter { it.isNotEmpty() }.sortedByDescending { it.length }
            .forEach { safe = safe.replace(it, "[redacted]") }
        safe = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+").replace(safe) { it.groupValues[1] + "[redacted]" }
        safe = Regex("(?i)\\b(api[_-]?key|token|password|secret)=([^\\s]+)").replace(safe) { it.groupValues[1] + "=[redacted]" }
        return safe
    }

    private suspend fun repeatUntil(fields: Map<String, String>, index: Int): RecipeOutcome {
        val surface = fields["surface"].orEmpty()
        val expectedText = fields["verify_text"]
        val expectedIdentity = fields["verify_identity"]
        val maxAttempts = fields["max_attempts"]?.toIntOrNull()
        val action = RecipeValidator.parseRepeatAction(fields["action"])
            ?: return RecipeOutcome.Blocked("repeat_until action is malformed.")
        if (!RecipeFences.validPackageName(surface) || (expectedText.isNullOrBlank() == expectedIdentity.isNullOrBlank()) ||
            maxAttempts == null || maxAttempts !in 1..20 || action.type !in setOf("press_back", "click_text", "ui_click_identity", "click_if_present", "wait_seconds"))
            return RecipeOutcome.Blocked("repeat_until fields or action are invalid.")
        var actions = 0
        while (true) {
            val observation = device.observe()
                ?: return RecipeOutcome.Failed("repeat_until could not read the current surface (attempts=$actions).")
            if (observation.foregroundPackage != surface)
                return RecipeOutcome.Failed("repeat_until surface changed from $surface to ${observation.foregroundPackage} (attempts=$actions).")
            val present = if (expectedText != null)
                observation.nodes.any { it.text == expectedText }
            else observation.nodes.any { it.text == expectedIdentity || it.viewId == expectedIdentity }
            if (present) {
                log("imported_step=$index repeat_until=verified attempts=$actions")
                return RecipeOutcome.Verified("repeat_until verified after $actions actions.")
            }
            if (actions >= maxAttempts) {
                log("imported_step=$index repeat_until=exhausted attempts=$actions")
                return RecipeOutcome.Failed("repeat_until exhausted after $actions actions.")
            }
            val actionResult = runRepeatAction(action, surface)
            if (actionResult !is RecipeOutcome.DispatchedUnverified && actionResult !is RecipeOutcome.Verified)
                return actionResult
            actions++
            sleeper(150)
        }
    }

    private suspend fun runRepeatAction(action: RecipeStep, surface: String): RecipeOutcome {
        val f = action.fields
        return when (action.type) {
            "press_back" -> {
                if (f["surface"] != null && f["surface"] != surface) RecipeOutcome.Blocked("repeat_until press_back surface must match its surface.")
                else if (device.key(RecipeKey.BACK)) RecipeOutcome.DispatchedUnverified("Pressed back once.") else RecipeOutcome.Failed("repeat_until press_back failed.")
            }
            "click_text" -> {
                val text = f["text"].orEmpty()
                val obs = device.observe()
                if (f.keys.any { it !in setOf("surface", "text") } || f["surface"]?.let { it != surface } == true || text.isBlank()) RecipeOutcome.Blocked("repeat_until click_text fields are invalid.")
                else if (obs?.foregroundPackage != surface) RecipeOutcome.Failed("repeat_until click_text surface changed.")
                else if (obs.nodes.none { (it.text == text || it.viewId == text) && "clickable" in it.flags }) RecipeOutcome.Failed("repeat_until click_text target was not found.")
                else if (device.tapText(text)) RecipeOutcome.DispatchedUnverified("Tapped repeat_until text once.") else RecipeOutcome.Failed("repeat_until click_text failed.")
            }
            "ui_click_identity" -> {
                val identity = f["content_description"].orEmpty()
                val obs = device.observe()
                if (f.keys != setOf("surface", "content_description") || identity.isBlank() || f["surface"] != surface)
                    RecipeOutcome.Blocked("repeat_until ui_click_identity fields are invalid.")
                else if (obs?.foregroundPackage != surface) RecipeOutcome.Failed("repeat_until identity surface changed.")
                else {
                    val matches = obs.nodes.filter { (it.contentDescription == identity || it.text == identity) && "clickable" in it.flags }
                    val target = RecipeIdentity.unique(matches) { true }
                    if (target == null) RecipeOutcome.Failed("repeat_until identity could not be identified uniquely.")
                    else if (device.tapNodeIdentity(target)) RecipeOutcome.DispatchedUnverified("Tapped the selected control once.")
                    else RecipeOutcome.Failed("repeat_until identity tap failed.")
                }
            }
            "click_if_present" -> {
                val text = f["text"]
                val description = f["content_description"]
                val target = description ?: text
                if (f.keys.any { it !in setOf("surface", "text", "content_description") } || f["surface"]?.let { it != surface } == true || target.isNullOrBlank() || (text != null && description != null)) RecipeOutcome.Blocked("repeat_until click_if_present fields are invalid.")
                else {
                    val obs = device.observe()
                    if (obs?.foregroundPackage != surface) RecipeOutcome.Failed("repeat_until click_if_present surface changed.")
                    else if (obs.nodes.none { it.text == target || it.viewId == target }) RecipeOutcome.DispatchedUnverified("repeat_until optional target absent.")
                    else if (device.tapIfPresent(description, text)) RecipeOutcome.DispatchedUnverified("Tapped repeat_until optional target once.") else RecipeOutcome.Failed("repeat_until optional tap failed.")
                }
            }
            "wait_seconds" -> {
                val seconds = (f["value"] ?: f["seconds"])?.toDoubleOrNull()
                if (f.keys.any { it !in setOf("value", "seconds") } || seconds == null || seconds !in 0.0..30.0) RecipeOutcome.Blocked("repeat_until wait_seconds must be 0..30.")
                else { sleeper((seconds * 1000).toLong()); RecipeOutcome.DispatchedUnverified("Waited ${seconds}s.") }
            }
            else -> RecipeOutcome.Blocked("repeat_until action is not allowed.")
        }
    }

    private suspend fun observeUntil(
        attempts: Int,
        onObservation: (RecipeObservation?) -> Unit = {},
        predicate: (RecipeObservation) -> Boolean,
    ): RecipeObservation? {
        repeat(attempts) { attempt ->
            val observation = device.observe()
            onObservation(observation)
            if (observation != null && predicate(observation)) return observation
            if (attempt < attempts - 1) sleeper(500)
        }
        return null
    }

    private suspend fun launchVerified(packageName: String, label: String): RecipeOutcome? {
        if (!RecipeFences.validPackageName(packageName))
            return RecipeOutcome.Blocked("Package '$packageName' has invalid Android package syntax; nothing ran.")
        if (!device.launch(packageName))
            return RecipeOutcome.Failed("$label did not launch on the operated display.")
        val observation = observeUntil(12) { it.foregroundPackage == packageName }
        if (observation == null) {
            val seen = device.observe()?.foregroundPackage
            log("launch_verify package=$packageName foreground=${seen ?: "none"}")
            return RecipeOutcome.Failed(
                "The operated display showed ${seen ?: "no focused app"}, not $label, so I stopped.")
        }
        log("launch_verified package=$packageName")
        return null
    }

    private suspend fun launchVerifiedWithRetries(packageName: String, label: String): RecipeOutcome? {
        if (!RecipeFences.validPackageName(packageName))
            return RecipeOutcome.Blocked("Package '$packageName' has invalid Android package syntax; nothing ran.")
        var lastSeen: String? = null
        val startedAt = System.currentTimeMillis()
        var attempts = 0
        while (attempts < 10 && System.currentTimeMillis() - startedAt < 30_000L) {
            attempts++
            val launched = device.launch(packageName)
            val seen = device.observe()?.foregroundPackage
            lastSeen = seen
            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0)
            log("launch_retry package=$packageName attempt=$attempts elapsedMs=$elapsed foreground=${seen ?: "none"} launched=$launched")
            if (launched && seen == packageName) {
                log("launch_verified package=$packageName attempt=$attempts elapsedMs=$elapsed foreground=${seen} launched=$launched")
                return null
            }
            if (attempts < 10 && System.currentTimeMillis() - startedAt < 30_000L) sleeper(1000)
        }
        val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0)
        log("launch_verify package=$packageName attempts=$attempts elapsedMs=$elapsed foreground=${lastSeen ?: "none"}")
        return RecipeOutcome.Failed("$label ($packageName) never focused after $attempts launch attempts in ${elapsed / 1000.0} seconds; last foreground was ${lastSeen ?: "none"}.")
    }

    private suspend fun openApp(values: Map<String, String>, derived: Map<String, String>): RecipeOutcome {
        val app = values.getValue("app")
        val packageName = derived["package"] ?: RecipeFences.APP_PACKAGES[app]
            ?: return RecipeOutcome.Blocked("App '$app' is not allowlisted.")
        val label = derived["label"] ?: RecipeFences.APP_LABELS[app] ?: app
        launchVerifiedWithRetries(packageName, label)?.let { return it }
        return RecipeOutcome.Verified("Opened $label on the operated display and verified it in the foreground.")
    }

    private suspend fun youtubeSearch(values: Map<String, String>, derived: Map<String, String>): RecipeOutcome {
        val query = values.getValue("query")
        val encoded = derived["query_urlencoded"]
            ?: java.net.URLEncoder.encode(query, "UTF-8")
        val uri = "https://www.youtube.com/results?search_query=$encoded"
        if (!device.intentView("com.google.android.youtube", uri))
            return RecipeOutcome.Failed("YouTube did not accept the search intent, so I did not search for \"$query\".")
        var lastObservation: RecipeObservation? = null
        var attemptsUsed = 0
        var foregroundSeen = false
        val observation = observeUntil(24, onObservation = { current ->
            attemptsUsed++
            if (current?.foregroundPackage == "com.google.android.youtube") foregroundSeen = true
            if (current != null) lastObservation = current
        }) { current ->
            current.foregroundPackage == "com.google.android.youtube" && youtubeResultsVisible(current, query)
        }
        val finalObservation = observation ?: lastObservation
        val foregroundVerified = foregroundSeen || finalObservation?.foregroundPackage == "com.google.android.youtube"
        val resultsVisible = finalObservation?.let {
            it.foregroundPackage == "com.google.android.youtube" && youtubeResultsVisible(it, query)
        } == true
        log("youtube_search foreground_verified=$foregroundVerified results_visible=$resultsVisible attempts=$attemptsUsed")
        return if (resultsVisible)
            RecipeOutcome.Verified("Opened YouTube on the operated display and searched for \"$query\"; matching results are visible.")
        else if (foregroundVerified)
            RecipeOutcome.DispatchedUnverified(
                "Opened YouTube search for \"$query\" and verified YouTube in the foreground, but no matching result text was readable yet.")
        else RecipeOutcome.Failed(
            "YouTube never came to the foreground on the operated display, so I cannot confirm the search for \"$query\".")
    }

    private fun youtubeResultsVisible(observation: RecipeObservation, query: String): Boolean {
        val tokens = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
        return observation.nodes.any { node ->
            val text = node.text.orEmpty().lowercase()
            text.isNotBlank() && !text.equals(query, true) && tokens.any { it in text }
        }
    }

    private fun flashlight(values: Map<String, String>): RecipeOutcome {
        val state = values["state"] ?: "toggle"
        if (state !in RecipeFences.TORCH_STATES)
            return RecipeOutcome.Blocked("Torch state '$state' is not allowed.")
        val before = device.torchState()
        val result = device.torch(state)
        log("torch state=$state before=$before dispatched=${result.dispatched} after=${result.stateAfter}")
        if (!result.dispatched) return RecipeOutcome.Failed("The torch did not accept the $state command.")
        val after = result.stateAfter
            ?: return RecipeOutcome.DispatchedUnverified("Sent torch $state; the torch state could not be read back.")
        val verified = when (state) {
            "on" -> after
            "off" -> !after
            else -> before == null || after != before
        }
        return if (verified) RecipeOutcome.Verified("Flashlight is now ${if (after) "on" else "off"} (read back).")
        else RecipeOutcome.Failed("Torch was asked for $state but read back ${if (after) "on" else "off"}.")
    }

    private suspend fun volumeStep(values: Map<String, String>): RecipeOutcome {
        val direction = values.getValue("direction")
        if (direction !in RecipeFences.VOLUME_DIRECTIONS)
            return RecipeOutcome.Blocked("Volume direction '$direction' is not allowed.")
        val before = device.volumeLevel()
        if (!device.volumeStep(direction))
            return RecipeOutcome.Failed("The volume $direction step was not accepted.")
        val max = device.volumeMax()
        if (before == null) {
            log("volume_step direction=$direction before=unreadable dispatched=true attempts=0 final=unreadable")
            return RecipeOutcome.DispatchedUnverified("Sent volume $direction; the level could not be read back.")
        }
        var after: Int? = null
        var attempts = 0
        for (attempt in 0 until 8) {
            attempts++
            after = device.volumeLevel()
            val current = after
            log("volume_step direction=$direction before=$before attempt=$attempts after=${current ?: "unreadable"} max=$max")
            if (current == null) {
                log("volume_step direction=$direction final=unreadable attempts=$attempts")
                return RecipeOutcome.DispatchedUnverified("Sent volume $direction; the level could not be read back.")
            }
            val movedNow = if (direction == "up") current > before else current < before
            if (movedNow) break
            if (attempt < 7) sleeper(125)
        }
        val final = after ?: return RecipeOutcome.DispatchedUnverified("Sent volume $direction; the level could not be read back.")
        log("volume_step direction=$direction final=$final attempts=$attempts max=$max")
        val moved = if (direction == "up") final > before else final < before
        val atBound = if (direction == "up") max != null && before >= max else before <= 0
        return when {
            moved -> RecipeOutcome.Verified("Volume stepped $direction ($before to $final).")
            atBound -> RecipeOutcome.Verified("Volume was already at the $direction limit ($before), so it stayed there.")
            else -> RecipeOutcome.Failed("Volume was asked to step $direction but stayed at $final.")
        }
    }

    private fun brightness(values: Map<String, String>): RecipeOutcome {
        val level = values.getValue("level")
        val target = level.toIntOrNull()?.takeIf { it in 0..100 }
            ?: return RecipeOutcome.Blocked("Brightness level '$level' must be an integer from 0 to 100.")
        val result = device.setBrightness(target)
        log("brightness level=$target dispatched=${result.dispatched} after=${result.percentAfter} " +
            "write_settings=${result.writeSettingsGranted}")
        if (!result.writeSettingsGranted)
            return RecipeOutcome.Blocked(
                "Faraday does not have permission to modify system settings, so brightness was not changed. " +
                    "Grant \"Modify system settings\" for Faraday, then ask again.")
        if (!result.dispatched) return RecipeOutcome.Failed("The brightness change was not accepted.")
        val after = result.percentAfter
            ?: return RecipeOutcome.DispatchedUnverified("Set brightness to $target%; the level could not be read back.")
        return if (kotlin.math.abs(after - target) <= 2)
            RecipeOutcome.Verified("Brightness set to $target% (read back $after%).")
        else RecipeOutcome.Failed("Brightness was asked for $target% but read back $after%.")
    }

    private fun goHome(): RecipeOutcome {
        if (!device.goHome()) return RecipeOutcome.Failed("The home intent was not accepted.")
        val foreground = device.mainForegroundPackage()
        val launcher = device.launcherPackage()
        log("go_home foreground=${foreground ?: "unknown"} launcher=${launcher ?: "unknown"}")
        return when {
            foreground != null && launcher != null && foreground == launcher ->
                RecipeOutcome.Verified("Went to the home screen (launcher verified in the foreground).")
            foreground == null || launcher == null ->
                RecipeOutcome.DispatchedUnverified("Sent go-home; the foreground app could not be read back.")
            else -> RecipeOutcome.Failed("Go-home was sent but $foreground is still in the foreground.")
        }
    }

    private fun mediaControl(values: Map<String, String>): RecipeOutcome {
        val command = values.getValue("command")
        if (command !in RecipeFences.MEDIA_COMMANDS)
            return RecipeOutcome.Blocked("Media command '$command' is not allowed.")
        if (!device.media(command)) return RecipeOutcome.Failed("Media $command was not accepted.")
        log("media_control command=$command dispatched=true")
        // Dispatch is all Android reports; playback state is not claimed.
        return RecipeOutcome.DispatchedUnverified("Sent media $command to the active media session.")
    }

    /**
     * Proven composite, registry play-music v12 (router v28 proof
     * 2026-12-17, Battles confirmed the searched lofi playlist played):
     * launch Spotify first (clears the stopped state that blocks search
     * intents), press back past the free-plan upsell, deep-link search
     * (query prefilled by Spotify, no typing), click the first result row,
     * then the playlist play button by its captured identity
     * (contentDescription "Play playlist", which the tree read surfaces as
     * node text). Deliberately NOT MEDIA_PLAY_FROM_SEARCH (proven to resume
     * the old queue ignoring the query) and NO trailing media Play (would
     * resume the queue on a miss). Result/play clicks fire exactly once,
     * never blind-retried; playback is not read back, so the honest
     * outcome is dispatched-unverified.
     */
    private suspend fun playMusic(values: Map<String, String>): RecipeOutcome {
        val query = values.getValue("query")
        val spotify = "com.spotify.music"
        var launched: RecipeOutcome? = null
        for (attempt in 0 until 2) {
            launched = launchVerified(spotify, "Spotify")
            if (launched == null) break
            log("play_music launch_attempt=$attempt failed")
        }
        launched?.let { return it }
        sleeper(5000)
        // Back past the upsell. If no upsell is up this may exit Spotify;
        // stopped state is already cleared, so the deep link still lands.
        val backAccepted = device.key(RecipeKey.BACK)
        log("play_music press_back accepted=$backAccepted (exit/fence rejection normalized)")
        sleeper(2000)
        val encoded = java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        if (!device.intentView(spotify, "https://open.spotify.com/search/$encoded"))
            return RecipeOutcome.Failed("Spotify did not accept the search for \"$query\", so nothing was played.")
        val searchSurface = device.observe()
        if (searchSurface?.foregroundPackage != spotify)
            return RecipeOutcome.Failed("Spotify did not reach the foreground for the search; nothing was played.")
        sleeper(8000)
        // The proven flow uses a fixed settle. Only a short, bounded re-read
        // follows it; never keep polling a screen that did not render a row.
        val results = observeUntil(5) { it.foregroundPackage == spotify && firstResultRow(it, query) != null }
        if (results == null) {
            device.observe()?.let { firstResultRow(it, query, logCandidates = true) }
            log("play_music results_not_readable")
            return RecipeOutcome.Failed(
                "Spotify's first result for \"$query\" could not be identified uniquely, so I did not open a row.")
        }
        val row = firstResultRow(results, query, logCandidates = true)!!
        log("play_music first_result text=${row.text} top=${row.bounds?.top}")
        // Result click: exactly once, never blind-retried. Bounds pin the
        // tap to this row; click-text on the query itself is forbidden
        // (proven to match the search field and open suggestions).
        val rowTop = row.bounds!!.top
        if (!tapSelectedNode(row)) {
            log("play_music result_click_failed")
            return RecipeOutcome.Failed(
                "Spotify search for \"$query\" opened, but the first result could not be tapped; nothing was played.")
        }
        log("play_music result_clicked_once")
        sleeper(6000)
        val playlist = device.observe()?.takeIf { observation ->
            observation.foregroundPackage == spotify && playlistPlayButton(observation) != null
        }
        val playNode = playlist?.let(::playlistPlayButton)
        if (playNode == null) {
            log("play_music play_playlist_not_found")
            return RecipeOutcome.DispatchedUnverified(
                "Opened the first Spotify result for \"$query\", but no \"Play playlist\" control appeared, " +
                    "and I did not send a media Play (that could resume the old queue). " +
                    "If it is not playing, say so and I will look again.")
        }
        val playClicked = device.tapNodeIdentity(playNode)
        log("play_music click_play_playlist tapped=$playClicked")
        if (!playClicked)
            return RecipeOutcome.Failed(
                "Opened the first Spotify result for \"$query\", but its Play control could not be tapped; nothing was played.")
        return RecipeOutcome.DispatchedUnverified(
            "Opened Spotify search for \"$query\", chose the first result and pressed its Play control. " +
                "Playback itself is not read back, so I can't confirm the exact track; a free account may shuffle.")
    }

    /**
     * First search-result row: topmost clickable, non-editable node below
     * the search field whose text is not the query (the field itself), not
     * Spotify chrome/chips, and with live bounds (without bounds "first"
     * is unknowable -- the observation order is alphabetical, not visual).
     */
    private fun firstResultRow(
        observation: RecipeObservation,
        query: String,
        excludeTextPrefixes: List<String> = emptyList(),
        logCandidates: Boolean = false,
    ): RecipeNode? {
        val editor = observation.editor()
        val queryAnchor = if (editor?.bounds == null) observation.nodes
            .filter { it.text?.trim() == query.trim() && it.bounds != null }
            .minByOrNull { it.bounds!!.top } else null
        val anchorKind = if (editor?.bounds != null) "editor" else if (queryAnchor != null) "query" else "none"
        val anchorBottom = editor?.bounds?.bottom ?: queryAnchor?.bounds?.bottom ?: 0
        val screenBottom = observation.nodes.mapNotNull { it.bounds?.bottom }.maxOrNull() ?: 0
        val nowPlaying = { node: RecipeNode ->
            val marker = "${node.text.orEmpty()} ${node.contentDescription.orEmpty()} ${node.descendantLabel.orEmpty()} ${node.context.orEmpty()} ${node.viewId.orEmpty()}".lowercase()
            marker.contains("now playing") || marker.contains("now_playing") ||
                marker.contains("now-playing") || marker.contains("nowplaying") ||
                marker.contains("mini-player") || marker.contains("mini player") || marker.contains("mini_player") ||
                marker.contains("miniplayer") || marker.contains("player_bar") ||
                marker.contains("player-bar") || marker.contains("player bar") || marker.contains("playerbar")
        }
        fun rejectionReason(node: RecipeNode): String? {
            val text = RecipeIdentity.name(node)?.trim().orEmpty()
            val bounds = node.bounds ?: return "below_results_region"
            return when {
                text.isBlank() && node.viewId.isNullOrBlank() -> "identity_missing"
                "editable" in node.flags || "password" in node.flags -> "editable"
                text.equals(query, true) -> "query"
                text.lowercase() in SPOTIFY_CHROME_TEXTS -> "chrome"
                (text.startsWith("Add ", true) && text.contains("to My Library", true) ||
                    node.viewId.orEmpty().endsWith(":id/add_button")) && editor?.bounds == null && query.isBlank() -> "unanchored_add_control"
                (text.equals("Add", true) && !node.viewId.orEmpty().endsWith(":id/add_button")) || text.startsWith("Remove ", true) ||
                    text.contains("More options", true) -> "action_row"
                text.lowercase().startsWith("connect to a device") || text.lowercase().startsWith("connect a device") ||
                    (node.viewId.orEmpty().contains("connect", true) && node.viewId.orEmpty().contains("device", true)) -> "player_bar"
                excludeTextPrefixes.any { prefix -> text.startsWith(prefix, true) } -> "excluded_prefix"
                nowPlaying(node) -> "player_bar"
                text.equals("Item added", true) || text.equals("Added", true) || text.startsWith("Item added", true) ||
                    listOf("add_to_", "add-to-", "library_add", "checkmark").any { it in "${text} ${node.viewId.orEmpty()}".lowercase() } ||
                    Regex("(^|[/_.-])check([/_.-]|$)").containsMatchIn(node.viewId.orEmpty().lowercase()) -> "library_control"
                bounds.top.toDouble() >= screenBottom * 0.78 -> "below_results_region"
                bounds.top < anchorBottom -> "above_anchor"
                else -> null
            }
        }
        val ordered = observation.nodes.filter {
            "clickable" in it.flags && it.bounds != null
        }.sortedWith(compareBy({ it.bounds!!.top }, { it.bounds!!.left }))
        val eligible = ordered.filter { rejectionReason(it) == null }
        fun queryMatch(node: RecipeNode): Boolean {
            val label = listOfNotNull(node.text, node.contentDescription, node.descendantLabel, node.context).joinToString(" ")
            val words = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            return words.isNotEmpty() && words.all { word -> Regex("(?iu)(^|[^\\p{L}\\p{N}])${Regex.escape(word)}([^\\p{L}\\p{N}]|$)").containsMatchIn(label) }
        }
        val queryRows = eligible.filter(::queryMatch)
        val pool = if (queryRows.isNotEmpty()) queryRows else eligible
        val chosen = RecipeIdentity.unique(pool) { true }
        if (logCandidates) {
            fun sanitize(value: String, limit: Int): String = value
                .replace(Regex("[\\p{Cntrl}\\r\\n]+"), " ").take(limit)
            log("first_result_row anchor=$anchorKind anchor_bottom=$anchorBottom screen_bottom=$screenBottom " +
                "candidate_count=${ordered.size} eligible_count=${eligible.size} " +
                "chosen=${chosen?.let { sanitize(RecipeIdentity.name(it).orEmpty().trim(), 80) } ?: "none"} " +
                "top=${chosen?.bounds?.top ?: "none"}")
            ordered.take(16).forEachIndexed { rank, node ->
                val reason = rejectionReason(node)
                val verdict = if (node === chosen) "chosen" else if (reason != null) "rejected:$reason" else if (queryMatch(node)) "query_match" else if (eligible.size > 1) "ambiguous" else "eligible"
                log("first_result_candidate rank=${rank + 1} text=${sanitize(RecipeIdentity.name(node).orEmpty().trim(), 80)} " +
                    "top=${node.bounds!!.top} bottom=${node.bounds.bottom} left=${node.bounds.left} " +
                    "view_id=${sanitize(node.viewId.orEmpty(), 80)} verdict=$verdict")
            }
        }
        return chosen
    }

    private suspend fun tapSelectedNode(node: RecipeNode): Boolean {
        val addRow = node.text.orEmpty().startsWith("Add ", true) && node.text.orEmpty().contains("to My Library", true) ||
            node.viewId.orEmpty().endsWith(":id/add_button")
        if (addRow) {
            val bounds = node.bounds ?: return false
            // Spotify's result-row tap point is derived from the row's left
            // bound and vertical center, rather than the Add control center.
            return device.tapPoint(bounds.left / 2, bounds.centerY())
        }
        return device.tapNodeIdentity(node)
    }

    private fun playlistPlayButton(observation: RecipeObservation): RecipeNode? {
        val screenBottom = observation.nodes.mapNotNull { it.bounds?.bottom }.maxOrNull() ?: return null
        val matches = observation.nodes.filter { node ->
            val marker = "${node.text.orEmpty()} ${node.viewId.orEmpty()}".lowercase()
            val bounds = node.bounds
            "clickable" in node.flags && bounds != null && bounds.top.toDouble() < screenBottom * 0.85 &&
                !marker.contains("now playing") && !marker.contains("now_playing") &&
                !marker.contains("now-playing") && !marker.contains("nowplaying") &&
                !marker.contains("mini-player") && !marker.contains("mini player") && !marker.contains("mini_player") &&
                !marker.contains("miniplayer") &&
                (node.text == "Play playlist" || node.viewId == "Play playlist")
        }
        return RecipeIdentity.unique(matches) { true }
    }

    /**
     * Class C composite. Exact recipient + exact text approval every time,
     * abort before Send on any mismatch, send tapped exactly once, never
     * blind-retried. The native UI tree replaces the MacroDroid
     * normalization loop: already-in-thread is read directly and skips the
     * recipient click that used to open chat settings.
     */
    private suspend fun sendMessage(recipe: Recipe, values: Map<String, String>): RecipeOutcome {
        if (lockScreenWriteGate.isLockedNow())
            return RecipeOutcome.Blocked("Your phone is locked, so nothing was sent. Unlock it and try again.")
        val recipient = values.getValue("recipient")
        val text = values.getValue("text")
        val surface = values.getValue("surface")
        val dedupeKey = values.getValue("dedupe_key")
        if (surface !in RecipeFences.SEND_SURFACES)
            return RecipeOutcome.Blocked("Surface $surface is not an allowlisted messaging app; nothing was sent.")
        if (text.length > RecipeFences.TEXT_MAX)
            return RecipeOutcome.Blocked("Message text exceeds ${RecipeFences.TEXT_MAX} characters; nothing was sent.")
        if (dedupe.contains(dedupeKey))
            return RecipeOutcome.Blocked("This send (dedupe key already seen) was already run; it will not be sent twice.")
        // Exact v16 send_flow.py normalization: launch verified -> back ->
        // back -> relaunch verified, with a 2s settle after each step.
        // Messenger treats back fence rejection/exit as normalized state.
        if (surface == "com.facebook.orca") {
            launchVerifiedWithRetries(surface, surface)?.let { return it }
            sleeper(2000)
            repeat(2) { index ->
                val accepted = device.key(RecipeKey.BACK)
                log("send_message v16 normalize_back index=$index accepted=$accepted")
                sleeper(2000)
            }
            launchVerifiedWithRetries(surface, surface)?.let { return it }
            sleeper(2000)
        } else {
            launchVerified(surface, surface)?.let { return it }
        }

        var inThread = false
        var hadReadableObservation = false
        var recipientRowTapped = false
        for (attempt in 0 until 8) {
            val observation = device.observe()
            if (observation == null) { sleeper(600); continue }
            hadReadableObservation = true
            if (observation.foregroundPackage != surface) { sleeper(600); continue }
            val title = observation.title()
            if (threadVerified(observation, recipient)) {
                inThread = true; log("send_message in_thread attempt=$attempt"); break
            }
            // A successful recipient tap is a one-shot dispatch. Later reads may
            // confirm the thread, but a stale chat list must never trigger a retry.
            if (recipientRowTapped) {
                sleeper(600)
                continue
            }
            val rows = observation.nodes.mapNotNull { node ->
                if ("clickable" !in node.flags || "editable" in node.flags || "password" in node.flags ||
                    !observation.selectable(node)) return@mapNotNull null
                val tier = listOf(node.text, node.contentDescription, node.descendantLabel)
                    .mapNotNull { recipientLabelTier(it, recipient) }.minOrNull() ?: return@mapNotNull null
                node to tier
            }
            val distinctRows = rows.fold(mutableListOf<Pair<RecipeNode, Int>>()) { acc, candidate ->
                val duplicate = acc.indexOfFirst { (existing, _) ->
                    val existingBounds = existing.bounds
                    val candidateBounds = candidate.first.bounds
                    existingBounds != null && candidateBounds != null && (
                        boundsContain(existingBounds, candidateBounds) ||
                            boundsContain(candidateBounds, existingBounds))
                }
                if (duplicate < 0) acc += candidate
                else if (candidate.second < acc[duplicate].second) acc[duplicate] = candidate
                acc
            }
            val exactRows = distinctRows.filter { it.second == 0 }
            val chosenTier = if (exactRows.isNotEmpty()) exactRows else distinctRows.filter { it.second == 1 }
            val row = chosenTier.singleOrNull()?.first
            if (chosenTier.size > 1) {
                log("send_message recipient_ambiguous exact_count=${exactRows.size} fuller_count=${distinctRows.count { it.second == 1 }}")
                return RecipeOutcome.Failed("I could not uniquely identify the recipient, so nothing was sent.")
            }
            when {
                row != null -> {
                    if (!device.tapNodeIdentity(row)) {
                        log("send_message recipient_tap_failed attempt=$attempt")
                        return RecipeOutcome.Failed("The recipient row could not be opened, so nothing was sent.")
                    }
                    recipientRowTapped = true
                    sleeper(700)
                }
                title != null && !titleMatches(title, recipient) -> {
                    // Wrong thread or chat settings: back out, bounded.
                    log("send_message back_from_wrong_title attempt=$attempt")
                    device.key(RecipeKey.BACK); sleeper(600)
                }
                else -> sleeper(600)
            }
        }
        if (!inThread) {
            if (!hadReadableObservation) return RecipeOutcome.Failed("The messaging app window could not be read; nothing was sent.")
            return RecipeOutcome.Failed(
                "I opened the messaging app but could not verify a thread with \"$recipient\", so nothing was sent.")
        }

        if (!device.tapEditor("message"))
            return RecipeOutcome.Failed("The message field could not be focused; nothing was sent.")
        if (!device.type(text))
            return RecipeOutcome.Failed("The message text was not accepted; nothing was sent.")
        val typedObservation = device.observe()
            ?: return RecipeOutcome.Failed("The message field could not be verified; nothing was sent.")
        val typed = typedObservation.editor("message")?.text.orEmpty()
        if (typed.trim() != text.trim()) {
            log("send_message typed_mismatch len=${typed.length} expected_len=${text.length}")
            return RecipeOutcome.Failed(
                "The message field did not show the exact approved text, so nothing was sent.")
        }
        log("send_message typed_verified recipient_len=${recipient.length} len=${text.length}")

        val gate = approvals ?: return RecipeOutcome.Blocked(
            "Class C send needs your exact approval; no approval gate is installed, so nothing was sent.")
        if (!awaitApprovalTimed(gate, recipe, values)) {
            log("send_message approval_declined")
            return RecipeOutcome.Declined("The message to $recipient wasn't sent — you declined the approval.")
        }
        log("send_message approval_granted")

        // Re-verify after approval: same surface, same thread, same exact
        // text. Any drift aborts before Send.
        val beforeSend = device.observe()
            ?: return RecipeOutcome.Failed("The thread could not be re-read after approval; nothing was sent.")
        val stillExact = beforeSend.foregroundPackage == surface &&
            visibleRecipient(beforeSend, recipient) &&
            beforeSend.editor("message")?.text?.trim() == text.trim()
        if (!stillExact) {
            log("send_message post_approval_mismatch foreground_matches=${beforeSend.foregroundPackage == surface}")
            return RecipeOutcome.Failed(
                "The thread changed after approval, so I aborted before Send. Nothing was sent.")
        }
        val wait = outwardPacer?.tryClaim() ?: 0
        if (wait > 0)
            return RecipeOutcome.Blocked("Outward writes are spaced out. Wait about ${((wait + 999) / 1000)} seconds; nothing was sent.")
        if (!dedupe.claim(dedupeKey))
            return RecipeOutcome.Blocked("This send was already run; it will not be sent twice.")
        stageTiming?.mark(Stage.ACTION_DISPATCHED)
        if (!device.tapSend()) {
            dedupe.release(dedupeKey)
            return RecipeOutcome.Failed("No send control could be tapped; nothing was sent.")
        }
        log("send_message send_tapped_once")
        sleeper(800)
        val after = device.observe()
            ?: return RecipeOutcome.Failed(
                "Send was tapped once but the result could not be observed; I will not retry it.")
        val editorAfter = after.editor("message")?.text.orEmpty()
        val cleared = editorAfter.isBlank() ||
            (editorAfter.contains("message", true) && editorAfter.trim() != text.trim())
        val bodyVisible = after.nodes.any { it.text?.contains(text) == true }
        log("send_message after_send cleared=$cleared body_visible=$bodyVisible")
        return if (cleared && (bodyVisible || after.fingerprint != beforeSend.fingerprint))
            RecipeOutcome.Verified("Message sent to $recipient: \"$text\"")
        else RecipeOutcome.Failed(
            "Send was tapped once but the thread did not show a verified send result; I will not retry it.")
    }

    private fun titleMatches(title: String?, recipient: String): Boolean {
        return recipientLabelTier(title, recipient) != null
    }

    private fun threadVerified(observation: RecipeObservation, recipient: String): Boolean {
        val titleMatch = titleMatches(observation.title(), recipient)
        val visibleName = visibleRecipient(observation, recipient)
        val messageEditor = observation.nodes.any { node ->
            "editable" in node.flags && "password" !in node.flags && node.visibleToUser &&
                node.visibilityReason == null &&
                (node.text.orEmpty().contains("messag", true) || node.hintText.orEmpty().contains("messag", true))
        }
        val anyEditor = observation.nodes.any { "editable" in it.flags && "password" !in it.flags && it.visibleToUser && it.visibilityReason == null }
        return visibleName && (messageEditor || titleMatch && anyEditor)
    }

    private fun visibleRecipient(observation: RecipeObservation, recipient: String): Boolean =
        titleMatches(observation.title(), recipient) || observation.nodes.any { node ->
            node.visibleToUser && node.visibilityReason == null && "editable" !in node.flags &&
                listOf(node.text, node.contentDescription, node.descendantLabel).any { label ->
                    val tier = recipientLabelTier(label, recipient)
                    tier == 0 || tier == 1 && isShortNameRemainder(label, recipient)
                }
        }

    private fun isShortNameRemainder(label: String?, recipient: String): Boolean {
        val normalized = normalizeRecipientLabel(label) ?: return false
        if (normalized.contains(',') || normalized.contains("Open conversation", true)) return false
        val target = normalizeRecipientLabel(recipient) ?: return false
        val remainder = normalized.drop(target.length).trim().trimEnd('.')
        val words = remainder.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.isNotEmpty() && words.size <= 3 && words.all { word -> word.all { it.isLetter() || it == '.' || it == '-' } }
    }

    private fun recipientLabelTier(label: String?, recipient: String): Int? {
        val value = normalizeRecipientLabel(label) ?: return null
        val target = normalizeRecipientLabel(recipient) ?: return null
        if (value.equals(target, true) || value.equals("$target.", true)) return 0
        if (!value.startsWith(target, true)) return null
        val next = value.getOrNull(target.length) ?: return 0
        return if (next.isWhitespace() || next in ".,·•-") 1 else null
    }

    private fun normalizeRecipientLabel(label: String?): String? = label?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }

    private fun boundsContain(outer: RecipeBounds, inner: RecipeBounds): Boolean =
        outer.left <= inner.left && outer.top <= inner.top && outer.right >= inner.right && outer.bottom >= inner.bottom
}
