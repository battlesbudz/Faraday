package com.battlesbudz.faraday.pendant.transport

import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Simulator transport: TCP frames from pendant/PROTOCOL.md. */
class TcpPendantTransport(
    private val host: String,
    private val port: Int,
) : PendantTransport {
    override var connected: Boolean = false
        private set
    private var listener: PendantTransport.Listener? = null
    private var socket: Socket? = null
    private var reader: Thread? = null
    @Volatile private var lastBattery: ByteArray = OrbitalProtocol.battery(0, 0, 0)
    @Volatile private var lastBench: ByteArray = OrbitalProtocol.bench(0, 0, 0, 0, 0)

    override fun setListener(listener: PendantTransport.Listener?) {
        this.listener = listener
    }

    override suspend fun connect() = withContext(Dispatchers.IO) {
        val next = Socket()
        next.connect(InetSocketAddress(host, port), 5_000)
        next.tcpNoDelay = true
        socket = next
        connected = true
        reader = thread(name = "orbital-sim-reader", isDaemon = true) { readLoop(next) }
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        connected = false
        runCatching { socket?.close() }
        socket = null
    }

    override suspend fun writeControl(payload: ByteArray) = write(1, payload)
    override suspend fun writeSpeaker(payload: ByteArray) = write(3, payload)
    override suspend fun writeDisplay(payload: ByteArray) = write(5, payload)
    override suspend fun readBattery(): ByteArray = lastBattery
    override suspend fun readBench(): ByteArray = lastBench

    private suspend fun write(channel: Int, payload: ByteArray) = withContext(Dispatchers.IO) {
        val output = socket?.getOutputStream() ?: error("Simulator socket is closed.")
        synchronized(output) {
            output.write(OrbitalProtocol.tcpFrame(channel, payload))
            output.flush()
        }
    }

    private fun readLoop(socket: Socket) {
        try {
            val input = DataInputStream(socket.getInputStream())
            while (connected) {
                val channel = input.readUnsignedByte()
                val length = java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xFFFF
                val payload = ByteArray(length)
                input.readFully(payload)
                when (channel) {
                    1 -> listener?.onControl(payload)
                    2 -> listener?.onMic(payload)
                    4 -> listener?.onEvent(payload)
                    6 -> {
                        lastBattery = payload
                        listener?.onBattery(payload)
                    }
                    7 -> {
                        lastBench = payload
                        listener?.onBench(payload)
                    }
                }
            }
        } catch (error: Exception) {
            if (connected) {
                connected = false
                listener?.onDisconnected(error.message ?: "simulator closed")
            }
        }
    }

    companion object {
        fun decodeLength(lo: Int, hi: Int): Int =
            ByteBuffer.wrap(byteArrayOf(lo.toByte(), hi.toByte())).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
    }
}
