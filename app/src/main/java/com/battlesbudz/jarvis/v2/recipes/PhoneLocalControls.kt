package com.battlesbudz.jarvis.v2.recipes

import android.content.Context
import android.content.ClipboardManager
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.app.KeyguardManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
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

    /**
     * Silently reads location and basic phone state. It does not change the
     * screen or show an indicator; location permission must be granted by
     * Battles in setup. Coordinates only leave the phone through the
     * token-guarded door answer.
     */
    suspend fun locationPing(): LocationPingResult {
        val fine = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        else context.packageManager.checkPermission(android.Manifest.permission.ACCESS_FINE_LOCATION, context.packageName) == PackageManager.PERMISSION_GRANTED
        val coarse = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        else context.packageManager.checkPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION, context.packageName) == PackageManager.PERMISSION_GRANTED
        val battery = runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return@runCatching null to null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else null
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            percent to if (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL) true
                else if (status == BatteryManager.BATTERY_STATUS_DISCHARGING || status == BatteryManager.BATTERY_STATUS_NOT_CHARGING) false
                else null
        }.getOrNull() ?: (null to null)
        val screenOn = runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive }.getOrNull()
        val locked = runCatching { context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked }.getOrNull()
        if (!fine && !coarse)
            return LocationPingResult(null, null, null, null, null, battery.first, battery.second, screenOn, locked, false)

        val manager = context.getSystemService(LocationManager::class.java)
        var fix: Location? = null
        if (manager != null) {
            val enabled = try { manager.getProviders(true) } catch (_: SecurityException) { emptyList() } catch (_: Exception) { emptyList() }
            val freshProvider = if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in enabled)
                LocationManager.FUSED_PROVIDER
            else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull { it in enabled }
            if (Build.VERSION.SDK_INT >= 30 && freshProvider != null) {
                fix = try {
                    withTimeoutOrNull(15_000) {
                        suspendCancellableCoroutine { continuation ->
                            val cancellation = CancellationSignal()
                            continuation.invokeOnCancellation { cancellation.cancel() }
                            try {
                                manager.getCurrentLocation(freshProvider, cancellation, Executor { it.run() }) { location ->
                                    if (continuation.isActive) continuation.resume(location)
                                }
                            } catch (_: SecurityException) { if (continuation.isActive) continuation.resume(null) }
                            catch (_: Exception) { if (continuation.isActive) continuation.resume(null) }
                        }
                    }
                } catch (_: SecurityException) { null } catch (_: Exception) { null }
            }
            if (fix == null) {
                val providers = try { manager.getProviders(true) } catch (_: SecurityException) { emptyList() } catch (_: Exception) { emptyList() }
                fix = providers.mapNotNull { provider ->
                    try { manager.getLastKnownLocation(provider) }
                    catch (_: SecurityException) { null }
                    catch (_: Exception) { null }
                }.maxByOrNull { it.time }
            }
        }
        return LocationPingResult(fix?.latitude, fix?.longitude,
            fix?.takeIf { it.hasAccuracy() }?.accuracy, fix?.provider, fix?.time,
            battery.first, battery.second, screenOn, locked, true)
    }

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
