package com.example.util

import android.content.Context
import androidx.compose.runtime.Immutable
import com.example.data.db.AppDatabase
import com.example.voice.WakeAndKeywordCloudSyncEngine
import com.example.voice.WakeAndKeywordSyncStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

enum class RoomFirestoreSyncState {
    SYNCED,
    OUT_OF_SYNC
}

@Immutable
data class RoomFirestoreSyncStatusSnapshot(
    val syncState: RoomFirestoreSyncState = RoomFirestoreSyncState.SYNCED,
    val pendingRoomChatsCount: Int = 0,
    val pendingRoomMessagesCount: Int = 0,
    val pendingRoomWakeWordsCount: Int = 0,
    val pendingNexusOpsCount: Int = 0,
    val pendingAdventureMutationsCount: Int = 0,
    val totalPendingCount: Int = 0,
    val isOfflineCacheMode: Boolean = false,
    val isNetworkConnected: Boolean = true,
    val isCloudSyncInProgress: Boolean = false,
    val hasRecentSyncError: Boolean = false,
    val lastErrorMessage: String? = null,
    val lastSyncedEpochMs: Long = 0L,
    val batteryPercent: Int = 100,
    val isBatteryCharging: Boolean = false,
    val isLowBatterySyncPaused: Boolean = false,
    val isManualLowBatterySyncOverride: Boolean = false,
    val hasPendingVoiceSnapshot: Boolean = false,
    val statusSummary: String = "Room & Cloud Firestore synchronized"
)

/**
 * Unified reactive Room ↔ Cloud Firestore sync parity monitor shared across all TopAppBars.
 *
 * Strictly read-only over existing Room v29 DAOs (`ChatDao`, `MessageDao`, `WakeWordDao`,
 * `NexusWorkspaceDao`), [WakeAndKeywordCloudSyncEngine], [AppSettingsManager], [NetworkStatusTracker],
 * and [BridgeAndSyncTelemetryTracker]. Zero Room schema or migration changes.
 */
