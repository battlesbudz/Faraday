package com.battlesbudz.jarvis.v2.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.battlesbudz.jarvis.v2.ai.ModelCatalog
import com.battlesbudz.jarvis.v2.ai.ModelStore
import com.battlesbudz.jarvis.v2.ai.storage.DownloadSpeedTracker
import com.battlesbudz.jarvis.v2.ai.storage.downloadProgressLabel
import com.battlesbudz.jarvis.v2.voice.smartturn.SmartTurnSettings
import kotlinx.coroutines.runBlocking

/**
 * Owns model setup outside the Activity lifecycle. A user can leave Jarvis,
 * lock the phone, or rotate the app while the large local models continue.
 */
class JarvisModelSetupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        // A model download is long-running work. Keeping it foreground prevents
        // Android from killing it when the user opens the notification shade or
        // leaves Jarvis, while the unique WorkManager name prevents duplicates.
        setForeground(createForegroundInfo())

        val models = ModelStore(applicationContext)
        // Capture the requested model, including when this work resumes after process death.
        val requestedId = inputData.getString("model_id")
        val spec = if (requestedId == null) models.selectedModel() else ModelCatalog.find(requestedId)
            ?: return Result.failure(workDataOf("error" to "Unknown requested model."))
        val voice = TtsModelStore(applicationContext)
        var downloaded = 0L
        var total = -1L
        var stage = "Preparing local Jarvis…"
        var stallNote: String? = null
        val progressLock = Any()
        var lastProgressAt = 0L
        val speedTracker = DownloadSpeedTracker(clockMs = { android.os.SystemClock.elapsedRealtime() })
        var lastNotificationAt = 0L
        fun updateNotification() {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastNotificationAt < 1_000L) return
            lastNotificationAt = now
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            val base = if (total > 0L)
                "Downloading ${spec.id} · " + downloadProgressLabel(downloaded, total, speedTracker.speedBytesPerSec)
            else stage
            val builder = Notification.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Jarvis model setup")
                .setContentText(stallNote ?: base)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
            if (stallNote != null) builder.setStyle(Notification.BigTextStyle().bigText("$base\n$stallNote"))
            if (total > 0L) builder.setProgress(100, ((downloaded * 100L) / total).toInt().coerceIn(0, 100), false)
            else builder.setProgress(0, 0, true)
            manager.notify(NOTIFICATION_ID, builder.build())
        }
        fun publishProgress(force: Boolean = false) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && now - lastProgressAt < 250L && downloaded != total) return
            lastProgressAt = now
            updateNotification()
            runBlocking { setProgress(workDataOf(
                "model_id" to spec.id,
                "stage" to stage,
                "downloaded" to downloaded,
                "total" to total,
                "stall" to (stallNote ?: "")
            )) }
        }
        val gemma = models.downloadOrReuse(
            spec = spec,
            onProgress = { bytes, length ->
                synchronized(progressLock) {
                    downloaded = bytes
                    total = length
                    speedTracker.addSample(bytes)
                    // Retain the actual phase: hashing starts a new byte count,
                    // but is verification, not a second download.
                    publishProgress()
                }
            },
            onStatus = { status ->
                synchronized(progressLock) {
                    stage = status
                    downloaded = 0L
                    total = -1L
                    publishProgress(force = true)
                }
            },
            onStall = { note ->
                synchronized(progressLock) {
                    stallNote = note
                    publishProgress(force = true)
                }
            }
        ).getOrElse { error ->
            return Result.failure(workDataOf("error" to (error.message ?: "AI model setup failed.")))
        }
        check(gemma.isFile) { "AI model setup did not produce a model file." }
        // The user may have chosen an installed model while this file transferred.
        // Voice setup now belongs to that current session, not this old request.
        if (!inputData.getBoolean("prepare_voice", true) || spec.id != models.selectedModel().id) return Result.success()
        try {
            val selectedVoice = if (VoiceLanguage.selected(applicationContext) == VoiceLanguage.FRENCH) TtsEngine.PIPER_FRENCH else TtsEngine.PIPER_NORTHERN
            val piper = voice.ensureReady(selectedVoice) { status ->
                synchronized(progressLock) { stage = status; downloaded = 0L; total = -1L; publishProgress() }
            }
            check(piper.isDirectory) { "Piper setup did not produce a model directory." }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            return Result.failure(workDataOf("error" to (error.message ?: "Voice model setup failed.")))
        }
        try {
            AsrEngine.forLanguage(applicationContext).prepare(applicationContext) { status ->
                synchronized(progressLock) { stage = status; publishProgress() }
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            return Result.failure(workDataOf("error" to (error.message ?: "Speech recognition setup failed.")))
        }
        try {
            SmartTurnSettings.store(applicationContext).ensureReady { status ->
                synchronized(progressLock) { stage = status; publishProgress() }
            }
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            return Result.failure(workDataOf("error" to (error.message ?: "Smart Turn model setup failed.")))
        }
        return Result.success()
    }

    private fun createForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Jarvis model setup",
                NotificationManager.IMPORTANCE_LOW
            )
        )
        val notification = Notification.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Jarvis model setup")
            .setContentText("Preparing local models…")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        // SPECIAL_USE, not DATA_SYNC: from Android 15 the dataSync type gets a
        // daily time budget that a multi-gigabyte model download can exhaust.
        // The manifest's SystemForegroundService entry declares the matching
        // specialUse type and subtype; the two must agree (Android 14+).
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )
    }

    private companion object {
        const val CHANNEL_ID = "jarvis_model_setup"
        const val NOTIFICATION_ID = 4202
    }
}
