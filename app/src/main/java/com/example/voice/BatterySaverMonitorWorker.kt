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
import com.example.util.rethrowIfCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

enum class AdaptiveSyncBatteryTier(
    val shortBadge: String,
    val accessibleSummary: String
) {
    GREEN_ABOVE_50("Green (>50%)", "Battery healthy above 50% — Adaptive Sync glowing green"),
    HEALTHY_34_TO_50("Healthy (34–50%)", "Battery steady between 34% and 50% — Adaptive Sync active"),
    ORANGE_LOW_POWER_33("Low Power (≤33%)", "Battery at or below 33% — Low Power reminder active"),
    RED_PULSE_BELOW_20("Critical (<20%)", "Battery below 20% — Adaptive Sync pulsing red"),
    PAUSED_CRITICAL_OR_SAVER("Paused (<15% / Saver)", "Battery below 15% or Battery Saver active — Room-to-Firestore sync paused")
}

data class AdaptiveSyncFlushResult(
    val usedLowBatteryOverride: Boolean,
    val noticeMessage: String,
    val synchronizedVoiceSessionState: VoiceSessionState = VoiceSessionState.IDLE,
    val voiceSessionSyncSummary: String = ""
)

/**
 * Snapshot of the real-time wake-word detection & Adaptive Sync battery-saver state exposed to
 * TopAppBar pills, global alerts, Settings UI, and diagnostic monitors.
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
    val backgroundSyncThrottleEnabled: Boolean = true,
    val adaptiveSyncEnabled: Boolean = true,
    val adaptiveSyncTier: AdaptiveSyncBatteryTier = AdaptiveSyncBatteryTier.GREEN_ABOVE_50,
    val isManualLowBatterySyncOverride: Boolean = false,
    val isRoomFirestoreSyncPausedByAdaptiveSync: Boolean = false,
    val autoResetErrorCorrectionEnabled: Boolean = true,
    val autoResetOverrideOnLowBatteryEnabled: Boolean = true,
    val isLowPowerReminderPromptVisible: Boolean = false,
    val lastAutoCorrectedErrorSummary: String? = null,
    val lastOverrideAutoResetNotice: String? = null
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
            rethrowIfCancellation(e)
            Log.w(TAG, "BatterySaverMonitorWorker encountered error: ${e.message}", e)
            Result.success()
        }
    }

    companion object {
        private const val TAG = "BatterySaverWorker"

        /** Battery percentage threshold at or below which (`<= 33%` unplugged) Adaptive Sync turns orange & shows Low Power reminder. */
        const val LOW_POWER_REMINDER_THRESHOLD_PCT = 33

        /** Battery percentage threshold below which (`< 20%` unplugged) Adaptive Sync pulses red. */
        const val CRITICAL_RED_PULSE_THRESHOLD_PCT = 20

        /** Battery percentage threshold below which (`< 15%` unplugged) wake-word & Room-to-Firestore sync pause to conserve power. */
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

        private val _smartBatterySaverToastEvent = MutableSharedFlow<String>(extraBufferCapacity = 12)
        val smartBatterySaverToastEvent: SharedFlow<String> = _smartBatterySaverToastEvent.asSharedFlow()

        @Volatile
        private var lastSmartSaverThrottledState: Boolean = false

        @Volatile
        private var lastEvaluationAutoResumed: Boolean = false

        @Volatile
        private var wasCriticalLowPowerOrSaver: Boolean = false

        @Volatile
        private var lowPowerReminderDismissedForDrop: Boolean = false

        @Volatile
        private var notifiedThreshold33ForDrop: Boolean = false

        @Volatile
        private var notifiedThreshold20ForDrop: Boolean = false

        @Volatile
        private var notifiedThreshold15ForDrop: Boolean = false

        @Volatile
        private var lastAutoCorrectedErrorSummary: String? = null

        @Volatile
        private var lastOverrideAutoResetNotice: String? = null

        @Volatile
        private var lastErrorRecoveryAttemptMs: Long = 0L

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
            wasCriticalLowPowerOrSaver = false
            lowPowerReminderDismissedForDrop = false
            notifiedThreshold33ForDrop = false
            notifiedThreshold20ForDrop = false
            notifiedThreshold15ForDrop = false
            lastAutoCorrectedErrorSummary = null
            lastOverrideAutoResetNotice = null
            lastErrorRecoveryAttemptMs = 0L
            _isPausedByBatterySaver.value = false
            _batterySaverUiState.value = WakeBatterySaverUiState()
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

        fun resolveAdaptiveSyncTier(
            batteryPercent: Int,
            isCharging: Boolean,
            isSystemPowerSaveMode: Boolean
        ): AdaptiveSyncBatteryTier {
            return when {
                isSystemPowerSaveMode || (!isCharging && batteryPercent in 0 until LOW_BATTERY_PAUSE_THRESHOLD_PCT) ->
                    AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER
                !isCharging && batteryPercent in LOW_BATTERY_PAUSE_THRESHOLD_PCT until CRITICAL_RED_PULSE_THRESHOLD_PCT ->
                    AdaptiveSyncBatteryTier.RED_PULSE_BELOW_20
                !isCharging && batteryPercent in CRITICAL_RED_PULSE_THRESHOLD_PCT..LOW_POWER_REMINDER_THRESHOLD_PCT ->
                    AdaptiveSyncBatteryTier.ORANGE_LOW_POWER_33
                isCharging || batteryPercent > 50 ->
                    AdaptiveSyncBatteryTier.GREEN_ABOVE_50
                else ->
                    AdaptiveSyncBatteryTier.HEALTHY_34_TO_50
            }
        }

        /**
         * Returns `true` when Room-to-Firestore automatic background sync should pause due to
         * low battery (`< 15%` unplugged or Android Battery Saver active), unless Adaptive Sync
         * is turned off or the user has explicitly enabled the manual low-battery sync override.
         */
        fun isLowBatterySyncBlocked(context: Context): Boolean {
            val appCtx = context.applicationContext ?: context
            val adaptiveEnabled = com.example.util.AppSettingsManager.isAdaptiveSyncEnabled(appCtx)
            if (!adaptiveEnabled) return false
            val (pct, charging) = readBatteryTelemetry(appCtx)
            val powerSave = isBatterySaverActive(appCtx)
            val belowThresholdUnplugged = pct in 0 until LOW_BATTERY_PAUSE_THRESHOLD_PCT && !charging
            val manualOverride = com.example.util.AppSettingsManager.isManualLowBatterySyncOverrideEnabled(appCtx)
            return (belowThresholdUnplugged || powerSave) && !manualOverride
        }

        fun dismissLowPowerReminderPrompt(context: Context) {
            lowPowerReminderDismissedForDrop = true
            refreshBatterySaverStatus(context.applicationContext ?: context)
        }

        fun resetManualSyncOverride(
            context: Context,
            reason: String = "manual_settings_reset"
        ): WakeBatterySaverUiState {
            val appCtx = context.applicationContext ?: context
            com.example.util.AppSettingsManager.setManualLowBatterySyncOverride(appCtx, false)
            lastOverrideAutoResetNotice = "Manual sync override reset ($reason)"
            com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                context = appCtx,
                operation = "ADAPTIVE_SYNC_OVERRIDE_RESET",
                docPath = "bridge/room_firestore",
                outcome = com.example.util.RoomFirestoreSyncOutcome.OFFLINE_QUEUED,
                latencyMs = 0L,
                summary = lastOverrideAutoResetNotice.orEmpty()
            )
            val updated = refreshBatterySaverStatus(appCtx)
            com.example.widget.BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
            return updated
        }

        fun resetSyncErrorsWithAutoRecovery(
            context: Context,
            triggerFlushAfterReset: Boolean = false,
            reason: String = "adaptive_auto_reset"
        ): WakeBatterySaverUiState {
            val appCtx = context.applicationContext ?: context
            com.example.util.BridgeAndSyncTelemetryTracker.clearSyncErrorsForAutoRecovery()
            WakeAndKeywordCloudSyncEngine.clearSyncErrorState()
            lastAutoCorrectedErrorSummary = "Sync error state auto-reset ($reason)"
            com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                context = appCtx,
                operation = "ADAPTIVE_SYNC_ERROR_AUTO_RESET",
                docPath = "bridge/room_firestore",
                outcome = com.example.util.RoomFirestoreSyncOutcome.SYNCED,
                latencyMs = 0L,
                summary = lastAutoCorrectedErrorSummary.orEmpty()
            )
            if (triggerFlushAfterReset && !isLowBatterySyncBlocked(appCtx)) {
                com.example.nexus.sync.BridgeSyncWorker.enqueueOneTimeSync(appCtx, respectBatteryThrottle = false)
                WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
                    context = appCtx,
                    reason = "error_auto_recovery"
                )
            }
            val updated = refreshBatterySaverStatus(appCtx)
            com.example.widget.BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
            return updated
        }

        fun triggerManualFlushAndSyncWithOverride(
            context: Context,
            source: String = "adaptive_sync_ui"
        ): AdaptiveSyncFlushResult {
            val appCtx = context.applicationContext ?: context
            com.example.util.AppSettingsManager.ensureInitialized(appCtx)
            val (pct, charging) = readBatteryTelemetry(appCtx)
            val powerSave = isBatterySaverActive(appCtx)
            val isCriticalOrSaver = (!charging && pct in 0 until LOW_BATTERY_PAUSE_THRESHOLD_PCT) || powerSave

            if (isCriticalOrSaver) {
                com.example.util.AppSettingsManager.setManualLowBatterySyncOverride(appCtx, true)
                wasCriticalLowPowerOrSaver = true
            }
            if (com.example.util.AppSettingsManager.isOfflineQuestQueueingEnabled(appCtx)) {
                com.example.util.AppSettingsManager.setOfflineQuestQueueingEnabled(appCtx, false)
            }
            if (com.example.util.AppSettingsManager.isAdaptiveSyncAutoResetErrorEnabled(appCtx)) {
                com.example.util.BridgeAndSyncTelemetryTracker.clearSyncErrorsForAutoRecovery()
                WakeAndKeywordCloudSyncEngine.clearSyncErrorState()
            }

            val voiceSyncResult = AudioStateMediator.resyncVoiceSessionState(
                forceLowPowerOverride = isCriticalOrSaver,
                reason = "manual_flush_sync:$source"
            )

            val notice = if (isCriticalOrSaver) {
                val modeStr = if (powerSave) "Battery Saver active" else "$pct% battery (<15%)"
                "Low-Battery Notice ($modeStr): Manual Flush & Sync override enabled — ${voiceSyncResult.summary}; flushing Room queue to Cloud Firestore."
            } else {
                "Flushing local Room records & ${voiceSyncResult.summary} ($pct%)."
            }

            com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                context = appCtx,
                operation = if (isCriticalOrSaver) "ADAPTIVE_MANUAL_FLUSH_OVERRIDE" else "ADAPTIVE_MANUAL_FLUSH",
                docPath = "bridge/room_firestore",
                outcome = com.example.util.RoomFirestoreSyncOutcome.SYNCED,
                latencyMs = 0L,
                summary = "$notice [$source]"
            )
            com.example.nexus.sync.BridgeSyncWorker.enqueueOneTimeSync(appCtx, respectBatteryThrottle = false)
            WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
                context = appCtx,
                reason = "manual_$source"
            )
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching {
                    com.example.tasks.GoogleTasksRepository.getInstance(appCtx)
                        .flushOfflineMutationQueue(bypassBatteryGuard = true)
                }
            }
            _smartBatterySaverToastEvent.tryEmit(notice)
            AudioStateMediator.emitVisualAlert(
                title = if (isCriticalOrSaver) "Low-Power Flush/Sync Override" else "Flush/Sync Complete",
                message = notice,
                category = "ADAPTIVE_FLUSH_SYNC",
                visualHapticOnly = true
            )
            refreshBatterySaverStatus(appCtx)
            com.example.widget.BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
            return AdaptiveSyncFlushResult(
                usedLowBatteryOverride = isCriticalOrSaver,
                noticeMessage = notice,
                synchronizedVoiceSessionState = voiceSyncResult.synchronizedState,
                voiceSessionSyncSummary = voiceSyncResult.summary
            )
        }

        /**
         * Emits a transient UI toast (native Android Toast via [smartBatterySaverToastEvent] plus
         * a non-blocking [AudioStateMediator.emitVisualAlert]) once per unplugged drop cycle when
         * battery crosses 33%, 20%, or 15%. Re-arms when charging starts or battery rises above
         * each threshold.
         */
        private fun evaluateBatteryThresholdCrossings(
            pct: Int,
            charging: Boolean
        ) {
            if (charging) {
                notifiedThreshold33ForDrop = false
                notifiedThreshold20ForDrop = false
                notifiedThreshold15ForDrop = false
                return
            }
            if (pct > LOW_POWER_REMINDER_THRESHOLD_PCT) {
                notifiedThreshold33ForDrop = false
            }
            if (pct > CRITICAL_RED_PULSE_THRESHOLD_PCT) {
                notifiedThreshold20ForDrop = false
            }
            if (pct > LOW_BATTERY_PAUSE_THRESHOLD_PCT) {
                notifiedThreshold15ForDrop = false
            }

            val crossedThreshold: Int?
            val toastMsg: String?
            when {
                pct <= LOW_BATTERY_PAUSE_THRESHOLD_PCT && !notifiedThreshold15ForDrop -> {
                    notifiedThreshold15ForDrop = true
                    notifiedThreshold20ForDrop = true
                    notifiedThreshold33ForDrop = true
                    crossedThreshold = LOW_BATTERY_PAUSE_THRESHOLD_PCT
                    toastMsg = "Low Power Critical (15%): Battery at $pct% — Sync & passive wake paused to conserve power."
                }
                pct <= CRITICAL_RED_PULSE_THRESHOLD_PCT && !notifiedThreshold20ForDrop -> {
                    notifiedThreshold20ForDrop = true
                    notifiedThreshold33ForDrop = true
                    crossedThreshold = CRITICAL_RED_PULSE_THRESHOLD_PCT
                    toastMsg = "Low Power Warning (20%): Battery at $pct% — Adaptive Sync pulsing red; wake sampling throttled."
                }
                pct <= LOW_POWER_REMINDER_THRESHOLD_PCT && !notifiedThreshold33ForDrop -> {
                    notifiedThreshold33ForDrop = true
                    crossedThreshold = LOW_POWER_REMINDER_THRESHOLD_PCT
                    toastMsg = "Low Power Notice (33%): Battery at $pct% — Low Power state active."
                }
                else -> {
                    crossedThreshold = null
                    toastMsg = null
                }
            }

            if (toastMsg != null && crossedThreshold != null) {
                _smartBatterySaverToastEvent.tryEmit(toastMsg)
                AudioStateMediator.emitVisualAlert(
                    title = "Low Power ($crossedThreshold%)",
                    message = toastMsg,
                    category = "LOW_POWER_BATTERY_THRESHOLD_$crossedThreshold",
                    visualHapticOnly = true
                )
            }
        }

        private fun buildAdaptiveSnapshot(
            appCtx: Context,
            pct: Int,
            charging: Boolean,
            powerSave: Boolean,
            belowThresholdUnplugged: Boolean,
            activePause: Boolean,
            smartEnabled: Boolean,
            smartThrottled: Boolean,
            syncTier: SyncThrottleTier,
            syncThresholdPct: Int,
            syncThrottleEnabled: Boolean
        ): WakeBatterySaverUiState {
            val adaptiveEnabled = com.example.util.AppSettingsManager.isAdaptiveSyncEnabled(appCtx)
            val autoResetErrors = com.example.util.AppSettingsManager.isAdaptiveSyncAutoResetErrorEnabled(appCtx)
            val autoResetOverride = com.example.util.AppSettingsManager.isAutoResetOverrideOnLowBatteryEnabled(appCtx)
            val manualOverride = com.example.util.AppSettingsManager.isManualLowBatterySyncOverrideEnabled(appCtx)
            val adaptiveTier = resolveAdaptiveSyncTier(
                batteryPercent = pct,
                isCharging = charging,
                isSystemPowerSaveMode = powerSave
            )
            val isLowPowerRange = !charging && (pct <= LOW_POWER_REMINDER_THRESHOLD_PCT || powerSave)
            if (!isLowPowerRange) {
                lowPowerReminderDismissedForDrop = false
            }
            val showReminder = adaptiveEnabled && isLowPowerRange && !lowPowerReminderDismissedForDrop
            val syncPausedByAdaptive = adaptiveEnabled &&
                (belowThresholdUnplugged || powerSave) &&
                !manualOverride

            return WakeBatterySaverUiState(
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
                backgroundSyncThrottleEnabled = syncThrottleEnabled,
                adaptiveSyncEnabled = adaptiveEnabled,
                adaptiveSyncTier = adaptiveTier,
                isManualLowBatterySyncOverride = manualOverride,
                isRoomFirestoreSyncPausedByAdaptiveSync = syncPausedByAdaptive,
                autoResetErrorCorrectionEnabled = autoResetErrors,
                autoResetOverrideOnLowBatteryEnabled = autoResetOverride,
                isLowPowerReminderPromptVisible = showReminder,
                lastAutoCorrectedErrorSummary = lastAutoCorrectedErrorSummary,
                lastOverrideAutoResetNotice = lastOverrideAutoResetNotice
            )
        }

        /**
         * Refreshes [batterySaverUiState] without mutating active pause state unless needed.
         */
        fun refreshBatterySaverStatus(
            context: Context,
            explicitBatteryIntent: Intent? = null
        ): WakeBatterySaverUiState {
            val appCtx = context.applicationContext ?: context
            val (pct, charging) = readBatteryTelemetry(appCtx, explicitBatteryIntent)
            val powerSave = isBatterySaverActive(appCtx)
            val belowThresholdUnplugged = pct in 0 until LOW_BATTERY_PAUSE_THRESHOLD_PCT && !charging
            val activePause = _isPausedByBatterySaver.value ||
                WakeWordVoiceService.isBatterySaverPausedGlobal.value ||
                belowThresholdUnplugged ||
                powerSave
            val smartEnabled = com.example.util.AppSettingsManager.isSmartBatterySaverEnabled(appCtx)
            val smartThrottled = smartEnabled && !charging &&
                pct in 0 until com.example.util.AppSettingsManager.SMART_BATTERY_SAVER_THRESHOLD_PCT
            val syncThrottleEnabled = com.example.util.AppSettingsManager.isBackgroundSyncThrottleEnabled(appCtx)
            val syncThresholdPct = com.example.util.AppSettingsManager.getBackgroundSyncBatteryThresholdPct(appCtx)
            val syncTier = resolveSyncThrottleTier(
                batteryPercent = pct,
                isCharging = charging,
                isSystemPowerSaveMode = powerSave,
                throttleEnabled = syncThrottleEnabled,
                userThresholdPercent = syncThresholdPct
            )
            val updated = buildAdaptiveSnapshot(
                appCtx = appCtx,
                pct = pct,
                charging = charging,
                powerSave = powerSave,
                belowThresholdUnplugged = belowThresholdUnplugged,
                activePause = activePause,
                smartEnabled = smartEnabled,
                smartThrottled = smartThrottled,
                syncTier = syncTier,
                syncThresholdPct = syncThresholdPct,
                syncThrottleEnabled = syncThrottleEnabled
            )
            _batterySaverUiState.value = updated
            return updated
        }

        /**
         * Evaluates both the `< 15%` low-battery threshold and Android Battery Saver state,
         * Adaptive Sync color tiers (`>50%`, `34-50%`, `<=33%`, `<20%`, `<15%/Saver`),
         * automatic override reset on entering `< 15%` / Battery Saver, and error auto-recovery.
         */
        fun evaluateAndApplyBatteryState(
            context: Context,
            explicitBatteryIntent: Intent? = null
        ): WakeBatterySaverUiState {
            val appCtx = context.applicationContext ?: context
            com.example.util.AppSettingsManager.ensureInitialized(appCtx)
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

            // Edge-triggered auto-reset of Manual/Automatic Sync Override when falling below 15% or Battery Saver activates
            val autoResetOverrideEnabled = com.example.util.AppSettingsManager.isAutoResetOverrideOnLowBatteryEnabled(appCtx)
            if (shouldConservePower && !wasCriticalLowPowerOrSaver && autoResetOverrideEnabled) {
                if (com.example.util.AppSettingsManager.isManualLowBatterySyncOverrideEnabled(appCtx)) {
                    com.example.util.AppSettingsManager.setManualLowBatterySyncOverride(appCtx, false)
                    val triggerLabel = if (isPowerSaveActive) "Battery Saver active" else "$pct% < 15%"
                    val resetMsg = "Adaptive Sync auto-reset sync override ($triggerLabel)"
                    lastOverrideAutoResetNotice = resetMsg
                    com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                        context = appCtx,
                        operation = "ADAPTIVE_SYNC_OVERRIDE_AUTO_RESET",
                        docPath = "bridge/room_firestore",
                        outcome = com.example.util.RoomFirestoreSyncOutcome.OFFLINE_QUEUED,
                        latencyMs = 0L,
                        summary = resetMsg
                    )
                    _smartBatterySaverToastEvent.tryEmit(resetMsg)
                }
            }
            wasCriticalLowPowerOrSaver = shouldConservePower

            // Auto-reset error correction when Adaptive Sync is enabled & power/network permits clean sync
            val adaptiveEnabled = com.example.util.AppSettingsManager.isAdaptiveSyncEnabled(appCtx)
            val autoResetErrorsEnabled = com.example.util.AppSettingsManager.isAdaptiveSyncAutoResetErrorEnabled(appCtx)
            if (adaptiveEnabled && autoResetErrorsEnabled) {
                val telemetrySnap = com.example.util.BridgeAndSyncTelemetryTracker.telemetryState.value
                val wakeSyncSnap = WakeAndKeywordCloudSyncEngine.syncStatus.value
                val hasErrorState = !telemetrySnap.lastFirestoreSyncSuccess || !wakeSyncSnap.lastError.isNullOrBlank()
                val manualOverride = com.example.util.AppSettingsManager.isManualLowBatterySyncOverrideEnabled(appCtx)
                val canRecoverNow = (!shouldConservePower || manualOverride) &&
                    com.example.util.NetworkStatusTracker.resolveCurrentState(appCtx) != com.example.util.NetworkConnectionState.OFFLINE
                val nowMs = System.currentTimeMillis()
                if (hasErrorState && canRecoverNow && (nowMs - lastErrorRecoveryAttemptMs >= 1_500L)) {
                    lastErrorRecoveryAttemptMs = nowMs
                    com.example.util.BridgeAndSyncTelemetryTracker.clearSyncErrorsForAutoRecovery(nowMs)
                    WakeAndKeywordCloudSyncEngine.clearSyncErrorState()
                    lastAutoCorrectedErrorSummary = "Auto-reset transient sync error at $pct% battery"
                    com.example.util.RoomFirestoreSyncHistoryManager.recordSyncEvent(
                        context = appCtx,
                        operation = "ADAPTIVE_SYNC_ERROR_AUTO_RESET",
                        docPath = "bridge/room_firestore",
                        outcome = com.example.util.RoomFirestoreSyncOutcome.SYNCED,
                        latencyMs = 0L,
                        summary = lastAutoCorrectedErrorSummary.orEmpty(),
                        timestampMs = nowMs
                    )
                }
            }

            evaluateBatteryThresholdCrossings(pct = pct, charging = charging)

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

            val updated = buildAdaptiveSnapshot(
                appCtx = appCtx,
                pct = pct,
                charging = charging,
                powerSave = isPowerSaveActive,
                belowThresholdUnplugged = isBelowThresholdUnplugged,
                activePause = _isPausedByBatterySaver.value || WakeWordVoiceService.isBatterySaverPausedGlobal.value,
                smartEnabled = smartSaverEnabled,
                smartThrottled = smartSaverThrottledNow,
                syncTier = syncTier,
                syncThresholdPct = syncThresholdPct,
                syncThrottleEnabled = syncThrottleEnabled
            )
            _batterySaverUiState.value = updated
            com.example.widget.BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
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
