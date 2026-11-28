package com.example.analytics

import android.content.Context
import android.content.SharedPreferences
import com.example.util.AdaptiveSamplingMode
import com.example.util.AppSettingsManager
import com.example.util.MultiFormatReportExporter
import com.example.util.ReplyNotificationHelper
import com.example.util.StructuredReportDocument
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class WakeSamplingBatteryIntervalRecord(
    val timestampMs: Long,
    val hourOfDay: Int,
    val dayKey: String,
    val modeName: String,
    val samplingFrequencyHz: Float,
    val highFidelityPowerMa: Float,
    val actualAdaptivePowerMa: Float,
    val batteryDrainPctPerHour: Float,
    val estimatedBatterySavedPct: Float,
    val intervalDurationHours: Float = 0.25f,
    val isSpike: Boolean = false,
    val spikeReason: String = ""
)

data class LiveWakePowerSnapshot(
    val highFidelityDrawMa: Float = AppSettingsManager.WAKE_WORD_LISTENER_OVERHEAD_MA,
    val adaptiveDrawMa: Float = 24.5f,
    val powerSavedMa: Float = 43.5f,
    val powerSavedPct: Float = 64.0f,
    val highFidelitySamplingHz: Float = 16.67f,
    val effectiveSamplingHz: Float = 4.55f,
    val highFidelityDrainPctPerHour: Float = 1.58f,
    val currentDrainRatePctPerHour: Float = 0.57f,
    val activeModeLabel: String = "Balanced Adaptive",
    val isAdaptivePaused: Boolean = false,
    val isAggressiveMode: Boolean = false,
    val isSmartBatterySaverThrottled: Boolean = false,
    val adaptiveSensitivityThreshold: Float = AppSettingsManager.DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD,
    val batteryPercent: Int = 100,
    val sixHourDrainPct: Float = 0f,
    val sixHourThresholdPct: Float = AppSettingsManager.DEFAULT_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT,
    val sixHourThresholdExceeded: Boolean = false,
    val twentyFourHourDrainPct: Float = 0f,
    val dailyThresholdPct: Float = AppSettingsManager.DEFAULT_DAILY_BATTERY_DRAIN_THRESHOLD_PCT,
    val dailyThresholdExceeded: Boolean = false,
    val softPowerThresholdPct: Float = AppSettingsManager.DEFAULT_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT,
    val softPowerThresholdNotificationEnabled: Boolean = AppSettingsManager.DEFAULT_SOFT_POWER_THRESHOLD_NOTIFICATION_ENABLED,
    val softPowerThresholdExceeded: Boolean = false,
    val spikeCountLast24h: Int = 0,
    val generatedAtMs: Long = System.currentTimeMillis()
)

data class FrequencyVsDrainPoint(
    val label: String,
    val samplingFrequencyHz: Float,
    val batteryDrainRatePctPerHour: Float,
    val powerDrawMa: Float,
    val modeTag: String,
    val isCurrentOperatingPoint: Boolean = false
)

data class DailyBatteryTrendPoint(
    val dayLabel: String,
    val dayKey: String,
    val currentWeekDrainPct: Float,
    val previousWeekDrainPct: Float,
    val highFidelityBaselinePct: Float,
    val savedBatteryPct: Float,
    val hasSpike: Boolean = false,
    val spikeLabel: String = ""
)

data class HourlyBatteryComparisonPoint(
    val slotIndex: Int,
    val hourLabel: String,
    val last24HoursDrainPct: Float,
    val previousWeekAvgDrainPct: Float,
    val isSpike: Boolean = false,
    val spikeNote: String = ""
)

data class TimeOfDaySavingsBucket(
    val windowLabel: String,
    val hourRangeLabel: String,
    val savedBatteryPct: Float,
    val savedMah: Float,
    val avgAdaptiveDrawMa: Float,
    val sampleCount: Int
)

data class WeeklyBatterySavingsSummary(
    val totalWeeklyDrainPct: Float,
    val totalWeeklySavedPct: Float,
    val totalWeeklySavedMah: Float,
    val bestTimeOfDayLabel: String,
    val bestTimeOfDaySavedPct: Float,
    val topSavingsTimeWindows: List<TimeOfDaySavingsBucket>,
    val spikeCount: Int,
    val summaryNarrative: String,
    val generatedAtMs: Long = System.currentTimeMillis()
)

data class WakeBatteryAnalyticsDashboardState(
    val livePower: LiveWakePowerSnapshot = LiveWakePowerSnapshot(),
    val frequencyVsDrainCurve: List<FrequencyVsDrainPoint> = emptyList(),
    val sevenDayTrend: List<DailyBatteryTrendPoint> = emptyList(),
    val twentyFourHourComparison: List<HourlyBatteryComparisonPoint> = emptyList(),
    val weeklySummary: WeeklyBatterySavingsSummary = WeeklyBatterySavingsSummary(
        totalWeeklyDrainPct = 0f,
        totalWeeklySavedPct = 0f,
        totalWeeklySavedMah = 0f,
        bestTimeOfDayLabel = "Late Night (00:00-06:00)",
        bestTimeOfDaySavedPct = 0f,
        topSavingsTimeWindows = emptyList(),
        spikeCount = 0,
        summaryNarrative = "Sampling telemetry will summarize savings as background intervals are recorded."
    ),
    val recentIntervals: List<WakeSamplingBatteryIntervalRecord> = emptyList()
)

/**
 * Tracks live & historical wake-word sampling power consumption, high-fidelity vs. adaptive
 * draw delta, 6-hour / daily / soft threshold alerts, 24h vs. previous-week comparisons,
 * battery spike intervals, and weekly time-of-day savings in SharedPreferences JSON
 * without altering the locked Room v29 schema.
 */
object WakeSamplingBatteryAnalyticsManager {

    private const val PREFS_NAME = "gemi_wake_battery_analytics_v1"
    private const val KEY_INTERVALS_JSON = "battery_intervals_json_v1"
    private const val MAX_STORED_INTERVALS = 672 // Up to 14 days of 30m/1h intervals
    private const val HIGH_FIDELITY_SAMPLING_HZ = 16.67f // 1000ms / 60ms @ 1/1 stride
    private const val SIX_HOURS_MS = 6L * 60L * 60L * 1000L
    private const val TWENTY_FOUR_HOURS_MS = 24L * 60L * 60L * 1000L
    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
    private const val FOURTEEN_DAYS_MS = 14L * 24L * 60L * 60L * 1000L

    private val lock = Any()

    @Volatile
    private var isInitialized = false

    @Volatile
    private var lastAutoRecordedTickAtMs = 0L

    private val _intervals = MutableStateFlow<List<WakeSamplingBatteryIntervalRecord>>(emptyList())
    val intervals: StateFlow<List<WakeSamplingBatteryIntervalRecord>> = _intervals.asStateFlow()

