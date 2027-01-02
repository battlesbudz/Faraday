package com.battlesbudz.jarvis.v2.pendant

import android.content.Context
import com.battlesbudz.faraday.pendant.android.AndroidBleTransport
import com.battlesbudz.faraday.pendant.transport.TcpPendantTransport
import com.battlesbudz.faraday.pendant.audio.PendantPcmBridge
import com.battlesbudz.faraday.pendant.codec.OpusCodec
import com.battlesbudz.faraday.pendant.gesture.PendantAction
import com.battlesbudz.faraday.pendant.gesture.PendantGesturePolicy
import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import com.battlesbudz.faraday.pendant.session.PendantLinkState
import com.battlesbudz.faraday.pendant.session.PendantSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Process owner for the Orbital pendant link, reconnects, bench meter and gesture routing. */
class PendantLinkOwner(
    context: Context,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    private val onAction: (PendantAction) -> Unit,
) {
    private val app = context.applicationContext
    private val mutex = Mutex()
    private var session: PendantSession? = null
    private var bridge: PendantPcmBridge? = null
    private var eventsJob: Job? = null
    private var reconnectJob: Job? = null
    private val playback = ArrayList<Short>()
    private val stateOut = MutableStateFlow("Pendant disconnected")
    val status: StateFlow<String> = stateOut
    val connected: Boolean get() = session?.state?.value == PendantLinkState.CONNECTED

    fun pcmBridge(): PendantPcmBridge? = bridge

    fun connect() {
        scope.launch { connectOnce() }
        if (reconnectJob?.isActive != true) {
            reconnectJob = scope.launch {
                while (true) {
                    delay(4_000)
                    if (!connected) runCatching { connectOnce() }
                }
            }
        }
    }

    suspend fun connectOnce() = mutex.withLock {
        if (connected) return
        val loopback = PendantLinkPrefs.useLoopback(app)
        stateOut.value = if (loopback) "Connecting to the emulator" else "Looking for pendant"
        val transport = if (loopback) {
            TcpPendantTransport("127.0.0.1", PendantLinkPrefs.LOOPBACK_PORT)
        } else {
            AndroidBleTransport(app)
        }
        val next = PendantSession(transport)
        next.connect()
        session = next
        bridge = PendantPcmBridge(next, scope)
        eventsJob?.cancel()
        eventsJob = scope.launch {
            next.events.collect { event ->
                when (event.kind) {
                    OrbitalProtocol.EVENT_MEDIA -> PendantPhoneBridge.mediaCommand(app, event.code)
                    OrbitalProtocol.EVENT_FIND_PHONE -> PendantPhoneBridge.findPhone(app)
                    OrbitalProtocol.EVENT_NOTIFICATION_DISMISS -> PendantPhoneBridge.dismiss(event.extra)
                    else -> PendantGesturePolicy.actionFor(event)?.let(onAction)
                }
            }
        }
        next.setCaption("Connected", "Ready")
        val now = (System.currentTimeMillis() / 1000L).toInt()
        val offsetMin = java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
        next.syncTime(now, offsetMin)
        next.sendWeather(0, "Weather unavailable")
        stateOut.value = "Pendant connected · battery ${next.batteryPercent}%"
        log("Pendant connected")
    }

    fun disconnect() {
        scope.launch {
            mutex.withLock {
                eventsJob?.cancel()
                session?.disconnect()
                session = null
                bridge = null
                stateOut.value = "Pendant disconnected"
            }
        }
    }

    fun startBench() {
        scope.launch {
            val current = session ?: return@launch
            current.enterBench(OrbitalProtocol.BENCH_DURATION_MS)
            stateOut.value = "Pendant bench test running"
            delay(OrbitalProtocol.BENCH_DURATION_MS.toLong())
            val result = current.meter.benchResult()
            val snap = result.snapshot
            stateOut.value = "Bench ${if (result.passed) "pass" else "fail"}: ${"%.1f".format(snap.kbps)} kbit/s, gap ${snap.longestGapMs} ms"
            log(stateOut.value)
        }
    }

    fun offerPlaybackPcm(pcm: ShortArray, offset: Int, size: Int, sampleRate: Int) {
        if (!connected) return
        synchronized(playback) {
            for (i in 0 until size) playback.add(pcm[offset + i])
        }
        scope.launch { flushPlayback(sampleRate) }
    }

    private suspend fun flushPlayback(sampleRate: Int) {
        val current = session ?: return
        val frame: ShortArray
        synchronized(playback) {
            if (playback.size < OrbitalProtocol.FRAME_SAMPLES && sampleRate == OrbitalProtocol.SAMPLE_RATE_HZ) return
            val take = minOf(playback.size, OrbitalProtocol.FRAME_SAMPLES * 8)
            frame = ShortArray(take) { playback[it] }
            repeat(take) { playback.removeAt(0) }
        }
        val pcm16 = if (sampleRate == OrbitalProtocol.SAMPLE_RATE_HZ) frame else resampleTo16k(frame, sampleRate)
        current.startSpeaker()
        current.sendSpeakerPcm(OpusCodec.shortsToPcmBytes(pcm16))
    }

    suspend fun showApproval(cardId: Int, prompt: String) {
        session?.showApproval(cardId, prompt)
    }

    fun clearApproval() {
        scope.launch { session?.clearCard() }
    }

    fun onSpeech(role: String, text: String) {
        if (!connected || text.isBlank()) return
        scope.launch {
            if (role == "You") session?.sendUserCaption(text) else session?.sendReplyCaption(text)
        }
    }

    fun forwardNotification(id: Int, title: String, body: String) {
        scope.launch { session?.sendNotification(id, title, body) }
    }

    fun publishMedia() {
        val media = PendantPhoneBridge.currentMedia(app) ?: return
        scope.launch {
            session?.sendMedia(media.playing, media.volume, media.positionS, media.durationS, media.title, media.artist)
        }
    }

    companion object {
        fun resampleTo16k(input: ShortArray, sampleRate: Int): ShortArray {
            if (sampleRate == 16_000) return input
            val outLen = (input.size.toLong() * 16_000 / sampleRate).toInt().coerceAtLeast(1)
            return ShortArray(outLen) { i ->
                val src = (i.toLong() * sampleRate / 16_000).toInt().coerceAtMost(input.lastIndex)
                input[src]
            }
        }
    }
}
