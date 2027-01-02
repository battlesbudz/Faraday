package com.battlesbudz.faraday.pendant.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.battlesbudz.faraday.pendant.protocol.OrbitalProtocol
import com.battlesbudz.faraday.pendant.transport.PendantTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/** Android GATT central for one Orbital pendant. */
@SuppressLint("MissingPermission")
class AndroidBleTransport(
    context: Context,
    private val address: String? = null,
) : PendantTransport {
    private val app = context.applicationContext
    private val adapter: BluetoothAdapter =
        requireNotNull(app.getSystemService(BluetoothManager::class.java).adapter) { "Bluetooth is not available." }
    override var connected: Boolean = false
        private set
    private var listener: PendantTransport.Listener? = null
    private var gatt: BluetoothGatt? = null
    private var connectWait: CompletableDeferred<Unit>? = null
    private val writes = ConcurrentLinkedQueue<Pair<UUID, ByteArray>>()

    override fun setListener(listener: PendantTransport.Listener?) {
        this.listener = listener
    }

    override suspend fun connect() {
        val device = findDevice()
        val ready = CompletableDeferred<Unit>()
        connectWait = ready
        gatt = device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE)
        withTimeout(15_000) { ready.await() }
        connected = true
        gatt?.requestMtu(517)
        gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        if (Build.VERSION.SDK_INT >= 26) {
            gatt?.setPreferredPhy(
                BluetoothDevice.PHY_LE_2M_MASK,
                BluetoothDevice.PHY_LE_2M_MASK,
                BluetoothDevice.PHY_OPTION_NO_PREFERRED,
            )
        }
        enableNotifications()
    }

    override suspend fun disconnect() {
        connected = false
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    override suspend fun writeControl(payload: ByteArray) = write(OrbitalProtocol.CONTROL, payload, false)
    override suspend fun writeSpeaker(payload: ByteArray) = write(OrbitalProtocol.SPEAKER, payload, true)
    override suspend fun writeDisplay(payload: ByteArray) = write(OrbitalProtocol.DISPLAY, payload, false)

    override suspend fun readBattery(): ByteArray = read(OrbitalProtocol.BATTERY)
    override suspend fun readBench(): ByteArray = read(OrbitalProtocol.BENCH)

    private suspend fun findDevice(): BluetoothDevice {
        address?.let { return adapter.getRemoteDevice(it) }
        val found = CompletableDeferred<BluetoothDevice>()
        val scanner = adapter.bluetoothLeScanner ?: error("BLE scanner is unavailable.")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.device.name ?: result.scanRecord?.deviceName.orEmpty()
                if (name.startsWith(OrbitalProtocol.ADVERTISED_NAME_PREFIX) ||
                    result.scanRecord?.serviceUuids?.contains(ParcelUuid(OrbitalProtocol.SERVICE)) == true
                ) {
                    found.complete(result.device)
                }
            }
        }
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(OrbitalProtocol.SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            callback,
        )
        return try {
            withTimeout(12_000) { found.await() }
        } finally {
            scanner.stopScan(callback)
        }
    }

    private suspend fun enableNotifications() {
        listOf(OrbitalProtocol.CONTROL, OrbitalProtocol.MIC, OrbitalProtocol.EVENT, OrbitalProtocol.BATTERY, OrbitalProtocol.BENCH)
            .forEach { uuid ->
                val characteristic = characteristic(uuid)
                gatt?.setCharacteristicNotification(characteristic, true)
                val cccd = characteristic.getDescriptor(OrbitalProtocol.CCCD)
                if (cccd != null) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        gatt?.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        gatt?.writeDescriptor(cccd)
                    }
                    delay(40)
                }
            }
    }

    private fun write(uuid: UUID, payload: ByteArray, noResponse: Boolean) {
        val characteristic = characteristic(uuid)
        val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        if (Build.VERSION.SDK_INT >= 33) {
            gatt?.writeCharacteristic(characteristic, payload, type)
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = payload
            characteristic.writeType = type
            @Suppress("DEPRECATION")
            gatt?.writeCharacteristic(characteristic)
        }
    }

    private suspend fun read(uuid: UUID): ByteArray {
        val pending = CompletableDeferred<ByteArray>()
        readWait = uuid to pending
        gatt?.readCharacteristic(characteristic(uuid))
        return withTimeout(3_000) { pending.await() }
    }

    private var readWait: Pair<UUID, CompletableDeferred<ByteArray>>? = null

    private fun characteristic(uuid: UUID): BluetoothGattCharacteristic {
        val service = gatt?.getService(OrbitalProtocol.SERVICE) ?: error("Orbital service is missing.")
        return service.getCharacteristic(uuid) ?: error("Characteristic $uuid is missing.")
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false
                connectWait?.completeExceptionally(IllegalStateException("Pendant disconnected during connect."))
                listener?.onDisconnected("gatt status $status")
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) connectWait?.complete(Unit)
            else connectWait?.completeExceptionally(IllegalStateException("Service discovery failed: $status"))
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            dispatch(characteristic.uuid, value)
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            dispatch(characteristic.uuid, characteristic.value ?: return)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            val wait = readWait
            if (wait != null && wait.first == characteristic.uuid) {
                if (status == BluetoothGatt.GATT_SUCCESS) wait.second.complete(value)
                else wait.second.completeExceptionally(IllegalStateException("Read failed: $status"))
            }
        }
    }

    private fun dispatch(uuid: UUID, value: ByteArray) {
        when (uuid) {
            OrbitalProtocol.CONTROL -> listener?.onControl(value)
            OrbitalProtocol.MIC -> listener?.onMic(value)
            OrbitalProtocol.EVENT -> listener?.onEvent(value)
            OrbitalProtocol.BATTERY -> listener?.onBattery(value)
            OrbitalProtocol.BENCH -> listener?.onBench(value)
        }
    }
}
