package com.battlesbudz.jarvis.v2.recipes

import android.content.Context
import android.content.ClipboardManager
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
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

    fun clipboardWriteSensitive(text: String): ClipboardWriteResult {
        if (text.length > 10000) return ClipboardWriteResult.FAILED
        val clipboard = try { context.getSystemService(ClipboardManager::class.java) }
            catch (_: Exception) { return ClipboardWriteResult.FAILED }
            ?: return ClipboardWriteResult.FAILED
        val setAccepted = try {
            clipboard.setPrimaryClip(SensitiveClipboard.clip(text))
            true
        } catch (_: Exception) { false }
        val readback = if (setAccepted) runCatching {
            clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        }.getOrNull() else null
        return ClipboardWriteClassification.classify(setAccepted, readback, text)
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
