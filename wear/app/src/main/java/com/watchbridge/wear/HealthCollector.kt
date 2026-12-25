package com.watchbridge.wear

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.health.services.client.HealthServices
import androidx.health.services.client.MeasureCallback
import androidx.health.services.client.PassiveListenerCallback
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.data.PassiveListenerConfig
import androidx.health.services.client.data.UserActivityInfo
import androidx.health.services.client.data.UserActivityState
import kotlinx.coroutines.guava.await
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Reads the watch sensors through Wear OS Health Services.
 *  - Passive monitoring (battery-friendly): heart rate, steps, calories, distance, sleep state.
 *  - Optional live mode (MeasureClient): ~1 Hz heart rate while the iPhone app asks for it.
 */
class HealthCollector(
    context: Context,
    private val emit: (JSONObject) -> Unit,      // persisted + acknowledged
    private val emitLive: (JSONObject) -> Unit,  // fire-and-forget, display only
) {
    private val client = HealthServices.getClient(context)
    private val passive = client.passiveMonitoringClient
    private val measure = client.measureClient
    private val prefs = context.getSharedPreferences("health", Context.MODE_PRIVATE)
    private val sleep = SleepTracker(emit) { start, end ->
        prefs.edit().putLong("sleep.start", start).putLong("sleep.end", end).apply()
        BridgeState.update { it.copy(lastSleepStart = start, lastSleepEnd = end) }
    }
    private val hrHistory = ArrayDeque<HrPoint>()
    private var liveOn = false

    private fun bootInstant(): Instant =
        Instant.ofEpochMilli(System.currentTimeMillis() - SystemClock.elapsedRealtime())

    suspend fun start() {
        BridgeState.update {
            it.copy(
                stepsToday = seenToday("steps").toLong(),
                caloriesToday = seenToday("cal"),
                distanceToday = seenToday("dist"),
                stepGoal = prefs.getInt("stepGoal", 10_000),
                lastSleepStart = prefs.getLong("sleep.start", 0L).takeIf { t -> t > 0 },
                lastSleepEnd = prefs.getLong("sleep.end", 0L).takeIf { t -> t > 0 },
            )
        }
        val caps = passive.getCapabilitiesAsync().await()
        val wanted: Set<DataType<*, *>> =
            setOf(
                DataType.HEART_RATE_BPM,
                DataType.STEPS_DAILY, DataType.CALORIES_DAILY, DataType.DISTANCE_DAILY,
                DataType.STEPS,   // only used by the sleep estimator
            )
        val types = wanted.filter { it in caps.supportedDataTypesPassiveMonitoring }.toSet()
        val watchSleep = UserActivityState.USER_ACTIVITY_ASLEEP in caps.supportedUserActivityStates
        sleep.useWatchSleepState = watchSleep
        BridgeState.update { it.copy(sleepSource = if (watchSleep) "watch" else "estimated") }

        val config = PassiveListenerConfig.builder()
            .setDataTypes(types)
            .setShouldUserActivityInfoBeRequested(watchSleep)
            .build()
        Log.i(TAG, "passive types=$types watchSleep=$watchSleep")
        passive.setPassiveListenerCallback(config, passiveCallback)
    }

    fun stop() {
        setLive(false)
        passive.clearPassiveListenerCallbackAsync()
    }

    fun setLive(on: Boolean) {
        if (on == liveOn) return
        liveOn = on
        if (on) measure.registerMeasureCallback(DataType.HEART_RATE_BPM, measureCallback)
        else measure.unregisterMeasureCallbackAsync(DataType.HEART_RATE_BPM, measureCallback)
        BridgeState.update { it.copy(liveHr = on) }
    }

    private val passiveCallback = object : PassiveListenerCallback {
        override fun onRegistered() { Log.i(TAG, "passive registered") }
        override fun onNewDataPointsReceived(dataPoints: DataPointContainer) = handle(dataPoints, live = false)

        override fun onUserActivityInfoReceived(info: UserActivityInfo) {
            sleep.onActivityState(
                asleep = info.userActivityState == UserActivityState.USER_ACTIVITY_ASLEEP,
                at = info.stateChangeTime.toEpochMilli(),
            )
        }

        override fun onRegistrationFailed(throwable: Throwable) {
            Log.e(TAG, "passive registration failed", throwable)
            BridgeState.update { it.copy(lastError = "Health sensors: ${throwable.message}") }
        }

        override fun onPermissionLost() {
            BridgeState.update { it.copy(lastError = "Sensor permission was revoked") }
        }
    }

    private val measureCallback = object : MeasureCallback {
        override fun onRegistered() { Log.i(TAG, "live HR registered") }
        override fun onRegistrationFailed(throwable: Throwable) { Log.e(TAG, "live HR failed", throwable) }
        override fun onAvailabilityChanged(dataType: DeltaDataType<*, *>, availability: Availability) {
        }
        override fun onDataReceived(data: DataPointContainer) {
            handle(data, live = true)
        }
    }

    private var lastStoredHr = 0L

    private fun handle(dp: DataPointContainer, live: Boolean) {
        val boot = bootInstant()
        for (p in dp.getData(DataType.HEART_RATE_BPM)) {
            val bpm = p.value.roundToInt()
            if (bpm !in 25..250) continue
            val ts = p.getTimeInstant(boot).toEpochMilli()
            BridgeState.update { it.copy(heartRate = bpm, heartRateAt = ts) }
            addHistory(ts, bpm)
            val msg = JSONObject().put("t", "hr").put("v", bpm).put("ts", ts)
            // Apple Health gets one reading per minute (batched). Every reading is streamed
            // only while the iPhone app is open (live mode).
            if (!live && ts - lastStoredHr >= HR_STORE_INTERVAL_MS) {
                lastStoredHr = ts
                emit(msg)
            } else if (liveOn) {
                emitLive(msg.put("live", true))
            }
            if (!live) sleep.onHeartRate(ts, bpm)
        }
        if (live) return

        // Sleep estimator still needs raw step bursts.
        for (p in dp.getData(DataType.STEPS)) {
            if (p.value > 0) sleep.onSteps(p.getStartInstant(boot).toEpochMilli(), p.getEndInstant(boot).toEpochMilli(), p.value)
        }

        // Daily totals (since local midnight) → match the watch's own counter.
        // Apple Health gets the increase since the last value, so steps taken before
        // WatchBridge started are backfilled too.
        dp.getData(DataType.STEPS_DAILY).lastOrNull()?.let { p ->
            val e = p.getEndInstant(boot).toEpochMilli()
            daily("steps", p.value.toDouble(), e) { d, start, end ->
                interval("steps", d.toLong(), start, end).also { if (end == e) it.put("today", p.value) }
            }
            BridgeState.update { it.copy(stepsToday = p.value) }
            if (liveOn) emitLive(JSONObject().put("t", "today").put("steps", p.value))
        }
        dp.getData(DataType.CALORIES_DAILY).lastOrNull()?.let { p ->
            BridgeState.update { it.copy(caloriesToday = p.value) }
            daily("cal", p.value, p.getEndInstant(boot).toEpochMilli()) { d, s, e -> interval("cal", d, s, e) }
        }
        dp.getData(DataType.DISTANCE_DAILY).lastOrNull()?.let { p ->
            BridgeState.update { it.copy(distanceToday = p.value) }
            daily("dist", p.value, p.getEndInstant(boot).toEpochMilli()) { d, s, e -> interval("dist", d, s, e) }
        }
    }

    /**
     * Turns a running daily total into Apple Health increments, coalesced into chunks of
     * at least [COALESCE_MS] (instead of one tiny sample every few seconds while walking).
     * At midnight the unsent remainder of the previous day is flushed first.
     */
    private inline fun daily(
        key: String, total: Double, endMs: Long,
        build: (delta: Double, start: Long, end: Long) -> JSONObject,
    ) {
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
        val storedDay = prefs.getLong("$key.day", -1)
        var sentTotal = prefs.getFloat("$key.total", 0f).toDouble()
        var sentEnd = prefs.getLong("$key.end", 0L)
        val edit = prefs.edit()

        if (storedDay != day.toEpochDay()) {
            if (storedDay >= 0) {
                val seen = prefs.getFloat("$key.seen", 0f).toDouble()
                val seenEnd = prefs.getLong("$key.seenEnd", 0L)
                if (seen > sentTotal && seenEnd > sentEnd) emit(build(seen - sentTotal, sentEnd, seenEnd))
            }
            sentTotal = 0.0
            sentEnd = day.atStartOfDay(zone).toInstant().toEpochMilli()
            edit.putLong("$key.day", day.toEpochDay()).putFloat("$key.total", 0f).putLong("$key.end", sentEnd)
        }
        edit.putFloat("$key.seen", total.toFloat()).putLong("$key.seenEnd", endMs)

        val delta = total - sentTotal
        if (delta > 0.0 && endMs - sentEnd >= COALESCE_MS) {
            emit(build(delta, sentEnd, endMs))
            edit.putFloat("$key.total", total.toFloat()).putLong("$key.end", endMs)
        }
        edit.apply()
    }

    private fun interval(t: String, v: Number, s: Long, e: Long) =
        JSONObject().put("t", t).put("v", v).put("s", s).put("e", e)

    private fun seenToday(key: String): Double =
        if (prefs.getLong("$key.day", -1) == LocalDate.now().toEpochDay()) prefs.getFloat("$key.seen", 0f).toDouble() else 0.0

    fun setStepGoal(goal: Int) {
        if (goal <= 0) return
        prefs.edit().putInt("stepGoal", goal).apply()
        BridgeState.update { it.copy(stepGoal = goal) }
    }

    /** One point per minute for the watch's heart-rate chart. */
    private fun addHistory(ts: Long, bpm: Int) {
        val last = hrHistory.lastOrNull()
        if (last != null && ts - last.t < 60_000) return
        hrHistory.addLast(HrPoint(ts, bpm))
        while (hrHistory.isNotEmpty() && hrHistory.first().t < ts - 24 * 3600_000L) hrHistory.removeFirst()
        BridgeState.update { it.copy(hrHistory = hrHistory.toList()) }
    }
}

