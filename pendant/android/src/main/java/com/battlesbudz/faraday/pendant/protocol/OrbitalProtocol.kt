package com.battlesbudz.faraday.pendant.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Shared Orbital pendant GATT constants. Keep in lockstep with pendant/PROTOCOL.md. */
object OrbitalProtocol {
    const val VERSION: Int = 2
    const val SAMPLE_RATE_HZ: Int = 16_000
    const val CHANNELS: Int = 1
    const val FRAME_MS: Int = 20
    const val FRAME_SAMPLES: Int = SAMPLE_RATE_HZ * FRAME_MS / 1000
    const val OPUS_BITRATE: Int = 24_000
    const val AUDIO_MAGIC: Int = 0xA1
    const val BENCH_MIN_KBPS: Int = 75
    const val BENCH_MAX_GAP_MS: Int = 100
    const val BENCH_DURATION_MS: Int = 600_000
    const val ADVERTISED_NAME_PREFIX: String = "Orbital"

    val SERVICE: UUID = UUID.fromString("6f726269-7461-4c00-a001-00000000f001")
    val CONTROL: UUID = UUID.fromString("6f726269-7461-4c00-a001-00000000f002")
    val MIC: UUID = UUID.fromString("6f726269-7461-4c00-a001-00000000f003")
    val SPEAKER: UUID = UUID.fromString("6f726269-7461-4c00-a001-00000000f004")
    val EVENT: UUID = UUID.fromString("6f726269-7461-4c00-a001-00000000f005")
    val DISPLAY: UUID = UUID.fromString("6f726269-7461-4c00-a001-00000000f006")
    val BATTERY: UUID = UUID.fromString("6f726269-7461-4c00-a001-00000000f007")
    val BENCH: UUID = UUID.fromString("6f726269-7461-4c00-a001-00000000f008")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val OP_HELLO: Int = 0x01
    const val OP_START_MIC: Int = 0x02
    const val OP_STOP_MIC: Int = 0x03
    const val OP_START_SPEAKER: Int = 0x04
    const val OP_STOP_SPEAKER: Int = 0x05
    const val OP_ENTER_BENCH: Int = 0x06
    const val OP_LEAVE_BENCH: Int = 0x07
    const val OP_REQUEST_BATTERY: Int = 0x08
    const val OP_SET_CAPTION: Int = 0x09
    const val OP_SHOW_APPROVAL: Int = 0x0A
    const val OP_CLEAR_CARD: Int = 0x0B
    const val OP_SET_STATUS: Int = 0x0C
    const val OP_SET_TIME: Int = 0x10
    const val OP_USER_CAPTION: Int = 0x11
    const val OP_REPLY_CAPTION: Int = 0x12
    const val OP_SPRITE: Int = 0x13
    const val OP_NOTIFICATION: Int = 0x14
    const val OP_DISMISS_NOTIFICATION: Int = 0x15
    const val OP_MEDIA_STATE: Int = 0x16
    const val OP_WEATHER: Int = 0x17
    const val OP_FIND_PHONE_ACK: Int = 0x18

    const val OP_HELLO_ACK: Int = 0x81
    const val OP_STREAM_STATE: Int = 0x82
    const val OP_ERROR: Int = 0x83

    const val EVENT_GESTURE: Int = 0x01
    const val EVENT_TOUCH: Int = 0x02
    const val EVENT_BATTERY: Int = 0x03
    const val EVENT_BENCH: Int = 0x04
    const val EVENT_MEDIA: Int = 0x05
    const val EVENT_NOTIFICATION_DISMISS: Int = 0x06
    const val EVENT_FIND_PHONE: Int = 0x07
    const val EVENT_APP: Int = 0x08

    const val MEDIA_PLAY_PAUSE: Int = 0x01
    const val MEDIA_NEXT: Int = 0x02
    const val MEDIA_PREVIOUS: Int = 0x03
    const val MEDIA_VOLUME_UP: Int = 0x04
    const val MEDIA_VOLUME_DOWN: Int = 0x05

    const val SPRITE_IDLE: Int = 0
    const val SPRITE_LISTEN: Int = 1
    const val SPRITE_THINK: Int = 2
    const val SPRITE_TALK: Int = 3

