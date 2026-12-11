package com.battlesbudz.jarvis.v2.memory

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.InputData
import java.io.File

/** Disposable round-2 trials: round 1 died during initialize for every GPU configuration. */
class EmbeddingGpuProbeService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger
    private val mainHandler by lazy { Handler(mainLooper) }

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("EmbeddingGpuProbe").apply { start() }
        messenger = Messenger(Handler(thread.looper) { message ->
            if (message.what == HELLO) message.replyTo?.let { reply ->
                runCatching { reply.send(Message.obtain(null, HELLO, android.os.Process.myPid(), 0)) }
            } else if (message.what == START) {
                if (message.data.getBoolean("mainThread")) mainHandler.post { runAttempt(message) }
                else runAttempt(message)
            }
            true
        })
    }
    override fun onBind(intent: Intent?): IBinder = messenger.binder
    override fun onDestroy() { thread.quitSafely(); super.onDestroy() }

    @OptIn(ExperimentalApi::class)
    private fun runAttempt(request: Message) {
        val reply = request.replyTo ?: return
        val data = request.data
        val start = android.os.SystemClock.elapsedRealtime()
        var embedding: EmbeddingEngine? = null
        var gemma: Engine? = null
        var modelPfd: ParcelFileDescriptor? = null
        var embeddingInitialized = false
        var outcomeReason: String? = null
        var succeeded = false
        fun send(what: Int, stage: String? = null, reason: String? = null) {
            val out = Message.obtain(null, what)
            out.data = android.os.Bundle().apply { putString("stage", stage); putString("reason", reason) }
            runCatching { reply.send(out) }
        }
        fun stage(value: String) = send(STAGE, value)

        try {
            require(!data.getString("variantId").isNullOrBlank()) { "Missing probe variant id" }
            val backend = when (data.getString("backend")) {
                "CPU" -> Backend.CPU()
                "GPU" -> Backend.GPU()
                else -> error("Unsupported probe backend")
            }
            if (data.getBoolean("afterGemma")) {
                val gemmaPath = File(data.getString("gemmaPath").orEmpty())
                stage("gemma_initialize_start")
                require(gemmaPath.isFile) { "Missing Gemma model file: ${gemmaPath.absolutePath}" }
                val gemmaCache = File(data.getString("gemmaCachePath").orEmpty())
                check(gemmaCache.isDirectory || gemmaCache.mkdirs()) { "Cannot create Gemma cache directory: ${gemmaCache.absolutePath}" }
                gemma = Engine(EngineConfig(
                    modelPath = gemmaPath.absolutePath,
                    cacheDir = gemmaCache.absolutePath,
                    backend = Backend.GPU(),
                    maxNumTokens = 4096,
                ))
                gemma.initialize()
                stage("gemma_initialize_returned")
            }

            if (data.getBoolean("modelFd")) {
                modelPfd = ParcelFileDescriptor.open(File(data.getString("modelPath")!!), ParcelFileDescriptor.MODE_READ_ONLY)
            }
            val previousBenchmark = ExperimentalFlags.enableBenchmark
            try {
                if (data.getBoolean("benchmarkFlag")) ExperimentalFlags.enableBenchmark = true
                val config = EmbeddingEngineConfig(
                    modelPath = if (data.getBoolean("modelFd")) null else data.getString("modelPath")!!,
                    modelFd = modelPfd?.fd,
                    backend = backend,
                    cacheDir = data.getString("cachePath")?.takeIf { it.isNotEmpty() },
                    maxInputLength = if (data.getBoolean("hasLength")) data.getInt("maxInputLength") else null,
                    activationDataType = data.getString("activation")?.let { ActivationDataType.valueOf(it) },
                )
                stage("config_accepted")
                embedding = EmbeddingEngine(config)
                stage("initialize_start")
                embedding.initialize()
                embeddingInitialized = true
            } finally {
                ExperimentalFlags.enableBenchmark = previousBenchmark
            }
            stage("initialize_returned")
            stage("compute_start")
            val vector = embedding!!.computeEmbedding(
                listOf(InputData.Text("task: classification | query: probe")), EmbeddingOptions()
            ).embedding
            val finite = vector.all(Float::isFinite)
            stage("compute_returned dim=${vector.size} finite=$finite")
            if (vector.size != data.getInt("dimension") || !finite) {
                throw IllegalStateException("Invalid embedding output dimension=${vector.size} finite=$finite")
            }
            succeeded = true
        } catch (error: Throwable) {
            outcomeReason = clean("${error.javaClass.name}: ${error.message ?: "no message"}")
        } finally {
            if (embedding != null) {
                if (embeddingInitialized) stage("close_start")
                runCatching { embedding!!.close() }.onSuccess { if (embeddingInitialized) stage("close_returned") }
                    .onFailure { if (outcomeReason == null) outcomeReason = clean("Embedding close failed: ${it.message}") }
            }
            if (gemma != null) {
                runCatching { gemma!!.close() }
                    .onFailure { if (outcomeReason == null) outcomeReason = clean("Gemma close failed: ${it.message}") }
            }
            runCatching { modelPfd?.close() }
                .onFailure { if (outcomeReason == null) outcomeReason = clean("Model descriptor close failed: ${it.message}") }
        }
        val elapsed = android.os.SystemClock.elapsedRealtime() - start
        val result = if (succeeded && outcomeReason == null) "success|$elapsed"
        else "failed|$elapsed|${outcomeReason ?: "Probe failed"}"
        send(RESULT, reason = result)
        Handler(thread.looper).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 500)
    }

    private fun clean(value: String): String = value.replace(Regex("\\s+"), " ").trim().take(200)

    companion object { const val HELLO = 4; const val START = 1; const val STAGE = 2; const val RESULT = 3 }
}