object RoomFirestoreSyncStatusMonitor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _syncSnapshot = MutableStateFlow(RoomFirestoreSyncStatusSnapshot())
    val syncSnapshot: StateFlow<RoomFirestoreSyncStatusSnapshot> = _syncSnapshot.asStateFlow()

    private val _adventurePendingCount = MutableStateFlow(0)
    private val _manualSyncInProgress = MutableStateFlow(false)
    private val _isTestOverridden = MutableStateFlow(false)

    @Volatile
    private var started = false
    @Volatile
    private var startedAppPath: String? = null
    private var monitorJob: Job? = null
    private var networkStatusTracker: NetworkStatusTracker? = null

    fun ensureStarted(context: Context) {
        if (_isTestOverridden.value) return
        val appCtx = context.applicationContext ?: context
        val basePath = runCatching { appCtx.filesDir?.absolutePath }.getOrNull().orEmpty()
        if (started && startedAppPath == basePath) return
        synchronized(this) {
            if (_isTestOverridden.value) return
            if (started && startedAppPath == basePath) return
            if (started && startedAppPath != basePath) {
                monitorJob?.cancel()
                monitorJob = null
                runCatching { networkStatusTracker?.stopTracking() }
                networkStatusTracker = null
            }
            started = true
            startedAppPath = basePath
        }
        val db = runCatching { AppDatabase.getDatabase(appCtx) }.getOrNull() ?: return
        val tracker = networkStatusTracker ?: runCatching {
            NetworkStatusTracker(appCtx, asyncStart = true).also { it.startTracking() }
        }.getOrNull()?.also { networkStatusTracker = it }
        val networkFlow = tracker?.networkState
            ?: MutableStateFlow(NetworkStatusTracker.resolveCurrentState(appCtx))

        val chatsFlow = db.chatDao().observePendingSyncChatCount().catch { emit(0) }
        val messagesFlow = db.messageDao().observePendingSyncMessageCount().catch { emit(0) }
        val wakeWordsFlow = db.wakeWordDao().observePendingSyncWakeWordCount().catch { emit(0) }
        val nexusFlow = db.nexusWorkspaceDao().observePendingSyncCount().catch { emit(0) }

        monitorJob?.cancel()
        monitorJob = scope.launch {
            val roomCountsFlow = combine(
                chatsFlow,
                messagesFlow,
                wakeWordsFlow,
                nexusFlow,
                _adventurePendingCount
            ) { chats, msgs, wakes, nexus, adv ->
                RoomPendingCounts(
                    chats = chats.coerceAtLeast(0),
                    messages = msgs.coerceAtLeast(0),
                    wakeWords = wakes.coerceAtLeast(0),
                    nexusOps = nexus.coerceAtLeast(0),
                    adventure = adv.coerceAtLeast(0)
                )
            }

            val powerAndOverrideFlow = combine(
                com.example.voice.BatterySaverMonitorWorker.batterySaverUiState,
                AppSettingsManager.manualLowBatterySyncOverride,
                com.example.data.firebase.VoiceSessionSnapshotStore.latestSnapshot
            ) { batteryUi, manualOverride, voiceSnap ->
                Triple(batteryUi, manualOverride, voiceSnap?.pendingCloudFlush == true)
            }

            combine(
                roomCountsFlow,
                WakeAndKeywordCloudSyncEngine.syncStatus,
                AppSettingsManager.offlineQuestQueueingEnabled,
                networkFlow,
                BridgeAndSyncTelemetryTracker.telemetryState,
                _manualSyncInProgress,
                powerAndOverrideFlow
            ) { args: Array<Any?> ->
                val counts = args[0] as RoomPendingCounts
                val wakeSync = args[1] as WakeAndKeywordSyncStatus
                val offlineMode = args[2] as Boolean
                val networkState = args[3] as NetworkConnectionState
                val telemetry = args[4] as BridgeAndSyncTelemetrySnapshot
                val manualFlushing = args[5] as Boolean
                @Suppress("UNCHECKED_CAST")
                val powerTriple = args[6] as Triple<com.example.voice.WakeBatterySaverUiState, Boolean, Boolean>
                val batteryUi = powerTriple.first
                val manualOverride = powerTriple.second
                val pendingVoiceSnapshot = powerTriple.third

                val networkConnected = networkState != NetworkConnectionState.OFFLINE
                val totalPending = counts.total
                val syncError = !telemetry.lastFirestoreSyncSuccess ||
                    !wakeSync.lastError.isNullOrBlank()
                val lowBatteryConstrained = batteryUi.isBelowThresholdUnplugged || batteryUi.isSystemPowerSaveMode
                val lowBatterySyncPaused = lowBatteryConstrained && !manualOverride
                val outOfSync = offlineMode || lowBatterySyncPaused || totalPending > 0 || pendingVoiceSnapshot || syncError
                val resolvedState = if (outOfSync) {
                    RoomFirestoreSyncState.OUT_OF_SYNC
                } else {
                    RoomFirestoreSyncState.SYNCED
                }
                val lastSynced = maxOf(wakeSync.lastSyncedAtMs, telemetry.lastFirestoreSyncMs)
                val summary = when {
                    lowBatterySyncPaused -> "Paused for low battery (${batteryUi.batteryPercent}%) • Toggle override on widget or dialog"
                    lowBatteryConstrained && manualOverride -> "Manual low-battery sync override active (${batteryUi.batteryPercent}%)"
                    offlineMode -> "Offline Cache active ($totalPending pending Room changes)"
                    totalPending > 0 -> "$totalPending local Room record(s) awaiting Cloud Firestore sync"
                    pendingVoiceSnapshot -> "Voice Session snapshot awaiting charging flush to Cloud Firestore"
                    syncError -> wakeSync.lastError ?: "Last Firestore sync encountered an error"
                    !networkConnected -> "Offline • All local changes already synced"
                    else -> "Room & Cloud Firestore synchronized"
                }

                RoomFirestoreSyncStatusSnapshot(
                    syncState = resolvedState,
                    pendingRoomChatsCount = counts.chats,
                    pendingRoomMessagesCount = counts.messages,
                    pendingRoomWakeWordsCount = counts.wakeWords,
                    pendingNexusOpsCount = counts.nexusOps,
                    pendingAdventureMutationsCount = counts.adventure,
                    totalPendingCount = totalPending,
                    isOfflineCacheMode = offlineMode,
                    isNetworkConnected = networkConnected,
                    isCloudSyncInProgress = wakeSync.isSyncing || manualFlushing,
                    hasRecentSyncError = syncError,
                    lastErrorMessage = wakeSync.lastError,
                    lastSyncedEpochMs = lastSynced,
                    batteryPercent = batteryUi.batteryPercent,
                    isBatteryCharging = batteryUi.isCharging,
                    isLowBatterySyncPaused = lowBatterySyncPaused,
                    isManualLowBatterySyncOverride = manualOverride,
                    hasPendingVoiceSnapshot = pendingVoiceSnapshot,
                    statusSummary = summary
                )
            }.collect { snap ->
                if (!_isTestOverridden.value) {
                    _syncSnapshot.value = snap
                    if (!snap.isOfflineCacheMode && (snap.totalPendingCount > 0 || snap.hasPendingVoiceSnapshot)) {
                        com.example.sync.BackgroundChargingFlushWorker.notifyLocalPendingDataChanged(
                            context = appCtx,
                            reason = "pending_room_or_voice_queue"
                        )
                    }
                    com.example.widget.BatteryAndSyncWidgetProvider.updateAllWidgetsIfBound(appCtx)
                }
            }
        }
    }

    fun updateAdventurePendingCount(count: Int) {
        _adventurePendingCount.value = count.coerceAtLeast(0)
    }

    fun setCloudSyncInProgress(active: Boolean) {
        _manualSyncInProgress.value = active
    }

    fun overrideForTest(snapshot: RoomFirestoreSyncStatusSnapshot) {
        _isTestOverridden.value = true
        _syncSnapshot.value = snapshot
    }

    fun resetForTest() {
        _isTestOverridden.value = false
        monitorJob?.cancel()
        monitorJob = null
        runCatching { networkStatusTracker?.stopTracking() }
        networkStatusTracker = null
        started = false
        startedAppPath = null
        _adventurePendingCount.value = 0
        _manualSyncInProgress.value = false
        _syncSnapshot.value = RoomFirestoreSyncStatusSnapshot()
    }

    private data class RoomPendingCounts(
        val chats: Int,
        val messages: Int,
        val wakeWords: Int,
        val nexusOps: Int,
        val adventure: Int
    ) {
        val total: Int get() = chats + messages + wakeWords + nexusOps + adventure
    }
}

