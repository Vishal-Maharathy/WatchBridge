package com.watchbridge.wear

import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Foreground service that owns sensors, the BLE link and the ANCS client. */
@OptIn(kotlinx.coroutines.FlowPreview::class)
class BridgeService : LifecycleService(), BlePeripheral.Listener {
    private lateinit var bleThread: HandlerThread
    private lateinit var bleHandler: Handler
    private lateinit var outbox: Outbox
    private lateinit var notifier: WatchNotifier
    private lateinit var ancs: AncsClient
    private lateinit var ble: BlePeripheral
    private lateinit var health: HealthCollector
    private lateinit var contacts: ContactsSync
    private val main = Handler(Looper.getMainLooper())
    private val liveTimeout = Runnable { setLive(false) }

    /** Re-creates the Bluetooth side whenever the radio is toggled. */
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON -> { ble.start(); ancs.start() }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    setLive(false); ble.stop(); ancs.suspend()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        bleThread = HandlerThread("watchbridge-ble").apply { start() }
        bleHandler = Handler(bleThread.looper)
        outbox = Outbox(this)
        notifier = WatchNotifier(this)
        ancs = AncsClient(this, bleHandler, notifier)
        ble = BlePeripheral(this, outbox, bleHandler, this)
        health = HealthCollector(this, ::emit, ::emitLive)
        contacts = ContactsSync(this) { sendHello() }
        if (contacts.storedCount > 0) {
            BridgeState.update { it.copy(contactsStatus = "${contacts.storedCount} contacts from iPhone") }
        }

        MediaControl.sender = { ancs.mediaCommand(it) }
        ble.start()
        ancs.start()
        ContextCompat.registerReceiver(
            this, bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        lifecycleScope.launch {
            runCatching { health.start() }.onFailure { e ->
                BridgeState.update { it.copy(lastError = "Health: ${e.message}") }
            }
        }
        // Keep the Now Playing tile in step with the iPhone.
        lifecycleScope.launch {
            BridgeState.status
                .map { listOf(it.media.title, it.media.playing, it.media.available, it.media.app, it.media.volume) }
                .distinctUntilChanged()
                .debounce(500)
                .collect { MusicTileService.refresh(this@BridgeService) }
        }
        prefs(this).edit().putBoolean(KEY_ENABLED, true).apply()
        BridgeState.update { it.copy(running = true, pending = outbox.size) }
    }

    private fun emit(msg: JSONObject) {
        ble.send(outbox.add(msg))
        BridgeState.update { it.copy(pending = outbox.size) }
    }

    private fun emitLive(msg: JSONObject) {
        ble.sendEphemeral(msg.toString())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                prefs(this).edit().putBoolean(KEY_ENABLED, false).apply()
                stopSelf()
            }
            ACTION_ANCS -> ancs.performAction(
                intent.getIntExtra(EXTRA_UID, 0),
                intent.getIntExtra(EXTRA_ACTION, WatchNotifier.ACTION_NEGATIVE),
            )
        }
        return START_STICKY
    }

    // --- BlePeripheral.Listener (called on the BLE thread) ---

    private var pendingAncs: Runnable? = null

    override fun onCentralConnected(device: BluetoothDevice) {
        // Let a flapping link settle before connecting back for notifications.
        pendingAncs?.let(bleHandler::removeCallbacks)
        pendingAncs = Runnable { ancs.connect(device) }.also { bleHandler.postDelayed(it, 1500) }
    }

    override fun onCentralDisconnected(device: BluetoothDevice) {
        pendingAncs?.let(bleHandler::removeCallbacks)
        pendingAncs = null
        main.post { setLive(false) }
    }

    override fun onCommand(cmd: JSONObject) {
        android.util.Log.i("WB-Bridge", "command $cmd")
        when (cmd.optString("cmd")) {
            "ack" -> {
                outbox.ack(cmd.optLong("id"))
                BridgeState.update { it.copy(pending = outbox.size) }
            }
            "live" -> main.post { setLive(cmd.optBoolean("on")) }
            "contacts" -> contacts.onChunk(cmd)
            "goals" -> main.post { health.setStepGoal(cmd.optInt("steps")) }
        }
    }

    override fun onSubscribed() = sendHello()

    /** Tells the iPhone which contact list the watch has, so it only re-sends on changes. */
    private fun sendHello() {
        ble.sendEphemeral(
            JSONObject().put("t", "hello")
                .put("contacts", contacts.storedHash)
                .put("contactsPerm", contacts.hasPermission())
                .toString()
        )
    }

    /** Live = iPhone app is open: 1 Hz heart rate and no batching. Auto-off as a battery safety net. */
    private fun setLive(on: Boolean) {
        health.setLive(on)
        ble.setRealtime(on)
        main.removeCallbacks(liveTimeout)
        if (on) main.postDelayed(liveTimeout, LIVE_MAX_MS)
    }

    override fun onDestroy() {
        main.removeCallbacks(liveTimeout)
        MediaControl.sender = null
        runCatching { unregisterReceiver(bluetoothReceiver) }
        health.stop()
        ble.stop()
        ancs.release()
        bleThread.quitSafely()
        BridgeState.update { BridgeStatus() }
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = NotificationManagerCompat.from(this)
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(FG_CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("Bridge running").build()
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, FG_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("WatchBridge")
            .setContentText("Syncing with iPhone")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        ServiceCompat.startForeground(this, 1, n, type)
    }

    companion object {
        const val ACTION_STOP = "com.watchbridge.wear.STOP"
        const val ACTION_ANCS = "com.watchbridge.wear.ANCS_ACTION"
        const val EXTRA_UID = "uid"
        const val EXTRA_ACTION = "action"
        const val KEY_ENABLED = "enabled"
        private const val FG_CHANNEL = "bridge"
        private const val LIVE_MAX_MS = 15 * 60_000L

        fun prefs(c: Context) = c.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, BridgeService::class.java))
        fun stop(c: Context) {
            c.startService(Intent(c, BridgeService::class.java).setAction(ACTION_STOP))
        }
    }
}
