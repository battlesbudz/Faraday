package com.battlesbudz.jarvis.v2.ai

import android.app.Service
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File

/** Disposable process host for one Omni GPU decoder construction trial. */
class OmniGpuProbeService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("Jarvis-Omni-GpuProbe").apply { start() }
        messenger = Messenger(Handler(thread.looper, ::handleMessage))
    }

    override fun onBind(intent: android.content.Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    private fun handleMessage(message: Message): Boolean {
        val replyTo = message.replyTo ?: return true
        when (message.what) {
            MSG_HANDSHAKE -> send(replyTo, Message.obtain(null, MSG_HANDSHAKE_ACK).apply { arg1 = Process.myPid() })
            MSG_RUN_ATTEMPT -> runAttempt(message.data, replyTo)
        }
        return true
    }

    private fun runAttempt(data: Bundle, replyTo: Messenger) {
        val variantId = data.getString(KEY_VARIANT_ID).orEmpty()
        val modelCacheKey = data.getString(KEY_MODEL_CACHE_KEY).orEmpty()
        val variant = OmniGpuDecoderVariants.list(OmniRuntime.gpuCacheDir(this), modelCacheKey)
            .firstOrNull { it.id == variantId }
        if (variant == null) {
            sendResult(replyTo, created = false, elapsedMs = 0L, reason = "IllegalArgumentException:unknown variant $variantId")
            scheduleExit()
            return
        }

        val startedAt = System.currentTimeMillis()
        try {
            OmniRuntime.probeVariantConstruction(
                this,
                File(data.getString(KEY_DECODER_PATH).orEmpty()),
                File(data.getString(KEY_EMBEDDER_PATH).orEmpty()),
                variant,
            ) { line -> sendStage(replyTo, line) }
            sendResult(replyTo, created = true, elapsedMs = System.currentTimeMillis() - startedAt)
        } catch (cause: Throwable) {
            sendResult(
                replyTo,
                created = false,
                elapsedMs = System.currentTimeMillis() - startedAt,
                reason = "${cause.javaClass.simpleName}:${cause.message ?: "unknown"}",
            )
        }
        scheduleExit()
    }

    private fun scheduleExit() {
        Handler(thread.looper).postDelayed({ Process.killProcess(Process.myPid()) }, EXIT_DELAY_MS)
    }

    private fun sendStage(replyTo: Messenger, line: String) {
        send(replyTo, Message.obtain(null, MSG_STAGE).apply {
            data = Bundle().apply { putString(KEY_STAGE_LINE, line) }
        })
    }

    private fun sendResult(replyTo: Messenger, created: Boolean, elapsedMs: Long, reason: String? = null) {
        send(replyTo, Message.obtain(null, MSG_RESULT).apply {
            arg1 = if (created) 1 else 0
            data = Bundle().apply {
                putLong(KEY_ELAPSED_MS, elapsedMs)
                if (reason != null) putString(KEY_REASON, reason)
            }
        })
    }

    private fun send(replyTo: Messenger, message: Message) {
        runCatching { replyTo.send(message) }
    }

    companion object {
        const val MSG_HANDSHAKE = 1
        const val MSG_HANDSHAKE_ACK = 2
        const val MSG_RUN_ATTEMPT = 3
        const val MSG_STAGE = 4
        const val MSG_RESULT = 5

        const val KEY_VARIANT_ID = "variant_id"
        const val KEY_DECODER_PATH = "decoder_path"
        const val KEY_EMBEDDER_PATH = "embedder_path"
        const val KEY_MODEL_CACHE_KEY = "model_cache_key"
        const val KEY_STAGE_LINE = "stage_line"
        const val KEY_ELAPSED_MS = "elapsed_ms"
        const val KEY_REASON = "reason"

        private const val EXIT_DELAY_MS = 500L
    }
}