/**
 * Shared coordinator connecting `Flush RAM`, Adaptive Sync `[Clear]` buttons, and `[Flush to Cloud Now]`
 * across [com.example.ui.MainViewModel], [com.example.voice.BatterySaverMonitorWorker],
 * [com.example.nexus.data.NexusWorkspaceDao], and [com.example.ui.auth.AuthRepository].
 */
object SyncErrorAndFlushCoordinator {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var onClearUiErrorsCallback: (() -> Unit)? = null

    @Volatile
    var onFlushActiveCloudCallback: (() -> Unit)? = null

    fun clearAllErrorsEverywhere(
        context: Context,
        triggerFlushAfterReset: Boolean = false,
        reason: String = "manual_clear"
    ) {
        val appCtx = context.applicationContext ?: context
        runCatching {
            com.example.voice.BatterySaverMonitorWorker.resetSyncErrorsWithAutoRecovery(
                context = appCtx,
                triggerFlushAfterReset = triggerFlushAfterReset,
                reason = reason
            )
        }
        runCatching {
            com.example.ui.auth.GoogleAuthManager.clearError()
        }
        runCatching {
            com.example.ui.auth.AuthRepository.dismissReauthBanner()
        }
        runCatching {
            onClearUiErrorsCallback?.invoke()
        }
        ioScope.launch {
            runCatching {
                val dao = AppDatabase.getDatabase(appCtx, ioScope).nexusWorkspaceDao()
                val failedOps = dao.getAllSyncOperationsSync(limit = 500)
                    .filter { it.status == com.example.nexus.data.SyncQueueOperationEntity.STATUS_FAILED }
                val now = System.currentTimeMillis()
                for (op in failedOps) {
                    dao.updateSyncOperation(
                        op.copy(
                            status = com.example.nexus.data.SyncQueueOperationEntity.STATUS_QUEUED,
                            attemptCount = 0,
                            lastError = null,
                            nextRetryEpochMs = 0L,
                            updatedAt = now
                        )
                    )
                }
            }
        }
    }

    fun triggerManualFlushAndSync(
        context: Context,
        source: String
    ): com.example.voice.AdaptiveSyncFlushResult {
        val appCtx = context.applicationContext ?: context
        val workerRes = com.example.voice.BatterySaverMonitorWorker.triggerManualFlushAndSyncWithOverride(
            context = appCtx,
            source = source
        )
        runCatching { onFlushActiveCloudCallback?.invoke() }
        return workerRes
    }
}

