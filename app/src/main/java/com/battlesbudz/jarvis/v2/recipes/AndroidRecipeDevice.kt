package com.battlesbudz.jarvis.v2.recipes

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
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
import com.battlesbudz.jarvis.v2.perception.OperatedObservation
import com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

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
    private val taskId = UUID.randomUUID().toString()
    private var identity: OperatedDisplayIdentity? = null
    private var frameFeed: OperatedFrameFeed? = null
    private val feedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val textEntry = OperatedTextEntry(injector, AndroidKeyEventMapper)
    private val torchState = AtomicReference<Boolean?>(null)
    private var torchCallback: CameraManager.TorchCallback? = null

    private fun ensureDisplay(appLabel: String): OperatedDisplayIdentity? {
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
        return launcher.launch(packageName, target)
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

    override suspend fun tapEditor(hintContains: String?): Boolean {
        val target = identity ?: return false
        val observation = observations.read(target)?.toRecipeObservation() ?: return false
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

    private fun startOnOperatedDisplay(intent: Intent, label: String): Boolean {
        val target = ensureDisplay(label) ?: return false
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(target.displayId)
            context.startActivity(intent, options.toBundle())
            true
        } catch (failure: Exception) {
            diagnostics("Recipe intent_failed label=$label error=${failure.message}")
            false
        }
    }

    override suspend fun intentView(packageName: String, uri: String): Boolean {
        if (packageName !in RecipeFences.LAUNCHABLE_PACKAGES) return false
        return startOnOperatedDisplay(
            Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(packageName), packageName)
    }

    // -- phone-local controls ------------------------------------------------

    private fun flashCameraId(manager: CameraManager): String? =
        manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }

    private fun ensureTorchTracking(manager: CameraManager) {
        if (torchCallback != null) return
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                torchState.set(enabled)
            }
            override fun onTorchModeUnavailable(cameraId: String) {
                torchState.set(null)
            }
        }
        torchCallback = callback
        // Registration immediately reports the current state per camera.
        manager.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
    }

    override fun torchState(): Boolean? {
        val manager = context.getSystemService(CameraManager::class.java) ?: return null
        ensureTorchTracking(manager)
        return torchState.get()
    }

    override fun torch(state: String): TorchResult {
        val manager = context.getSystemService(CameraManager::class.java)
            ?: return TorchResult(false, null)
        val cameraId = flashCameraId(manager) ?: return TorchResult(false, null)
        ensureTorchTracking(manager)
        val target = when (state) {
            "on" -> true
            "off" -> false
            else -> !(torchState.get() ?: false)
        }
        val dispatched = runCatching { manager.setTorchMode(cameraId, target) }.isSuccess
        if (dispatched) Thread.sleep(350)
        return TorchResult(dispatched, if (dispatched) torchState.get() else null)
    }

    private fun audio(): AudioManager? = context.getSystemService(AudioManager::class.java)

    override fun volumeLevel(): Int? = audio()?.getStreamVolume(AudioManager.STREAM_MUSIC)
    override fun volumeMax(): Int? = audio()?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    override fun volumeStep(direction: String): Boolean {
        val manager = audio() ?: return false
        val adjustment = if (direction == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        return runCatching {
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, adjustment, 0); true
        }.getOrDefault(false)
    }

    override fun setBrightness(levelPercent: Int): BrightnessResult {
        if (!Settings.System.canWrite(context))
            return BrightnessResult(false, null, writeSettingsGranted = false)
        val value = (levelPercent * 255 / 100.0).roundToInt().coerceIn(1, 255)
        val dispatched = runCatching {
            Settings.System.putInt(
                context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        }.getOrDefault(false)
        val readback = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull()?.let { (it * 100 / 255.0).roundToInt() }
        return BrightnessResult(dispatched, readback, writeSettingsGranted = true)
    }

    override fun media(command: String): Boolean {
        val manager = audio() ?: return false
        val keyCode = when (command) {
            "Play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "Pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "Play/Pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "Next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "Previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "Stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return false
        }
        val eventTime = SystemClock.uptimeMillis()
        manager.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0))
        manager.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0))
        return true
    }

    override fun goHome(): Boolean = try {
        context.startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(600)
        true
    } catch (_: Exception) { false }

    override fun mainForegroundPackage(): String? =
        OperatedTreeAccessibilityService.displayForegroundPackages()[0]

    override fun launcherPackage(): String? =
        context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            ?.activityInfo?.packageName

    override fun close() {
        frameFeed?.stop()
        frameFeed = null
        feedScope.cancel()
        torchCallback?.let { callback ->
            context.getSystemService(CameraManager::class.java)?.unregisterTorchCallback(callback)
        }
        torchCallback = null
        runCatching { display.close() }
        identity = null
    }
}