    const val GESTURE_LIFT_TO_WAKE: Int = 0x01
    const val GESTURE_TAP_TO_ANSWER: Int = 0x02
    const val GESTURE_SWIPE_AWAY: Int = 0x03
    const val GESTURE_SWIPE_UP: Int = 0x04
    const val GESTURE_SWIPE_DOWN: Int = 0x05
    const val GESTURE_TURN_TO_SCROLL: Int = 0x06
    const val GESTURE_FLIP_TO_SILENCE: Int = 0x07
    const val GESTURE_DOUBLE_SHAKE_UNDO: Int = 0x08
    const val GESTURE_GLANCE_CARDS: Int = 0x09
    const val GESTURE_COVER_TO_SILENCE: Int = 0x0A

    const val TOUCH_TAP: Int = 0x01
    const val TOUCH_APPROVE: Int = 0x02
    const val TOUCH_DECLINE: Int = 0x03

    const val SCREEN_STATUS: Int = 0x01
    const val SCREEN_APPROVAL: Int = 0x02
    const val SCREEN_BENCH: Int = 0x03

    const val CAP_MIC: Int = 1
    const val CAP_SPEAKER: Int = 2
    const val CAP_TOUCH: Int = 4
    const val CAP_IMU: Int = 8
    const val CAP_BATTERY: Int = 16
    const val CAP_BENCH: Int = 32
    const val CAP_DISPLAY: Int = 64
    const val CAP_UI_V2: Int = 128

