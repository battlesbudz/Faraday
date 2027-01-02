package com.battlesbudz.faraday.pendant.session

import com.battlesbudz.faraday.pendant.codec.OpusCodec
import com.battlesbudz.faraday.pendant.meter.ThroughputGapMeter
import com.battlesbudz.faraday.pendant.protocol.HelloAck
import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import com.battlesbudz.faraday.pendant.protocol.PendantEvent
import com.battlesbudz.faraday.pendant.protocol.PendantGesture
import com.battlesbudz.faraday.pendant.transport.PendantTransport
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicInteger

/** Owns one pendant connection: protocol, Opus, reconnect policy and the bench meter. */
class PendantSession(
    private val transport: PendantTransport,
    private val codec: OpusCodec = OpusCodec(),
    val meter: ThroughputGapMeter = ThroughputGapMeter(),
) : PendantTransport.Listener {
    private val pcmOut = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val eventsOut = MutableSharedFlow<PendantEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val stateOut = MutableStateFlow(PendantLinkState.DISCONNECTED)
    val pcm: SharedFlow<ByteArray> = pcmOut
    val events: SharedFlow<PendantEvent> = eventsOut
    val state: StateFlow<PendantLinkState> = stateOut
    var hello: HelloAck? = null
        private set
    var batteryPercent: Int = -1
        private set
    private val speakerSeq = AtomicInteger(0)
    private var speakerStartedAt = 0L
    var reconnectAttempts: Int = 0
        private set

    init {
        transport.setListener(this)
    }

    suspend fun connect() {
        stateOut.value = PendantLinkState.CONNECTING
        transport.connect()
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_HELLO, byteArrayOf(OrbitalProtocol.VERSION.toByte())))
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_REQUEST_BATTERY))
        stateOut.value = PendantLinkState.CONNECTED
    }

    suspend fun disconnect() {
        runCatching { transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_STOP_MIC)) }
        transport.disconnect()
        stateOut.value = PendantLinkState.DISCONNECTED
    }

    suspend fun reconnect(): Boolean {
        reconnectAttempts += 1
        return try {
            connect()
            true
        } catch (_: Exception) {
            stateOut.value = PendantLinkState.DISCONNECTED
            false
        }
    }

    suspend fun startMic() {
        meter.reset()
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_START_MIC))
    }

    suspend fun stopMic() {
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_STOP_MIC))
    }

    suspend fun startSpeaker() {
        speakerSeq.set(0)
        speakerStartedAt = System.nanoTime() / 1_000_000L
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_START_SPEAKER))
    }

    suspend fun stopSpeaker() {
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_STOP_SPEAKER))
    }

    suspend fun sendSpeakerPcm(pcm: ByteArray) {
        val samples = OpusCodec.pcmBytesToShorts(pcm)
        var offset = 0
        while (offset + OrbitalProtocol.FRAME_SAMPLES <= samples.size) {
            val frame = samples.copyOfRange(offset, offset + OrbitalProtocol.FRAME_SAMPLES)
            val opus = codec.encode(frame)
            val timestamp = ((System.nanoTime() / 1_000_000L) - speakerStartedAt).toInt()
            transport.writeSpeaker(OrbitalProtocol.audioPacket(speakerSeq.getAndIncrement() and 0xFFFF, timestamp, opus))
            offset += OrbitalProtocol.FRAME_SAMPLES
        }
    }

    suspend fun setCaption(status: String, caption: String) {
        transport.writeDisplay(OrbitalProtocol.display(OrbitalProtocol.SCREEN_STATUS, "$status\n$caption"))
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_SET_STATUS, status.take(80).toByteArray()))
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_SET_CAPTION, caption.take(180).toByteArray()))
    }

    suspend fun showApproval(cardId: Int, prompt: String) {
        val payload = ByteArray(2 + prompt.take(160).toByteArray().size)
        payload[0] = (cardId and 0xFF).toByte()
        payload[1] = ((cardId shr 8) and 0xFF).toByte()
        prompt.take(160).toByteArray().copyInto(payload, 2)
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_SHOW_APPROVAL, payload))
        transport.writeDisplay(OrbitalProtocol.display(OrbitalProtocol.SCREEN_APPROVAL, prompt))
    }

    suspend fun clearCard() {
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_CLEAR_CARD))
    }

    suspend fun syncTime(unixSeconds: Int, tzOffsetMin: Int) {
        val payload = ByteArray(6)
        payload[0] = (unixSeconds and 0xFF).toByte()
        payload[1] = ((unixSeconds shr 8) and 0xFF).toByte()
        payload[2] = ((unixSeconds shr 16) and 0xFF).toByte()
        payload[3] = ((unixSeconds shr 24) and 0xFF).toByte()
        payload[4] = (tzOffsetMin and 0xFF).toByte()
        payload[5] = ((tzOffsetMin shr 8) and 0xFF).toByte()
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_SET_TIME, payload))
    }

    suspend fun sendUserCaption(text: String) {
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_USER_CAPTION, text.take(180).toByteArray()))
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_SPRITE, byteArrayOf(OrbitalProtocol.SPRITE_LISTEN.toByte(), 0)))
    }

    suspend fun sendReplyCaption(text: String) {
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_REPLY_CAPTION, text.take(180).toByteArray()))
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_SPRITE, byteArrayOf(OrbitalProtocol.SPRITE_TALK.toByte(), 180.toByte())))
    }

    suspend fun sendNotification(id: Int, title: String, body: String) {
        val text = "$title\n$body".take(180).toByteArray()
        val payload = ByteArray(2 + text.size)
        payload[0] = (id and 0xFF).toByte()
        payload[1] = ((id shr 8) and 0xFF).toByte()
        text.copyInto(payload, 2)
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_NOTIFICATION, payload))
    }

    suspend fun sendWeather(tempC: Int, condition: String) {
        val text = condition.take(40).toByteArray()
        val payload = ByteArray(2 + text.size)
        payload[0] = (tempC and 0xFF).toByte()
        payload[1] = ((tempC shr 8) and 0xFF).toByte()
        text.copyInto(payload, 2)
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_WEATHER, payload))
    }

    suspend fun sendMedia(playing: Boolean, volume: Int, positionS: Int, durationS: Int, title: String, artist: String) {
        val text = "$title\n$artist".take(160).toByteArray()
        val payload = ByteArray(6 + text.size)
        payload[0] = if (playing) 1 else 0
        payload[1] = volume.coerceIn(0, 100).toByte()
        payload[2] = (positionS and 0xFF).toByte()
        payload[3] = ((positionS shr 8) and 0xFF).toByte()
        payload[4] = (durationS and 0xFF).toByte()
        payload[5] = ((durationS shr 8) and 0xFF).toByte()
        text.copyInto(payload, 6)
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_MEDIA_STATE, payload))
    }

    suspend fun enterBench(durationMs: Int = OrbitalProtocol.BENCH_DURATION_MS) {
        meter.reset()
        val payload = byteArrayOf(
            (durationMs and 0xFF).toByte(),
            ((durationMs shr 8) and 0xFF).toByte(),
            ((durationMs shr 16) and 0xFF).toByte(),
            ((durationMs shr 24) and 0xFF).toByte(),
        )
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_ENTER_BENCH, payload))
        transport.writeControl(OrbitalProtocol.control(OrbitalProtocol.OP_START_MIC))
    }

    fun gestureOf(event: PendantEvent): PendantGesture? =
        if (event.kind == OrbitalProtocol.EVENT_GESTURE) PendantGesture.fromCode(event.code) else null

    override fun onControl(payload: ByteArray) {
        val (opcode, body) = OrbitalProtocol.parseControl(payload)
        if (opcode == OrbitalProtocol.OP_HELLO_ACK) hello = OrbitalProtocol.parseHelloAck(body)
    }

    override fun onMic(payload: ByteArray) {
        meter.onPacket(payload.size)
        val packet = runCatching { OrbitalProtocol.parseAudio(payload) }.getOrNull() ?: return
        val pcm = runCatching {
            if (packet.opus.isEmpty()) codec.decodePlc() else codec.decode(packet.opus)
        }.getOrNull() ?: return
        pcmOut.tryEmit(OpusCodec.shortsToPcmBytes(pcm))
    }

    override fun onEvent(payload: ByteArray) {
        eventsOut.tryEmit(OrbitalProtocol.parseEvent(payload))
    }

    override fun onBattery(payload: ByteArray) {
        batteryPercent = OrbitalProtocol.parseBattery(payload).percent
    }

    override fun onBench(payload: ByteArray) {
        OrbitalProtocol.parseBench(payload)
    }

    override fun onDisconnected(reason: String) {
        stateOut.value = PendantLinkState.DISCONNECTED
    }
}

enum class PendantLinkState { DISCONNECTED, CONNECTING, CONNECTED }
