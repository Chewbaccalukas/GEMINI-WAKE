package com.example.voice

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import com.example.util.AppSettingsManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Monitors the device hardware proximity sensor (`Sensor.TYPE_PROXIMITY`) when Gesture Control
 * is enabled in Settings so covering the sensor with a hand immediately mutes assistant audio.
 */
class ProximityGestureController(
    context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onProximityMuteTriggered: () -> Unit
) : SensorEventListener {

    companion object {
        private const val TAG = "ProximityGestureCtrl"
        const val DEFAULT_TRIGGER_COOLDOWN_MS = 450L
        const val MAX_NEAR_DISTANCE_THRESHOLD_CM = 5.0f

        @JvmStatic
        fun isDistanceConsideredNear(distanceCm: Float, maxRangeCm: Float): Boolean {
            if (!distanceCm.isFinite()) return false
            if (maxRangeCm <= 0f || !maxRangeCm.isFinite()) {
                return distanceCm <= 0f
            }
            val effectiveThreshold = minOf(maxRangeCm, MAX_NEAR_DISTANCE_THRESHOLD_CM)
            return distanceCm < effectiveThreshold
        }
    }

    private val appContext: Context = context.applicationContext
    private val sensorManager: SensorManager? =
        runCatching { appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager }.getOrNull()
    private val proximitySensor: Sensor? =
        runCatching { sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY) }.getOrNull()

    private val _isSensorAvailable = MutableStateFlow(proximitySensor != null)
    val isSensorAvailable: StateFlow<Boolean> = _isSensorAvailable.asStateFlow()

    private val _isMonitoring = MutableStateFlow(false)
    val isMonitoring: StateFlow<Boolean> = _isMonitoring.asStateFlow()

    private val _isProximityNear = MutableStateFlow(false)
    val isProximityNear: StateFlow<Boolean> = _isProximityNear.asStateFlow()

    private val _lastGestureMuteAtMs = MutableStateFlow(0L)
    val lastGestureMuteAtMs: StateFlow<Long> = _lastGestureMuteAtMs.asStateFlow()

    private val _statusSummary = MutableStateFlow(
        if (proximitySensor != null) {
            "Proximity sensor ready (cover sensor with hand to mute)"
        } else {
            "Hardware proximity sensor unavailable on this device"
        }
    )
    val statusSummary: StateFlow<String> = _statusSummary.asStateFlow()

    @Volatile
    private var lastNearState: Boolean = false

    @Volatile
    private var lastTriggerTimestampMs: Long = 0L

    @Volatile
    private var lastReleasedToFarTimestampMs: Long = 0L

    fun hasHardwareProximitySensor(): Boolean = proximitySensor != null

    fun refreshMonitoringState(): Boolean {
        val enabled = AppSettingsManager.isProximityGestureMuteEnabled(appContext)
        return if (enabled) {
            startMonitoring()
        } else {
            stopMonitoring()
            false
        }
    }

    fun startMonitoring(): Boolean {
        val enabled = AppSettingsManager.isProximityGestureMuteEnabled(appContext)
        if (!enabled) {
            stopMonitoring()
            return false
        }
        val manager = sensorManager
        val sensor = proximitySensor
        if (manager == null || sensor == null) {
            _isSensorAvailable.value = false
            _isMonitoring.value = false
            _statusSummary.value = "Hardware proximity sensor unavailable on this device"
            return false
        }
        _isSensorAvailable.value = true
        if (_isMonitoring.value) {
            return true
        }
        val registered = runCatching {
            manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }.getOrDefault(false)
        _isMonitoring.value = registered
        _statusSummary.value = if (registered) {
            "Proximity sensor active — cover sensor to mute"
        } else {
            "Could not register proximity sensor listener"
        }
        return registered
    }

    fun stopMonitoring() {
        val manager = sensorManager
        if (manager != null && _isMonitoring.value) {
            runCatching { manager.unregisterListener(this) }
        }
        _isMonitoring.value = false
        _isProximityNear.value = false
        lastNearState = false
        lastReleasedToFarTimestampMs = 0L
        _statusSummary.value = if (proximitySensor != null) {
            if (AppSettingsManager.isProximityGestureMuteEnabled(appContext)) {
                "Proximity gesture paused while backgrounded"
            } else {
                "Gesture control off"
            }
        } else {
            "Hardware proximity sensor unavailable on this device"
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val sensorEvent = event ?: return
        if (sensorEvent.sensor?.type != Sensor.TYPE_PROXIMITY) return
        val distanceCm = sensorEvent.values?.firstOrNull() ?: return
        val maxRangeCm = proximitySensor?.maximumRange ?: sensorEvent.sensor?.maximumRange ?: MAX_NEAR_DISTANCE_THRESHOLD_CM
        onProximityDistanceSample(
            distanceCm = distanceCm,
            maxRangeCm = maxRangeCm,
            nowMs = clockMs()
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    fun onProximityDistanceSample(
        distanceCm: Float,
        maxRangeCm: Float,
        nowMs: Long = clockMs()
    ): Boolean {
        if (!AppSettingsManager.isProximityGestureMuteEnabled(appContext)) {
            lastNearState = false
            lastReleasedToFarTimestampMs = 0L
            _isProximityNear.value = false
            return false
        }
        val nearNow = isDistanceConsideredNear(distanceCm = distanceCm, maxRangeCm = maxRangeCm)
        val wasNear = lastNearState
        lastNearState = nearNow
        _isProximityNear.value = nearNow

        if (wasNear && !nearNow) {
            lastReleasedToFarTimestampMs = nowMs
            return false
        }

        if (!wasNear && nearNow) {
            val elapsedSinceLastMs = (nowMs - lastTriggerTimestampMs).coerceAtLeast(0L)
            val elapsedSinceReleaseMs = (nowMs - lastReleasedToFarTimestampMs).coerceAtLeast(0L)
            val triggerCooldownClear =
                lastTriggerTimestampMs == 0L || elapsedSinceLastMs >= DEFAULT_TRIGGER_COOLDOWN_MS
            val releaseDebounceClear =
                lastReleasedToFarTimestampMs == 0L || elapsedSinceReleaseMs >= DEFAULT_TRIGGER_COOLDOWN_MS
            if (triggerCooldownClear && releaseDebounceClear) {
                lastTriggerTimestampMs = nowMs
                _lastGestureMuteAtMs.value = nowMs
                _statusSummary.value = "Muted by proximity hand gesture"
                Log.i(TAG, "Proximity hand gesture detected (distance=$distanceCm max=$maxRangeCm) -> muting assistant")
                runCatching { onProximityMuteTriggered() }
                return true
            }
        }
        return false
    }
}