    private val _liveSnapshot = MutableStateFlow(LiveWakePowerSnapshot())
    val liveSnapshot: StateFlow<LiveWakePowerSnapshot> = _liveSnapshot.asStateFlow()

    fun ensureInitialized(context: Context) {
        var needsRefresh = false
        if (!isInitialized) {
            synchronized(lock) {
                if (!isInitialized) {
                    val sp = prefs(context)
                    _intervals.value = parseIntervals(sp.getString(KEY_INTERVALS_JSON, null))
                    isInitialized = true
                    needsRefresh = true
                }
            }
        }
        if (needsRefresh) {
            refreshLiveSnapshot(context, evaluateNotifications = false)
        }
    }

    fun resetForTests() {
        synchronized(lock) {
            _intervals.value = emptyList()
            _liveSnapshot.value = LiveWakePowerSnapshot()
            lastAutoRecordedTickAtMs = 0L
            isInitialized = false
        }
    }

    fun clearHistory(context: Context? = null) {
        synchronized(lock) {
            _intervals.value = emptyList()
            if (context != null) {
                prefs(context).edit().remove(KEY_INTERVALS_JSON).apply()
            }
        }
        context?.let { refreshLiveSnapshot(it, evaluateNotifications = false) }
    }

    /**
     * Computes instantaneous power draw (mA) and sampling frequency (Hz) for the current wake
     * configuration and compares it against continuous high-fidelity wake sampling (`1/1 @ 60ms`).
     */
    fun computeCurrentPowerProfile(
        context: Context,
        mode: AdaptiveSamplingMode = AppSettingsManager.adaptiveSamplingModeState.value,
        sensitivityThreshold: Float = AppSettingsManager.adaptiveBackgroundSensitivityThresholdState.value,
        isAggressive: Boolean = AppSettingsManager.aggressiveBackgroundSamplingEnabledState.value,
        isPaused: Boolean = AppSettingsManager.adaptiveBackgroundSamplingPausedState.value,
        isSmartSaverThrottled: Boolean = WakeWordVoiceService.smartBatterySaverActiveThrottle.value,
        isScreenInteractive: Boolean = WakeWordVoiceService.isDeviceScreenInteractive.value,
        isAppInBackground: Boolean = WakeWordVoiceService.isAppInBackground.value,
        batteryCapacityMah: Float = AppSettingsManager.DEFAULT_BATTERY_CAPACITY_MAH
    ): LiveWakePowerSnapshot {
        val highFidelityDrawMa = AppSettingsManager.WAKE_WORD_LISTENER_OVERHEAD_MA // 68 mA continuous 1/1 @ 60ms
        val effectiveStride = WakeWordVoiceService.resolveAdaptivePcmStride(
            mode = mode,
            isAppInBackground = isAppInBackground,
            isScreenInteractive = isScreenInteractive,
            batterySaverEnabled = AppSettingsManager.screenOffBatterySaverEnabled.value,
            recentSpeechEnergyDetected = false,
            aggressiveSampling = isAggressive,
            adaptivePaused = isPaused,
            smartBatterySaverThrottled = isSmartSaverThrottled,
            sensitivityThreshold = sensitivityThreshold
        )
        val effectivePollMs = WakeWordVoiceService.resolveEffectivePollingIntervalMs(
            batterySaverEnabled = AppSettingsManager.screenOffBatterySaverEnabled.value,
            isScreenInteractive = isScreenInteractive,
            mode = mode,
            isAppInBackground = isAppInBackground,
            recentSpeechEnergyDetected = false,
            aggressiveSampling = isAggressive,
            adaptivePaused = isPaused,
            smartBatterySaverThrottled = isSmartSaverThrottled,
            sensitivityThreshold = sensitivityThreshold
        ).coerceAtLeast(40L)

        val isBackgroundPaused = isPaused && (isAppInBackground || !isScreenInteractive || effectiveStride == Int.MAX_VALUE)
        val adaptiveFreqHz = when {
            isBackgroundPaused -> 0f
            else -> ((1000f / effectivePollMs.toFloat()) / effectiveStride.coerceIn(1, 16).toFloat())
                .coerceIn(0.2f, HIGH_FIDELITY_SAMPLING_HZ)
        }

        // Sensitivity factor slightly scales DSP wakeup frequency (0.25 -> 0.85x, 0.95 -> 1.15x)
        val sensitivityFactor = 0.78f + (sensitivityThreshold.coerceIn(0.25f, 0.95f) * 0.38f)
        val adaptiveDrawMa = when {
            isBackgroundPaused -> 1.8f // Standby metadata wake-up only
            isAggressive -> (highFidelityDrawMa * 1.06f).coerceAtLeast(highFidelityDrawMa)
            isSmartSaverThrottled -> (highFidelityDrawMa * 0.16f * sensitivityFactor).coerceIn(8f, 18f)
            else -> {
                val freqRatio = (adaptiveFreqHz / HIGH_FIDELITY_SAMPLING_HZ).coerceIn(0.05f, 1.0f)
                // AudioRecord hardware floor (~10 mA) + proportional DSP spotter work
                val floorMa = if (effectiveStride == 1 && effectivePollMs <= 65L) 18f else 9.5f
                (floorMa + (highFidelityDrawMa - floorMa) * freqRatio * sensitivityFactor)
                    .coerceIn(8f, highFidelityDrawMa * 1.08f)
            }
        }

        val powerSavedMa = (highFidelityDrawMa - adaptiveDrawMa).coerceAtLeast(0f)
        val powerSavedPct = if (highFidelityDrawMa > 0f) {
            ((powerSavedMa / highFidelityDrawMa) * 100f).coerceIn(0f, 100f)
        } else {
            0f
        }

        val capMah = batteryCapacityMah.coerceAtLeast(1000f)
        val highFidelityPctHr = (highFidelityDrawMa / capMah) * 100f
        val adaptivePctHr = (adaptiveDrawMa / capMah) * 100f

        val activeModeLabel = when {
            isBackgroundPaused -> "Adaptive Paused"
            isAggressive -> "Aggressive High-Fidelity"
            isSmartSaverThrottled -> "Smart Saver (<20%)"
            else -> mode.displayLabel
        }

        val (batteryPct, _) = runCatching {
            BatterySaverMonitorWorker.readBatteryTelemetry(context)
        }.getOrDefault(100 to false)

        val nowMs = System.currentTimeMillis()
        val records = _intervals.value
        val sixHourPct = sumWindowDrainPct(records, nowMs - SIX_HOURS_MS, nowMs, fallbackCurrentPctHr = adaptivePctHr * 0.5f)
        val twentyFourHourPct = sumWindowDrainPct(records, nowMs - TWENTY_FOUR_HOURS_MS, nowMs, fallbackCurrentPctHr = adaptivePctHr * 1.0f)
        val spikesLast24h = records.count { it.timestampMs >= (nowMs - TWENTY_FOUR_HOURS_MS) && it.isSpike }

        val sixHourThresh = AppSettingsManager.sixHourBatteryAlertThresholdPctState.value
        val dailyThresh = AppSettingsManager.dailyBatteryDrainThresholdPctState.value
        val softEnabled = AppSettingsManager.softPowerThresholdNotificationEnabledState.value
        val softThresh = AppSettingsManager.softPowerNotificationThresholdPctState.value

        return LiveWakePowerSnapshot(
            highFidelityDrawMa = round1(highFidelityDrawMa),
            adaptiveDrawMa = round1(adaptiveDrawMa),
            powerSavedMa = round1(powerSavedMa),
            powerSavedPct = round1(powerSavedPct),
            highFidelitySamplingHz = round2(HIGH_FIDELITY_SAMPLING_HZ),
            effectiveSamplingHz = round2(adaptiveFreqHz),
            highFidelityDrainPctPerHour = round2(highFidelityPctHr),
            currentDrainRatePctPerHour = round2(adaptivePctHr),
            activeModeLabel = activeModeLabel,
            isAdaptivePaused = isBackgroundPaused,
            isAggressiveMode = isAggressive,
            isSmartBatterySaverThrottled = isSmartSaverThrottled,
            adaptiveSensitivityThreshold = sensitivityThreshold,
            batteryPercent = batteryPct,
            sixHourDrainPct = round2(sixHourPct),
            sixHourThresholdPct = sixHourThresh,
            sixHourThresholdExceeded = sixHourPct >= sixHourThresh,
            twentyFourHourDrainPct = round2(twentyFourHourPct),
            dailyThresholdPct = dailyThresh,
            dailyThresholdExceeded = twentyFourHourPct >= dailyThresh,
            softPowerThresholdPct = softThresh,
            softPowerThresholdNotificationEnabled = softEnabled,
            softPowerThresholdExceeded = twentyFourHourPct >= softThresh || sixHourPct >= softThresh,
            spikeCountLast24h = spikesLast24h,
            generatedAtMs = nowMs
        )
    }

