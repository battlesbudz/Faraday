package com.battlesbudz.jarvis.v2.ai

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
import android.os.Process
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Main-process client for one disposable Omni GPU probe process. */
internal class AndroidOmniGpuAttemptProbe(
    context: Context,
    private val decoderFile: File,
    private val embedderFile: File,
    private val modelCacheKey: String,
) : OmniGpuAttemptProbe {
    private val context = context.applicationContext

    override fun probe(
        variant: OmniGpuVariant,
        timeoutMs: Long,
        onStage: (String) -> Unit,
    ): OmniGpuAttemptOutcome {
        val terminal = CountDownLatch(1)
        val result = AtomicReference<OmniGpuAttemptOutcome?>(null)
        val died = AtomicBoolean(false)
        val servicePid = AtomicInteger(0)
        val attemptStartMs = System.currentTimeMillis()
        val connected = CountDownLatch(1)
        val handshake = CountDownLatch(1)
        val serviceMessenger = AtomicReference<Messenger?>(null)
        val serviceBinder = AtomicReference<IBinder?>(null)
        val bound = AtomicBoolean(false)
        val clientThread = HandlerThread("Jarvis-Omni-GpuProbeClient").apply { start() }
        val clientMessenger = Messenger(Handler(clientThread.looper) { message ->
            when (message.what) {
                OmniGpuProbeService.MSG_HANDSHAKE_ACK -> {
                    servicePid.set(message.arg1)
                    handshake.countDown()
                }
                OmniGpuProbeService.MSG_STAGE -> {
                    val line = message.data.getString(OmniGpuProbeService.KEY_STAGE_LINE).orEmpty()
                    val detail = line.removePrefix("stage1=")
                    onStage("stage1=decoderGpuProbeStage id=${variant.id} detail=$detail")
                }
                OmniGpuProbeService.MSG_RESULT -> {
                    val elapsedMs = message.data.getLong(OmniGpuProbeService.KEY_ELAPSED_MS)
                    result.set(
                        if (message.arg1 == 1) OmniGpuAttemptOutcome.Created(elapsedMs)
                        else OmniGpuAttemptOutcome.Failed(
                            message.data.getString(OmniGpuProbeService.KEY_REASON) ?: "unknown",
                            elapsedMs,
                        ),
                    )
                    terminal.countDown()
                }
            }
            true
        })
        val deathRecipient = IBinder.DeathRecipient {
            died.set(true)
            terminal.countDown()
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder == null) {
                    died.set(true)
                    terminal.countDown()
                } else {
                    serviceBinder.set(binder)
                    serviceMessenger.set(Messenger(binder))
                    runCatching { binder.linkToDeath(deathRecipient, 0) }
                        .onFailure { died.set(true); terminal.countDown() }
                    connected.countDown()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) = markDied()
            override fun onBindingDied(name: ComponentName?) = markDied()

            private fun markDied() {
                died.set(true)
                terminal.countDown()
            }
        }

        var outcome: OmniGpuAttemptOutcome? = null
        var handshakeTimedOut = false
        try {
            val didBind = runCatching {
                context.bindService(
                    Intent(context, OmniGpuProbeService::class.java),
                    connection,
                    Context.BIND_AUTO_CREATE,
                )
            }.getOrDefault(false)
            if (!didBind) {
                outcome = bindFailure("probeBindFailed:service did not connect", attemptStartMs)
                return checkNotNull(outcome)
            }
            bound.set(true)
            if (!connected.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                outcome = if (died.get()) processDiedOutcome(servicePid.get(), attemptStartMs) else
                    bindFailure("probeBindFailed:service did not connect", attemptStartMs)
                return checkNotNull(outcome)
            }

            send(
                serviceMessenger.get(),
                Message.obtain(null, OmniGpuProbeService.MSG_HANDSHAKE).apply { replyTo = clientMessenger },
                died,
                terminal,
            )
            val handshakeDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HANDSHAKE_TIMEOUT_MS)
            while (handshake.count > 0 && !died.get()) {
                if (terminal.count == 0L) break
                val remaining = handshakeDeadline - System.nanoTime()
                if (remaining <= 0L) break
                handshake.await(minOf(100L, TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1L)), TimeUnit.MILLISECONDS)
            }
            if (died.get() || (terminal.count == 0L && handshake.count > 0)) {
                outcome = processDiedOutcome(servicePid.get(), attemptStartMs)
                return checkNotNull(outcome)
            }
            if (handshake.count > 0) {
                handshakeTimedOut = true
                outcome = bindFailure("probeBindFailed:handshake timed out", attemptStartMs)
                return checkNotNull(outcome)
            }

            val request = Message.obtain(null, OmniGpuProbeService.MSG_RUN_ATTEMPT).apply {
                replyTo = clientMessenger
                data = Bundle().apply {
                    putString(OmniGpuProbeService.KEY_VARIANT_ID, variant.id)
                    putString(OmniGpuProbeService.KEY_DECODER_PATH, decoderFile.absolutePath)
                    putString(OmniGpuProbeService.KEY_EMBEDDER_PATH, embedderFile.absolutePath)
                    putString(OmniGpuProbeService.KEY_MODEL_CACHE_KEY, modelCacheKey)
                }
            }
            send(serviceMessenger.get(), request, died, terminal)
            if (!terminal.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                if (died.get()) outcome = processDiedOutcome(servicePid.get(), attemptStartMs)
                else {
                    outcome = OmniGpuAttemptOutcome.TimedOut(timeoutMs)
                    kill(servicePid.get())
                }
            } else {
                outcome = result.get() ?: processDiedOutcome(servicePid.get(), attemptStartMs)
            }
            return checkNotNull(outcome)
        } catch (interrupted: InterruptedException) {
            kill(servicePid.get())
            Thread.currentThread().interrupt()
            throw interrupted
        } catch (failure: Exception) {
            outcome = OmniGpuAttemptOutcome.Failed(
                "${failure.javaClass.simpleName}:${failure.message ?: "unknown"}",
                System.currentTimeMillis() - attemptStartMs,
            )
            return checkNotNull(outcome)
        } finally {
            runCatching { serviceBinder.get()?.unlinkToDeath(deathRecipient, 0) }
            if (bound.get()) runCatching { context.unbindService(connection) }
            clientThread.quitSafely()
            if (outcome is OmniGpuAttemptOutcome.Created || outcome is OmniGpuAttemptOutcome.Failed || handshakeTimedOut) {
                kill(servicePid.get())
            }
        }
    }

    private fun send(target: Messenger?, message: Message, died: AtomicBoolean, terminal: CountDownLatch) {
        if (target == null) {
            died.set(true)
            terminal.countDown()
            return
        }
        runCatching { target.send(message) }.onFailure {
            died.set(true)
            terminal.countDown()
        }
    }

    private fun bindFailure(reason: String, startedAtMs: Long) =
        OmniGpuAttemptOutcome.Failed(reason, System.currentTimeMillis() - startedAtMs)

    private fun kill(pid: Int) {
        if (pid > 0) runCatching { Process.killProcess(pid) }
    }

    private fun processDiedOutcome(pid: Int, startedAtMs: Long): OmniGpuAttemptOutcome.ProcessDied =
        OmniGpuAttemptOutcome.ProcessDied(exitEvidence(pid, startedAtMs))

    private fun exitEvidence(pid: Int, attemptStartMs: Long): String {
        if (android.os.Build.VERSION.SDK_INT < 30) return "exitInfo=unavailable"
        val manager = context.getSystemService(ActivityManager::class.java) ?: return "exitInfo=unavailable"
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(EXIT_POLL_TOTAL_MS)
        do {
            val entries = runCatching {
                manager.getHistoricalProcessExitReasons(context.packageName, if (pid > 0) pid else 0, if (pid > 0) 1 else 5)
            }.getOrDefault(emptyList())
            val chosen = if (pid > 0) entries.firstOrNull() else entries.firstOrNull {
                it.processName.endsWith(":omniGpuProbe") && it.timestamp >= attemptStartMs - 1_000L
            }
            if (chosen != null) return chosen.toEvidence()
            if (System.nanoTime() >= deadline) break
            Thread.sleep(EXIT_POLL_INTERVAL_MS)
        } while (true)
        return "exitInfo=unavailable"
    }

    private fun ApplicationExitInfo.toEvidence(): String {
        val reasonName = when (reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
            ApplicationExitInfo.REASON_CRASH -> "managed_crash"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
            ApplicationExitInfo.REASON_ANR -> "not_responding"
            else -> "reason_$reason"
        }
        val collapsedDescription = description?.replace(Regex("\\s+"), " ")?.trim()?.take(200)
        return buildString {
            append("exitReason=$reasonName status=$status pssKb=$pss rssKb=$rss")
            if (collapsedDescription != null) append(" description=$collapsedDescription")
        }
    }

    private companion object {
        const val BIND_TIMEOUT_MS = 30_000L
        const val HANDSHAKE_TIMEOUT_MS = 10_000L
        const val EXIT_POLL_TOTAL_MS = 3_000L
        const val EXIT_POLL_INTERVAL_MS = 500L
    }
}
