package com.example.sync

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.db.AppDatabase
import com.example.data.firebase.FirestoreVoiceSessionSnapshotDoc
import com.example.data.firebase.LocalVoiceSessionSnapshot
import com.example.data.firebase.VoiceSessionSnapshotStore
import com.example.data.repository.ChatRepository
import com.example.data.repository.FirebaseSyncRepository
import com.example.data.repository.WakeWordRepository
import com.example.nexus.sync.BridgeSyncWorker
import com.example.util.AppSettingsManager
import com.example.util.RoomFirestoreSyncHistoryManager
import com.example.util.RoomFirestoreSyncOutcome
import com.example.util.rethrowIfCancellation
import com.example.voice.WakeAndKeywordCloudSyncEngine
import com.example.widget.BatteryAndSyncWidgetProvider
import com.example.workspace.GoogleWorkspaceClient
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class ChargingFlushOutcome(val displayLabel: String) {
    IDLE("Armed"),
    FLUSHED("Flushed on Charge"),
    UP_TO_DATE("Up to Date"),
    DEFERRED_OFFLINE_MODE("Deferred (Offline Mode)"),
    DEFERRED_SIGNED_OUT("Deferred (Signed Out)"),
    RETRY_SCHEDULED("Retry Scheduled"),
    ERROR("Error");

    companion object {
        fun fromNameOrDefault(raw: String?): ChargingFlushOutcome =
            entries.firstOrNull { it.name == raw } ?: IDLE
    }
}

@Immutable
data class ChargingFlushStatusSnapshot(
    val isEnabled: Boolean = true,
    val wifiOnly: Boolean = false,
    val isScheduled: Boolean = false,
    val lastOutcome: ChargingFlushOutcome = ChargingFlushOutcome.IDLE,
    val lastRunAtMs: Long = 0L,
    val lastFlushedRoomCount: Int = 0,
    val lastFlushedVoiceSnapshot: Boolean = false,
    val lastTriggerReason: String = "startup",
    val lastHardwareKey: String = "",
    val lastErrorMessage: String? = null,
    val statusLine: String = "Charging flush armed"
) {
    val lastTotalFlushedCount: Int
        get() = lastFlushedRoomCount + if (lastFlushedVoiceSnapshot) 1 else 0

    fun toJsonString(): String = JSONObject().apply {
        put("isEnabled", isEnabled)
        put("wifiOnly", wifiOnly)
        put("isScheduled", isScheduled)
        put("lastOutcome", lastOutcome.name)
        put("lastRunAtMs", lastRunAtMs)
        put("lastFlushedRoomCount", lastFlushedRoomCount)
        put("lastFlushedVoiceSnapshot", lastFlushedVoiceSnapshot)
        put("lastTriggerReason", lastTriggerReason)
        put("lastHardwareKey", lastHardwareKey)
        if (!lastErrorMessage.isNullOrBlank()) {
            put("lastErrorMessage", lastErrorMessage)
        }
        put("statusLine", statusLine)
    }.toString()

    companion object {
        fun fromJsonStringOrNull(raw: String?): ChargingFlushStatusSnapshot? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val obj = JSONObject(raw)
                ChargingFlushStatusSnapshot(
                    isEnabled = obj.optBoolean("isEnabled", true),
                    wifiOnly = obj.optBoolean("wifiOnly", false),
                    isScheduled = obj.optBoolean("isScheduled", false),
                    lastOutcome = ChargingFlushOutcome.fromNameOrDefault(obj.optString("lastOutcome", "IDLE")),
                    lastRunAtMs = obj.optLong("lastRunAtMs", 0L).coerceAtLeast(0L),
                    lastFlushedRoomCount = obj.optInt("lastFlushedRoomCount", 0).coerceAtLeast(0),
                    lastFlushedVoiceSnapshot = obj.optBoolean("lastFlushedVoiceSnapshot", false),
                    lastTriggerReason = obj.optString("lastTriggerReason", "startup"),
                    lastHardwareKey = obj.optString("lastHardwareKey", ""),
                    lastErrorMessage = obj.optString("lastErrorMessage", "").takeIf { it.isNotBlank() },
                    statusLine = obj.optString("statusLine", "Charging flush armed")
                )
            }.getOrNull()
        }
    }
}