    fun refreshLiveSnapshot(
        context: Context,
        evaluateNotifications: Boolean = true
    ): LiveWakePowerSnapshot {
        val snapshot = computeCurrentPowerProfile(context)
        _liveSnapshot.value = snapshot
        if (evaluateNotifications) {
            evaluateAndDispatchThresholdNotifications(context, snapshot)
        }
        return snapshot
    }

    fun evaluateAndDispatchThresholdNotifications(
        context: Context,
        snapshot: LiveWakePowerSnapshot = _liveSnapshot.value
    ) {
        if (snapshot.sixHourThresholdExceeded) {
            ReplyNotificationHelper.notifyWakeBatteryThresholdExceeded(
                context = context,
                alertKey = "SIX_HOUR_BATTERY_ALERT",
                title = "6-Hour Wake Sampling Alert",
                message = "Wake sampling used ${fmt1(snapshot.sixHourDrainPct)}% in 6h (threshold ${fmt1(snapshot.sixHourThresholdPct)}%).",
                isSoftNotification = true
            )
        }
        if (snapshot.dailyThresholdExceeded) {
            ReplyNotificationHelper.notifyWakeBatteryThresholdExceeded(
                context = context,
                alertKey = "DAILY_BATTERY_ALERT",
                title = "Daily Wake Battery Threshold Exceeded",
                message = "Background wake sampling used ${fmt1(snapshot.twentyFourHourDrainPct)}% over 24h (limit ${fmt1(snapshot.dailyThresholdPct)}%).",
                isSoftNotification = false
            )
        } else if (snapshot.softPowerThresholdNotificationEnabled && snapshot.softPowerThresholdExceeded) {
            ReplyNotificationHelper.notifyWakeBatteryThresholdExceeded(
                context = context,
                alertKey = "SOFT_POWER_THRESHOLD_ALERT",
                title = "Soft Power Consumption Notice",
                message = "Background wake activity reached ${fmt1(maxOf(snapshot.sixHourDrainPct, snapshot.twentyFourHourDrainPct))}% (soft limit ${fmt1(snapshot.softPowerThresholdPct)}%).",
                isSoftNotification = true
            )
        }
    }

