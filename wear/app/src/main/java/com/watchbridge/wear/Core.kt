package com.watchbridge.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

object Uuids {
    // WatchBridge custom GATT service (watch = peripheral, iPhone app = central)
    val SERVICE: UUID = UUID.fromString("7a1e0001-5c3b-4f2a-9b8e-2d6f0c9a1b00")
    val DATA: UUID = UUID.fromString("7a1e0002-5c3b-4f2a-9b8e-2d6f0c9a1b00")     // notify: newline-delimited JSON
    val COMMAND: UUID = UUID.fromString("7a1e0003-5c3b-4f2a-9b8e-2d6f0c9a1b00")  // write: JSON commands from iPhone
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // Apple Notification Center Service (iPhone = server, watch = client)
    val ANCS_SERVICE: UUID = UUID.fromString("7905F431-B5CE-4E99-A40F-4B1E122D00D0")
    val ANCS_NOTIFICATION_SOURCE: UUID = UUID.fromString("9FBF120D-6301-42D9-8C58-25E699A21DBD")
    val ANCS_CONTROL_POINT: UUID = UUID.fromString("69D1D8F3-45E1-49A8-9821-9BBDFDAAD9D9")
    val ANCS_DATA_SOURCE: UUID = UUID.fromString("22EAC6E9-24D6-4BB5-BE44-B36ACE7C7BFB")

    // Apple Media Service (iPhone = server): now playing + remote control
    val AMS_SERVICE: UUID = UUID.fromString("89D3502B-0F36-433A-8EF4-C502AD55F8DC")
    val AMS_REMOTE_COMMAND: UUID = UUID.fromString("9B3C81D8-57B1-4A8A-B8DF-0E56F7CA51C2")
    val AMS_ENTITY_UPDATE: UUID = UUID.fromString("2F7CABCE-808D-411F-9A0C-BB92BA96C102")
}

data class HrPoint(val t: Long, val bpm: Int)

/** iPhone now-playing state from the Apple Media Service. */
data class MediaState(
    val available: Boolean = false,
    val app: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val playing: Boolean = false,
    val volume: Float = -1f,
    val duration: Double = 0.0,     // seconds
    val elapsed: Double = 0.0,      // seconds, at [elapsedAt]
    val elapsedAt: Long = 0,
    val commands: Set<Int> = emptySet(),
)

/** Lets the UI send media commands to the service's AMS client. */
object MediaControl {
    const val PLAY = 0; const val PAUSE = 1; const val TOGGLE = 2; const val NEXT = 3
    const val PREVIOUS = 4; const val VOLUME_UP = 5; const val VOLUME_DOWN = 6
    @Volatile var sender: ((Int) -> Unit)? = null
    fun send(command: Int) { sender?.invoke(command) }
}

data class BridgeStatus(
    val running: Boolean = false,
    val iphoneConnected: Boolean = false,
    val subscribed: Boolean = false,
    val ancs: String = "Not connected",
    val heartRate: Int? = null,
    val heartRateAt: Long = 0,
    val liveHr: Boolean = false,
    val stepsToday: Long = 0,
    val stepGoal: Int = 10_000,
    val caloriesToday: Double = 0.0,
    val distanceToday: Double = 0.0,          // meters
    val hrHistory: List<HrPoint> = emptyList(), // ~1 point per minute, last 24 h
    val lastSleepStart: Long? = null,
    val lastSleepEnd: Long? = null,
    val media: MediaState = MediaState(),
    val sleeping: Boolean = false,
    val sleepSource: String = "",
    val lastSleepMinutes: Int? = null,
    val pending: Int = 0,
    val contactsStatus: String = "",
    val lastError: String? = null,
)

/** Process-wide observable state shared by the service and the UI. */
object BridgeState {
    val status = MutableStateFlow(BridgeStatus())
    fun update(f: (BridgeStatus) -> BridgeStatus) = status.update(f)
}

object Permissions {
    val required = arrayOf(
        Manifest.permission.BODY_SENSORS,
        Manifest.permission.ACTIVITY_RECOGNITION,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.POST_NOTIFICATIONS,
    )

    fun granted(c: Context) = required.all {
        ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED
    }
}

internal fun ByteArray.u16le(i: Int) = (this[i].toInt() and 0xFF) or ((this[i + 1].toInt() and 0xFF) shl 8)
internal fun ByteArray.u32le(i: Int) = u16le(i) or (u16le(i + 2) shl 16)
internal fun Int.le32() = byteArrayOf(toByte(), (this shr 8).toByte(), (this shr 16).toByte(), (this shr 24).toByte())
