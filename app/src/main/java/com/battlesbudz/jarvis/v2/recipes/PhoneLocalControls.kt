package com.battlesbudz.jarvis.v2.recipes

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Phone-local recipe controls with device readbacks (torch, volume,
 * brightness, media keys, home). Shared by the main-screen device (first
 * target, Battles 2026-12-17) and the operated-display session (later
 * target). Readback semantics are Faraday's proven ones: dispatched is
 * never dressed up as verified.
 */
class PhoneLocalControls(private val context: Context) : AutoCloseable {
    private val torchState = AtomicReference<Boolean?>(null)
    private var torchCallback: CameraManager.TorchCallback? = null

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

    fun torchState(): Boolean? {
        val manager = context.getSystemService(CameraManager::class.java) ?: return null
        ensureTorchTracking(manager)
        return torchState.get()
    }

    fun torch(state: String): TorchResult {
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

    fun volumeLevel(): Int? = audio()?.getStreamVolume(AudioManager.STREAM_MUSIC)
    fun volumeMax(): Int? = audio()?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    fun setVolumeLevel(level: Int): Boolean {
        val manager = audio() ?: return false
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return runCatching { manager.setStreamVolume(AudioManager.STREAM_MUSIC, level.coerceIn(0, max), 0); true }.getOrDefault(false)
    }

    fun volumeStep(direction: String): Boolean {
        val manager = audio() ?: return false
        val adjustment = if (direction == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        return runCatching {
            manager.adjustVolume(adjustment, 0); true
        }.getOrDefault(false)
    }

    fun setBrightness(levelPercent: Int): BrightnessResult {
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

    fun brightnessLevel(): Int? = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
    }.getOrNull()?.let { (it * 100 / 255.0).roundToInt() }

    // This mirrors SandboxStore.workspaceDir; it is the only root these verbs may touch.
    private fun workspaceRoot(): File = File(context.filesDir, "sandbox/workspace")

    fun workspaceRootFile(): File = workspaceRoot().also { it.mkdirs() }

    fun readWorkspaceFile(path: String): FileVerbResult {
        val root = workspaceRoot(); root.mkdirs()
        return WorkspaceFiles.read(root, path)
    }

    fun writeWorkspaceFile(path: String, text: String, append: Boolean): FileVerbResult {
        val root = workspaceRoot(); root.mkdirs()
        return WorkspaceFiles.write(root, path, text, append)
    }

    fun searchWorkspaceFiles(query: String, subPath: String?): FileVerbResult {
        val root = workspaceRoot(); root.mkdirs()
        return WorkspaceFiles.search(root, query, subPath)
    }

    fun editProfile(field: String, value: String): FileVerbResult {
        val root = workspaceRoot(); root.mkdirs()
        return ProfileStore.edit(root, field, value)
    }

    fun shareWorkspaceFile(path: String, packageName: String?): Boolean = try {
        val root = workspaceRoot()
        val source = WorkspaceFiles.resolve(root, path) ?: return false
        if (WorkspaceFiles.isSecretName(path) || WorkspaceFiles.isSecretName(source.relativeTo(root.canonicalFile).path) || !source.isFile) return false
        val exports = File(context.cacheDir, "code-exports")
        if (!exports.mkdirs() && !exports.isDirectory) return false
        val copy = File(exports, source.name)
        source.copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".code-exports", copy)
        val mime = when (source.extension.lowercase()) {
            "txt", "md", "log", "json" -> "text/plain"
            "png", "jpg", "jpeg" -> "image/*"
            "pdf" -> "application/pdf"
            else -> "*/*"
        }
        val send = Intent(Intent.ACTION_SEND).setType(mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (packageName != null) send.setPackage(packageName)
        context.startActivity(if (packageName == null) Intent.createChooser(send, "Share file").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else send)
        true
    } catch (_: Exception) { false }

    fun media(command: String): Boolean {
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

    fun goHome(): Boolean = try {
        context.startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(600)
        true
    } catch (_: Exception) { false }

    fun launcherPackage(): String? =
        context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            ?.activityInfo?.packageName

    override fun close() {
        torchCallback?.let { callback ->
            context.getSystemService(CameraManager::class.java)?.unregisterTorchCallback(callback)
        }
        torchCallback = null
    }
}
