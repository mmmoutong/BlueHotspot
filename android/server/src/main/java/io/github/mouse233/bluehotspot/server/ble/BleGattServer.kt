package io.github.mouse233.bluehotspot.server.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelUuid
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.mouse233.bluehotspot.server.battery.BatteryLevelProvider
import io.github.mouse233.bluehotspot.server.tethering.TetheringController
import io.github.mouse233.bluehotspot.server.tethering.TetheringState
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface BlePeripheralState {
    data object Stopped : BlePeripheralState
    data object Advertising : BlePeripheralState
    data class Failed(val reason: String) : BlePeripheralState
}

data class BleConnectedDevice(
    val address: String,
    val name: String,
)

/** Android BLE peripheral for the deliberately small, hotspot-only v1 API. */
@SuppressLint("MissingPermission")
internal class BleGattServer(
    private val context: Context,
    private val tethering: TetheringController,
    private val battery: BatteryLevelProvider,
) {
    private companion object {
        const val DEVICE_INFO_TEXT = "BlueHotspot/1"
        const val ATT_OVERHEAD = 3
        const val DEFAULT_ATT_MTU = 23
        const val MAX_CHUNK = 180
        const val MAX_QUEUED_NOTIFICATIONS = 128
    }

    private data class Notification(val device: BluetoothDevice, val value: ByteArray)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<BlePeripheralState>(BlePeripheralState.Stopped)
    val state: StateFlow<BlePeripheralState> = _state.asStateFlow()

    private val _connectedDevices = MutableStateFlow<List<BleConnectedDevice>>(emptyList())
    val connectedDevices: StateFlow<List<BleConnectedDevice>> = _connectedDevices.asStateFlow()

    private val decoders = mutableMapOf<String, BleFrameDecoder>()
    private val connectedDevicesByAddress = mutableMapOf<String, BluetoothDevice>()
    private val subscribedDevices = mutableSetOf<String>()
    private val mtuByAddress = mutableMapOf<String, Int>()
    private val notifications = ArrayDeque<Notification>()
    private var notificationInFlight: Notification? = null
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var stateJobStarted = false

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            synchronized(decoders) {
                if (server == null) return
                if (newState == BluetoothGatt.STATE_CONNECTED) {
                    decoders[device.address] = BleFrameDecoder()
                    connectedDevicesByAddress[device.address] = device
                } else {
                    decoders.remove(device.address)
                    connectedDevicesByAddress.remove(device.address)
                    mtuByAddress.remove(device.address)
                    clearNotificationsLocked(device.address)
                    if (notificationInFlight?.device?.address == device.address) {
                        notificationInFlight = null
                        sendNextNotificationLocked()
                    }
                }
                publishConnectedDevicesLocked()
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            synchronized(decoders) {
                if (device.address in connectedDevicesByAddress) mtuByAddress[device.address] = mtu
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            synchronized(decoders) {
                if (notificationInFlight?.device?.address != device.address) return
                notificationInFlight = null
                if (status != BluetoothGatt.GATT_SUCCESS) cancelNotificationStreamLocked(device)
                sendNextNotificationLocked()
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (characteristic.uuid != BleUuids.DEVICE_INFO) {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
                return
            }
            val value = DEVICE_INFO_TEXT.toByteArray(Charsets.UTF_8)
            if (offset > value.size) {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
            } else {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value.copyOfRange(offset, value.size))
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            if (responseNeeded) {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            }
            if (preparedWrite || offset != 0 || characteristic.uuid != BleUuids.COMMAND) return
            try {
                val decoder = synchronized(decoders) {
                    decoders.getOrPut(device.address) { BleFrameDecoder() }
                }
                decoder.append(value).forEach { frame -> handleFrame(device, frame) }
            } catch (error: BleProtocolException) {
                send(device, BleFrame(BleMessage.ERROR, UUID.randomUUID(), "INVALID_MESSAGE"))
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            if (descriptor.uuid != BleUuids.CLIENT_CONFIG || preparedWrite || offset != 0) {
                if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, 0, null)
                return
            }
            val enabled = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            synchronized(decoders) {
                if (enabled) subscribedDevices.add(device.address) else clearNotificationsLocked(device.address)
            }
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }
    }

    fun start() {
        if (server != null) return
        if (!hasBluetoothPermissions()) {
            _state.value = BlePeripheralState.Failed("Bluetooth permission is required")
            return
        }
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            _state.value = BlePeripheralState.Failed("Bluetooth is unavailable")
            return
        }
        val localServer = manager.openGattServer(context, gattCallback)
        if (localServer == null) {
            _state.value = BlePeripheralState.Failed("Unable to open GATT server")
            return
        }
        val service = BluetoothGattService(BleUuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val encryptedRead = BluetoothGattCharacteristic(
            BleUuids.DEVICE_INFO,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
        )
        val encryptedCommand = BluetoothGattCharacteristic(
            BleUuids.COMMAND,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
        )
        val encryptedEvent = BluetoothGattCharacteristic(
            BleUuids.EVENT,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
        )
        encryptedEvent.addDescriptor(
            BluetoothGattDescriptor(
                BleUuids.CLIENT_CONFIG,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED,
            ),
        )
        val encryptedPairing = BluetoothGattCharacteristic(
            BleUuids.PAIRING,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED or BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
        )
        service.addCharacteristic(encryptedRead)
        service.addCharacteristic(encryptedCommand)
        service.addCharacteristic(encryptedEvent)
        service.addCharacteristic(encryptedPairing)
        if (!localServer.addService(service)) {
            localServer.close()
            _state.value = BlePeripheralState.Failed("Unable to add GATT service")
            return
        }
        synchronized(decoders) { server = localServer }
        advertiser = adapter.bluetoothLeAdvertiser
        val localAdvertiser = advertiser
        if (localAdvertiser == null) {
            stop()
            _state.value = BlePeripheralState.Failed("BLE advertising is unavailable")
            return
        }
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                if (advertiseCallback === this) {
                    _state.value = BlePeripheralState.Advertising
                }
            }

            override fun onStartFailure(errorCode: Int) {
                if (advertiseCallback !== this) return
                failAdvertising("BLE advertising failed: $errorCode")
            }
        }
        advertiseCallback = callback
        runCatching {
            localAdvertiser.startAdvertising(
                AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setConnectable(true)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .build(),
                AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .addServiceUuid(ParcelUuid(BleUuids.SERVICE))
                    .build(),
                callback,
            )
        }.onFailure { error ->
            failAdvertising("Unable to start BLE advertising: ${error.message ?: error.javaClass.simpleName}")
            return
        }
        if (!stateJobStarted) {
            stateJobStarted = true
            scope.launch {
                tethering.state.collect { current -> broadcastState(current) }
            }
        }
    }

    fun stop() {
        val previousCallback = advertiseCallback
        advertiseCallback = null
        // While Bluetooth is turning off, the advertiser throws because the adapter is no
        // longer on; advertising is already ending, so the server can still be torn down.
        if (previousCallback != null && hasBluetoothPermissions()) {
            runCatching { advertiser?.stopAdvertising(previousCallback) }
        }
        advertiser = null
        val previousServer = synchronized(decoders) {
            val current = server
            server = null
            decoders.clear()
            connectedDevicesByAddress.clear()
            subscribedDevices.clear()
            mtuByAddress.clear()
            notifications.clear()
            notificationInFlight = null
            publishConnectedDevicesLocked()
            current
        }
        runCatching { previousServer?.close() }
        _state.value = BlePeripheralState.Stopped
    }

    private fun failAdvertising(reason: String) {
        stop()
        _state.value = BlePeripheralState.Failed(reason)
    }

    private fun handleFrame(device: BluetoothDevice, frame: BleFrame) {
        when (frame.type) {
            BleMessage.HELLO -> send(device, frame.copy(type = BleMessage.HELLO_ACK, payload = "v1"))
            BleMessage.GET_STATUS -> sendStatus(device, frame.requestId, tethering.state.value)
            BleMessage.PING -> send(device, frame.copy(type = BleMessage.PONG))
            BleMessage.GET_BATTERY -> sendBattery(device, frame.requestId)
            BleMessage.START_HOTSPOT -> {
                send(device, frame.copy(type = BleMessage.HOTSPOT_STARTING))
                tethering.start()
            }
            BleMessage.STOP_HOTSPOT -> {
                tethering.stop()
            }
            else -> send(device, BleFrame(BleMessage.ERROR, frame.requestId, "UNKNOWN_REQUEST"))
        }
    }

    private fun broadcastState(state: TetheringState) {
        val event = when (state) {
            TetheringState.Starting -> BleMessage.HOTSPOT_STARTING
            TetheringState.Active -> BleMessage.HOTSPOT_READY
            TetheringState.ExternalActive -> BleMessage.HOTSPOT_READY
            TetheringState.Stopping -> BleMessage.STATUS
            TetheringState.Idle -> BleMessage.HOTSPOT_STOPPED
            TetheringState.Unsupported -> BleMessage.ERROR
            is TetheringState.Failed -> BleMessage.HOTSPOT_FAILED
        }
        val payload = when (state) {
            TetheringState.Starting -> "STARTING"
            TetheringState.Active -> "ACTIVE"
            TetheringState.ExternalActive -> "ACTIVE"
            TetheringState.Stopping -> "STOPPING"
            TetheringState.Idle -> "IDLE"
            TetheringState.Unsupported -> "TETHERING_UNSUPPORTED"
            is TetheringState.Failed -> "FAILED"
        }
        val frame = BleFrame(event, UUID.randomUUID(), payload)
        synchronized(decoders) {
            subscribedDevices.toList().forEach { address ->
                connectedDevicesByAddress[address]?.let { send(it, frame) }
            }
        }
    }

    private fun publishConnectedDevicesLocked() {
        _connectedDevices.value = connectedDevicesByAddress.values
            .map { device ->
                BleConnectedDevice(
                    address = device.address,
                    name = device.name ?: "Unknown BLE controller",
                )
            }
            .sortedBy { it.name.lowercase() }
    }

    private fun sendBattery(device: BluetoothDevice, requestId: UUID) {
        val level = battery.read()
        val frame = if (level == null) {
            BleFrame(BleMessage.ERROR, requestId, "BATTERY_UNAVAILABLE")
        } else {
            BleFrame(BleMessage.BATTERY, requestId, level.coerceIn(0, 100).toString())
        }
        send(device, frame)
    }

    private fun sendStatus(device: BluetoothDevice, requestId: UUID, state: TetheringState) {
        val payload = when (state) {
            TetheringState.Idle -> "IDLE"
            TetheringState.Starting -> "STARTING"
            TetheringState.Active -> "ACTIVE"
            TetheringState.ExternalActive -> "ACTIVE"
            TetheringState.Stopping -> "STOPPING"
            TetheringState.Unsupported -> "UNSUPPORTED"
            is TetheringState.Failed -> "FAILED"
        }
        send(device, BleFrame(BleMessage.STATUS, requestId, payload))
    }

    private fun send(device: BluetoothDevice, frame: BleFrame) {
        synchronized(decoders) {
            if (device.address !in subscribedDevices) return
            val value = BleFrameCodec.encode(frame)
            val mtu = mtuByAddress[device.address] ?: DEFAULT_ATT_MTU
            val chunkSize = (mtu - ATT_OVERHEAD).coerceIn(DEFAULT_ATT_MTU - ATT_OVERHEAD, MAX_CHUNK)
            val chunkCount = (value.size + chunkSize - 1) / chunkSize
            if (notifications.size + chunkCount > MAX_QUEUED_NOTIFICATIONS) {
                cancelNotificationStreamLocked(device)
                return
            }
            for (offset in value.indices step chunkSize) {
                val end = minOf(offset + chunkSize, value.size)
                notifications.addLast(Notification(device, value.copyOfRange(offset, end)))
            }
            sendNextNotificationLocked()
        }
    }

    private fun sendNextNotificationLocked() {
        if (notificationInFlight != null || !hasBluetoothPermissions()) return
        val localServer = server ?: return
        val characteristic = localServer.getService(BleUuids.SERVICE)?.getCharacteristic(BleUuids.EVENT) ?: return
        while (notifications.isNotEmpty()) {
            val next = notifications.removeFirst()
            val result = localServer.notifyCharacteristicChanged(next.device, characteristic, false, next.value)
            if (result == BluetoothStatusCodes.SUCCESS) {
                notificationInFlight = next
                return
            }
            cancelNotificationStreamLocked(next.device)
        }
    }

    private fun clearNotificationsLocked(address: String) {
        subscribedDevices.remove(address)
        notifications.removeAll { it.device.address == address }
    }

    private fun cancelNotificationStreamLocked(device: BluetoothDevice) {
        clearNotificationsLocked(device.address)
        // A partial frame cannot be recovered on the receiver's current stream.
        if (hasBluetoothPermissions()) server?.cancelConnection(device)
    }

    private fun hasBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
    }
}
