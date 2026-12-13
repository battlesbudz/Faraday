package com.battlesbudz.jarvis.v2.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.battlesbudz.jarvis.v2.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Optional, explicitly user-started transcript-only listener. It never retains microphone audio. */
class AlwaysListeningService : Service() {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)
    @Volatile private var paused = false
    @Volatile private var captureJob: kotlinx.coroutines.Job? = null
    private val store by lazy { AlwaysListeningTranscriptStore(File(filesDir, "always-listening/transcripts.json")) }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Always listening", NotificationManager.IMPORTANCE_LOW))
        paused = settings(this).getBoolean(PAUSED, false)
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        scope.launch {
            while (job.isActive && settings(this@AlwaysListeningService).getBoolean(ENABLED, false)) {
                if (paused) { delay(300); continue }
                captureJob = launch { captureOneUtterance() }
                try { captureJob?.join() } catch (_: CancellationException) { }
                captureJob = null
                delay(100)
            }
            if (!settings(this@AlwaysListeningService).getBoolean(ENABLED, false)) stopSelf()
        }
    }

    private suspend fun captureOneUtterance() {
        val input = AndroidAudioInput(scope, echoCancellation = true, noiseSuppression = true,
            log = {})
        var capture: AudioTurnCapture? = null
        try {
            val asr = AsrEngine.selected(this)
            val directory = asr.prepare(this) { updateStatus(it) }
            capture = AudioTurnCapture(input, scope,
                createDetector = { SileroSpeechDetector.create(assets) },
                createTranscriber = { asr.create(directory, log = {}) },
                allowAudioOnlyTurns = false,
                onPartialTranscript = { updateStatus("Speech detected · transcribing locally") },
                turnStopPolicy = TurnStopPolicy.DEADLINE)
            capture.start(initialSilenceTimeoutMs = null)
            capture.awaitTurnCompletion()
            val text = capture.finalTranscript.trim()
            if (text.isNotBlank()) withContext(Dispatchers.IO) { store.append(text) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SecurityException) {
            updateStatus("Microphone permission required")
            settings(this).edit().putBoolean(ENABLED, false).apply()
            stopSelf()
        } catch (error: Throwable) {
            updateStatus("Listener unavailable · ${error.javaClass.simpleName}")
            delay(1500)
        } finally {
            runCatching { capture?.stop() }
            if (capture == null) runCatching { input.stop() }
        }
    }

    private fun updateStatus(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(status: String = if (paused) "Paused · transcript memory retained for 30 days" else "Listening for speech · text only") : Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 1,
            Intent(this, AlwaysListeningService::class.java).setAction(TOGGLE_PAUSE)
                .putExtra(PAUSE_VALUE, !paused),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2,
            Intent(this, AlwaysListeningService::class.java).setAction(STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Jarvis always listening")
            .setContentText(status)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, if (paused) "Resume" else "Pause", pause)
            .addAction(0, "Stop", stop)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            TOGGLE_PAUSE -> {
                paused = intent.getBooleanExtra(PAUSE_VALUE, !paused)
                settings(this).edit().putBoolean(PAUSED, paused).apply()
                if (paused) captureJob?.cancel()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
            }
            STOP -> {
                settings(this).edit().putBoolean(ENABLED, false).apply()
                captureJob?.cancel()
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        captureJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "jarvis_always_listening"
        private const val NOTIFICATION_ID = 482
        private const val TOGGLE_PAUSE = "com.battlesbudz.jarvis.v2.ALWAYS_LISTENING_PAUSE"
        const val PAUSE_ACTION = TOGGLE_PAUSE
        const val PAUSE_VALUE = "paused"
        private const val STOP = "com.battlesbudz.jarvis.v2.ALWAYS_LISTENING_STOP"
        const val ENABLED = "always_listening_enabled"
        const val PAUSED = "always_listening_paused"
        fun settings(context: android.content.Context) = context.getSharedPreferences("always_listening", android.content.Context.MODE_PRIVATE)
        fun start(context: android.content.Context) {
            settings(context).edit().putBoolean(ENABLED, true).apply()
            androidx.core.content.ContextCompat.startForegroundService(context,
                Intent(context, AlwaysListeningService::class.java))
        }
        fun stop(context: android.content.Context) {
            settings(context).edit().putBoolean(ENABLED, false).apply()
            context.stopService(Intent(context, AlwaysListeningService::class.java))
        }
    }
}