    /**
     * Records a real interval sample from live service telemetry, throttling auto-ticks to
     * at most once every 5 minutes unless [forceRecord] is true (e.g. mode changes or unit tests).
     */
    fun recordIntervalSample(
        context: Context? = null,
        timestampMs: Long = System.currentTimeMillis(),
        intervalDurationHours: Float = 0.25f,
        modeNameOverride: String? = null,
        samplingFrequencyHzOverride: Float? = null,
        actualAdaptivePowerMaOverride: Float? = null,
        isSpikeOverride: Boolean? = null,
        spikeReasonOverride: String = "",
        forceRecord: Boolean = true
    ): WakeSamplingBatteryIntervalRecord? {
        if (context != null && !isInitialized) {
            ensureInitialized(context)
        }
        if (!forceRecord && (timestampMs - lastAutoRecordedTickAtMs) < 5L * 60L * 1000L) {
            return null
        }

        val live = if (context != null) {
            computeCurrentPowerProfile(context)
        } else {
            _liveSnapshot.value
        }

        val highFidelityMa = AppSettingsManager.WAKE_WORD_LISTENER_OVERHEAD_MA
        val actualMa = (actualAdaptivePowerMaOverride ?: live.adaptiveDrawMa).coerceAtLeast(0f)
        val freqHz = (samplingFrequencyHzOverride ?: live.effectiveSamplingHz).coerceAtLeast(0f)
        val durationH = intervalDurationHours.coerceIn(0.05f, 6.0f)
        val drainPctHr = (actualMa / AppSettingsManager.DEFAULT_BATTERY_CAPACITY_MAH) * 100f
        val intervalDrainPct = drainPctHr * durationH
        val savedMa = (highFidelityMa - actualMa).coerceAtLeast(0f)
        val savedPct = ((savedMa / AppSettingsManager.DEFAULT_BATTERY_CAPACITY_MAH) * 100f) * durationH

        val autoSpike = actualMa >= highFidelityMa * 0.92f || drainPctHr >= 1.45f
        val isSpike = isSpikeOverride ?: autoSpike
        val spikeReason = spikeReasonOverride.ifBlank {
            when {
                isSpike && live.isAggressiveMode -> "Aggressive high-fidelity background polling"
                isSpike && actualMa >= highFidelityMa * 0.92f -> "Sustained 1/1 continuous PCM spike (${fmt1(actualMa)} mA)"
                isSpike -> "Elevated wake sampling power spike (${fmt2(drainPctHr)}%/hr)"
                else -> ""
            }
        }

        val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val hourOfDay = cal.get(Calendar.HOUR_OF_DAY)
        val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timestampMs))

        val record = WakeSamplingBatteryIntervalRecord(
            timestampMs = timestampMs,
            hourOfDay = hourOfDay,
            dayKey = dayKey,
            modeName = modeNameOverride ?: live.activeModeLabel,
            samplingFrequencyHz = round2(freqHz),
            highFidelityPowerMa = round1(highFidelityMa),
            actualAdaptivePowerMa = round1(actualMa),
            batteryDrainPctPerHour = round2(drainPctHr),
            estimatedBatterySavedPct = round3(savedPct),
            intervalDurationHours = durationH,
            isSpike = isSpike,
            spikeReason = spikeReason
        )

        synchronized(lock) {
            val updated = (listOf(record) + _intervals.value)
                .sortedByDescending { it.timestampMs }
                .take(MAX_STORED_INTERVALS)
            _intervals.value = updated
            lastAutoRecordedTickAtMs = timestampMs
            if (context != null) {
                prefs(context).edit().putString(KEY_INTERVALS_JSON, serializeIntervals(updated)).apply()
            }
        }

        if (context != null) {
            refreshLiveSnapshot(context, evaluateNotifications = true)
        } else {
            _liveSnapshot.value = _liveSnapshot.value.copy(
                generatedAtMs = timestampMs,
                spikeCountLast24h = _intervals.value.count { it.timestampMs >= (timestampMs - TWENTY_FOUR_HOURS_MS) && it.isSpike }
            )
        }
        return record
    }

    /**
     * Builds the dashboard snapshot combining live power draw, Frequency-vs-Drain curve (#7),
     * 7-day battery trend (#8/#3A), 24h vs previous week comparison + spikes (#7A/#9A),
     * and weekly time-of-day savings summary (#3).
     */
    fun buildDashboardState(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): WakeBatteryAnalyticsDashboardState {
        if (!isInitialized) {
            ensureInitialized(context)
        }
        val live = computeCurrentPowerProfile(context)
        val records = _intervals.value
        val curve = buildFrequencyVsDrainCurve(live)
        val sevenDay = buildSevenDayTrend(records, live, nowMs)
        val comparison24h = build24HourVsPreviousWeekComparison(records, live, nowMs)
        val weekly = buildWeeklySavingsSummary(records, live, nowMs)
        return WakeBatteryAnalyticsDashboardState(
            livePower = live,
            frequencyVsDrainCurve = curve,
            sevenDayTrend = sevenDay,
            twentyFourHourComparison = comparison24h,
            weeklySummary = weekly,
            recentIntervals = records.take(48)
        )
    }

    fun buildFrequencyVsDrainCurve(live: LiveWakePowerSnapshot): List<FrequencyVsDrainPoint> {
        val capMah = AppSettingsManager.DEFAULT_BATTERY_CAPACITY_MAH
        fun maToPctHr(ma: Float): Float = round2((ma / capMah) * 100f)
        val baselinePoints = listOf(
            FrequencyVsDrainPoint("Paused", 0.0f, maToPctHr(1.8f), 1.8f, "PAUSED"),
            FrequencyVsDrainPoint("Smart<20%", 1.33f, maToPctHr(11.5f), 11.5f, "SMART_SAVER"),
            FrequencyVsDrainPoint("Ultra", 2.22f, maToPctHr(16.2f), 16.2f, "ULTRA_SAVER"),
            FrequencyVsDrainPoint("Balanced", 4.55f, maToPctHr(24.5f), 24.5f, "BALANCED"),
            FrequencyVsDrainPoint("Low-Lat", 9.09f, maToPctHr(41.0f), 41.0f, "LOW_LATENCY"),
            FrequencyVsDrainPoint("High-Fid", 16.67f, maToPctHr(68.0f), 68.0f, "HIGH_FIDELITY")
        )
        val currentPoint = FrequencyVsDrainPoint(
            label = "Now",
            samplingFrequencyHz = live.effectiveSamplingHz,
            batteryDrainRatePctPerHour = live.currentDrainRatePctPerHour,
            powerDrawMa = live.adaptiveDrawMa,
            modeTag = live.activeModeLabel,
            isCurrentOperatingPoint = true
        )
        return (baselinePoints + currentPoint).sortedBy { it.samplingFrequencyHz }
    }

    fun buildSevenDayTrend(
        records: List<WakeSamplingBatteryIntervalRecord>,
        live: LiveWakePowerSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): List<DailyBatteryTrendPoint> {
        val dayKeyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val labelFmt = SimpleDateFormat("MM/dd", Locale.US)
        val byDay = records.groupBy { it.dayKey }
        val dailyThresh = live.dailyThresholdPct

        return (6 downTo 0).map { daysAgo ->
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                add(Calendar.DAY_OF_YEAR, -daysAgo)
            }
            val key = dayKeyFmt.format(cal.time)
            val label = labelFmt.format(cal.time)
            val prevCal = Calendar.getInstance().apply {
                timeInMillis = cal.timeInMillis
                add(Calendar.DAY_OF_YEAR, -7)
            }
            val prevKey = dayKeyFmt.format(prevCal.time)

            val dayRecords = byDay[key].orEmpty()
            val prevRecords = byDay[prevKey].orEmpty()

            val currentDrain = if (dayRecords.isNotEmpty()) {
                dayRecords.sumOf { (it.batteryDrainPctPerHour * it.intervalDurationHours).toDouble() }.toFloat()
            } else if (daysAgo == 0) {
                live.twentyFourHourDrainPct
            } else {
                0f
            }

            val prevDrain = if (prevRecords.isNotEmpty()) {
                prevRecords.sumOf { (it.batteryDrainPctPerHour * it.intervalDurationHours).toDouble() }.toFloat()
            } else {
                0f
            }

            val savedPct = if (dayRecords.isNotEmpty()) {
                dayRecords.sumOf { it.estimatedBatterySavedPct.toDouble() }.toFloat()
            } else {
                0f
            }

            val hiFiBaseline = if (dayRecords.isNotEmpty()) {
                dayRecords.sumOf {
                    (((it.highFidelityPowerMa / AppSettingsManager.DEFAULT_BATTERY_CAPACITY_MAH) * 100f) * it.intervalDurationHours).toDouble()
                }.toFloat()
            } else {
                currentDrain + savedPct
            }

            val spikeRecs = dayRecords.filter { it.isSpike }
            val hasSpike = spikeRecs.isNotEmpty() || currentDrain >= dailyThresh
            val spikeLabel = when {
                spikeRecs.isNotEmpty() -> spikeRecs.first().spikeReason.ifBlank { "Wake spike detected" }
                currentDrain >= dailyThresh -> "Exceeded daily threshold (${fmt1(dailyThresh)}%)"
                else -> ""
            }

            DailyBatteryTrendPoint(
                dayLabel = label,
                dayKey = key,
                currentWeekDrainPct = round2(currentDrain),
                previousWeekDrainPct = round2(prevDrain),
                highFidelityBaselinePct = round2(hiFiBaseline),
                savedBatteryPct = round2(savedPct),
                hasSpike = hasSpike,
                spikeLabel = spikeLabel
            )
        }
    }

    fun build24HourVsPreviousWeekComparison(
        records: List<WakeSamplingBatteryIntervalRecord>,
        live: LiveWakePowerSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): List<HourlyBatteryComparisonPoint> {
        val last24Start = nowMs - TWENTY_FOUR_HOURS_MS
        val prevWeekStart = nowMs - (TWENTY_FOUR_HOURS_MS * 8L)
        val prevWeekEnd = last24Start

        val recent24 = records.filter { it.timestampMs in last24Start..nowMs }
        val prevWeek = records.filter { it.timestampMs in prevWeekStart until prevWeekEnd }

        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val currentHour = cal.get(Calendar.HOUR_OF_DAY)

        // 12 two-hour buckets: 00:00, 02:00, ..., 22:00
        return (0 until 12).map { slot ->
            val startHour = slot * 2
            val endHour = startHour + 1
            val hourLabel = String.format(Locale.US, "%02d:00", startHour)

            val slotRecent = recent24.filter { it.hourOfDay in startHour..endHour }
            val slotPrev = prevWeek.filter { it.hourOfDay in startHour..endHour }

            val recentDrain = if (slotRecent.isNotEmpty()) {
                slotRecent.sumOf { (it.batteryDrainPctPerHour * it.intervalDurationHours).toDouble() }.toFloat()
            } else if (currentHour in startHour..endHour) {
                round2(live.currentDrainRatePctPerHour * 0.5f)
            } else {
                0f
            }

            val prevAvg = if (slotPrev.isNotEmpty()) {
                val distinctDays = slotPrev.map { it.dayKey }.distinct().size.coerceAtLeast(1)
                (slotPrev.sumOf { (it.batteryDrainPctPerHour * it.intervalDurationHours).toDouble() } / distinctDays).toFloat()
            } else {
                0f
            }

            val spikeThresholdFor2hSlot = (live.dailyThresholdPct / 6f).coerceAtLeast(1.2f)
            val explicitlyFlagged = slotRecent.any { it.isSpike }
            val statisticalSpike = recentDrain >= spikeThresholdFor2hSlot ||
                (prevAvg > 0.1f && recentDrain >= prevAvg * 1.65f)
            val isSpike = explicitlyFlagged || statisticalSpike
            val spikeNote = when {
                explicitlyFlagged -> slotRecent.firstOrNull { it.isSpike }?.spikeReason.orEmpty()
                recentDrain >= spikeThresholdFor2hSlot -> "2h interval drain ${fmt2(recentDrain)}% >= spike threshold"
                prevAvg > 0.1f && recentDrain >= prevAvg * 1.65f -> "Drain ${fmt2(recentDrain)}% is >1.65x prev week avg (${fmt2(prevAvg)}%)"
                else -> ""
            }

            HourlyBatteryComparisonPoint(
                slotIndex = slot,
                hourLabel = hourLabel,
                last24HoursDrainPct = round2(recentDrain),
                previousWeekAvgDrainPct = round2(prevAvg),
                isSpike = isSpike,
                spikeNote = spikeNote
            )
        }
    }

    fun buildWeeklySavingsSummary(
        records: List<WakeSamplingBatteryIntervalRecord>,
        live: LiveWakePowerSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ): WeeklyBatterySavingsSummary {
        val cutoff = nowMs - SEVEN_DAYS_MS
        val weekRecords = records.filter { it.timestampMs >= cutoff }

        val bucketsSpec = listOf(
            "Late Night" to (0..5),
            "Morning" to (6..11),
            "Afternoon" to (12..17),
            "Evening" to (18..23)
        )

        val buckets = bucketsSpec.map { (name, range) ->
            val matching = weekRecords.filter { it.hourOfDay in range }
            val savedPct = matching.sumOf { it.estimatedBatterySavedPct.toDouble() }.toFloat()
            val savedMah = (savedPct / 100f) * AppSettingsManager.DEFAULT_BATTERY_CAPACITY_MAH
            val avgMa = if (matching.isNotEmpty()) {
                matching.map { it.actualAdaptivePowerMa }.average().toFloat()
            } else {
                live.adaptiveDrawMa
            }
            TimeOfDaySavingsBucket(
                windowLabel = name,
                hourRangeLabel = String.format(Locale.US, "%02d:00-%02d:00", range.first, range.last + 1),
                savedBatteryPct = round2(savedPct),
                savedMah = round1(savedMah),
                avgAdaptiveDrawMa = round1(avgMa),
                sampleCount = matching.size
            )
        }.sortedByDescending { it.savedBatteryPct }

        val totalWeeklyDrain = round2(
            weekRecords.sumOf { (it.batteryDrainPctPerHour * it.intervalDurationHours).toDouble() }.toFloat()
        )
        val totalWeeklySaved = round2(
            weekRecords.sumOf { it.estimatedBatterySavedPct.toDouble() }.toFloat()
        )
        val totalSavedMah = round1((totalWeeklySaved / 100f) * AppSettingsManager.DEFAULT_BATTERY_CAPACITY_MAH)
        val best = buckets.firstOrNull { it.sampleCount > 0 } ?: buckets.first()
        val spikeCount = weekRecords.count { it.isSpike }

        val narrative = if (weekRecords.isEmpty()) {
            "Current posture saves ${fmt1(live.powerSavedMa)} mA (${fmt1(live.powerSavedPct)}%) vs. high-fidelity sampling. Keep adaptive sampling enabled to accumulate 7-day time-of-day savings."
        } else {
            "Greatest adaptive battery savings occurred during ${best.windowLabel} (${best.hourRangeLabel}), saving ${fmt2(best.savedBatteryPct)}% (${fmt1(best.savedMah)} mAh) out of ${fmt2(totalWeeklySaved)}% weekly savings across ${weekRecords.size} intervals."
        }

        return WeeklyBatterySavingsSummary(
            totalWeeklyDrainPct = totalWeeklyDrain,
            totalWeeklySavedPct = totalWeeklySaved,
            totalWeeklySavedMah = totalSavedMah,
            bestTimeOfDayLabel = "${best.windowLabel} (${best.hourRangeLabel})",
            bestTimeOfDaySavedPct = best.savedBatteryPct,
            topSavingsTimeWindows = buckets,
            spikeCount = spikeCount,
            summaryNarrative = narrative,
            generatedAtMs = nowMs
        )
    }

    /**
     * Builds a comprehensive 5-format ([GemiReportFormat.JSON], [GemiReportFormat.MD],
     * [GemiReportFormat.TXT], [GemiReportFormat.DOC], [GemiReportFormat.PDF]) log & battery
     * usage report for the Analytics Dashboard & Secondary Visualization Overlay.
     */
    fun buildBatterySamplingReportDocument(
        state: WakeBatteryAnalyticsDashboardState
    ): StructuredReportDocument {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val live = state.livePower
        val weekly = state.weeklySummary
        val generatedLabel = dateFmt.format(Date(live.generatedAtMs))
        val spikeIntervals = state.twentyFourHourComparison.filter { it.isSpike }

        val jsonRoot = JSONObject().apply {
            put("reportType", "GemiWakeSamplingBatteryAnalytics")
            put("generatedAtMs", live.generatedAtMs)
            put("generatedAt", generatedLabel)
            put(
                "livePowerBreakdown",
                JSONObject().apply {
                    put("activeMode", live.activeModeLabel)
                    put("highFidelityDrawMa", live.highFidelityDrawMa.toDouble())
                    put("adaptiveDrawMa", live.adaptiveDrawMa.toDouble())
                    put("powerSavedMa", live.powerSavedMa.toDouble())
                    put("powerSavedPct", live.powerSavedPct.toDouble())
                    put("highFidelitySamplingHz", live.highFidelitySamplingHz.toDouble())
                    put("effectiveSamplingHz", live.effectiveSamplingHz.toDouble())
                    put("currentDrainRatePctPerHour", live.currentDrainRatePctPerHour.toDouble())
                    put("adaptiveSensitivityThreshold", live.adaptiveSensitivityThreshold.toDouble())
                    put("isAdaptivePaused", live.isAdaptivePaused)
                    put("isAggressiveMode", live.isAggressiveMode)
                    put("isSmartBatterySaverThrottled", live.isSmartBatterySaverThrottled)
                    put("batteryPercent", live.batteryPercent)
                }
            )
            put(
                "thresholdsAndAlerts",
                JSONObject().apply {
                    put("sixHourDrainPct", live.sixHourDrainPct.toDouble())
                    put("sixHourThresholdPct", live.sixHourThresholdPct.toDouble())
                    put("sixHourThresholdExceeded", live.sixHourThresholdExceeded)
                    put("twentyFourHourDrainPct", live.twentyFourHourDrainPct.toDouble())
                    put("dailyThresholdPct", live.dailyThresholdPct.toDouble())
                    put("dailyThresholdExceeded", live.dailyThresholdExceeded)
                    put("softPowerThresholdPct", live.softPowerThresholdPct.toDouble())
                    put("softPowerThresholdNotificationEnabled", live.softPowerThresholdNotificationEnabled)
                    put("softPowerThresholdExceeded", live.softPowerThresholdExceeded)
                    put("spikeCountLast24h", live.spikeCountLast24h)
                }
            )
            put(
                "weeklySavingsSummary",
                JSONObject().apply {
                    put("totalWeeklyDrainPct", weekly.totalWeeklyDrainPct.toDouble())
                    put("totalWeeklySavedPct", weekly.totalWeeklySavedPct.toDouble())
                    put("totalWeeklySavedMah", weekly.totalWeeklySavedMah.toDouble())
                    put("bestTimeOfDayLabel", weekly.bestTimeOfDayLabel)
                    put("bestTimeOfDaySavedPct", weekly.bestTimeOfDaySavedPct.toDouble())
                    put("summaryNarrative", weekly.summaryNarrative)
                    put(
                        "timeOfDayWindows",
                        JSONArray().apply {
                            weekly.topSavingsTimeWindows.forEach { b ->
                                put(
                                    JSONObject().apply {
                                        put("window", b.windowLabel)
                                        put("hours", b.hourRangeLabel)
                                        put("savedBatteryPct", b.savedBatteryPct.toDouble())
                                        put("savedMah", b.savedMah.toDouble())
                                        put("avgAdaptiveDrawMa", b.avgAdaptiveDrawMa.toDouble())
                                        put("sampleCount", b.sampleCount)
                                    }
                                )
                            }
                        }
                    )
                }
            )
            put(
                "frequencyVsDrainCurve",
                JSONArray().apply {
                    state.frequencyVsDrainCurve.forEach { pt ->
                        put(
                            JSONObject().apply {
                                put("label", pt.label)
                                put("modeTag", pt.modeTag)
                                put("samplingFrequencyHz", pt.samplingFrequencyHz.toDouble())
                                put("batteryDrainRatePctPerHour", pt.batteryDrainRatePctPerHour.toDouble())
                                put("powerDrawMa", pt.powerDrawMa.toDouble())
                                put("isCurrentOperatingPoint", pt.isCurrentOperatingPoint)
                            }
                        )
                    }
                }
            )
            put(
                "sevenDayTrend",
                JSONArray().apply {
                    state.sevenDayTrend.forEach { day ->
                        put(
                            JSONObject().apply {
                                put("dayLabel", day.dayLabel)
                                put("dayKey", day.dayKey)
                                put("currentWeekDrainPct", day.currentWeekDrainPct.toDouble())
                                put("previousWeekDrainPct", day.previousWeekDrainPct.toDouble())
                                put("highFidelityBaselinePct", day.highFidelityBaselinePct.toDouble())
                                put("savedBatteryPct", day.savedBatteryPct.toDouble())
                                put("hasSpike", day.hasSpike)
                                put("spikeLabel", day.spikeLabel)
                            }
                        )
                    }
                }
            )
            put(
                "twentyFourHourComparison",
                JSONArray().apply {
                    state.twentyFourHourComparison.forEach { slot ->
                        put(
                            JSONObject().apply {
                                put("hourLabel", slot.hourLabel)
                                put("last24HoursDrainPct", slot.last24HoursDrainPct.toDouble())
                                put("previousWeekAvgDrainPct", slot.previousWeekAvgDrainPct.toDouble())
                                put("isSpike", slot.isSpike)
                                put("spikeNote", slot.spikeNote)
                            }
                        )
                    }
                }
            )
        }

        val md = buildString {
            appendLine("# Gemi Wake Sampling Battery & Power Optimization Log")
            appendLine()
            appendLine("- **Generated**: $generatedLabel")
            appendLine("- **Active Mode**: ${live.activeModeLabel} (Battery: ${live.batteryPercent}%)")
            appendLine("- **High-Fidelity Draw**: ${fmt1(live.highFidelityDrawMa)} mA (${fmt2(live.highFidelitySamplingHz)} Hz)")
            appendLine("- **Adaptive Draw**: ${fmt1(live.adaptiveDrawMa)} mA (${fmt2(live.effectiveSamplingHz)} Hz) -> **Saves ${fmt1(live.powerSavedMa)} mA (${fmt1(live.powerSavedPct)}%)**")
            appendLine("- **Drain Windows**: 6h=${fmt2(live.sixHourDrainPct)}% (Limit ${fmt1(live.sixHourThresholdPct)}%) | 24h=${fmt2(live.twentyFourHourDrainPct)}% (Limit ${fmt1(live.dailyThresholdPct)}%)")
            appendLine("- **Weekly Summary**: ${weekly.summaryNarrative}")
            appendLine()
            appendLine("## Sampling Frequency vs. Battery Drain Rate")
            appendLine("| Mode | Frequency (Hz) | Drain Rate (%/hr) | Draw (mA) | Active |")
            appendLine("| --- | ---: | ---: | ---: | --- |")
            state.frequencyVsDrainCurve.forEach { pt ->
                appendLine("| ${pt.label} | ${fmt2(pt.samplingFrequencyHz)} | ${fmt2(pt.batteryDrainRatePctPerHour)} | ${fmt1(pt.powerDrawMa)} | ${if (pt.isCurrentOperatingPoint) "CURRENT" else "-"} |")
            }
            appendLine()
            appendLine("## Weekly Savings by Time of Day")
            appendLine("| Time Window | Hours | Saved (%) | Saved (mAh) | Avg Draw (mA) |")
            appendLine("| --- | --- | ---: | ---: | ---: |")
            weekly.topSavingsTimeWindows.forEach { b ->
                appendLine("| ${b.windowLabel} | ${b.hourRangeLabel} | ${fmt2(b.savedBatteryPct)}% | ${fmt1(b.savedMah)} | ${fmt1(b.avgAdaptiveDrawMa)} |")
            }
            appendLine()
            appendLine("## 7-Day Historical Consumption & Spikes")
            appendLine("| Day | Current (%) | Prev Week (%) | Saved (%) | Spike |")
            appendLine("| --- | ---: | ---: | ---: | --- |")
            state.sevenDayTrend.forEach { day ->
                appendLine("| ${day.dayLabel} | ${fmt2(day.currentWeekDrainPct)}% | ${fmt2(day.previousWeekDrainPct)}% | ${fmt2(day.savedBatteryPct)}% | ${if (day.hasSpike) day.spikeLabel else "Normal"} |")
            }
        }

        val txt = buildString {
            appendLine("GEMI WAKE SAMPLING BATTERY & POWER OPTIMIZATION LOG")
            appendLine("Generated: $generatedLabel | Battery: ${live.batteryPercent}% | Mode: ${live.activeModeLabel}")
            appendLine("High-Fidelity: ${fmt1(live.highFidelityDrawMa)} mA @ ${fmt2(live.highFidelitySamplingHz)} Hz (${fmt2(live.highFidelityDrainPctPerHour)}%/hr)")
            appendLine("Adaptive Now:  ${fmt1(live.adaptiveDrawMa)} mA @ ${fmt2(live.effectiveSamplingHz)} Hz (${fmt2(live.currentDrainRatePctPerHour)}%/hr)")
            appendLine("Power Delta:   -${fmt1(live.powerSavedMa)} mA saved (${fmt1(live.powerSavedPct)}% reduction)")
            appendLine("6h Drain: ${fmt2(live.sixHourDrainPct)}% / ${fmt1(live.sixHourThresholdPct)}% | 24h Drain: ${fmt2(live.twentyFourHourDrainPct)}% / ${fmt1(live.dailyThresholdPct)}%")
            appendLine("Weekly Summary: ${weekly.summaryNarrative}")
            appendLine("------------------------------------------------------------")
            appendLine("Sampling Frequency vs. Battery Drain Rate:")
            state.frequencyVsDrainCurve.forEach { pt ->
                val tag = if (pt.isCurrentOperatingPoint) " [CURRENT]" else ""
                appendLine("  - ${pt.label}: ${fmt2(pt.samplingFrequencyHz)} Hz -> ${fmt2(pt.batteryDrainRatePctPerHour)}%/hr (${fmt1(pt.powerDrawMa)} mA)$tag")
            }
            appendLine("------------------------------------------------------------")
            appendLine("Weekly Time-of-Day Savings:")
            weekly.topSavingsTimeWindows.forEach { b ->
                appendLine("  - ${b.windowLabel} (${b.hourRangeLabel}): saved ${fmt2(b.savedBatteryPct)}% (${fmt1(b.savedMah)} mAh)")
            }
            if (spikeIntervals.isNotEmpty()) {
                appendLine("------------------------------------------------------------")
                appendLine("Flagged 24h Battery Spikes (${spikeIntervals.size}):")
                spikeIntervals.forEach { s ->
                    appendLine("  * ${s.hourLabel}: ${fmt2(s.last24HoursDrainPct)}% (${s.spikeNote})")
                }
            }
        }

        val htmlBody = buildString {
            appendLine(
                "<p><strong>Mode:</strong> ${MultiFormatReportExporter.escapeHtml(live.activeModeLabel)} &nbsp;|&nbsp; " +
                    "<strong>High-Fidelity:</strong> ${fmt1(live.highFidelityDrawMa)} mA &nbsp;|&nbsp; " +
                    "<strong>Adaptive:</strong> ${fmt1(live.adaptiveDrawMa)} mA &nbsp;|&nbsp; " +
                    "<strong>Savings:</strong> ${fmt1(live.powerSavedMa)} mA (${fmt1(live.powerSavedPct)}%)</p>"
            )
            appendLine(
                "<p><strong>6h Drain:</strong> ${fmt2(live.sixHourDrainPct)}% (Threshold ${fmt1(live.sixHourThresholdPct)}%) &nbsp;|&nbsp; " +
                    "<strong>24h Drain:</strong> ${fmt2(live.twentyFourHourDrainPct)}% (Daily Limit ${fmt1(live.dailyThresholdPct)}%)</p>"
            )
            appendLine("<p><strong>Weekly Savings Summary:</strong> ${MultiFormatReportExporter.escapeHtml(weekly.summaryNarrative)}</p>")
            appendLine("<h2>Sampling Frequency vs. Battery Drain Rate</h2>")
            appendLine("<table><thead><tr><th>Profile</th><th>Freq (Hz)</th><th>Drain (%/hr)</th><th>Power (mA)</th><th>Status</th></tr></thead><tbody>")
            state.frequencyVsDrainCurve.forEach { pt ->
                val cls = if (pt.isCurrentOperatingPoint) "badge-ok" else ""
                appendLine(
                    "<tr><td>${MultiFormatReportExporter.escapeHtml(pt.label)}</td>" +
                        "<td>${fmt2(pt.samplingFrequencyHz)}</td>" +
                        "<td>${fmt2(pt.batteryDrainRatePctPerHour)}%</td>" +
                        "<td>${fmt1(pt.powerDrawMa)} mA</td>" +
                        "<td class='$cls'>${if (pt.isCurrentOperatingPoint) "ACTIVE" else pt.modeTag}</td></tr>"
                )
            }
            appendLine("</tbody></table>")
            appendLine("<h2>Weekly Savings by Time of Day</h2>")
            appendLine("<table><thead><tr><th>Window</th><th>Hours</th><th>Saved (%)</th><th>Saved (mAh)</th></tr></thead><tbody>")
            weekly.topSavingsTimeWindows.forEach { b ->
                appendLine(
                    "<tr><td>${MultiFormatReportExporter.escapeHtml(b.windowLabel)}</td>" +
                        "<td>${b.hourRangeLabel}</td>" +
                        "<td class='badge-ok'>${fmt2(b.savedBatteryPct)}%</td>" +
                        "<td>${fmt1(b.savedMah)} mAh</td></tr>"
                )
            }
            appendLine("</tbody></table>")
            appendLine("<h2>7-Day Battery Impact Trend</h2>")
            appendLine("<table><thead><tr><th>Day</th><th>Current Week (%)</th><th>Prev Week (%)</th><th>Saved (%)</th><th>Spike Status</th></tr></thead><tbody>")
            state.sevenDayTrend.forEach { day ->
                val cls = if (day.hasSpike) "badge-warn" else "badge-ok"
                appendLine(
                    "<tr><td>${day.dayLabel}</td>" +
                        "<td>${fmt2(day.currentWeekDrainPct)}%</td>" +
                        "<td>${fmt2(day.previousWeekDrainPct)}%</td>" +
                        "<td>${fmt2(day.savedBatteryPct)}%</td>" +
                        "<td class='$cls'>${MultiFormatReportExporter.escapeHtml(if (day.hasSpike) day.spikeLabel else "Normal")}</td></tr>"
                )
            }
            appendLine("</tbody></table>")
        }

        val pdfLines = buildList {
            add("Active Mode: ${live.activeModeLabel} | Device Battery: ${live.batteryPercent}%")
            add("High-Fidelity Draw: ${fmt1(live.highFidelityDrawMa)} mA (${fmt2(live.highFidelitySamplingHz)} Hz)")
            add("Adaptive Draw: ${fmt1(live.adaptiveDrawMa)} mA (${fmt2(live.effectiveSamplingHz)} Hz)")
            add("Live Savings: ${fmt1(live.powerSavedMa)} mA (${fmt1(live.powerSavedPct)}% reduction)")
            add("6h Drain: ${fmt2(live.sixHourDrainPct)}% / ${fmt1(live.sixHourThresholdPct)}% | 24h Drain: ${fmt2(live.twentyFourHourDrainPct)}% / ${fmt1(live.dailyThresholdPct)}%")
            add("")
            add("Weekly Adaptive Savings Summary:")
            add(weekly.summaryNarrative)
            weekly.topSavingsTimeWindows.forEach { b ->
                add("  - ${b.windowLabel} (${b.hourRangeLabel}): ${fmt2(b.savedBatteryPct)}% saved (${fmt1(b.savedMah)} mAh)")
            }
            add("")
            add("Wake Sampling Frequency vs. Battery Drain Rate:")
            state.frequencyVsDrainCurve.forEach { pt ->
                val marker = if (pt.isCurrentOperatingPoint) " [CURRENT]" else ""
                add("  - ${pt.label}: ${fmt2(pt.samplingFrequencyHz)} Hz -> ${fmt2(pt.batteryDrainRatePctPerHour)}%/hr (${fmt1(pt.powerDrawMa)} mA)$marker")
            }
            add("")
            add("7-Day Historical Trend:")
            state.sevenDayTrend.forEach { day ->
                val flag = if (day.hasSpike) " [SPIKE: ${day.spikeLabel}]" else ""
                add("  - ${day.dayLabel}: ${fmt2(day.currentWeekDrainPct)}% (prev ${fmt2(day.previousWeekDrainPct)}%, saved ${fmt2(day.savedBatteryPct)}%)$flag")
            }
        }

        return StructuredReportDocument(
            title = "Gemi Wake Battery & Sampling Analytics Report",
            subtitle = "Power Draw Delta, 7-Day Trend, Spike Log & Weekly Savings",
            generatedAtLabel = generatedLabel,
            jsonContent = jsonRoot.toString(2),
            markdownContent = md,
            plainTextContent = txt,
            htmlBodyContent = htmlBody,
            pdfLines = pdfLines
        )
    }

    private fun sumWindowDrainPct(
        records: List<WakeSamplingBatteryIntervalRecord>,
        startMs: Long,
        endMs: Long,
        fallbackCurrentPctHr: Float
    ): Float {
        val windowRecs = records.filter { it.timestampMs in startMs..endMs }
        return if (windowRecs.isNotEmpty()) {
            windowRecs.sumOf { (it.batteryDrainPctPerHour * it.intervalDurationHours).toDouble() }.toFloat()
        } else {
            fallbackCurrentPctHr.coerceAtLeast(0f)
        }
    }

    private fun serializeIntervals(list: List<WakeSamplingBatteryIntervalRecord>): String {
        val arr = JSONArray()
        list.take(MAX_STORED_INTERVALS).forEach { rec ->
            arr.put(
                JSONObject().apply {
                    put("timestampMs", rec.timestampMs)
                    put("hourOfDay", rec.hourOfDay)
                    put("dayKey", rec.dayKey)
                    put("modeName", rec.modeName)
                    put("samplingFrequencyHz", rec.samplingFrequencyHz.toDouble())
                    put("highFidelityPowerMa", rec.highFidelityPowerMa.toDouble())
                    put("actualAdaptivePowerMa", rec.actualAdaptivePowerMa.toDouble())
                    put("batteryDrainPctPerHour", rec.batteryDrainPctPerHour.toDouble())
                    put("estimatedBatterySavedPct", rec.estimatedBatterySavedPct.toDouble())
                    put("intervalDurationHours", rec.intervalDurationHours.toDouble())
                    put("isSpike", rec.isSpike)
                    put("spikeReason", rec.spikeReason)
                }
            )
        }
        return arr.toString()
    }

    private fun parseIntervals(raw: String?): List<WakeSamplingBatteryIntervalRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        WakeSamplingBatteryIntervalRecord(
                            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
                            hourOfDay = obj.optInt("hourOfDay", 0).coerceIn(0, 23),
                            dayKey = obj.optString("dayKey", ""),
                            modeName = obj.optString("modeName", "BALANCED_ADAPTIVE"),
                            samplingFrequencyHz = obj.optDouble("samplingFrequencyHz", 4.55).toFloat(),
                            highFidelityPowerMa = obj.optDouble("highFidelityPowerMa", 68.0).toFloat(),
                            actualAdaptivePowerMa = obj.optDouble("actualAdaptivePowerMa", 24.5).toFloat(),
                            batteryDrainPctPerHour = obj.optDouble("batteryDrainPctPerHour", 0.57).toFloat(),
                            estimatedBatterySavedPct = obj.optDouble("estimatedBatterySavedPct", 0.25).toFloat(),
                            intervalDurationHours = obj.optDouble("intervalDurationHours", 0.25).toFloat(),
                            isSpike = obj.optBoolean("isSpike", false),
                            spikeReason = obj.optString("spikeReason", "")
                        )
                    )
                }
            }.sortedByDescending { it.timestampMs }.take(MAX_STORED_INTERVALS)
        }.getOrDefault(emptyList())
    }

    private fun prefs(context: Context): SharedPreferences {
        val appCtx = context.applicationContext ?: context
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f
    private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
    private fun round3(v: Float): Float = (v * 1000f).roundToInt() / 1000f
    private fun fmt1(v: Float): String = String.format(Locale.US, "%.1f", v)
    private fun fmt2(v: Float): String = String.format(Locale.US, "%.2f", v)
}