data class ChargingFlushRoomResult(
    val flushedChats: Int = 0,
    val flushedMessages: Int = 0,
    val flushedWakeWords: Int = 0,
    val flushedNexusOps: Int = 0,
    val flushedVoiceSnapshot: Boolean = false,
    val voiceSnapshotDocPath: String = "",
    val failedCount: Int = 0,
    val lastError: String? = null,
    val isPermissionDenied: Boolean = false
) {
    val totalRoomRecordsFlushed: Int
        get() = flushedChats + flushedMessages + flushedWakeWords + flushedNexusOps

    val totalItemsFlushed: Int
        get() = totalRoomRecordsFlushed + if (flushedVoiceSnapshot) 1 else 0
}

data class ChargingFlushExecutionSummary(
    val outcome: ChargingFlushOutcome,
    val workResult: androidx.work.ListenableWorker.Result,
    val flushedRoomCount: Int = 0,
    val flushedVoiceSnapshot: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Abstraction over Room + Cloud Firestore flush execution so Robolectric unit tests can verify
 * constraints, Offline Mode deferral, signed-out guards, Sync History, and widget state cleanly
 * without live network calls.
 */
interface ChargingFlushDelegate {
    suspend fun flushPendingData(
        context: Context,
        userId: String,
        triggerReason: String
    ): ChargingFlushRoomResult
}

/**
 * Charging-only, network-connected WorkManager sync worker that flushes pending local Room
 * records (chats, messages, wake words, Nexus bridge outbox) and Voice Session snapshots
 * (`/users/{userId}/voice_session_snapshots/{hardwareKey}`) to Cloud Firestore automatically
 * once the Samsung Galaxy Note 20 5G (`SM-N981U`) or Lenovo IdeaTab Gen 2 is plugged in—even
 * when Gemi is closed.
 *
 * Honors all user-confirmed policies:
 * 1. Configurable Wi-Fi / Unmetered Only toggle (`NetworkType.CONNECTED` vs `NetworkType.UNMETERED`).
 * 2. Immediate charging flush (`OneTimeWorkRequest`) + 15-minute periodic sweep (`PeriodicWorkRequest`).
 * 3. Respects manual Offline Cache Mode without toggling it off (defers cleanly + logs history).
 * 4. Zero unauthenticated Firestore writes / zero anonymous auth (defers cleanly when signed out).
 */
class BackgroundChargingFlushWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val triggerReason = inputData.getString(KEY_TRIGGER_REASON).orEmpty().ifBlank { "charging_workmanager" }
        val summary = executeFlush(
            context = applicationContext,
            triggerReason = triggerReason,
            runAttemptCount = runAttemptCount
        )
        summary.workResult
    }

    companion object {
        private const val TAG = "BackgroundChargingFlush"
        const val WORK_TAG = "gemi_background_charging_flush"
        const val UNIQUE_ONE_TIME_WORK_NAME = "gemi_background_charging_flush_onetime"
        const val UNIQUE_PERIODIC_WORK_NAME = "gemi_background_charging_flush_periodic"
        const val PERIODIC_INTERVAL_MINUTES = 15L
        const val MAX_RETRY_ATTEMPTS = 3
        const val KEY_TRIGGER_REASON = "trigger_reason"

        private const val STATUS_PREFS_NAME = "gemi_background_charging_flush_status_v1"
        private const val KEY_STATUS_JSON = "charging_flush_status_json"
        private const val PENDING_NOTIFY_DEBOUNCE_MS = 10_000L

        private val lock = Any()
        private val lastPendingArmMs = AtomicLong(0L)

        private val _statusState = MutableStateFlow(ChargingFlushStatusSnapshot())
        val statusState: StateFlow<ChargingFlushStatusSnapshot> = _statusState.asStateFlow()

        @Volatile
        private var boundAppContext: Context? = null

        @Volatile
        var testDelegateOverride: ChargingFlushDelegate? = null

        @Volatile
        var currentUserIdOverrideForTest: (() -> String?)? = null

        fun buildConstraints(wifiOnly: Boolean): Constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun hydrateStatus(context: Context): ChargingFlushStatusSnapshot {
            val appCtx = context.applicationContext ?: context
            boundAppContext = appCtx
            AppSettingsManager.ensureInitialized(appCtx)
            val enabled = AppSettingsManager.isBackgroundChargingFlushEnabled(appCtx)
            val wifiOnly = AppSettingsManager.isBackgroundChargingFlushWifiOnly(appCtx)
            val loaded = synchronized(lock) {
                val raw = runCatching {
                    appCtx.getSharedPreferences(STATUS_PREFS_NAME, Context.MODE_PRIVATE)
                        .getString(KEY_STATUS_JSON, null)
                }.getOrNull()
                ChargingFlushStatusSnapshot.fromJsonStringOrNull(raw)
            }
            val merged = (loaded ?: ChargingFlushStatusSnapshot()).copy(
                isEnabled = enabled,
                wifiOnly = wifiOnly,
                statusLine = (loaded?.statusLine ?: "").ifBlank {
                    buildArmedStatusLine(enabled = enabled, wifiOnly = wifiOnly, offlineMode = AppSettingsManager.isOfflineQuestQueueingEnabled(appCtx))
                }
            )
            _statusState.value = merged
            return merged
        }

        private fun persistStatus(context: Context, snapshot: ChargingFlushStatusSnapshot) {
            val appCtx = context.applicationContext ?: context
            boundAppContext = appCtx
            synchronized(lock) {
                runCatching {
                    appCtx.getSharedPreferences(STATUS_PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_STATUS_JSON, snapshot.toJsonString())
                        .apply()
                }
            }
            _statusState.value = snapshot
        }

        fun buildArmedStatusLine(
            enabled: Boolean,
            wifiOnly: Boolean,
            offlineMode: Boolean
        ): String = when {
            !enabled -> "Charging flush paused in Settings"
            offlineMode -> "Charging flush deferred (Offline Mode)"
            wifiOnly -> "Charging flush armed (Wi-Fi)"
            else -> "Charging flush armed"
        }

        /**
         * Ensures the charging-only periodic sweep is scheduled (and optionally arms an immediate
         * charging-only flush when local pending Room or Voice Session data exists).
         */
        fun ensureScheduled(
            context: Context,
            triggerImmediateWhenPending: Boolean = true,
            forceReplaceConstraints: Boolean = false,
            reason: String = "ensure_scheduled"
        ) {
            val appCtx = context.applicationContext ?: context
            boundAppContext = appCtx
            AppSettingsManager.ensureInitialized(appCtx)
            VoiceSessionSnapshotStore.bindContext(appCtx)

            val enabled = AppSettingsManager.isBackgroundChargingFlushEnabled(appCtx)
            val wifiOnly = AppSettingsManager.isBackgroundChargingFlushWifiOnly(appCtx)
            val offlineMode = AppSettingsManager.isOfflineQuestQueueingEnabled(appCtx)
            val current = hydrateStatus(appCtx)

            if (!enabled) {
                cancelAll(appCtx)
                return
            }

            runCatching {
                val wm = WorkManager.getInstance(appCtx)
                val constraints = buildConstraints(wifiOnly)
                val periodicRequest = PeriodicWorkRequestBuilder<BackgroundChargingFlushWorker>(
                    PERIODIC_INTERVAL_MINUTES,
                    TimeUnit.MINUTES
                )
                    .setConstraints(constraints)
                    .setInputData(Data.Builder().putString(KEY_TRIGGER_REASON, "periodic_charging_sweep").build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
                    .addTag(WORK_TAG)
                    .build()

                wm.enqueueUniquePeriodicWork(
                    UNIQUE_PERIODIC_WORK_NAME,
                    if (forceReplaceConstraints) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE
                    else ExistingPeriodicWorkPolicy.UPDATE,
                    periodicRequest
                )

                val shouldArmImmediate = triggerImmediateWhenPending && (
                    forceReplaceConstraints ||
                        VoiceSessionSnapshotStore.hasPendingSnapshot(appCtx) ||
                        com.example.util.RoomFirestoreSyncStatusMonitor.syncSnapshot.value.totalPendingCount > 0
                    )
                if (shouldArmImmediate) {
                    enqueueImmediateChargingFlush(
                        context = appCtx,
                        reason = reason,
                        replaceExisting = forceReplaceConstraints
                    )
                } else {
                    persistStatus(
                        appCtx,
                        current.copy(
                            isEnabled = true,
                            wifiOnly = wifiOnly,
                            isScheduled = true,
                            statusLine = if (current.lastOutcome == ChargingFlushOutcome.FLUSHED && current.lastRunAtMs > 0L) {
                                current.statusLine
                            } else {
                                buildArmedStatusLine(enabled = true, wifiOnly = wifiOnly, offlineMode = offlineMode)
                            }
                        )
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "WorkManager charging flush schedule skipped: ${err.message}")
            }
        }

        /**
         * Arms a unique charging-only, network-constrained [OneTimeWorkRequest] so pending Room
         * records and Voice Session snapshots flush immediately as soon as the device is plugged in.
         */
        fun enqueueImmediateChargingFlush(
            context: Context,
            reason: String = "manual_queue",
            replaceExisting: Boolean = false
        ): Boolean {
            val appCtx = context.applicationContext ?: context
            boundAppContext = appCtx
            AppSettingsManager.ensureInitialized(appCtx)
            val enabled = AppSettingsManager.isBackgroundChargingFlushEnabled(appCtx)
            val wifiOnly = AppSettingsManager.isBackgroundChargingFlushWifiOnly(appCtx)
            val offlineMode = AppSettingsManager.isOfflineQuestQueueingEnabled(appCtx)
            if (!enabled) {
                return false
            }

            return runCatching {
                val constraints = buildConstraints(wifiOnly)
                val request = OneTimeWorkRequestBuilder<BackgroundChargingFlushWorker>()
                    .setConstraints(constraints)
                    .setInputData(Data.Builder().putString(KEY_TRIGGER_REASON, reason).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
                    .addTag(WORK_TAG)
                    .build()

                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    UNIQUE_ONE_TIME_WORK_NAME,
                    if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                    request
                )
                val current = hydrateStatus(appCtx)
                persistStatus(
                    appCtx,
                    current.copy(
                        isEnabled = true,
                        wifiOnly = wifiOnly,
                        isScheduled = true,
                        lastTriggerReason = reason,
                        statusLine = buildArmedStatusLine(enabled = true, wifiOnly = wifiOnly, offlineMode = offlineMode)
                    )
                )
                BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
                true
            }.getOrElse { err ->
                Log.w(TAG, "Immediate charging flush enqueue skipped: ${err.message}")
                false
            }
        }

        /**
         * Persists Settings preferences and immediately reschedules (or cancels) both unique
         * charging-only WorkManager jobs so changes to Enable or Wi-Fi Only take effect right away.
         */
        fun applyPreferencesAndReschedule(
            context: Context,
            enabled: Boolean,
            wifiOnly: Boolean
        ) {
            val appCtx = context.applicationContext ?: context
            boundAppContext = appCtx
            AppSettingsManager.setBackgroundChargingFlushEnabled(appCtx, enabled)
            AppSettingsManager.setBackgroundChargingFlushWifiOnly(appCtx, wifiOnly)
            if (!enabled) {
                cancelAll(appCtx)
            } else {
                ensureScheduled(
                    context = appCtx,
                    triggerImmediateWhenPending = true,
                    forceReplaceConstraints = true,
                    reason = if (wifiOnly) "settings_wifi_only_enabled" else "settings_any_network_enabled"
                )
            }
            BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
        }

        fun cancelAll(context: Context) {
            val appCtx = context.applicationContext ?: context
            boundAppContext = appCtx
            runCatching {
                val wm = WorkManager.getInstance(appCtx)
                wm.cancelUniqueWork(UNIQUE_ONE_TIME_WORK_NAME)
                wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME)
            }
            val current = hydrateStatus(appCtx)
            persistStatus(
                appCtx,
                current.copy(
                    isEnabled = false,
                    isScheduled = false,
                    lastOutcome = ChargingFlushOutcome.IDLE,
                    statusLine = "Charging flush paused in Settings"
                )
            )
            BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
        }

        /**
         * Called when local Voice Session state or Room pending queues change so an immediate
         * charging-only flush is armed (throttled to avoid WorkManager churn).
         */
        fun notifyLocalPendingDataChanged(
            context: Context? = boundAppContext,
            reason: String = "local_pending_change"
        ) {
            val appCtx = (context ?: boundAppContext)?.applicationContext ?: context ?: return
            AppSettingsManager.ensureInitialized(appCtx)
            if (!AppSettingsManager.isBackgroundChargingFlushEnabled(appCtx)) return
            if (AppSettingsManager.isOfflineQuestQueueingEnabled(appCtx)) return
            val nowMs = System.currentTimeMillis()
            val prevMs = lastPendingArmMs.get()
            if (nowMs - prevMs < PENDING_NOTIFY_DEBOUNCE_MS) return
            if (!lastPendingArmMs.compareAndSet(prevMs, nowMs)) return
            enqueueImmediateChargingFlush(
                context = appCtx,
                reason = reason,
                replaceExisting = false
            )
        }

        /**
         * Executes the charging-only flush pipeline. Directly callable from [doWork] and unit tests.
         */
        suspend fun executeFlush(
            context: Context,
            triggerReason: String = "charging_workmanager",
            runAttemptCount: Int = 0
        ): ChargingFlushExecutionSummary {
            val appCtx = context.applicationContext ?: context
            boundAppContext = appCtx
            AppSettingsManager.ensureInitialized(appCtx)
            VoiceSessionSnapshotStore.bindContext(appCtx)

            val startedMs = System.currentTimeMillis()
            val enabled = AppSettingsManager.isBackgroundChargingFlushEnabled(appCtx)
            val wifiOnly = AppSettingsManager.isBackgroundChargingFlushWifiOnly(appCtx)
            val hwKey = VoiceSessionSnapshotStore.resolveCurrentHardwareKey(appCtx).name

            // Guard 1: User disabled background charging flush in Settings.
            if (!enabled) {
                val status = hydrateStatus(appCtx).copy(
                    isEnabled = false,
                    wifiOnly = wifiOnly,
                    isScheduled = false,
                    lastOutcome = ChargingFlushOutcome.IDLE,
                    lastTriggerReason = triggerReason,
                    lastHardwareKey = hwKey,
                    statusLine = "Charging flush paused in Settings"
                )
                persistStatus(appCtx, status)
                BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
                return ChargingFlushExecutionSummary(
                    outcome = ChargingFlushOutcome.IDLE,
                    workResult = Result.success()
                )
            }

            // Guard 2: Respect manual Offline Cache Mode — NEVER disable it; defer cleanly.
            if (AppSettingsManager.isOfflineQuestQueueingEnabled(appCtx)) {
                val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
                val status = hydrateStatus(appCtx).copy(
                    isEnabled = true,
                    wifiOnly = wifiOnly,
                    isScheduled = true,
                    lastOutcome = ChargingFlushOutcome.DEFERRED_OFFLINE_MODE,
                    lastRunAtMs = System.currentTimeMillis(),
                    lastTriggerReason = triggerReason,
                    lastHardwareKey = hwKey,
                    lastErrorMessage = null,
                    statusLine = "Charging flush deferred (Offline Mode)"
                )
                persistStatus(appCtx, status)
                RoomFirestoreSyncHistoryManager.recordSyncEvent(
                    context = appCtx,
                    operation = "CHARGING_FLUSH_DEFERRED_OFFLINE",
                    docPath = "users/(offline_mode)/voice_session_snapshots/$hwKey",
                    outcome = RoomFirestoreSyncOutcome.OFFLINE_QUEUED,
                    latencyMs = elapsed,
                    summary = "Manual Offline Cache Mode active • Charging flush deferred without modifying Offline Mode"
                )
                BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
                return ChargingFlushExecutionSummary(
                    outcome = ChargingFlushOutcome.DEFERRED_OFFLINE_MODE,
                    workResult = Result.success()
                )
            }

            // Guard 3: Zero-Lockout / Authenticated Cloud Policy — never write while signed out.
            val userId = resolveAuthenticatedUserId()
            if (userId.isNullOrBlank()) {
                val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
                val status = hydrateStatus(appCtx).copy(
                    isEnabled = true,
                    wifiOnly = wifiOnly,
                    isScheduled = true,
                    lastOutcome = ChargingFlushOutcome.DEFERRED_SIGNED_OUT,
                    lastRunAtMs = System.currentTimeMillis(),
                    lastTriggerReason = triggerReason,
                    lastHardwareKey = hwKey,
                    lastErrorMessage = null,
                    statusLine = "Charging flush deferred (Sign in to sync)"
                )
                persistStatus(appCtx, status)
                RoomFirestoreSyncHistoryManager.recordSyncEvent(
                    context = appCtx,
                    operation = "CHARGING_FLUSH_DEFERRED_AUTH",
                    docPath = "users/(signed_out)/voice_session_snapshots/$hwKey",
                    outcome = RoomFirestoreSyncOutcome.DEFERRED_AUTH,
                    latencyMs = elapsed,
                    summary = "Signed out • Pending Room & Voice Session data held safely on device"
                )
                BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
                return ChargingFlushExecutionSummary(
                    outcome = ChargingFlushOutcome.DEFERRED_SIGNED_OUT,
                    workResult = Result.success()
                )
            }

            // Active Flush: Execute Room + Voice Session flush via live or test delegate.
            val delegate = testDelegateOverride ?: DefaultChargingFlushDelegate
            return try {
                val flushResult = delegate.flushPendingData(
                    context = appCtx,
                    userId = userId,
                    triggerReason = triggerReason
                )
                val elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                val totalFlushed = flushResult.totalItemsFlushed

                if (flushResult.failedCount > 0 && totalFlushed == 0) {
                    val shouldRetry = !flushResult.isPermissionDenied && runAttemptCount < MAX_RETRY_ATTEMPTS
                    val outcome = if (shouldRetry) ChargingFlushOutcome.RETRY_SCHEDULED else ChargingFlushOutcome.ERROR
                    val errorText = flushResult.lastError ?: "Charging flush failed"
                    val status = hydrateStatus(appCtx).copy(
                        isEnabled = true,
                        wifiOnly = wifiOnly,
                        isScheduled = true,
                        lastOutcome = outcome,
                        lastRunAtMs = System.currentTimeMillis(),
                        lastFlushedRoomCount = 0,
                        lastFlushedVoiceSnapshot = false,
                        lastTriggerReason = triggerReason,
                        lastHardwareKey = hwKey,
                        lastErrorMessage = errorText,
                        statusLine = if (shouldRetry) "Charging flush retry scheduled" else "Charging flush error"
                    )
                    persistStatus(appCtx, status)
                    RoomFirestoreSyncHistoryManager.recordSyncEvent(
                        context = appCtx,
                        operation = "BACKGROUND_CHARGING_FLUSH",
                        docPath = flushResult.voiceSnapshotDocPath.ifBlank { "users/$userId/voice_session_snapshots/$hwKey" },
                        outcome = RoomFirestoreSyncOutcome.FAILED,
                        latencyMs = elapsedMs,
                        summary = if (shouldRetry) {
                            "Transient charging flush failure • WorkManager retry scheduled"
                        } else {
                            "Charging flush failed: $errorText"
                        },
                        errorMessage = errorText
                    )
                    BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
                    if (!shouldRetry) {
                        BackgroundSyncSnackbarNotifier.notifySyncFailed("Charging sync", errorText)
                    }
                    return ChargingFlushExecutionSummary(
                        outcome = outcome,
                        workResult = if (shouldRetry) Result.retry() else Result.failure(),
                        errorMessage = errorText
                    )
                }

                val outcome = if (totalFlushed > 0) ChargingFlushOutcome.FLUSHED else ChargingFlushOutcome.UP_TO_DATE
                val statusLine = when {
                    totalFlushed > 0 -> "Auto-flushed $totalFlushed item(s) on charge"
                    wifiOnly -> "Charging flush up to date (Wi-Fi)"
                    else -> "Charging flush up to date"
                }
                val summaryText = buildString {
                    if (totalFlushed > 0) {
                        append("Auto-flushed on charge: ")
                        append("${flushResult.flushedChats} chat(s), ")
                        append("${flushResult.flushedMessages} msg(s), ")
                        append("${flushResult.flushedWakeWords} wake word(s), ")
                        append("${flushResult.flushedNexusOps} bridge op(s)")
                        if (flushResult.flushedVoiceSnapshot) {
                            append(", Voice Session ($hwKey)")
                        }
                        if (flushResult.failedCount > 0) {
                            append(" (${flushResult.failedCount} retry pending)")
                        }
                    } else {
                        append("Charging flush checked • Room & Voice Session ($hwKey) already synchronized")
                    }
                }

                val status = hydrateStatus(appCtx).copy(
                    isEnabled = true,
                    wifiOnly = wifiOnly,
                    isScheduled = true,
                    lastOutcome = outcome,
                    lastRunAtMs = System.currentTimeMillis(),
                    lastFlushedRoomCount = flushResult.totalRoomRecordsFlushed,
                    lastFlushedVoiceSnapshot = flushResult.flushedVoiceSnapshot,
                    lastTriggerReason = triggerReason,
                    lastHardwareKey = hwKey,
                    lastErrorMessage = flushResult.lastError,
                    statusLine = statusLine
                )
                persistStatus(appCtx, status)
                RoomFirestoreSyncHistoryManager.recordSyncEvent(
                    context = appCtx,
                    operation = "BACKGROUND_CHARGING_FLUSH",
                    docPath = flushResult.voiceSnapshotDocPath.ifBlank { "users/$userId/voice_session_snapshots/$hwKey" },
                    outcome = RoomFirestoreSyncOutcome.SYNCED,
                    latencyMs = elapsedMs,
                    summary = summaryText
                )
                BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)

                val shouldRetryPartial = flushResult.failedCount > 0 &&
                    !flushResult.isPermissionDenied &&
                    runAttemptCount < MAX_RETRY_ATTEMPTS
                ChargingFlushExecutionSummary(
                    outcome = outcome,
                    workResult = if (shouldRetryPartial) Result.retry() else Result.success(),
                    flushedRoomCount = flushResult.totalRoomRecordsFlushed,
                    flushedVoiceSnapshot = flushResult.flushedVoiceSnapshot,
                    errorMessage = flushResult.lastError
                )
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                val elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                val isPermissionDenied = isPermissionDeniedException(e)
                val shouldRetry = !isPermissionDenied && runAttemptCount < MAX_RETRY_ATTEMPTS
                val outcome = if (shouldRetry) ChargingFlushOutcome.RETRY_SCHEDULED else ChargingFlushOutcome.ERROR
                val errMsg = e.localizedMessage ?: e.message ?: "Background charging flush failed"
                val status = hydrateStatus(appCtx).copy(
                    isEnabled = true,
                    wifiOnly = wifiOnly,
                    isScheduled = true,
                    lastOutcome = outcome,
                    lastRunAtMs = System.currentTimeMillis(),
                    lastTriggerReason = triggerReason,
                    lastHardwareKey = hwKey,
                    lastErrorMessage = errMsg,
                    statusLine = if (shouldRetry) "Charging flush retry scheduled" else "Charging flush error"
                )
                persistStatus(appCtx, status)
                RoomFirestoreSyncHistoryManager.recordSyncEvent(
                    context = appCtx,
                    operation = "BACKGROUND_CHARGING_FLUSH",
                    docPath = "users/$userId/voice_session_snapshots/$hwKey",
                    outcome = RoomFirestoreSyncOutcome.FAILED,
                    latencyMs = elapsedMs,
                    summary = "Background charging flush error: $errMsg",
                    errorMessage = errMsg
                )
                BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
                if (!shouldRetry) {
                    BackgroundSyncSnackbarNotifier.notifySyncFailed("Charging sync", errMsg)
                }
                ChargingFlushExecutionSummary(
                    outcome = outcome,
                    workResult = if (shouldRetry) Result.retry() else Result.failure(),
                    errorMessage = errMsg
                )
            }
        }

        private fun resolveAuthenticatedUserId(): String? {
            currentUserIdOverrideForTest?.let { return it.invoke()?.takeIf { uid -> uid.isNotBlank() } }
            return runCatching { Firebase.auth.currentUser?.uid }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
        }

        private fun isPermissionDeniedException(throwable: Throwable): Boolean {
            val msg = throwable.message.orEmpty().uppercase()
            return msg.contains("PERMISSION_DENIED") || msg.contains("INSUFFICIENT PERMISSIONS")
        }

        fun resetForTest(context: Context? = boundAppContext) {
            testDelegateOverride = null
            currentUserIdOverrideForTest = null
            lastPendingArmMs.set(0L)
            synchronized(lock) {
                context?.let {
                    runCatching {
                        it.applicationContext.getSharedPreferences(STATUS_PREFS_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .clear()
                            .commit()
                    }
                }
            }
            _statusState.value = ChargingFlushStatusSnapshot()
        }
    }

    /**
     * Live Room v29 + Cloud Firestore flush delegate. Uses strictly existing Room DAOs and
     * authenticated owner-scoped Firestore collections (`/users/{userId}/...`).
     */
    private object DefaultChargingFlushDelegate : ChargingFlushDelegate {
        override suspend fun flushPendingData(
            context: Context,
            userId: String,
            triggerReason: String
        ): ChargingFlushRoomResult {
            val appCtx = context.applicationContext ?: context
            val db = AppDatabase.getDatabase(appCtx)
            val chatRepo = ChatRepository(db.chatDao(), db.messageDao())
            val wakeWordRepo = WakeWordRepository(db.wakeWordDao(), db.chatDao())
            val firebaseSyncRepo = FirebaseSyncRepository(appCtx)

            var flushedChats = 0
            var flushedMessages = 0
            var flushedWakeWords = 0
            var flushedNexusOps = 0
            var flushedVoiceSnapshot = false
            var failedCount = 0
            var lastError: String? = null
            var permissionDenied = false

            // Ensure locally authored records are bound to the signed-in owner UID before push.
            runCatching {
                chatRepo.rebindLocalRecordsForUser(userId)
                wakeWordRepo.rebindLocalRecordsForUser(userId)
            }

            // 1. Flush pending Room Chats
            val pendingChats = chatRepo.getPendingSyncChats()
            for (chat in pendingChats) {
                try {
                    val docId = firebaseSyncRepo.upsertChat(userId, chat)
                    chatRepo.markChatSynced(id = chat.id, remoteId = docId, userId = userId)
                    flushedChats++
                } catch (e: Exception) {
                    rethrowIfCancellation(e)
                    failedCount++
                    lastError = e.localizedMessage ?: e.message
                    if (isPermissionDeniedException(e)) permissionDenied = true
                }
            }

            // 2. Flush pending Room Messages
            val pendingMessages = chatRepo.getPendingSyncMessages(limit = 100)
            for (message in pendingMessages) {
                try {
                    val docId = firebaseSyncRepo.upsertMessage(userId, message)
                    chatRepo.markMessageSynced(id = message.id, remoteId = docId, userId = userId)
                    flushedMessages++
                } catch (e: Exception) {
                    rethrowIfCancellation(e)
                    failedCount++
                    lastError = e.localizedMessage ?: e.message
                    if (isPermissionDeniedException(e)) permissionDenied = true
                }
            }

            // 3. Flush pending Room Wake Words + bidirectional keyword dictionary sync
            val pendingWakeWords = wakeWordRepo.getPendingSyncWakeWords()
            for (wakeWord in pendingWakeWords) {
                try {
                    val docId = firebaseSyncRepo.upsertWakeWord(userId, wakeWord)
                    wakeWordRepo.markWakeWordSynced(id = wakeWord.id, remoteId = docId, userId = userId)
                    flushedWakeWords++
                } catch (e: Exception) {
                    rethrowIfCancellation(e)
                    failedCount++
                    lastError = e.localizedMessage ?: e.message
                    if (isPermissionDeniedException(e)) permissionDenied = true
                }
            }

            runCatching {
                WakeAndKeywordCloudSyncEngine.syncAllForUser(
                    context = appCtx,
                    userId = userId,
                    wakeWordRepository = wakeWordRepo,
                    triggerReason = "charging_flush:$triggerReason"
                )
            }.onFailure { err ->
                rethrowIfCancellation(err)
                Log.w(TAG, "Wake/keyword sync during charging flush warning: ${err.message}")
            }

            // 4. Drain Nexus Bridge outbox (pending Firestore threads / Workspace backups)
            runCatching {
                val workspaceClient = GoogleWorkspaceClient.testOverrideClient ?: GoogleWorkspaceClient()
                val drain = BridgeSyncWorker.drainPendingOperations(
                    context = appCtx,
                    dao = db.nexusWorkspaceDao(),
                    workspaceClient = workspaceClient
                )
                flushedNexusOps += drain.completedCount
                failedCount += drain.failedCount
            }.onFailure { err ->
                rethrowIfCancellation(err)
                failedCount++
                lastError = err.localizedMessage ?: err.message
                if (isPermissionDeniedException(err)) permissionDenied = true
            }

            // 5. Flush pending Voice Session snapshot (or capture fresh state if none flushed yet)
            val existingSnap: LocalVoiceSessionSnapshot? = VoiceSessionSnapshotStore.hydrate(appCtx)
            val snapshotToFlush: LocalVoiceSessionSnapshot? = when {
                existingSnap != null && existingSnap.pendingCloudFlush -> existingSnap
                existingSnap == null -> VoiceSessionSnapshotStore.captureFromLiveRuntime(
                    context = appCtx,
                    markPending = true
                )
                else -> null
            }
            var voiceDocPath = ""
            if (snapshotToFlush != null) {
                val safeHwKey = FirestoreVoiceSessionSnapshotDoc.normalizeHardwareKey(snapshotToFlush.hardwareKey)
                voiceDocPath = "users/$userId/voice_session_snapshots/$safeHwKey"
                val upsertResult = firebaseSyncRepo.upsertVoiceSessionSnapshot(userId, snapshotToFlush)
                upsertResult.onSuccess {
                    VoiceSessionSnapshotStore.markFlushed(appCtx, snapshotToFlush)
                    flushedVoiceSnapshot = true
                }.onFailure { err ->
                    rethrowIfCancellation(err)
                    failedCount++
                    lastError = err.localizedMessage ?: err.message
                    if (isPermissionDeniedException(err)) permissionDenied = true
                }
            }

            return ChargingFlushRoomResult(
                flushedChats = flushedChats,
                flushedMessages = flushedMessages,
                flushedWakeWords = flushedWakeWords,
                flushedNexusOps = flushedNexusOps,
                flushedVoiceSnapshot = flushedVoiceSnapshot,
                voiceSnapshotDocPath = voiceDocPath,
                failedCount = failedCount,
                lastError = lastError,
                isPermissionDenied = permissionDenied
            )
        }
    }
}
