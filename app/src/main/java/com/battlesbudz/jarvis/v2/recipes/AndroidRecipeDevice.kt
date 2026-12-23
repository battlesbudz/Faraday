package com.battlesbudz.jarvis.v2.recipes

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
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
    private val feedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val textEntry = OperatedTextEntry(injector, AndroidKeyEventMapper)

    private fun ensureDisplay(appLabel: String): OperatedDisplayIdentity? {
        if (finished) return null
        identity?.let { return it }
        val (width, height, dpi) = screenSize()
        val created = try {
            display.create(taskId, appLabel, width, height, dpi)
        } catch (failure: IllegalStateException) {
            diagnostics("Recipe display_create_failed ${failure.message}")
            return null
        }
        if (created.displayId <= 0) {
            diagnostics("Recipe display_invalid id=${created.displayId}")
            return null
        }
        identity = created
        OperatedFrameFeed(display).also { frameFeed = it; it.start(feedScope) }
        diagnostics("Recipe display_created id=${created.displayId} app=$appLabel")
        return created
    }

    override suspend fun launch(packageName: String): Boolean {
        if (!RecipeFences.validPackageName(packageName)) {
            diagnostics("Recipe launch_blocked package=$packageName reason=invalid_package_syntax")
            return false
        }
        when (taskLocation.location(packageName)) {
            TaskLocation.MAIN_DISPLAY -> {
                diagnostics("Recipe launch_blocked package=$packageName reason=open_on_main_screen")
                return false
            }
            TaskLocation.LIVE_VIRTUAL -> {
                diagnostics("Recipe launch_blocked package=$packageName reason=open_on_virtual_display")
                return false
            }
            TaskLocation.DEAD_VIRTUAL, TaskLocation.NONE -> Unit
        }
        val label = RecipeFences.APP_LABELS.entries.firstOrNull { it.value == packageName }?.key ?: packageName
        val target = ensureDisplay(label) ?: return false
        val accepted = launcher.launch(packageName, target)
        if (accepted) launchedPackages += packageName
        return accepted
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
                bounds?.let { RecipeBounds(it.left, it.top, it.right, it.bottom) })
        }
        return RecipeObservation(observation.foregroundPackage, nodes, observation.screenFingerprint)
    }

    private suspend fun tapNode(match: (RecipeNode) -> Boolean, description: String): Boolean {
        val target = identity ?: return false
        val before = observations.read(target) ?: return false
        val live = liveNodes(target).toMutableList()
        val node = before.nodes
            .map { observed ->
                val index = live.indexOfFirst {
                    it.className == observed.className && it.viewId == observed.viewId && it.text == observed.text
                }
                val bounds = if (index >= 0) live.removeAt(index).bounds else null
                RecipeNode(observed.text, observed.viewId, observed.className,
                    observed.stateFlags.toSet(),
                    bounds?.let { RecipeBounds(it.left, it.top, it.right, it.bottom) })
            }
            .filter { "password" !in it.flags }
            .sortedByDescending { if ("clickable" in it.flags) 1 else 0 }
            .firstOrNull(match) ?: run {
                diagnostics("Recipe tap_target_missing $description")
                return false
            }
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
        tapNode({ it.text.equals(text, true) }, "text=$text")

    override suspend fun tapTextAt(text: String, top: Int): Boolean =
        tapNode({ it.text.equals(text, true) && it.bounds != null &&
            kotlin.math.abs(it.bounds.top - top) <= 4 }, "text=$text top=$top")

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
        tapNode(
            { it.text.equals("Send", true) || it.viewId.orEmpty().contains("send", true) },
            "send",
        )

    override suspend fun type(text: String): Boolean {
        val target = identity ?: return false
        return textEntry.type(target.displayId, text).succeeded
    }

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

    private fun startOnOperatedDisplay(intent: Intent, label: String, packageName: String? = null): Boolean {
        val target = ensureDisplay(label) ?: return false
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(target.displayId)
            context.startActivity(intent, options.toBundle())
            if (packageName != null) launchedPackages += packageName
            true
        } catch (failure: Exception) {
            diagnostics("Recipe intent_failed label=$label error=${failure.message}")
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
            extras.forEach { (key, encoded) ->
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
        // Intents are delivered on the operated display when one can be created.
        val accepted = startOnOperatedDisplay(intent, packageName ?: "Recipe intent", packageName)
        return accepted
    }

    // -- phone-local controls (shared with the main-screen device) -----------

    private val phoneLocal = PhoneLocalControls(context)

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
        frameFeed?.stop()
        frameFeed = null
        feedScope.cancel()
        phoneLocal.close()
        if (identity != null) runCatching { doFinish(emptySet()) }
        runCatching { display.close() }
        identity = null
    }
}
