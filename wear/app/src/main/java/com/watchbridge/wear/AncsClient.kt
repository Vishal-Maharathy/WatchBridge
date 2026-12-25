package com.watchbridge.wear

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.ByteArrayOutputStream

/**
 * Apple Notification Center Service client.
 *
 * Once the iPhone app connects to the watch, the watch connects *back* to the
 * iPhone as a GATT client and subscribes to ANCS. iOS then asks the user to
 * pair (once), after which every iPhone notification is mirrored to the watch.
 * Spec: https://developer.apple.com/library/archive/documentation/CoreBluetooth/Reference/AppleNotificationCenterServiceSpecification/
 */
@SuppressLint("MissingPermission")
class AncsClient(
    private val context: Context,
    private val handler: Handler,
    private val notifier: WatchNotifier,
) {
    private sealed interface Request
    private data class Pending(val uid: Int, val flags: Int, val category: Int) : Request
    private data class AppName(val appId: String) : Request
    private data class Ready(val p: Pending, val appId: String, val title: String, val message: String)

    /** Display names reported by the iPhone ("net.whatsapp.WhatsApp" → "WhatsApp"), persisted. */
    private val appNames = HashMap<String, String>()
    /** Notifications waiting for their app's display name. */
    private val waitingForName = HashMap<String, MutableList<Ready>>()

    private var device: BluetoothDevice? = null
    private var gatt: BluetoothGatt? = null
    private var controlPoint: BluetoothGattCharacteristic? = null
    private var notificationSource: BluetoothGattCharacteristic? = null
    private var dataSource: BluetoothGattCharacteristic? = null
    private var amsRemote: BluetoothGattCharacteristic? = null
    private var amsEntity: BluetoothGattCharacteristic? = null
    private var authRetries = 0
    private var active = false
    private var linkUp = false
    private val prefs = context.getSharedPreferences("ancs", Context.MODE_PRIVATE)
    private val reconnect = Runnable { reconnectBonded() }
    private var directAttempts = 0
    /** Android occasionally never reports a direct connect (e.g. racing a reconnect); retry. */
    private val connectWatchdog = Runnable {
        val d = device ?: return@Runnable
        if (active || directAttempts >= 5) return@Runnable
        closeInternal()
        setState("Retrying…")
        connectDirect(d)
    }

    // Android allows one outstanding GATT operation at a time, so serialize them.
    private val ops = ArrayDeque<() -> Unit>()
    private var opBusy = false
    private val opTimeout = Runnable { opDone() }

    // One "get notification attributes" request at a time; responses may span packets.
    private val requests = ArrayDeque<Request>()
    private var inFlight: Request? = null
    private val buffer = ByteArrayOutputStream()
    private val requestTimeout = Runnable {
        (inFlight as? AppName)?.let { flushWaiting(it.appId, null) }   // show with a fallback name
        inFlight = null
        buffer.reset()
        nextRequest()
    }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val d = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                ?: return
            val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
            handler.post {
                if (d.address != device?.address) return@post
                when (state) {
                    BluetoothDevice.BOND_BONDED -> {
                        setState("Paired – subscribing…")
                        handler.postDelayed({ subscribe() }, 500)
                    }
                    BluetoothDevice.BOND_NONE -> setState("Not paired – accept the pairing prompt on your iPhone")
                }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            context, bondReceiver,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    /**
     * Start watching for the paired iPhone. Uses autoConnect, which makes the Bluetooth
     * controller reconnect in the background (low duty cycle) whenever the iPhone comes
     * back in range – even if the iOS app isn't running – so notifications keep working.
     */
    fun start() = handler.post { reconnectBonded() }

    /** Bluetooth turned off. */
    fun suspend() = handler.post {
        handler.removeCallbacks(reconnect)
        handler.removeCallbacks(connectWatchdog)
        closeInternal()
        setState("Bluetooth off")
    }

    private fun reconnectBonded() {
        if (gatt != null) return
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter ?: return
        if (!adapter.isEnabled) return
        val addr = prefs.getString("address", null) ?: return
        val name = prefs.getString("name", null)
        val dev = adapter.bondedDevices.firstOrNull { it.address == addr }
            ?: adapter.bondedDevices.firstOrNull { name != null && it.name == name }
            ?: return
        device = dev
        setState("Waiting for iPhone…")
        gatt = dev.connectGatt(context, true, callback, BluetoothDevice.TRANSPORT_LE)
    }

    /** The iPhone app connected to our GATT server – connect back for ANCS right away. */
    fun connect(dev: BluetoothDevice) = handler.post {
        // A pending autoConnect never completes over an already-existing link, so
        // replace it with a direct connect (which completes immediately).
        if (active) return@post
        if (gatt != null && linkUp) return@post   // already connected, discovery in progress (watchdog covers stalls)
        handler.removeCallbacks(reconnect)
        closeInternal()
        authRetries = 0
        directAttempts = 0
        setState("Connecting…")
        connectDirect(dev)
    }

    private fun connectDirect(dev: BluetoothDevice) {
        device = dev
        directAttempts++
        gatt = dev.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        handler.removeCallbacks(connectWatchdog)
        handler.postDelayed(connectWatchdog, 10_000L * directAttempts)
    }

    fun release() = handler.post {
        handler.removeCallbacks(reconnect)
        handler.removeCallbacks(connectWatchdog)
        closeInternal()
        runCatching { context.unregisterReceiver(bondReceiver) }
    }

    /** actionId: 0 = positive (e.g. answer call), 1 = negative (dismiss / decline). */
    fun performAction(uid: Int, actionId: Int) = handler.post {
        val cp = controlPoint ?: return@post
        write(cp, byteArrayOf(CMD_PERFORM_ACTION) + uid.le32() + byteArrayOf(actionId.toByte()))
    }

    private fun setState(s: String) = BridgeState.update { it.copy(ancs = s) }

    private fun closeInternal() {
        active = false
        linkUp = false
        gatt?.close()
        gatt = null
        controlPoint = null; notificationSource = null; dataSource = null
        amsRemote = null; amsEntity = null
        BridgeState.update { it.copy(media = MediaState()) }
        ops.clear(); opBusy = false
        handler.removeCallbacks(opTimeout)
        handler.removeCallbacks(requestTimeout)
        requests.clear(); inFlight = null; buffer.reset()
        waitingForName.keys.toList().forEach { flushWaiting(it, null) }
    }

    private fun subscribe() {
        val ds = dataSource ?: return
        val ns = notificationSource ?: return
        enableNotifications(ds)   // data source first, so no attribute responses are missed
        enableNotifications(ns)
        subscribeMedia()
    }

    // --- Apple Media Service -----------------------------------------------

    private fun subscribeMedia() {
        val remote = amsRemote ?: return
        val entity = amsEntity ?: return
        enableNotifications(remote)    // → list of commands the current player supports
        enableNotifications(entity)
        // Register for player + track attributes (iOS then pushes changes).
        write(entity, byteArrayOf(AMS_ENTITY_PLAYER, 0, 1, 2))      // name, playback info, volume
        write(entity, byteArrayOf(AMS_ENTITY_TRACK, 0, 1, 2, 3))    // artist, album, title, duration
    }

    /** Media button pressed in the watch UI. */
    fun mediaCommand(command: Int) = handler.post {
        val remote = amsRemote ?: return@post
        write(remote, byteArrayOf(command.toByte()))
    }

    private fun onMediaCommands(v: ByteArray) {
        val cmds = v.map { it.toInt() and 0xFF }.toSet()
        BridgeState.update { it.copy(media = it.media.copy(available = true, commands = cmds)) }
    }

    /** Entity update: entityId, attributeId, flags, UTF-8 value. */
    private fun onMediaUpdate(v: ByteArray) {
        if (v.size < 3) return
        val entity = v[0]
        val attr = v[1].toInt()
        val value = String(v, 3, v.size - 3, Charsets.UTF_8)
        BridgeState.update { st ->
            val m = st.media.copy(available = true)
            st.copy(media = when (entity) {
                AMS_ENTITY_PLAYER -> when (attr) {
                    0 -> m.copy(app = value)
                    1 -> {  // "state,rate,elapsed" – state 1 = playing
                        val parts = value.split(',')
                        m.copy(
                            playing = parts.getOrNull(0)?.trim() == "1",
                            elapsed = parts.getOrNull(2)?.toDoubleOrNull() ?: m.elapsed,
                            elapsedAt = System.currentTimeMillis(),
                        )
                    }
                    2 -> m.copy(volume = value.toFloatOrNull() ?: m.volume)
                    else -> m
                }
                AMS_ENTITY_TRACK -> when (attr) {
                    0 -> m.copy(artist = value)
                    1 -> m.copy(album = value)
                    2 -> m.copy(title = value)
                    3 -> m.copy(duration = value.toDoubleOrNull() ?: 0.0)
                    else -> m
                }
                else -> m
            })
        }
    }

    // --- GATT op queue -------------------------------------------------------

    private fun enqueue(op: () -> Unit) {
        ops.addLast(op)
        if (!opBusy) runNext()
    }

    private fun runNext() {
        val op = ops.removeFirstOrNull() ?: return
        opBusy = true
        handler.postDelayed(opTimeout, 5000)
        op()
    }

    private fun opDone() {
        handler.removeCallbacks(opTimeout)
        opBusy = false
        runNext()
    }

    private fun enableNotifications(ch: BluetoothGattCharacteristic) = enqueue {
        val g = gatt ?: return@enqueue opDone()
        val d = ch.getDescriptor(Uuids.CCCD) ?: return@enqueue opDone()
        g.setCharacteristicNotification(ch, true)
        val r = g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        if (r != BluetoothStatusCodes.SUCCESS) opDone()
    }

    private fun write(ch: BluetoothGattCharacteristic, value: ByteArray) = enqueue {
        val g = gatt ?: return@enqueue opDone()
        val r = g.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        if (r != BluetoothStatusCodes.SUCCESS) opDone()
    }

    // --- ANCS protocol -------------------------------------------------------

    private fun onNotificationSource(v: ByteArray) {
        if (v.size < 8) return
        val event = v[0].toInt()
        val flags = v[1].toInt() and 0xFF
        val category = v[2].toInt() and 0xFF
        val uid = v.u32le(4)
        when (event) {
            EVENT_ADDED -> if (flags and FLAG_PRE_EXISTING == 0) {
                requests.addLast(Pending(uid, flags, category))
                nextRequest()
            }
            EVENT_REMOVED -> notifier.cancel(uid)
        }
    }

    private fun nextRequest() {
        if (inFlight != null) return
        val cp = controlPoint ?: return
        val r = requests.removeFirstOrNull() ?: return
        inFlight = r
        buffer.reset()
        val cmd = when (r) {
            is Pending -> byteArrayOf(CMD_GET_ATTRS) + r.uid.le32() + byteArrayOf(
                ATTR_APP_ID,
                ATTR_TITLE, 64, 0,                 // max 64 bytes
                ATTR_MESSAGE, 0xF4.toByte(), 0x01, // max 500 bytes
            )
            is AppName -> byteArrayOf(CMD_GET_APP_ATTRS) + r.appId.toByteArray(Charsets.UTF_8) +
                byteArrayOf(0, APP_ATTR_DISPLAY_NAME)
        }
        write(cp, cmd)
        handler.postDelayed(requestTimeout, 5000)
    }

    private fun onDataSource(v: ByteArray) {
        buffer.write(v)
        val b = buffer.toByteArray()
        if (b.isEmpty()) return
        when (b[0]) {
            CMD_GET_ATTRS -> parseNotificationAttrs(b)
            CMD_GET_APP_ATTRS -> parseAppAttrs(b)
            else -> buffer.reset()
        }
    }

    /** Response: cmd, uid(4), then 3 × (attrId, len16, value). May span several packets. */
    private fun parseNotificationAttrs(b: ByteArray) {
        if (b.size < 5) return
        val uid = b.u32le(1)
        val attrs = readAttrs(b, 5, 3) ?: return   // wait for more packets
        val r = inFlight as? Pending
        completeRequest()
        if (r == null || r.uid != uid) return
        val appId = attrs[ATTR_APP_ID.toInt()].orEmpty()
        val ready = Ready(r, appId, attrs[ATTR_TITLE.toInt()].orEmpty(), attrs[ATTR_MESSAGE.toInt()].orEmpty())
        val name = appNames[appId] ?: prefs.getString("name:$appId", null)?.also { appNames[appId] = it }
        if (appId.isBlank() || name != null) {
            show(ready, name)
        } else {
            // Ask the iPhone for the app's display name first (once per app).
            val list = waitingForName.getOrPut(appId) { mutableListOf() }
            list += ready
            if (list.size == 1) requests.addFirst(AppName(appId))
        }
        nextRequest()
    }

    /** Response: cmd, appId (NUL-terminated), then (attrId, len16, value). */
    private fun parseAppAttrs(b: ByteArray) {
        val nul = b.indexOf(0, from = 1)
        if (nul < 0) return
        val appId = String(b, 1, nul - 1, Charsets.UTF_8)
        val attrs = readAttrs(b, nul + 1, 1) ?: return
        completeRequest()
        val name = attrs[APP_ATTR_DISPLAY_NAME.toInt()]?.takeIf { it.isNotBlank() }
        if (name != null) {
            appNames[appId] = name
            prefs.edit().putString("name:$appId", name).apply()
        }
        flushWaiting(appId, name)
        nextRequest()
    }

    private fun readAttrs(b: ByteArray, start: Int, count: Int): Map<Int, String>? {
        val attrs = HashMap<Int, String>()
        var pos = start
        repeat(count) {
            if (pos + 3 > b.size) return null
            val id = b[pos].toInt()
            val len = b.u16le(pos + 1)
            if (pos + 3 + len > b.size) return null
            attrs[id] = String(b, pos + 3, len, Charsets.UTF_8)
            pos += 3 + len
        }
        return attrs
    }

    private fun completeRequest() {
        handler.removeCallbacks(requestTimeout)
        inFlight = null
        buffer.reset()
    }

    private fun flushWaiting(appId: String, name: String?) {
        waitingForName.remove(appId)?.forEach { show(it, name) }
    }

    private fun show(r: Ready, appName: String?) = notifier.show(
        uid = r.p.uid, flags = r.p.flags, category = r.p.category,
        appId = r.appId, appName = appName, title = r.title, message = r.message,
    )

    private fun ByteArray.indexOf(value: Byte, from: Int): Int {
        for (i in from until size) if (this[i] == value) return i
        return -1
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (g != gatt) return@post
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        linkUp = true
                        setState("Discovering…")
                        g.discoverServices()
                        handler.removeCallbacks(connectWatchdog)
                        handler.postDelayed(connectWatchdog, 15_000L * (directAttempts + 1))
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        closeInternal()
                        setState("Not connected")
                        handler.removeCallbacks(reconnect)
                        handler.postDelayed(reconnect, 3000)
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (g != gatt) return@post
                val svc = g.getService(Uuids.ANCS_SERVICE)
                if (svc == null) { setState("iPhone notification service not found"); return@post }
                controlPoint = svc.getCharacteristic(Uuids.ANCS_CONTROL_POINT)
                notificationSource = svc.getCharacteristic(Uuids.ANCS_NOTIFICATION_SOURCE)
                dataSource = svc.getCharacteristic(Uuids.ANCS_DATA_SOURCE)
                g.getService(Uuids.AMS_SERVICE)?.let { ams ->
                    amsRemote = ams.getCharacteristic(Uuids.AMS_REMOTE_COMMAND)
                    amsEntity = ams.getCharacteristic(Uuids.AMS_ENTITY_UPDATE)
                }
                setState("Subscribing…")
                subscribe()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post {
                when (status) {
                    BluetoothGatt.GATT_SUCCESS -> {
                        if (d.characteristic.uuid == Uuids.ANCS_NOTIFICATION_SOURCE) {
                            active = true
                            handler.removeCallbacks(connectWatchdog)
                            setState("Active")
                            device?.let { prefs.edit().putString("address", it.address).putString("name", it.name).apply() }
                            // ~100 ms interval with slave latency: big radio saving, still instant for notifications.
                            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
                        }
                        opDone()
                    }
                    BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION,
                    BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION, GATT_AUTH_FAIL -> {
                        // ANCS requires an encrypted (bonded) link → trigger pairing.
                        ops.clear(); opDone()
                        val dev = device ?: return@post
                        setState("Pairing – accept the prompt on your iPhone")
                        if (dev.bondState == BluetoothDevice.BOND_NONE) dev.createBond()
                        else if (dev.bondState == BluetoothDevice.BOND_BONDED && authRetries++ < 3) {
                            handler.postDelayed({ subscribe() }, 2000)
                        }
                    }
                    else -> { setState("Subscribe failed ($status)"); opDone() }
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post {
                if (status != BluetoothGatt.GATT_SUCCESS && inFlight != null) {
                    handler.removeCallbacks(requestTimeout)
                    inFlight = null
                    buffer.reset()
                    handler.post { nextRequest() }
                }
                opDone()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf()
            handler.post {
                when (c.uuid) {
                    Uuids.ANCS_NOTIFICATION_SOURCE -> onNotificationSource(copy)
                    Uuids.ANCS_DATA_SOURCE -> onDataSource(copy)
                    Uuids.AMS_REMOTE_COMMAND -> onMediaCommands(copy)
                    Uuids.AMS_ENTITY_UPDATE -> onMediaUpdate(copy)
                }
            }
        }
    }

    private companion object {
        const val CMD_GET_ATTRS: Byte = 0
        const val CMD_GET_APP_ATTRS: Byte = 1
        const val CMD_PERFORM_ACTION: Byte = 2
        const val APP_ATTR_DISPLAY_NAME: Byte = 0
        const val ATTR_APP_ID: Byte = 0
        const val ATTR_TITLE: Byte = 1
        const val ATTR_MESSAGE: Byte = 3
        const val EVENT_ADDED = 0
        const val EVENT_REMOVED = 2
        const val FLAG_PRE_EXISTING = 0x04
        const val GATT_AUTH_FAIL = 0x89
        const val AMS_ENTITY_PLAYER: Byte = 0
        const val AMS_ENTITY_TRACK: Byte = 2
    }
}
