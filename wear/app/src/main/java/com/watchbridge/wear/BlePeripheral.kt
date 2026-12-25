package com.watchbridge.wear

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.Handler
import android.os.ParcelUuid
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * The watch acts as a BLE peripheral: it advertises the WatchBridge service and
 * the iPhone app connects to it (iOS can do this in the background).
 * Messages are newline-delimited JSON split into MTU-sized notifications.
 *
 * Battery:
 *  - persisted messages are batched and sent every [BATCH_MS] (immediately in realtime mode)
 *  - advertising runs in balanced mode for [FAST_ADVERTISE_MS] after a disconnect, then low-power
 *  - advertising stops entirely while the iPhone app is subscribed
 *
 * All state is confined to [handler]'s thread.
 */
@SuppressLint("MissingPermission")
class BlePeripheral(
    private val context: Context,
    private val outbox: Outbox,
    private val handler: Handler,
    private val listener: Listener,
) {
    interface Listener {
        fun onCentralConnected(device: BluetoothDevice)
        fun onCentralDisconnected(device: BluetoothDevice)
        fun onCommand(cmd: JSONObject)
        fun onSubscribed()
    }

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private var server: BluetoothGattServer? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private var central: BluetoothDevice? = null
    private var subscribed = false
    private var mtu = 23
    private var sentUpTo = 0L
    private val chunks = ArrayDeque<ByteArray>()
    private var inFlight = false
    private var advertising = false
    private var advertisingFast = false
    private var includeName = true
    private var realtime = false
    private var batchScheduled = false

    private val sendWatchdog = Runnable { inFlight = false; pump() }
    private val batchFlush = Runnable { flushOutbox() }
    private val slowDownAdvertising = Runnable {
        if (advertising && advertisingFast) { stopAdvertising(); startAdvertising(fast = false) }
    }

    fun start() = handler.post {
        if (server != null) return@post
        val adapter = manager.adapter
        if (adapter == null || !adapter.isEnabled) {
            BridgeState.update { it.copy(lastError = "Bluetooth is off") }
            return@post
        }
        val s = manager.openGattServer(context, callback) ?: run {
            BridgeState.update { it.copy(lastError = "Couldn't open Bluetooth GATT server") }
            return@post
        }
        server = s
        val data = BluetoothGattCharacteristic(
            Uuids.DATA,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        ).apply {
            addDescriptor(
                BluetoothGattDescriptor(
                    Uuids.CCCD,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                )
            )
        }
        val cmd = BluetoothGattCharacteristic(
            Uuids.COMMAND,
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        dataChar = data
        BridgeState.update { it.copy(lastError = null) }
        s.addService(BluetoothGattService(Uuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(data)
            addCharacteristic(cmd)
        })
        // Advertising starts once onServiceAdded fires.
    }

    fun stop() = handler.post {
        stopAdvertising()
        server?.close()
        server = null
        dataChar = null
        resetLink()
    }

    /** A persisted outbox entry is ready. Sent in the next batch (or now, in realtime mode). */
    fun send(entry: Outbox.Entry) = handler.post {
        if (!subscribed || entry.id <= sentUpTo) return@post
        if (realtime) flushOutbox()
        else if (!batchScheduled) {
            batchScheduled = true
            handler.postDelayed(batchFlush, BATCH_MS)
        }
    }

    /** Transient message (live heart rate). Dropped if not connected. */
    fun sendEphemeral(line: String) = handler.post { if (subscribed) enqueueLine(line) }

    /** Realtime mode = iPhone app is open: send everything immediately. */
    fun setRealtime(on: Boolean) = handler.post {
        realtime = on
        if (on && subscribed) flushOutbox()
    }

    private fun resetLink() {
        central = null
        subscribed = false
        chunks.clear()
        inFlight = false
        sentUpTo = 0          // anything not acknowledged gets resent next time
        mtu = 23
        batchScheduled = false
        handler.removeCallbacks(sendWatchdog)
        handler.removeCallbacks(batchFlush)
        BridgeState.update { it.copy(iphoneConnected = false, subscribed = false) }
    }

    private fun flushOutbox() {
        handler.removeCallbacks(batchFlush)
        batchScheduled = false
        if (!subscribed) return
        for (e in outbox.snapshot()) if (e.id > sentUpTo) {
            enqueueLine(e.line)
            sentUpTo = e.id
        }
    }

    private fun enqueueLine(line: String) {
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        val size = max(20, mtu - 3)
        var i = 0
        while (i < bytes.size) {
            chunks.addLast(bytes.copyOfRange(i, min(bytes.size, i + size)))
            i += size
        }
        pump()
    }

    private fun pump() {
        if (inFlight || !subscribed) return
        val dev = central ?: return
        val ch = dataChar ?: return
        val s = server ?: return
        val next = chunks.firstOrNull() ?: return
        if (s.notifyCharacteristicChanged(dev, ch, false, next) == BluetoothStatusCodes.SUCCESS) {
            chunks.removeFirst()
            inFlight = true
            handler.postDelayed(sendWatchdog, 1000)
        } else {
            handler.postDelayed({ pump() }, 200)
        }
    }

    private fun startAdvertising(fast: Boolean = true) {
        if (advertising || subscribed || server == null) return
        val adv = manager.adapter?.bluetoothLeAdvertiser ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                if (fast) AdvertiseSettings.ADVERTISE_MODE_BALANCED   // ~250 ms
                else AdvertiseSettings.ADVERTISE_MODE_LOW_POWER       // ~1 s
            )
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(Uuids.SERVICE))
            .setIncludeDeviceName(false)
            .build()
        val scanResponse = AdvertiseData.Builder().setIncludeDeviceName(includeName).build()
        adv.startAdvertising(settings, data, scanResponse, advertiseCallback)
        advertising = true
        advertisingFast = fast
        handler.removeCallbacks(slowDownAdvertising)
        if (fast) handler.postDelayed(slowDownAdvertising, FAST_ADVERTISE_MS)
    }

    private fun stopAdvertising() {
        handler.removeCallbacks(slowDownAdvertising)
        if (!advertising) return
        manager.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        advertising = false
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            handler.post {
                advertising = false
                if (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE && includeName) {
                    includeName = false   // long device name; advertise without it
                    startAdvertising(advertisingFast)
                } else if (errorCode != ADVERTISE_FAILED_ALREADY_STARTED) {
                    BridgeState.update { it.copy(lastError = "Bluetooth advertising failed ($errorCode)") }
                    handler.postDelayed({ startAdvertising(fast = false) }, 30_000)
                }
            }
        }
    }

    private fun onCentralSeen(device: BluetoothDevice) {
        if (central?.address == device.address) return
        central = device
        BridgeState.update { it.copy(iphoneConnected = true) }
        listener.onCentralConnected(device)
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            handler.post { startAdvertising(fast = true) }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            handler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    if (central == null) onCentralSeen(device)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED && device.address == central?.address) {
                    resetLink()
                    listener.onCentralDisconnected(device)
                    startAdvertising(fast = true)
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            handler.post { this@BlePeripheral.mtu = mtu }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            handler.post {
                if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                if (descriptor.uuid != Uuids.CCCD) return@post
                val enabled = value != null && value.isNotEmpty() && (value[0].toInt() and 1) != 0
                if (enabled) {
                    onCentralSeen(device)   // the subscriber is who we notify
                    subscribed = true
                    stopAdvertising()
                    sentUpTo = 0
                    listener.onSubscribed()
                    flushOutbox()
                } else {
                    subscribed = false
                    startAdvertising(fast = true)
                }
                BridgeState.update { it.copy(subscribed = enabled) }
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor,
        ) {
            handler.post {
                val v = if (subscribed) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, v)
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            handler.post {
                if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
                if (characteristic.uuid == Uuids.COMMAND && value != null) {
                    runCatching { JSONObject(String(value, Charsets.UTF_8)) }.getOrNull()?.let(listener::onCommand)
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            handler.post {
                handler.removeCallbacks(sendWatchdog)
                inFlight = false
                pump()
            }
        }
    }

    private companion object {
        const val BATCH_MS = 60_000L
        const val FAST_ADVERTISE_MS = 60_000L
    }
}
