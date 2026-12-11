package com.battlesbudz.jarvis.v2.memory

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object EmbeddingGpuProbeRunner {
    suspend fun run(context: Context, store: EmbeddingModelStore) {
        val app = context.applicationContext
        val file = File(app.noBackupFilesDir, "embedding-gpu-probe.json")
        val persistence = EmbeddingGpuProbeStateStore(file)
        val spec = EmbeddingModelCatalog.default
        val packageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
        val longVersion = packageInfo.longVersionCode
        val versionName = packageInfo.versionName ?: "unknown"
        val fingerprint = "$versionName+$longVersion|${spec.id}|${spec.expectedSha256}|${EmbeddingGpuProbeMatrix.VERSION}"
        val previous = persistence.read()
        if (EmbeddingGpuProbeState.isCompleteFor(previous, fingerprint)) return
        if (!store.isInstalled(spec)) {
            persistence.write(EmbeddingGpuProbeState(status = "not_run", fingerprint = fingerprint, build = "$versionName+$longVersion", model = spec.id, reason = "Model missing or failed SHA-256 integrity verification."))
            return
        }
        var state = EmbeddingGpuProbeState(
            status = "running", fingerprint = fingerprint, build = "$versionName+$longVersion", model = spec.id,
            startedAt = System.currentTimeMillis(), attempts = EmbeddingGpuProbeMatrix.variants.map { EmbeddingGpuProbeAttempt(it.id, it.summary()) },
        )
        var persistenceFailure: String? = null
        runCatching { persistence.write(state) }.onFailure {
            persistenceFailure = "Initial running-state persistence failed: ${clean(it.message ?: it.javaClass.simpleName)}"
            state = state.copy(reason = persistenceFailure)
        }
        val stateLock = Any()
        fun update(index: Int, transform: (EmbeddingGpuProbeAttempt) -> EmbeddingGpuProbeAttempt) {
            synchronized(stateLock) {
                state = state.copy(attempts = state.attempts.toMutableList().also { it[index] = transform(it[index]) })
                runCatching { persistence.write(state) }.onFailure { error ->
                    val failure = "State persistence failed: ${clean(error.message ?: error.javaClass.simpleName)}"
                    persistenceFailure = failure
                    state = state.copy(attempts = state.attempts.toMutableList().also {
                        it[index] = it[index].copy(reason = listOfNotNull(it[index].reason, failure).joinToString("; "))
                    })
                }
            }
        }
        for ((index, variant) in EmbeddingGpuProbeMatrix.variants.withIndex()) {
            val cacheRoot = if (variant.cacheLocation == "filesDir/models/embedding-gpu-probe") {
                File(app.filesDir, "models/embedding-gpu-probe")
            } else File(app.cacheDir, "embedding-gpu-probe")
            val cache = if (variant.cache) File(cacheRoot, variant.id) else null
            val gemmaPath = File(app.filesDir, "models/gemma-4-E2B-it.litertlm")
            // Exact compiled-cache directory the working Gemma path uses (ModelStore: models/<spec.id>).
            val gemmaCachePath = File(app.filesDir, "models/Gemma-4-E2B-it")
            update(index) { it.copy(outcome = "running", elapsedMs = null, lastStage = "bind_start", reason = persistenceFailure, exitEvidence = null) }
            val attemptStart = SystemClock.elapsedRealtime()
            val result = runCatching {
                if (cache != null) { cache.deleteRecursively(); check(cache.mkdirs() || cache.isDirectory) { "Cannot create probe cache" } }
                if (variant.afterGemma) check(gemmaCachePath.mkdirs() || gemmaCachePath.isDirectory) { "Cannot create Gemma cache directory" }
                attempt(app, store.fileFor(spec), cache, variant, spec.outputDimension, gemmaPath, gemmaCachePath) { newStage ->
                    update(index) { it.copy(lastStage = newStage) }
                }
            }.getOrElse { AttemptResult("bind_failed", null, "cache_or_bind", clean("${it.javaClass.simpleName}: ${it.message}"), null) }
            val processGone = result.processGone.get()
            val evidence = when {
                result.outcome == "survived" && processGone -> "not_applicable_survived"
                else -> result.exitEvidence ?: exitEvidence(app, result.pid, result.outcome)
            }
            update(index) { it.copy(
                outcome = result.outcome, elapsedMs = result.elapsed ?: (SystemClock.elapsedRealtime() - attemptStart),
                lastStage = result.stage ?: it.lastStage,
                reason = listOfNotNull(result.reason, persistenceFailure).distinct().joinToString("; ").ifBlank { null },
                exitEvidence = evidence,
            ) }
            if (result.serviceBound.get() && !processGone) {
                for (remaining in index + 1 until EmbeddingGpuProbeMatrix.variants.size) {
                    update(remaining) { it.copy(
                        outcome = "process_died", lastStage = "process_exit_confirmation",
                        reason = listOf("Previous probe process exit was not confirmed; refusing to reuse it", persistenceFailure).filterNotNull().joinToString("; "),
                    ) }
                }
                break
            }
        }
        synchronized(stateLock) {
            state = state.copy(status = "complete", finishedAt = System.currentTimeMillis(), reason = persistenceFailure)
            runCatching { persistence.write(state) }.onFailure { error ->
                state = state.copy(reason = listOfNotNull(state.reason, "Final state persistence failed: ${clean(error.message ?: error.javaClass.simpleName)}").joinToString("; "))
                runCatching { persistence.write(state) }
            }
        }
    }

    private data class AttemptResult(val outcome: String, val elapsed: Long?, val stage: String?, val reason: String?, val pid: Int? = null, val exitEvidence: String? = null, val binderDied: AtomicBoolean = AtomicBoolean(false), val processGone: AtomicBoolean = AtomicBoolean(false), val serviceBound: AtomicBoolean = AtomicBoolean(false))

    private fun attempt(context: Context, model: File, cache: File?, variant: EmbeddingGpuProbeVariant, dimension: Int, gemmaPath: File, gemmaCachePath: File, onStage: (String) -> Unit): AttemptResult {
        val thread = HandlerThread("EmbeddingGpuProbeClient").apply { start() }
        val stageLock = Any()
        var stage: String? = null
        var pid: Int? = null
        val dead = AtomicBoolean(false)
        val processGone = AtomicBoolean(false)
        val serviceBound = AtomicBoolean(false)
        var final: AttemptResult? = null
        val hello = CountDownLatch(1)
        val result = CountDownLatch(1)
        val incoming = Messenger(Handler(thread.looper) { message ->
            when (message.what) {
                EmbeddingGpuProbeService.HELLO -> { pid = message.arg1; hello.countDown() }
                EmbeddingGpuProbeService.STAGE -> {
                    val newStage = message.data.getString("stage")
                    synchronized(stageLock) { stage = newStage }
                    if (newStage != null) onStage(newStage)
                }
                EmbeddingGpuProbeService.RESULT -> {
                    val fields = message.data.getString("reason").orEmpty().split('|', limit = 3)
                    final = if (fields.firstOrNull() == "success") AttemptResult("survived", fields.getOrNull(1)?.toLongOrNull(), stage, null, pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound)
                    else AttemptResult("failed", fields.getOrNull(1)?.toLongOrNull(), stage, fields.getOrNull(2) ?: "Managed probe failure", pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound)
                    result.countDown()
                }
            }; true
        })
        val connected = CountDownLatch(1)
        val serviceRef = java.util.concurrent.atomic.AtomicReference<Messenger?>()
        var deathRecipient: IBinder.DeathRecipient? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                try {
                    val remote = Messenger(binder)
                    serviceRef.set(remote)
                    val recipient = IBinder.DeathRecipient {
                        dead.set(true)
                        hello.countDown()
                        result.countDown()
                    }
                    deathRecipient = recipient
                    remote.binder.linkToDeath(recipient, 0)
                    val helloMessage = Message.obtain(null, EmbeddingGpuProbeService.HELLO); helloMessage.replyTo = incoming
                    remote.send(helloMessage)
                    connected.countDown()
                } catch (_: Throwable) {
                    dead.set(true)
                    hello.countDown()
                    result.countDown()
                    connected.countDown()
                }
            }
            override fun onServiceDisconnected(name: ComponentName) { dead.set(true); result.countDown(); hello.countDown() }
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName) { connected.countDown(); result.countDown() }
        }
        var bound = false
        val overallStart = SystemClock.elapsedRealtime()
        try {
            bound = context.bindService(Intent(context, EmbeddingGpuProbeService::class.java), connection, Context.BIND_AUTO_CREATE)
            serviceBound.set(bound)
            if (!bound || !connected.await(30, TimeUnit.SECONDS)) return AttemptResult("bind_failed", SystemClock.elapsedRealtime() - overallStart, "bind", "Probe service bind timed out or failed", pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound)
            val remote = serviceRef.get() ?: return AttemptResult("bind_failed", SystemClock.elapsedRealtime() - overallStart, "bind", "Probe service binder unavailable", pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound)
            if (!hello.await(10, TimeUnit.SECONDS)) return AttemptResult(if (dead.get()) "process_died" else "bind_failed", SystemClock.elapsedRealtime() - overallStart, "handshake", if (dead.get()) "Probe process died during handshake" else "Probe service handshake timed out", pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound)
            val request = Message.obtain(null, EmbeddingGpuProbeService.START)
            request.replyTo = incoming
            request.data = Bundle().apply {
                putString("variantId", variant.id); putString("modelPath", model.absolutePath); putString("cachePath", cache?.absolutePath.orEmpty())
                putInt("dimension", dimension); putBoolean("hasLength", variant.maxInputLength != null)
                variant.maxInputLength?.let { putInt("maxInputLength", it) }
                putString("activation", null)
                putString("backend", variant.backend)
                putBoolean("benchmarkFlag", variant.benchmarkFlag)
                putBoolean("mainThread", variant.mainThread)
                putBoolean("modelFd", variant.modelFd)
                putBoolean("afterGemma", variant.afterGemma)
                putString("gemmaPath", gemmaPath.absolutePath)
                putString("gemmaCachePath", gemmaCachePath.absolutePath)
            }
            try { remote.send(request) } catch (_: Throwable) { return AttemptResult("process_died", SystemClock.elapsedRealtime() - overallStart, "handshake", "Probe process died before attempt", pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound) }
            // Gemma GPU initialization compiles/loads a second model before the embedding attempt.
            val timeoutSeconds = if (variant.afterGemma) 180L else 90L
            if (!result.await(timeoutSeconds, TimeUnit.SECONDS)) return AttemptResult(if (dead.get()) "process_died" else "timed_out", SystemClock.elapsedRealtime() - overallStart, stage, if (dead.get()) "Probe process died" else "GPU probe exceeded $timeoutSeconds seconds", pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound)
            return final ?: AttemptResult(if (dead.get()) "process_died" else "failed", SystemClock.elapsedRealtime() - overallStart, stage, "Probe ended without a result", pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound)
        } catch (error: Throwable) {
            return AttemptResult("bind_failed", SystemClock.elapsedRealtime() - overallStart, stage, clean("${error.javaClass.simpleName}: ${error.message}"), pid, binderDied = dead, processGone = processGone, serviceBound = serviceBound)
        } finally {
            if (pid != null) {
                runCatching { android.os.Process.killProcess(pid!!) }
                processGone.set(waitForProcessGone(context, pid, dead))
            } else processGone.set(dead.get())
            if (bound) runCatching { context.unbindService(connection) }
            serviceRef.get()?.let { remote -> deathRecipient?.let { recipient -> runCatching { remote.binder.unlinkToDeath(recipient, 0) } } }
            thread.quitSafely()
        }
    }

    private fun waitForProcessGone(context: Context, pid: Int?, binderDied: AtomicBoolean): Boolean {
        if (pid == null) return binderDied.get()
        val deadline = SystemClock.elapsedRealtime() + 3_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (binderDied.get() || hasExitRecord(context, pid)) return true
            runCatching { Thread.sleep(200) }
        }
        return binderDied.get() || hasExitRecord(context, pid)
    }
    private fun hasExitRecord(context: Context, pid: Int): Boolean = runCatching {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getHistoricalProcessExitReasons(context.packageName, pid, 8).any { it.pid == pid }
    }.getOrDefault(false)

    private fun exitEvidence(context: Context, pid: Int?, outcome: String): String {
        if (pid == null) return "unavailable"
        return runCatching {
            val deadline = SystemClock.elapsedRealtime() + if (outcome in setOf("process_died", "timed_out", "failed")) 3_000 else 0
            var info: ApplicationExitInfo? = null
            do {
                info = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
                    .getHistoricalProcessExitReasons(context.packageName, pid, 8).firstOrNull { it.pid == pid }
                if (info != null || SystemClock.elapsedRealtime() >= deadline) break
                Thread.sleep(200)
            } while (true)
            val exit = info ?: return@runCatching "unavailable"
            val reason = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
                ApplicationExitInfo.REASON_CRASH -> "managed_crash"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
                ApplicationExitInfo.REASON_ANR -> "not_responding"
                else -> "reason_${exit.reason}"
            }
            clean("$reason status=${exit.status} pssKb=${exit.pss} rssKb=${exit.rss} description=${exit.description ?: ""}")
        }.getOrDefault("unavailable")
    }
    private fun clean(s: String) = EmbeddingGpuProbeState.clean(s)
}
