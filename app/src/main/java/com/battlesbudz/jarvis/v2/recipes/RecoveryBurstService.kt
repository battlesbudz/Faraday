package com.battlesbudz.jarvis.v2.recipes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Size
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class RecoveryBurstService : Service() {
    companion object {
        const val EXTRA_TRIGGER = "trigger"
        const val EXTRA_EPOCH_MS = "epoch_ms"
        private const val CHANNEL_ID = "recovery_burst"
        private const val NOTIFICATION_ID = 8412
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching { startForeground(NOTIFICATION_ID, notification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) }
            .onFailure {
                writeFailureMetadata(intent, "foreground_start_failed")
                stopSelf(startId)
                return START_NOT_STICKY
            }
        val trigger = intent?.getStringExtra(EXTRA_TRIGGER) ?: "wrong_credential"
        val epochMs = intent?.getLongExtra(EXTRA_EPOCH_MS, System.currentTimeMillis()) ?: System.currentTimeMillis()
        serviceScope.launch {
            try {
                val dir = File(recoveryRoot(this@RecoveryBurstService), burstDirName(epochMs))
                val photos = mutableListOf<String>()
                var error: String? = null
                var result: LocationPingResult? = null
                try {
                    if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        error = "camera_permission_denied"
                    } else {
                        dir.mkdirs()
                        captureBurst(dir, epochMs, photos)
                    }
                } catch (failure: Throwable) {
                    error = failure.javaClass.simpleName.ifBlank { "capture_failed" }
                }
                val faceCheck = try {
                    if (photos.isEmpty()) summarizeFaceCheck(emptyList(), 0)
                    else checkBurstPhotos(dir, photos)
                } catch (_: Throwable) {
                    summarizeFaceCheck(photos.map { PhotoFaceResult(it, 0, null) }, 0)
                }
                try {
                    result = withTimeout(18_000) {
                        withContext(Dispatchers.IO) { PhoneLocalControls(applicationContext).locationPing() }
                    }
                } catch (_: Throwable) {
                    if (error == null) error = "location_ping_failed"
                }
                runCatching {
                    dir.mkdirs()
                    File(dir, "metadata.json").writeText(metadataJson(
                        trigger = trigger,
                        epochMs = epochMs,
                        photoNames = photos,
                        lat = result?.latitude,
                        lon = result?.longitude,
                        accuracyM = result?.accuracyMeters,
                        batteryPercent = result?.batteryPercent,
                        screenOn = result?.screenOn,
                        locked = result?.locked,
                        error = error,
                        faceCheck = faceCheck,
                    ))
                }
            } catch (_: Throwable) {
                writeFailureMetadata(intent, "burst_failed")
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Recovery check", NotificationManager.IMPORTANCE_LOW))
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Faraday recovery check")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    private suspend fun captureBurst(dir: File, epochMs: Long, photoNames: MutableList<String>) {
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        } ?: throw IllegalStateException("front_camera_unavailable")
        val characteristics = manager.getCameraCharacteristics(cameraId)
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: throw IllegalStateException("jpeg_sizes_unavailable")
        val sizes = map.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
        if (sizes.isEmpty()) throw IllegalStateException("jpeg_sizes_unavailable")
        val qualifying = sizes.filter { it.width >= 640 && it.height >= 480 }
        val size = (qualifying.ifEmpty { sizes }).minWithOrNull(compareBy<Size> { it.width.toLong() * it.height }.thenBy { it.width })!!
        val thread = HandlerThread("recovery-camera").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
        var camera: CameraDevice? = null
        var session: CameraCaptureSession? = null
        try {
            val openedCamera = withTimeout(5_000) {
                suspendCancellableCoroutine { continuation ->
                    manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                        override fun onOpened(device: CameraDevice) { if (continuation.isActive) continuation.resume(device) else device.close() }
                        override fun onDisconnected(device: CameraDevice) { device.close(); if (continuation.isActive) continuation.resumeWithException(IllegalStateException("camera_disconnected")) }
                        override fun onError(device: CameraDevice, error: Int) { device.close(); if (continuation.isActive) continuation.resumeWithException(IllegalStateException("camera_error_$error")) }
                    }, handler)
                }
            }
            camera = openedCamera
            val configuredSession = withTimeout(5_000) {
                suspendCancellableCoroutine { continuation ->
                    openedCamera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(configured: CameraCaptureSession) { if (continuation.isActive) continuation.resume(configured) else configured.close() }
                        override fun onConfigureFailed(failed: CameraCaptureSession) { failed.close(); if (continuation.isActive) continuation.resumeWithException(IllegalStateException("capture_session_failed")) }
                    }, handler)
                }
            }
            session = configuredSession
            repeat(3) { index ->
                if (index > 0) delay(400)
                val image = CompletableDeferred<ByteArray>()
                reader.setOnImageAvailableListener({ source ->
                    val next = runCatching { source.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    val bytes = try {
                        val buffer = next.planes[0].buffer
                        ByteArray(buffer.remaining()).also(buffer::get)
                    } finally { next.close() }
                    image.complete(bytes)
                }, handler)
                val request = openedCamera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                }.build()
                configuredSession.capture(request, object : CameraCaptureSession.CaptureCallback() {}, handler)
                val bytes = withTimeout(5_000) { image.await() }
                val name = "burst-$epochMs-${index + 1}.jpg"
                File(dir, name).writeBytes(bytes)
                photoNames += name
            }
        } finally {
            runCatching { session?.close() }
            runCatching { camera?.close() }
            runCatching { reader.close() }
            runCatching { thread.quitSafely() }
        }
    }

    private fun writeFailureMetadata(intent: Intent?, error: String) {
        runCatching {
            val epoch = intent?.getLongExtra(EXTRA_EPOCH_MS, System.currentTimeMillis()) ?: System.currentTimeMillis()
            val trigger = intent?.getStringExtra(EXTRA_TRIGGER) ?: "wrong_credential"
            val dir = File(recoveryRoot(this), burstDirName(epoch)).apply { mkdirs() }
            File(dir, "metadata.json").writeText(metadataJson(
                trigger, epoch, emptyList(), error = error,
                faceCheck = summarizeFaceCheck(emptyList(), 0)))
        }
    }
}
