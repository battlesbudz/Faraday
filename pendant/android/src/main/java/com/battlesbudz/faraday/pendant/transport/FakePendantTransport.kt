package com.battlesbudz.faraday.pendant.transport

import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import java.util.concurrent.CopyOnWriteArrayList

/** In-memory pendant that speaks protocol version 1. Used by unit tests. */
class FakePendantTransport(
    private val firmwareMajor: Int = 0,
    private val firmwareMinor: Int = 1,
) : PendantTransport {
    override var connected: Boolean = false
        private set
    private var listener: PendantTransport.Listener? = null
    val writtenControl = CopyOnWriteArrayList<ByteArray>()
    val writtenSpeaker = CopyOnWriteArrayList<ByteArray>()
    val writtenDisplay = CopyOnWriteArrayList<ByteArray>()
    private var battery = OrbitalProtocol.battery(87, 0, 3920)
    private var bench = OrbitalProtocol.bench(0, 0, 0, 0, 0)
    var micStreaming = false
        private set

    override fun setListener(listener: PendantTransport.Listener?) {
        this.listener = listener
    }

    override suspend fun connect() {
        connected = true
    }

    override suspend fun disconnect() {
        connected = false
        listener?.onDisconnected("fake disconnect")
    }

    override suspend fun writeControl(payload: ByteArray) {
        check(connected) { "Fake pendant is not connected." }
        writtenControl += payload
        val (opcode, body) = OrbitalProtocol.parseControl(payload)
        when (opcode) {
            OrbitalProtocol.OP_HELLO -> listener?.onControl(
                OrbitalProtocol.control(
                    OrbitalProtocol.OP_HELLO_ACK,
                    OrbitalProtocol.helloAck(
                        firmwareMajor, firmwareMinor,
                        OrbitalProtocol.CAP_MIC or OrbitalProtocol.CAP_SPEAKER or OrbitalProtocol.CAP_TOUCH or
                            OrbitalProtocol.CAP_IMU or OrbitalProtocol.CAP_BATTERY or OrbitalProtocol.CAP_BENCH or
                            OrbitalProtocol.CAP_DISPLAY or OrbitalProtocol.CAP_UI_V2,
                    ),
                ),
            )
            OrbitalProtocol.OP_START_MIC -> {
                micStreaming = true
                listener?.onControl(OrbitalProtocol.control(OrbitalProtocol.OP_STREAM_STATE, byteArrayOf(1, 0, 0)))
            }
            OrbitalProtocol.OP_STOP_MIC -> {
                micStreaming = false
                listener?.onControl(OrbitalProtocol.control(OrbitalProtocol.OP_STREAM_STATE, byteArrayOf(0, 0, 0)))
            }
            OrbitalProtocol.OP_REQUEST_BATTERY -> listener?.onBattery(battery)
            OrbitalProtocol.OP_ENTER_BENCH -> {
                micStreaming = true
                listener?.onControl(OrbitalProtocol.control(OrbitalProtocol.OP_STREAM_STATE, byteArrayOf(1, 0, 1)))
            }
            OrbitalProtocol.OP_SET_CAPTION, OrbitalProtocol.OP_SHOW_APPROVAL,
            OrbitalProtocol.OP_CLEAR_CARD, OrbitalProtocol.OP_SET_STATUS,
            OrbitalProtocol.OP_START_SPEAKER, OrbitalProtocol.OP_STOP_SPEAKER,
            OrbitalProtocol.OP_LEAVE_BENCH,
            OrbitalProtocol.OP_SET_TIME, OrbitalProtocol.OP_USER_CAPTION,
            OrbitalProtocol.OP_REPLY_CAPTION, OrbitalProtocol.OP_SPRITE,
            OrbitalProtocol.OP_NOTIFICATION, OrbitalProtocol.OP_DISMISS_NOTIFICATION,
            OrbitalProtocol.OP_MEDIA_STATE, OrbitalProtocol.OP_WEATHER,
            OrbitalProtocol.OP_FIND_PHONE_ACK,
            -> Unit
            else -> listener?.onControl(
                OrbitalProtocol.control(OrbitalProtocol.OP_ERROR, byteArrayOf(1) + "unknown opcode".toByteArray()),
            )
        }
        if (body.isNotEmpty() && opcode == OrbitalProtocol.OP_HELLO) {
            require(body[0].toInt() == OrbitalProtocol.VERSION)
        }
    }

    override suspend fun writeSpeaker(payload: ByteArray) {
        check(connected)
        writtenSpeaker += payload
    }

    override suspend fun writeDisplay(payload: ByteArray) {
        check(connected)
        writtenDisplay += payload
    }

    override suspend fun readBattery(): ByteArray = battery
    override suspend fun readBench(): ByteArray = bench

    fun emitMic(packet: ByteArray) {
        listener?.onMic(packet)
    }

    fun emitEvent(kind: Int, code: Int, extra: Int = 0) {
        listener?.onEvent(OrbitalProtocol.event(kind, code, extra))
    }

    fun emitBattery(percent: Int, flags: Int, millivolts: Int) {
        battery = OrbitalProtocol.battery(percent, flags, millivolts)
        listener?.onBattery(battery)
    }

    fun emitBench(snapshot: ByteArray) {
        bench = snapshot
        listener?.onBench(snapshot)
    }

    fun drop() {
        connected = false
        listener?.onDisconnected("link lost")
    }
}
