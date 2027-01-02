package com.battlesbudz.orbital.emulator

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Private loopback transport. Binds 127.0.0.1 only and speaks pendant/PROTOCOL.md TCP frames. */
class LoopbackServer(
    private val quality: LinkQuality,
    private val onMic: (ByteArray) -> Unit,
) {
    @Volatile var running = false
        private set
    @Volatile private var client: Socket? = null
    private var server: ServerSocket? = null
    var bytesOut: Long = 0
        private set
    var longestGapMs: Int = 0
        private set
    private var lastMicMs = 0L
    private var startedMs = 0L

    fun start(port: Int = PORT) {
        if (running) return
        running = true
        startedMs = System.currentTimeMillis()
        thread(name = "orbital-loopback", isDaemon = true) {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            server = socket
            while (running) {
                val next = runCatching { socket.accept() }.getOrNull() ?: break
                client = next
                serve(next)
            }
        }
        thread(name = "orbital-notify", isDaemon = true) {
            val frame = ByteArray(3 + 320)
            while (running) {
                val len = NativeFirmware.takeFrame(frame)
                if (len < 0) {
                    Thread.sleep(4)
                    continue
                }
                val channel = frame[0].toInt() and 0xFF
                val payload = frame.copyOfRange(3, 3 + len)
                send(channel, payload)
            }
        }
    }

    fun stop() {
        running = false
        runCatching { client?.close() }
        runCatching { server?.close() }
    }

    fun sendMic(packet: ByteArray) {
        val now = System.currentTimeMillis()
        if (lastMicMs != 0L) {
            val gap = (now - lastMicMs).toInt()
            if (gap > longestGapMs) longestGapMs = gap
        }
        lastMicMs = now
        bytesOut += packet.size
        onMic(packet)
        send(2, packet)
    }

    fun throughputKbps(): Double {
        val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1)
        return bytesOut * 8.0 / elapsed
    }

    private fun serve(socket: Socket) {
        try {
            val input = DataInputStream(socket.getInputStream())
            while (running && !socket.isClosed) {
                val channel = input.readUnsignedByte()
                val length = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
                val payload = ByteArray(length)
                input.readFully(payload)
                if (quality.drop()) continue
                val delay = quality.delayMs()
                thread(isDaemon = true) {
                    Thread.sleep(delay.toLong())
                    when (channel) {
                        1 -> NativeFirmware.control(payload)
                        3 -> NativeFirmware.speaker(payload)
                        5 -> NativeFirmware.display(payload)
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun send(channel: Int, payload: ByteArray) {
        if (quality.drop()) return
        val delay = quality.delayMs()
        thread(isDaemon = true) {
            Thread.sleep(delay.toLong())
            val socket = client ?: return@thread
            val frame = ByteArray(3 + payload.size)
            frame[0] = channel.toByte()
            frame[1] = (payload.size and 0xFF).toByte()
            frame[2] = ((payload.size shr 8) and 0xFF).toByte()
            payload.copyInto(frame, 3)
            synchronized(socket) {
                runCatching {
                    socket.getOutputStream().write(frame)
                    socket.getOutputStream().flush()
                }
            }
        }
    }

    companion object {
        const val PORT = 17820
    }
}