/**
 * Produces sleep sessions.
 *  - Preferred: the watch's own "asleep" activity state from Health Services.
 *  - Fallback (if the watch doesn't expose it): a long overnight stretch with no
 *    walking and a heart rate below the 24-hour median.
 */
private const val TAG = "WB-Health"
private const val HR_STORE_INTERVAL_MS = 60_000L
private const val COALESCE_MS = 5 * 60_000L

class SleepTracker(
    private val emit: (JSONObject) -> Unit,
    private val onSession: (start: Long, end: Long) -> Unit,
) {
    var useWatchSleepState = false
    private var asleepSince: Long? = null
    private var lastActive = System.currentTimeMillis()
    private val heartRates = ArrayDeque<Pair<Long, Int>>()

    fun onActivityState(asleep: Boolean, at: Long) {
        val since = asleepSince
        if (asleep) {
            if (since == null) asleepSince = at
        } else if (since != null) {
            asleepSince = null
            if (at - since >= 15 * MIN) record(since, at, "watch")
        }
        BridgeState.update { it.copy(sleeping = asleep) }
    }

    fun onHeartRate(ts: Long, bpm: Int) {
        heartRates.addLast(ts to bpm)
        while (heartRates.isNotEmpty() && heartRates.first().first < ts - 24 * HOUR) heartRates.removeFirst()
    }

    fun onSteps(start: Long, end: Long, count: Long) {
        if (useWatchSleepState || count < 30) return   // ignore tiny movements (rolling over, bathroom trip)
        val quietFrom = lastActive
        lastActive = end
        val gap = start - quietFrom
        if (gap < HOUR || !isNight(quietFrom, start)) return
        val during = heartRates.filter { it.first in quietFrom..start }.map { it.second }
        if (during.size >= 3) {
            val median = heartRates.map { it.second }.sorted()[heartRates.size / 2]
            if (during.average() >= median) return
        } else if (gap < 3 * HOUR) return
        record(quietFrom, start, "estimated")
    }

    private fun isNight(a: Long, b: Long): Boolean {
        val hour = Instant.ofEpochMilli((a + b) / 2).atZone(ZoneId.systemDefault()).hour
        return hour >= 21 || hour < 11
    }

    private fun record(s: Long, e: Long, by: String) {
        emit(JSONObject().put("t", "sleep").put("s", s).put("e", e).put("by", by))
        BridgeState.update { it.copy(lastSleepMinutes = ((e - s) / MIN).toInt()) }
        onSession(s, e)
    }

    private companion object {
        const val MIN = 60_000L
        const val HOUR = 60 * MIN
    }
}
