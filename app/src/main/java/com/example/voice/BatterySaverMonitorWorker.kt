package com.example.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

enum class SyncThrottleTier(
    val displayLabel: String,
    val intervalMinutes: Long
) {
    NORMAL_15M("Normal (15m)", 15L),
    THROTTLED_60M("Throttled (60m)", 60L),
    DEEP_CONSERVATION_120M("Conservation (120m)", 120L)
}

/**
 * Snapshot of the real-time wake-word detection battery-saver state exposed to Settings UI
 * and diagnostic monitors.
 */
data class WakeBatterySaverUiState(
    val batteryPercent: Int = 100,
    val thresholdPercent: Int = BatterySaverMonitorWorker.LOW_BATTERY_PAUSE_THRESHOLD_PCT,
    val isCharging: Boolean = false,
    val isSystemPowerSaveMode: Boolean = false,
    val isBelowThresholdUnplugged: Boolean = false,
    val isWakeBatterySaverActive: Boolean = false,
    val isSmartBatterySaverEnabled: Boolean = false,
    val isSmartBatterySaverThrottled: Boolean = false,
    val syncThrottleTier: SyncThrottleTier = SyncThrottleTier.NORMAL_15M,
    val syncBatteryThresholdPercent: Int = 20,
    val backgroundSyncThrottleEnabled: Boolean = true
) {
    val statusBadgeLabel: String
        get() = if (isWakeBatterySaverActive) {
            "ACTIVE • PAUSED (<$thresholdPercent%)"
        } else {
            "DISABLED • NORMAL (≥$thresholdPercent%)"
        }

    val statusShortBadge: String
        get() = if (isWakeBatterySaverActive) "ACTIVE" else "DISABLED"

    val detailSummary: String
        get() = when {
            isBelowThresholdUnplugged ->
                "Battery at $batteryPercent% (below $thresholdPercent% threshold) — wake-word detection paused to conserve power"
            isSystemPowerSaveMode && isWakeBatterySaverActive ->
                "System Battery Saver active ($batteryPercent%) — wake-word detection paused"
            isCharging ->
                "Battery at $batteryPercent% (Charging) — wake-word battery-saver disabled"
            else ->
                "Battery at $batteryPercent% (≥$thresholdPercent% threshold) — wake-word detection active"
        }
}

/**
 * WorkManager [CoroutineWorker] + real-time background [BroadcastReceiver] observer that monitors
 * both Android's Battery Saver mode ([PowerManager.isPowerSaveMode]) and live device battery level
 * (`< 15%` unplugged threshold), pausing [SpeechRecognitionCoordinator], [AudioRecorder], and
 * [WakeWordVoiceService] microphone hardware when power drops below `15%` (or System Battery Saver
 * turns on) while not in active voice use.
 *
 * - Observes `Intent.ACTION_BATTERY_CHANGED`, `ACTION_BATTERY_LOW`, `ACTION_BATTERY_OKAY`,
 *   `ACTION_POWER_CONNECTED`, `ACTION_POWER_DISCONNECTED`, and `ACTION_POWER_SAVE_MODE_CHANGED`
 *   in the background via [registerBackgroundBatteryObserver].
 * - Runs on a periodic 15-minute schedule ([schedulePeriodicWork]) and immediately when the app
 *   transitions to the background ([enqueueImmediateCheck]).
 * - Automatically resumes listening when battery rises to `>= 15%` / starts charging and Battery Saver turns off.
 */
class BatterySaverMonitorWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val state = evaluateAndApplyBatteryState(applicationContext)
            Result.success(
                Data.Builder()
                    .putBoolean(KEY_BATTERY_SAVER_ACTIVE, state.isWakeBatterySaverActive)
                    .putInt(KEY_BATTERY_PERCENT, state.batteryPercent)
                    .putBoolean(KEY_LOW_BATTERY_TRIGGERED, state.isBelowThresholdUnplugged)
                    .putBoolean(KEY_PAUSED_COORDINATOR, _isPausedByBatterySaver.value)
                    .putBoolean(KEY_AUTO_RESUMED, lastEvaluationAutoResumed)
                    .build()
            )
        } catch (e: Exception) {
            Log.w(TAG, "BatterySaverMonitorWorker encountered error: ${e.message}", e)
            Result.success()
        }
    }

    companion object {
        private const val TAG = "BatterySaverWorker"

        /** Battery percentage threshold below which (`< 15%` unplugged) wake-word detection pauses to conserve power. */
        const val LOW_BATTERY_PAUSE_THRESHOLD_PCT = 15

        const val UNIQUE_PERIODIC_WORK_NAME = "gemini_wake_battery_saver_periodic_monitor"
        const val UNIQUE_IMMEDIATE_WORK_NAME = "gemini_wake_battery_saver_immediate_check"
        const val PERIODIC_INTERVAL_MINUTES = 15L

        const val KEY_BATTERY_SAVER_ACTIVE = "battery_saver_active"
        const val KEY_BATTERY_PERCENT = "battery_percent"
        const val KEY_LOW_BATTERY_TRIGGERED = "low_battery_below_15_triggered"
        const val KEY_PAUSED_COORDINATOR = "paused_coordinator"
        const val KEY_AUTO_RESUMED = "auto_resumed"

        private val _isPausedByBatterySaver = MutableStateFlow(false)
        val isPausedByBatterySaver: StateFlow<Boolean> = _isPausedByBatterySaver.asStateFlow()

        private val _batterySaverUiState = MutableStateFlow(WakeBatterySaverUiState())
        val batterySaverUiState: StateFlow<WakeBatterySaverUiState> = _batterySaverUiState.asStateFlow()

        private val _smartBatterySaverToastEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val smartBatterySaverToastEvent: SharedFlow<String> = _smartBatterySaverToastEvent.asSharedFlow()

        @Volatile
        private var lastSmartSaverThrottledState: Boolean = false

        @Volatile
        private var lastEvaluationAutoResumed: Boolean = false

        @Volatile
        private var coordinatorRef: WeakReference<SpeechRecognitionCoordinator>? = null

        @Volatile
        private var audioRecorderRef: WeakReference<AudioRecorder>? = null

        @Volatile
        var isActiveVoiceUseProvider: (() -> Boolean)? = null

        @Volatile
        var onBatterySaverStateChanged: ((pausedByBatterySaver: Boolean) -> Unit)? = null

        /** Optional test overrides for deterministic unit & Robolectric tests. */
        @Volatile
        var powerSaveModeOverrideForTesting: Boolean? = null

        @Volatile
        var batteryPercentOverrideForTesting: Int? = null

        @Volatile
        var isChargingOverrideForTesting: Boolean? = null

        private val observerLock = Any()

        @Volatile
        private var isBackgroundObserverRegistered = false

        @Volatile
        private var registeredAppContext: Context? = null

        private val backgroundBatteryReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val ctx = context?.applicationContext ?: registeredAppContext ?: return
                val action = intent?.action ?: return
                when (action) {
                    Intent.ACTION_BATTERY_CHANGED -> {
                        evaluateAndApplyBatteryState(ctx, explicitBatteryIntent = intent)
                    }
                    Intent.ACTION_BATTERY_LOW,
                    Intent.ACTION_BATTERY_OKAY,
                    Intent.ACTION_POWER_CONNECTED,
                    Intent.ACTION_POWER_DISCONNECTED,
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                        evaluateAndApplyBatteryState(ctx, explicitBatteryIntent = null)
                    }
                }
            }
        }

        fun resetTestingOverrides() {
            powerSaveModeOverrideForTesting = null
            batteryPercentOverrideForTesting = null
            isChargingOverrideForTesting = null
            lastSmartSaverThrottledState = false
        }

        /**
         * Registers the application-scoped background battery & power-save observer if not already active,
         * immediately hydrating [batterySaverUiState] from the sticky `ACTION_BATTERY_CHANGED` broadcast.
         */
        fun registerBackgroundBatteryObserver(context: Context) {
            val appCtx = context.applicationContext ?: context
            synchronized(observerLock) {
                registeredAppContext = appCtx
                if (!isBackgroundObserverRegistered) {
                    runCatching {
                        val filter = IntentFilter().apply {
                            addAction(Intent.ACTION_BATTERY_CHANGED)
                            addAction(Intent.ACTION_BATTERY_LOW)
                            addAction(Intent.ACTION_BATTERY_OKAY)
                            addAction(Intent.ACTION_POWER_CONNECTED)
                            addAction(Intent.ACTION_POWER_DISCONNECTED)
                            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                        }
                        ContextCompat.registerReceiver(
                            appCtx,
                            backgroundBatteryReceiver,
                            filter,
                            ContextCompat.RECEIVER_NOT_EXPORTED
                        )
                        isBackgroundObserverRegistered = true
                    }.onFailure { e ->
                        Log.w(TAG, "Unable to register backgroundBatteryReceiver: ${e.message}")
                    }
                }
            }
            refreshBatterySaverStatus(appCtx)
        }

        fun unregisterBackgroundBatteryObserver(context: Context) {
            val appCtx = context.applicationContext ?: registeredAppContext ?: context
            synchronized(observerLock) {
                if (isBackgroundObserverRegistered) {
                    runCatching { appCtx.unregisterReceiver(backgroundBatteryReceiver) }
                    isBackgroundObserverRegistered = false
                }
            }
        }

        /**
         * Registers the active [SpeechRecognitionCoordinator] and [AudioRecorder] instances
         * so [BatterySaverMonitorWorker] and the background battery observer can directly pause and resume them.
         */
        fun registerVoiceComponents(
            coordinator: SpeechRecognitionCoordinator,
            audioRecorder: AudioRecorder,
            activeUseChecker: () -> Boolean,
            onStateChanged: (Boolean) -> Unit = {}
        ) {
            coordinatorRef = WeakReference(coordinator)
            audioRecorderRef = WeakReference(audioRecorder)
            isActiveVoiceUseProvider = activeUseChecker
            onBatterySaverStateChanged = onStateChanged
        }

        /**
         * Returns `true` if Android Battery Saver ([PowerManager.isPowerSaveMode]) is currently enabled.
         */
        fun isBatterySaverActive(context: Context): Boolean {
            powerSaveModeOverrideForTesting?.let { return it }
            val powerManager = context.applicationContext
                .getSystemService(Context.POWER_SERVICE) as? PowerManager
            return powerManager?.isPowerSaveMode == true
        }

        /**
         * Reads `(batteryPercent, isCharging)` from test overrides, an explicit [Intent.ACTION_BATTERY_CHANGED],
         * or the sticky system broadcast, falling back gracefully to `(100, false)` in unconfigured unit tests.
         */
        fun readBatteryTelemetry(
            context: Context,
            explicitBatteryIntent: Intent? = null
        ): Pair<Int, Boolean> {
            val overridePct = batteryPercentOverrideForTesting
            val overrideCharging = isChargingOverrideForTesting
            if (overridePct != null && overrideCharging != null) {
                return overridePct.coerceIn(0, 100) to overrideCharging
            }

            val appCtx = context.applicationContext ?: context
            val batteryIntent = explicitBatteryIntent?.takeIf { it.action == Intent.ACTION_BATTERY_CHANGED }
                ?: runCatching {
                    appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                }.getOrNull()

            var resolvedPct: Int? = overridePct?.coerceIn(0, 100)
            var resolvedCharging: Boolean? = overrideCharging

            if (batteryIntent != null) {
                if (resolvedPct == null) {
                    val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (level >= 0 && scale > 0) {
                        resolvedPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
                    }
                }
                if (resolvedCharging == null) {
                    val status = batteryIntent.getIntExtra(
                        BatteryManager.EXTRA_STATUS,
                        BatteryManager.BATTERY_STATUS_UNKNOWN
                    )
                    val plugged = batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                    resolvedCharging = plugged != 0 ||
                        status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL
                }
            }

            if (resolvedPct == null) {
                val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val capacity = runCatching {
                    bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                }.getOrDefault(-1)
                resolvedPct = if (capacity in 1..100) capacity else 100
            }

            return resolvedPct to (resolvedCharging ?: false)
        }

        fun resolveSyncThrottleTier(
            batteryPercent: Int,
            isCharging: Boolean,
            isSystemPowerSaveMode: Boolean,
            throttleEnabled: Boolean,
            userThresholdPercent: Int
        ): SyncThrottleTier {
            if (!throttleEnabled || isCharging) return SyncThrottleTier.NORMAL_15M
            val safeThreshold = userThresholdPercent.coerceIn(
                com.example.util.AppSettingsManager.MIN_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT,
                com.example.util.AppSettingsManager.MAX_BACKGROUND_SYNC_BATTERY_THRESHOLD_PCT
            )
            return when {
                isSystemPowerSaveMode || batteryPercent in 0..LOW_BATTERY_PAUSE_THRESHOLD_PCT ->
                    SyncThrottleTier.DEEP_CONSERVATION_120M
                batteryPercent in 0..safeThreshold ->
                    SyncThrottleTier.THROTTLED_60M
                else -> SyncThrottleTier.NORMAL_15M
            }
        }

        fun setBackgroundSyncThrottleSettings(
            context: Context,
            enabled: Boolean,
            thresholdPercent: Int
        ): WakeBatterySaverUiState {
            val appCtx = context.applicationContext ?: context
            com.example.util.AppSettingsManager.setBackgroundSyncThrottleEnabled(appCtx, enabled)
            com.example.util.AppSettingsManager.setBackgroundSyncBatteryThresholdPct(appCtx, thresholdPercent)
            return evaluateAndApplyBatteryState(appCtx)
        }

        /**
         * Refreshes [batterySaverUiState] without mutating active pause state unless needed.
         */
        fun refreshBatterySaverStatus(
            context: Context,
            explicitBatteryIntent: Intent? = null
        ): WakeBatterySaverUiState {
            val (pct, charging) = readBatteryTelemetry(context, explicitBatteryIntent)
            val powerSave = isBatterySaverActive(context)
            val belowThresholdUnplugged = pct in 0 until LOW_BATTERY_PAUSE_THRESHOLD_PCT && !charging
            val activePause = _isPausedByBatterySaver.value ||
                WakeWordVoiceService.isBatterySaverPausedGlobal.value ||
                belowThresholdUnplugged ||
                powerSave
            val smartEnabled = com.example.util.AppSettingsManager.isSmartBatterySaverEnabled(context)
            val smartThrottled = smartEnabled && !charging &&
                pct in 0 until com.example.util.AppSettingsManager.SMART_BATTERY_SAVER_THRESHOLD_PCT
            val syncThrottleEnabled = com.example.util.AppSettingsManager.isBackgroundSyncThrottleEnabled(context)
            val syncThresholdPct = com.example.util.AppSettingsManager.getBackgroundSyncBatteryThresholdPct(context)
            val syncTier = resolveSyncThrottleTier(
                batteryPercent = pct,
                isCharging = charging,
                isSystemPowerSaveMode = powerSave,
                throttleEnabled = syncThrottleEnabled,
                userThresholdPercent = syncThresholdPct
            )
            val updated = WakeBatterySaverUiState(
                batteryPercent = pct,
                thresholdPercent = LOW_BATTERY_PAUSE_THRESHOLD_PCT,
                isCharging = charging,
                isSystemPowerSaveMode = powerSave,
                isBelowThresholdUnplugged = belowThresholdUnplugged,
                isWakeBatterySaverActive = activePause,
                isSmartBatterySaverEnabled = smartEnabled,
                isSmartBatterySaverThrottled = smartThrottled,
                syncThrottleTier = syncTier,
                syncBatteryThresholdPercent = syncThresholdPct,
                backgroundSyncThrottleEnabled = syncThrottleEnabled
            )
            _batterySaverUiState.value = updated
            return updated
        }

        /**
         * Evaluates both the `< 15%` low-battery threshold and Android Battery Saver state,
         * as well as the `< 20%` Smart Battery Saver adaptive throttling mode and configurable
         * background sync throttling tier, pausing or auto-resuming accordingly.
         */
        fun evaluateAndApplyBatteryState(
            context: Context,
            explicitBatteryIntent: Intent? = null
        ): WakeBatterySaverUiState {
            val appCtx = context.applicationContext ?: context
            val (pct, charging) = readBatteryTelemetry(appCtx, explicitBatteryIntent)
            val isPowerSaveActive = isBatterySaverActive(appCtx)
            val isBelowThresholdUnplugged = pct in 0 until LOW_BATTERY_PAUSE_THRESHOLD_PCT && !charging
            val smartSaverEnabled = com.example.util.AppSettingsManager.isSmartBatterySaverEnabled(appCtx)
            val smartSaverThrottledNow = smartSaverEnabled && !charging &&
                pct in 0 until com.example.util.AppSettingsManager.SMART_BATTERY_SAVER_THRESHOLD_PCT
            val syncThrottleEnabled = com.example.util.AppSettingsManager.isBackgroundSyncThrottleEnabled(appCtx)
            val syncThresholdPct = com.example.util.AppSettingsManager.getBackgroundSyncBatteryThresholdPct(appCtx)
            val syncTier = resolveSyncThrottleTier(
                batteryPercent = pct,
                isCharging = charging,
                isSystemPowerSaveMode = isPowerSaveActive,
                throttleEnabled = syncThrottleEnabled,
                userThresholdPercent = syncThresholdPct
            )
            val shouldConservePower = isPowerSaveActive || isBelowThresholdUnplugged
            val inActiveUse = isInActiveVoiceUse()

            lastEvaluationAutoResumed = false

            WakeWordVoiceService.setSmartBatterySaverThrottled(smartSaverThrottledNow, appCtx)
            if (smartSaverThrottledNow && !lastSmartSaverThrottledState) {
                _smartBatterySaverToastEvent.tryEmit(
                    "Smart Battery Saver active ($pct% < 20%): background wake sampling throttled"
                )
            }
            lastSmartSaverThrottledState = smartSaverThrottledNow

            runCatching {
                com.example.bridge.ChromeSyncWorker.applyBatteryThrottleInterval(
                    context = appCtx,
                    intervalMinutes = syncTier.intervalMinutes
                )
            }

            Log.d(
                TAG,
                "Battery check: pct=$pct%, charging=$charging, below15=$isBelowThresholdUnplugged, " +
                    "smartSaver20=$smartSaverThrottledNow, syncTier=${syncTier.name}(thresh=$syncThresholdPct%), " +
                    "powerSave=$isPowerSaveActive, inActiveUse=$inActiveUse, wasPaused=${_isPausedByBatterySaver.value}"
            )

            if (shouldConservePower && !inActiveUse) {
                applyBatterySaverPause(appCtx)
            } else if (!shouldConservePower && _isPausedByBatterySaver.value) {
                resumeFromBatterySaverPause(appCtx)
                lastEvaluationAutoResumed = true
            }

            runCatching {
                com.example.analytics.WakeSamplingBatteryAnalyticsManager.recordIntervalSample(
                    context = appCtx,
                    forceRecord = false
                )
            }

            val updated = WakeBatterySaverUiState(
                batteryPercent = pct,
                thresholdPercent = LOW_BATTERY_PAUSE_THRESHOLD_PCT,
                isCharging = charging,
                isSystemPowerSaveMode = isPowerSaveActive,
                isBelowThresholdUnplugged = isBelowThresholdUnplugged,
                isWakeBatterySaverActive = _isPausedByBatterySaver.value || WakeWordVoiceService.isBatterySaverPausedGlobal.value,
                isSmartBatterySaverEnabled = smartSaverEnabled,
                isSmartBatterySaverThrottled = smartSaverThrottledNow,
                syncThrottleTier = syncTier,
                syncBatteryThresholdPercent = syncThresholdPct,
                backgroundSyncThrottleEnabled = syncThrottleEnabled
            )
            _batterySaverUiState.value = updated
            return updated
        }

        /**
         * Returns `true` if the user is actively speaking a command, recording a snippet,
         * or receiving a live AI / TTS response (so we never cut off an active turn).
         */
        fun isInActiveVoiceUse(): Boolean {
            val providerResult = isActiveVoiceUseProvider?.invoke() ?: false
            val coordinatorProcessing = coordinatorRef?.get()?.isProcessing == true
            val recorderCapturing = audioRecorderRef?.get()?.isRecording == true
            return providerResult || coordinatorProcessing || recorderCapturing
        }

        /**
         * Pauses [SpeechRecognitionCoordinator], [AudioRecorder], and [WakeWordVoiceService]
         * to conserve battery while `< 15%` unplugged or System Battery Saver is active.
         */
        fun applyBatterySaverPause(context: Context) {
            _isPausedByBatterySaver.value = true
            coordinatorRef?.get()?.setIntentionallyPaused(true)
            audioRecorderRef?.get()?.setIntentionallyPaused(true)
            WakeWordVoiceService.setIntentionallyPaused(true)
            WakeWordVoiceService.setBatterySaverPaused(true)
            WakeWordVoiceService.startServiceSafely(
                context = context.applicationContext ?: context,
                action = WakeWordVoiceService.ACTION_BATTERY_SAVER_PAUSE
            )
            _batterySaverUiState.value = _batterySaverUiState.value.copy(isWakeBatterySaverActive = true)
            onBatterySaverStateChanged?.invoke(true)
        }

        /**
         * Clears the Battery Saver pause flag and resumes [SpeechRecognitionCoordinator]
         * and [WakeWordVoiceService] when battery recovers (`>= 15%` or charging) and Battery Saver turns off.
         */
        fun resumeFromBatterySaverPause(context: Context) {
            _isPausedByBatterySaver.value = false
            if (!WakeWordVoiceService.isSleepModeGlobal.value) {
                coordinatorRef?.get()?.setIntentionallyPaused(false)
                audioRecorderRef?.get()?.setIntentionallyPaused(false)
                WakeWordVoiceService.setIntentionallyPaused(false)
            }
            WakeWordVoiceService.setBatterySaverPaused(false)
            WakeWordVoiceService.startServiceSafely(
                context = context.applicationContext ?: context,
                action = WakeWordVoiceService.ACTION_BATTERY_SAVER_RESUME
            )
            _batterySaverUiState.value = _batterySaverUiState.value.copy(
                isBelowThresholdUnplugged = false,
                isWakeBatterySaverActive = false
            )
            onBatterySaverStateChanged?.invoke(false)
        }

        /**
         * Schedules the periodic 15-minute WorkManager battery-saver monitor task and registers
         * the real-time background battery observer.
         */
        fun schedulePeriodicWork(context: Context) {
            val appCtx = context.applicationContext ?: context
            registerBackgroundBatteryObserver(appCtx)
            try {
                val request = PeriodicWorkRequestBuilder<BatterySaverMonitorWorker>(
                    PERIODIC_INTERVAL_MINUTES,
                    TimeUnit.MINUTES
                )
                    .addTag(UNIQUE_PERIODIC_WORK_NAME)
                    .build()

                WorkManager.getInstance(appCtx).enqueueUniquePeriodicWork(
                    UNIQUE_PERIODIC_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            } catch (e: Exception) {
                Log.w(TAG, "Unable to schedule periodic BatterySaverMonitorWorker: ${e.message}")
            }
        }

        /**
         * Enqueues an immediate one-time WorkManager battery-saver check (e.g., when the app
         * moves to the background or when power state changes).
         */
        fun enqueueImmediateCheck(context: Context) {
            val appCtx = context.applicationContext ?: context
            registerBackgroundBatteryObserver(appCtx)
            try {
                val request = OneTimeWorkRequestBuilder<BatterySaverMonitorWorker>()
                    .addTag(UNIQUE_IMMEDIATE_WORK_NAME)
                    .build()

                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    UNIQUE_IMMEDIATE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request
                )
            } catch (e: Exception) {
                Log.w(TAG, "Unable to enqueue immediate BatterySaverMonitorWorker check: ${e.message}")
            }
        }
    }
}
