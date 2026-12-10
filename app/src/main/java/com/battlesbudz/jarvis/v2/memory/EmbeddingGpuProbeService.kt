package com.battlesbudz.jarvis.v2.memory

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData

/** Disposable GPU creation trials run here so native process death cannot take down Faraday. */
class EmbeddingGpuProbeService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger
    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("EmbeddingGpuProbe").apply { start() }
        messenger = Messenger(Handler(thread.looper) { message ->
            if (message.what == HELLO) message.replyTo?.let { reply ->
                runCatching { reply.send(Message.obtain(null, HELLO, android.os.Process.myPid(), 0)) }
            } else if (message.what == START) runAttempt(message)
            true
        })
    }
    override fun onBind(intent: Intent?): IBinder = messenger.binder
    override fun onDestroy() { thread.quitSafely(); super.onDestroy() }

    private fun runAttempt(request: Message) {
        val reply = request.replyTo ?: return
        val data = request.data
        val start = android.os.SystemClock.elapsedRealtime()
        var engine: EmbeddingEngine? = null
        var initialized = false
        fun send(what: Int, stage: String? = null, reason: String? = null) {
            val out = Message.obtain(null, what)
            out.replyTo = null
            out.data = android.os.Bundle().apply { putString("stage", stage); putString("reason", reason) }
            runCatching { reply.send(out) }
        }
        try {
            require(!data.getString("variantId").isNullOrBlank()) { "Missing probe variant id" }
            val config = EmbeddingEngineConfig(
                modelPath = data.getString("modelPath")!!,
                backend = Backend.GPU(),
                cacheDir = data.getString("cachePath")?.takeIf { it.isNotEmpty() },
                maxInputLength = if (data.getBoolean("hasLength")) data.getInt("maxInputLength") else null,
                activationDataType = data.getString("activation")?.let { ActivationDataType.valueOf(it) },
            )
            send(STAGE, "config_accepted")
            engine = EmbeddingEngine(config)
            send(STAGE, "initialize_start")
            engine.initialize()
            initialized = true
            send(STAGE, "initialize_returned")
            send(STAGE, "compute_start")
            val vector = engine.computeEmbedding(listOf(InputData.Text("task: classification | query: probe")), EmbeddingOptions()).embedding
            val finite = vector.all(Float::isFinite)
            send(STAGE, "compute_returned dim=${vector.size} finite=$finite")
            if (vector.size != data.getInt("dimension") || !finite) throw IllegalStateException("Invalid embedding output dimension=${vector.size} finite=$finite")
            send(STAGE, "close_start")
            engine.close(); engine = null
            send(STAGE, "close_returned")
            send(RESULT, reason = "success|${android.os.SystemClock.elapsedRealtime() - start}")
            Handler(thread.looper).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 500)
        } catch (error: Throwable) {
            if (engine != null && initialized) {
                send(STAGE, "close_start")
                if (runCatching { engine.close() }.isSuccess) send(STAGE, "close_returned")
            }
            val reason = clean("${error.javaClass.name}: ${error.message ?: "no message"}")
            send(RESULT, reason = "failed|${android.os.SystemClock.elapsedRealtime() - start}|$reason")
            Handler(thread.looper).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 500)
        }
    }

    private fun clean(value: String): String = value.replace(Regex("\\s+"), " ").trim().take(200)

    companion object { const val HELLO = 4; const val START = 1; const val STAGE = 2; const val RESULT = 3 }
}