    fun control(opcode: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= 255) { "Control payload is too long." }
        return byteArrayOf(opcode.toByte(), payload.size.toByte()) + payload
    }

    fun parseControl(bytes: ByteArray): Pair<Int, ByteArray> {
        require(bytes.size >= 2) { "Control frame is truncated." }
        val opcode = bytes[0].toInt() and 0xFF
        val length = bytes[1].toInt() and 0xFF
        require(bytes.size >= 2 + length) { "Control payload is truncated." }
        return opcode to bytes.copyOfRange(2, 2 + length)
    }

    fun audioPacket(seq: Int, timestampMs: Int, opus: ByteArray, flags: Int = 0): ByteArray {
        val buffer = ByteBuffer.allocate(10 + opus.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(AUDIO_MAGIC.toByte())
        buffer.put(flags.toByte())
        buffer.putShort(seq.toShort())
        buffer.putInt(timestampMs)
        buffer.putShort(opus.size.toShort())
        buffer.put(opus)
        return buffer.array()
    }

    fun parseAudio(bytes: ByteArray): AudioPacket {
        require(bytes.size >= 10) { "Audio packet is truncated." }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buffer.get().toInt() and 0xFF
        require(magic == AUDIO_MAGIC) { "Audio packet magic mismatch." }
        val flags = buffer.get().toInt() and 0xFF
        val seq = buffer.short.toInt() and 0xFFFF
        val timestampMs = buffer.int
        val length = buffer.short.toInt() and 0xFFFF
        require(bytes.size >= 10 + length) { "Audio payload is truncated." }
        val opus = ByteArray(length)
        buffer.get(opus)
        return AudioPacket(flags, seq, timestampMs, opus)
    }

    fun event(kind: Int, code: Int, extra: Int = 0): ByteArray {
        val buffer = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(kind.toByte())
        buffer.put(code.toByte())
        buffer.putShort(extra.toShort())
        return buffer.array()
    }

    fun parseEvent(bytes: ByteArray): PendantEvent {
        require(bytes.size >= 4) { "Event frame is truncated." }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return PendantEvent(
            kind = buffer.get().toInt() and 0xFF,
            code = buffer.get().toInt() and 0xFF,
            extra = buffer.short.toInt() and 0xFFFF,
        )
    }

    fun display(screen: Int, text: String): ByteArray {
        val payload = text.toByteArray(Charsets.UTF_8)
        val buffer = ByteBuffer.allocate(3 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(screen.toByte())
        buffer.putShort(payload.size.toShort())
        buffer.put(payload)
        return buffer.array()
    }

    fun parseDisplay(bytes: ByteArray): Pair<Int, String> {
        require(bytes.size >= 3) { "Display frame is truncated." }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val screen = buffer.get().toInt() and 0xFF
        val length = buffer.short.toInt() and 0xFFFF
        require(bytes.size >= 3 + length) { "Display payload is truncated." }
        val text = ByteArray(length)
        buffer.get(text)
        return screen to text.toString(Charsets.UTF_8)
    }

    fun battery(percent: Int, flags: Int, millivolts: Int): ByteArray {
        val buffer = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(percent.coerceIn(0, 100).toByte())
        buffer.put(flags.toByte())
        buffer.putShort(millivolts.toShort())
        return buffer.array()
    }

    fun parseBattery(bytes: ByteArray): BatteryReading {
        require(bytes.size >= 4) { "Battery frame is truncated." }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return BatteryReading(
            percent = buffer.get().toInt() and 0xFF,
            flags = buffer.get().toInt() and 0xFF,
            millivolts = buffer.short.toInt() and 0xFFFF,
        )
    }

    fun bench(elapsedMs: Int, micBytes: Int, micPackets: Int, longestGapMs: Int, bitrateKbps: Int): ByteArray {
        val buffer = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(elapsedMs)
        buffer.putInt(micBytes)
        buffer.putInt(micPackets)
        buffer.putShort(longestGapMs.toShort())
        buffer.putShort(bitrateKbps.toShort())
        return buffer.array()
    }

    fun parseBench(bytes: ByteArray): BenchSnapshot {
        require(bytes.size >= 16) { "Bench frame is truncated." }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return BenchSnapshot(
            elapsedMs = buffer.int,
            micBytes = buffer.int,
            micPackets = buffer.int,
            longestGapMs = buffer.short.toInt() and 0xFFFF,
            bitrateKbps = buffer.short.toInt() and 0xFFFF,
        )
    }

    fun helloAck(firmwareMajor: Int, firmwareMinor: Int, caps: Int): ByteArray =
        byteArrayOf(VERSION.toByte(), firmwareMajor.toByte(), firmwareMinor.toByte(),
            (caps and 0xFF).toByte(), ((caps shr 8) and 0xFF).toByte())

    fun parseHelloAck(payload: ByteArray): HelloAck {
        require(payload.size >= 5) { "Hello ack is truncated." }
        val caps = (payload[3].toInt() and 0xFF) or ((payload[4].toInt() and 0xFF) shl 8)
        return HelloAck(payload[0].toInt() and 0xFF, payload[1].toInt() and 0xFF, payload[2].toInt() and 0xFF, caps)
    }

    fun tcpFrame(channel: Int, payload: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(3 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(channel.toByte())
        buffer.putShort(payload.size.toShort())
        buffer.put(payload)
        return buffer.array()
    }
}

data class AudioPacket(val flags: Int, val seq: Int, val timestampMs: Int, val opus: ByteArray)
data class PendantEvent(val kind: Int, val code: Int, val extra: Int)
data class BatteryReading(val percent: Int, val flags: Int, val millivolts: Int)
data class BenchSnapshot(
    val elapsedMs: Int,
    val micBytes: Int,
    val micPackets: Int,
    val longestGapMs: Int,
    val bitrateKbps: Int,
)
data class HelloAck(val protocolVersion: Int, val firmwareMajor: Int, val firmwareMinor: Int, val caps: Int)

enum class PendantGesture(val code: Int, val label: String) {
    LIFT_TO_WAKE(OrbitalProtocol.GESTURE_LIFT_TO_WAKE, "Lift to Wake"),
    TAP_TO_ANSWER(OrbitalProtocol.GESTURE_TAP_TO_ANSWER, "Tap to Answer"),
    SWIPE_AWAY(OrbitalProtocol.GESTURE_SWIPE_AWAY, "Swipe Away"),
    SWIPE_UP(OrbitalProtocol.GESTURE_SWIPE_UP, "Swipe Up"),
    SWIPE_DOWN(OrbitalProtocol.GESTURE_SWIPE_DOWN, "Swipe Down"),
    TURN_TO_SCROLL(OrbitalProtocol.GESTURE_TURN_TO_SCROLL, "Turn to Scroll"),
    FLIP_TO_SILENCE(OrbitalProtocol.GESTURE_FLIP_TO_SILENCE, "Flip to Silence"),
    DOUBLE_SHAKE_UNDO(OrbitalProtocol.GESTURE_DOUBLE_SHAKE_UNDO, "Double-Shake Undo"),
    GLANCE_CARDS(OrbitalProtocol.GESTURE_GLANCE_CARDS, "Glance Cards"),
    COVER_TO_SILENCE(OrbitalProtocol.GESTURE_COVER_TO_SILENCE, "Cover to Silence");

    companion object {
        fun fromCode(code: Int): PendantGesture? = entries.firstOrNull { it.code == code }
    }
}
