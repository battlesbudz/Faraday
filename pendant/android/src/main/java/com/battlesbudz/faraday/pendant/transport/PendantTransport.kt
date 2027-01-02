package com.battlesbudz.faraday.pendant.transport

/** Byte pipe for the Orbital GATT characteristics. Android BLE and tests share this surface. */
interface PendantTransport {
    val connected: Boolean
    fun setListener(listener: Listener?)
    suspend fun connect()
    suspend fun disconnect()
    suspend fun writeControl(payload: ByteArray)
    suspend fun writeSpeaker(payload: ByteArray)
    suspend fun writeDisplay(payload: ByteArray)
    suspend fun readBattery(): ByteArray
    suspend fun readBench(): ByteArray

    interface Listener {
        fun onControl(payload: ByteArray)
        fun onMic(payload: ByteArray)
        fun onEvent(payload: ByteArray)
        fun onBattery(payload: ByteArray)
        fun onBench(payload: ByteArray)
        fun onDisconnected(reason: String)
    }
}
