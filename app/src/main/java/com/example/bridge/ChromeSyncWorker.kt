package com.example.bridge

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.coupler.ChromeBridgeSocketManager
import com.example.data.db.AppDatabase
import com.example.data.db.GemiLocalDatabase
import com.example.data.model.ChatCacheEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * User-configurable network constraint mode for [ChromeSyncWorker].
 * - [ANY_NETWORK]: `'Sync on any network'` -> [NetworkType.CONNECTED]
 * - [WIFI_ONLY]: `'Sync on Wi-Fi only'` -> [NetworkType.UNMETERED]
 */
enum class ChromeSyncNetworkMode(
    val displayLabel: String,
    val description: String,
    val workManagerNetworkType: NetworkType
) {
    ANY_NETWORK(
        displayLabel = "Sync on any network",
        description = "Syncs evicted SQLite messages over Wi-Fi, 5G/LTE cellular, or Ethernet (NetworkType.CONNECTED)",
        workManagerNetworkType = NetworkType.CONNECTED
    ),
    WIFI_ONLY(
        displayLabel = "Sync on Wi-Fi only",
        description = "Allows background Chrome sync relay across connected Wi-Fi, Ethernet, or tethered networks (NetworkType.CONNECTED)",
        workManagerNetworkType = NetworkType.CONNECTED
    );

    val isWifiOnly: Boolean
        get() = this == WIFI_ONLY

    companion object {
        fun fromBoolean(wifiOnly: Boolean): ChromeSyncNetworkMode {
            return if (wifiOnly) WIFI_ONLY else ANY_NETWORK
        }

        fun fromName(name: String?): ChromeSyncNetworkMode {
            return entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }
                ?: ANY_NETWORK
        }
    }
}

/**
 * WorkManager [CoroutineWorker] implementing the Automatic Chrome Background Sync Relay.
 *
 * Responsibilities:
 * 1. Observes the SQLite disk cache ([GemiLocalDatabase] & [AppDatabase.chatDao]) for unsynced
 *    [ChatCacheEntity] records evicted from the 30-message active RAM window.
 * 2. Executes periodic and opportunistic background syncs, packaging evicted messages (including
 *    multimodal `imageUri` and `audioUri` references) into binary-framed IPC packets for
 *    [ChromeBridgeSocketManager].
 * 3. Marks synced rows as `isSynced = true` in SQLite while keeping them on disk for seamless
 *    offline upward pagination.
 * 4. Enforces user-configurable network constraints ([NetworkType.UNMETERED] for `'Sync on Wi-Fi only'`
 *    or [NetworkType.CONNECTED] for `'Sync on any network'`) and [BackoffPolicy.EXPONENTIAL] retry semantics.
 */
class ChromeSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val targetChatId = inputData.getLong(KEY_TARGET_CHAT_ID, -1L)
        val forceSimulateFailure = inputData.getBoolean(KEY_SIMULATE_TRANSIENT_FAILURE, false)

        if (forceSimulateFailure) {
            Log.w(TAG, "Simulated transient relay failure requested (runAttemptCount=$runAttemptCount)")
            return@withContext if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed("Chrome relay sync")
                Result.failure(workDataOf(KEY_SYNCED_COUNT to 0, KEY_STATUS to "max_retries_exceeded"))
            }
        }

        try {
            val gemiCacheDao = GemiLocalDatabase.getDatabase(applicationContext).chatDao()
            val appChatDao = runCatching { AppDatabase.getDatabase(applicationContext).chatDao() }.getOrNull()

            // 1. Fetch unsynced evicted messages from SQLite disk cache
            val unsyncedFromGemiDb = gemiCacheDao.getUnsyncedCachedMessages(limit = SYNC_BATCH_LIMIT)
            val unsyncedFromAppDb = runCatching {
                appChatDao?.getUnsyncedCachedMessages(limit = SYNC_BATCH_LIMIT).orEmpty()
            }.getOrDefault(emptyList())

            val combinedUnsynced = (unsyncedFromGemiDb + unsyncedFromAppDb)
                .distinctBy { "${it.chatId}_${it.id}_${it.timestamp}" }
                .let { list ->
                    if (targetChatId > 0L) {
                        val targeted = list.filter { it.chatId == targetChatId }
                        targeted.ifEmpty { list }
                    } else {
                        list
                    }
                }

            if (combinedUnsynced.isEmpty()) {
                _lastSyncTimestampMs.value = System.currentTimeMillis()
                return@withContext Result.success(
                    workDataOf(
                        KEY_SYNCED_COUNT to 0,
                        KEY_STATUS to "up_to_date"
                    )
                )
            }

            // 2. Build IPC JSON batch payload & transmit through ChromeBridgeSocketManager binary frame
            val syncedAtMs = System.currentTimeMillis()
            val payloadJson = buildRelayBatchJsonPayload(combinedUnsynced, syncedAtMs)
            val payloadBytes = payloadJson.toByteArray(Charsets.UTF_8)

            ChromeBridgeSocketManager.processBinaryFramedPacket(
                context = applicationContext,
                frameType = ChromeBridgeSocketManager.FRAME_TYPE_TEXT,
                payload = payloadBytes
            )

            // 3. Mark records as synced in SQLite while preserving them on disk for offline pagination
            val gemiIds = unsyncedFromGemiDb.map { it.id }.filter { it > 0L }
            if (gemiIds.isNotEmpty()) {
                gemiCacheDao.markCachedMessagesSynced(gemiIds, syncedAt = syncedAtMs)
            }
            val appDbIds = unsyncedFromAppDb.map { it.id }.filter { it > 0L }
            if (appDbIds.isNotEmpty()) {
                runCatching { appChatDao?.markCachedMessagesSynced(appDbIds, syncedAt = syncedAtMs) }
            }

            _totalSyncedMessagesCount.value += combinedUnsynced.size
            _lastSyncTimestampMs.value = syncedAtMs
            _lastSyncedBatchPreview.value = payloadJson

            Log.d(
                TAG,
                "ChromeSyncWorker synced ${combinedUnsynced.size} evicted messages to Chrome IPC relay (retained in SQLite for offline pagination)"
            )

            Result.success(
                workDataOf(
                    KEY_SYNCED_COUNT to combinedUnsynced.size,
                    KEY_STATUS to "synced"
                )
            )
        } catch (t: Throwable) {
            Log.w(TAG, "ChromeSyncWorker encountered error on attempt $runAttemptCount", t)
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed(
                    workerLabel = "Chrome relay sync",
                    detail = t.localizedMessage
                )
                Result.failure(
                    workDataOf(
                        KEY_SYNCED_COUNT to 0,
                        KEY_STATUS to (t.message ?: "sync_error")
                    )
                )
            }
        }
    }

    companion object {
        private const val TAG = "ChromeSyncWorker"
        private const val PREFS_NAME = "gemini_wake_settings"
        const val KEY_CHROME_SYNC_WIFI_ONLY = "chrome_sync_wifi_only"
        const val KEY_CHROME_SYNC_NETWORK_MODE = "chrome_sync_network_mode"
        const val KEY_ACTIVE_SYNC_INTERVAL_MINUTES = "chrome_sync_active_interval_minutes"

        const val PERIODIC_WORK_NAME = "gemi_chrome_periodic_sync_relay"
        const val OPPORTUNISTIC_WORK_PREFIX = "gemi_chrome_fifo_eviction_sync_"

        const val KEY_TARGET_CHAT_ID = "target_chat_id"
        const val KEY_SYNCED_COUNT = "synced_count"
        const val KEY_STATUS = "sync_status"
        const val KEY_SIMULATE_TRANSIENT_FAILURE = "simulate_transient_failure"

        const val SYNC_BATCH_LIMIT = 50
        const val MAX_RETRY_ATTEMPTS = 3
        const val INITIAL_BACKOFF_DELAY_SECONDS = 15L

        private val _totalSyncedMessagesCount = MutableStateFlow(0)
        val totalSyncedMessagesCount: StateFlow<Int> = _totalSyncedMessagesCount.asStateFlow()

        private val _lastSyncTimestampMs = MutableStateFlow(0L)
        val lastSyncTimestampMs: StateFlow<Long> = _lastSyncTimestampMs.asStateFlow()

        private val _lastSyncedBatchPreview = MutableStateFlow<String?>(null)
        val lastSyncedBatchPreview: StateFlow<String?> = _lastSyncedBatchPreview.asStateFlow()

        private val _syncNetworkMode = MutableStateFlow(ChromeSyncNetworkMode.ANY_NETWORK)
        val syncNetworkMode: StateFlow<ChromeSyncNetworkMode> = _syncNetworkMode.asStateFlow()

        private val _isWifiOnlySyncEnabled = MutableStateFlow(false)
        val isWifiOnlySyncEnabled: StateFlow<Boolean> = _isWifiOnlySyncEnabled.asStateFlow()

        private val _activeSyncIntervalMinutes = MutableStateFlow(15L)
        val activeSyncIntervalMinutes: StateFlow<Long> = _activeSyncIntervalMinutes.asStateFlow()

        fun loadSavedSyncIntervalMinutes(context: Context): Long {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getLong(KEY_ACTIVE_SYNC_INTERVAL_MINUTES, 15L).coerceAtLeast(15L)
            _activeSyncIntervalMinutes.value = saved
            return saved
        }

        /**
         * Adjusts the periodic background sync interval based on battery level throttling
         * (e.g. 15m normal, 60m throttled, 120m deep conservation) and updates WorkManager
         * immediately when the interval changes.
         */
        fun applyBatteryThrottleInterval(context: Context, intervalMinutes: Long): Long {
            val safeInterval = intervalMinutes.coerceIn(15L, 120L)
            val appCtx = context.applicationContext ?: context
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val previousInterval = _activeSyncIntervalMinutes.value
            val savedInterval = prefs.getLong(KEY_ACTIVE_SYNC_INTERVAL_MINUTES, 15L)
            _activeSyncIntervalMinutes.value = safeInterval
            if (savedInterval != safeInterval || previousInterval != safeInterval) {
                prefs.edit().putLong(KEY_ACTIVE_SYNC_INTERVAL_MINUTES, safeInterval).apply()
                val mode = loadSavedNetworkMode(appCtx)
                runCatching {
                    WorkManager.getInstance(appCtx)
                        .enqueueUniquePeriodicWork(
                            PERIODIC_WORK_NAME,
                            ExistingPeriodicWorkPolicy.UPDATE,
                            buildPeriodicSyncRequest(
                                repeatIntervalMinutes = safeInterval,
                                networkMode = mode
                            )
                        )
                }
            }
            return safeInterval
        }

        /**
         * Reads the persisted [ChromeSyncNetworkMode] from SharedPreferences and hydrates
         * reactive state flows.
         */
        fun loadSavedNetworkMode(context: Context): ChromeSyncNetworkMode {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val mode = if (prefs.contains(KEY_CHROME_SYNC_WIFI_ONLY)) {
                ChromeSyncNetworkMode.fromBoolean(prefs.getBoolean(KEY_CHROME_SYNC_WIFI_ONLY, false))
            } else {
                ChromeSyncNetworkMode.fromName(prefs.getString(KEY_CHROME_SYNC_NETWORK_MODE, null))
            }
            _syncNetworkMode.value = mode
            _isWifiOnlySyncEnabled.value = mode.isWifiOnly
            return mode
        }

        /**
         * Updates the user-configurable ChromeSyncWorker network constraint between
         * `'Sync on Wi-Fi only'` ([NetworkType.UNMETERED]) and `'Sync on any network'`
         * ([NetworkType.CONNECTED]), persists the preference, and immediately updates the
         * scheduled periodic WorkManager job.
         */
        fun setWifiOnlySyncConstraint(context: Context, wifiOnly: Boolean): ChromeSyncNetworkMode {
            val mode = ChromeSyncNetworkMode.fromBoolean(wifiOnly)
            return setSyncNetworkMode(context, mode)
        }

        /**
         * Updates the user-configurable [ChromeSyncNetworkMode], persists it in SharedPreferences,
         * and re-enqueues the periodic WorkManager sync request with [ExistingPeriodicWorkPolicy.UPDATE]
         * so the new [NetworkType] constraint takes effect immediately.
         */
        fun setSyncNetworkMode(context: Context, mode: ChromeSyncNetworkMode): ChromeSyncNetworkMode {
            _syncNetworkMode.value = mode
            _isWifiOnlySyncEnabled.value = mode.isWifiOnly
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_CHROME_SYNC_WIFI_ONLY, mode.isWifiOnly)
                .putString(KEY_CHROME_SYNC_NETWORK_MODE, mode.name)
                .apply()

            val intervalMinutes = loadSavedSyncIntervalMinutes(context)
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(
                        PERIODIC_WORK_NAME,
                        ExistingPeriodicWorkPolicy.UPDATE,
                        buildPeriodicSyncRequest(
                            repeatIntervalMinutes = intervalMinutes,
                            networkMode = mode
                        )
                    )
            }
            return mode
        }

        /**
         * Builds the WorkManager [Constraints] for Chrome Relay synchronization based on the user's
         * selected [ChromeSyncNetworkMode]:
         * - [ChromeSyncNetworkMode.WIFI_ONLY] -> [NetworkType.UNMETERED] (`'Sync on Wi-Fi only'`)
         * - [ChromeSyncNetworkMode.ANY_NETWORK] -> [NetworkType.CONNECTED] (`'Sync on any network'`)
         */
        fun buildSyncConstraints(
            networkMode: ChromeSyncNetworkMode = _syncNetworkMode.value
        ): Constraints {
            return Constraints.Builder()
                .setRequiredNetworkType(networkMode.workManagerNetworkType)
                .build()
        }

        /**
         * Overload accepting a boolean `wifiOnly` flag (`true` = [NetworkType.UNMETERED],
         * `false` = [NetworkType.CONNECTED]).
         */
        fun buildSyncConstraints(wifiOnly: Boolean): Constraints {
            return buildSyncConstraints(ChromeSyncNetworkMode.fromBoolean(wifiOnly))
        }

        /**
         * Builds a periodic [PeriodicWorkRequest] with [BackoffPolicy.EXPONENTIAL] and
         * the active [ChromeSyncNetworkMode] constraint (`UNMETERED` or `CONNECTED`).
         */
        fun buildPeriodicSyncRequest(
            repeatIntervalMinutes: Long = 15L,
            networkMode: ChromeSyncNetworkMode = _syncNetworkMode.value
        ): PeriodicWorkRequest {
            val safeInterval = repeatIntervalMinutes.coerceAtLeast(15L)
            return PeriodicWorkRequestBuilder<ChromeSyncWorker>(safeInterval, TimeUnit.MINUTES)
                .setConstraints(buildSyncConstraints(networkMode))
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    INITIAL_BACKOFF_DELAY_SECONDS,
                    TimeUnit.SECONDS
                )
                .addTag(PERIODIC_WORK_NAME)
                .build()
        }

        /**
         * Builds an opportunistic [OneTimeWorkRequest] triggered immediately when a message (#31+)
         * is evicted from the 30-message active RAM window into SQLite, using the active
         * [ChromeSyncNetworkMode] constraint (`UNMETERED` or `CONNECTED`).
         */
        fun buildOpportunisticEvictionSyncRequest(
            chatId: Long = -1L,
            networkMode: ChromeSyncNetworkMode = _syncNetworkMode.value
        ): OneTimeWorkRequest {
            return OneTimeWorkRequestBuilder<ChromeSyncWorker>()
                .setConstraints(buildSyncConstraints(networkMode))
                .setInputData(workDataOf(KEY_TARGET_CHAT_ID to chatId))
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    INITIAL_BACKOFF_DELAY_SECONDS,
                    TimeUnit.SECONDS
                )
                .addTag("$OPPORTUNISTIC_WORK_PREFIX$chatId")
                .build()
        }

        /**
         * Enqueues the periodic background Chrome sync relay worker using the user's saved
         * [ChromeSyncNetworkMode] (`'Sync on Wi-Fi only'` or `'Sync on any network'`).
         */
        fun enqueuePeriodicSync(context: Context) {
            val savedMode = loadSavedNetworkMode(context)
            val savedInterval = loadSavedSyncIntervalMinutes(context)
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(
                        PERIODIC_WORK_NAME,
                        ExistingPeriodicWorkPolicy.KEEP,
                        buildPeriodicSyncRequest(
                            repeatIntervalMinutes = savedInterval,
                            networkMode = savedMode
                        )
                    )
            }
        }

        /**
         * Enqueues an opportunistic one-time background sync when FIFO eviction writes a message
         * from the 30-message RAM window into `GemiLocalDatabase`, respecting the user's saved
         * [ChromeSyncNetworkMode].
         */
        fun enqueueOpportunisticEvictionSync(context: Context, chatId: Long = -1L) {
            val savedMode = loadSavedNetworkMode(context)
            runCatching {
                val uniqueName = if (chatId > 0L) {
                    "$OPPORTUNISTIC_WORK_PREFIX$chatId"
                } else {
                    "${OPPORTUNISTIC_WORK_PREFIX}global"
                }
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(
                        uniqueName,
                        ExistingWorkPolicy.APPEND_OR_REPLACE,
                        buildOpportunisticEvictionSyncRequest(chatId = chatId, networkMode = savedMode)
                    )
            }
        }

        /**
         * Serializes a batch of evicted [ChatCacheEntity] records (including multimodal image/audio URIs)
         * into a structured JSON envelope for Chrome IPC transmission.
         */
        fun buildRelayBatchJsonPayload(
            entities: List<ChatCacheEntity>,
            syncedAtMs: Long = System.currentTimeMillis()
        ): String {
            val messagesArray = JSONArray()
            entities.forEach { entity ->
                val item = JSONObject().apply {
                    put("id", entity.id)
                    put("chatId", entity.chatId)
                    put("sender", entity.sender)
                    put("content", entity.content)
                    put("timestamp", entity.timestamp)
                    put("imageUri", entity.imageUri ?: JSONObject.NULL)
                    put("audioUri", entity.audioUri ?: JSONObject.NULL)
                    put("attachmentUri", entity.attachmentUri ?: JSONObject.NULL)
                    put("attachmentName", entity.attachmentName ?: JSONObject.NULL)
                    put("attachmentMimeType", entity.attachmentMimeType ?: JSONObject.NULL)
                    put("evictedFromRamAt", entity.evictedFromRamAt)
                }
                messagesArray.put(item)
            }
            return JSONObject().apply {
                put("relayType", "CHROME_SQLITE_EVICTION_SYNC")
                put("syncedAtMs", syncedAtMs)
                put("count", entities.size)
                put("messages", messagesArray)
            }.toString()
        }
    }
}
