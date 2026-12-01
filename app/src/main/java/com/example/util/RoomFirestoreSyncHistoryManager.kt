package com.example.util

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.example.voice.BatterySaverMonitorWorker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class RoomFirestoreSyncOutcome(val displayLabel: String) {
    SYNCED("Synced"),
    OFFLINE_QUEUED("Queued Offline"),
    DEFERRED_AUTH("Deferred (Signed Out)"),
    FAILED("Failed");

    companion object {
        fun fromNameOrDefault(raw: String?): RoomFirestoreSyncOutcome =
            entries.firstOrNull { it.name == raw } ?: SYNCED
    }
}

data class SyncBatterySnapshot(
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val chargeSource: String = "Battery",
    val isPowerSaveMode: Boolean = false,
    val syncThrottleTierName: String = "NORMAL_15M"
)

data class RoomFirestoreSyncLogEntry(
    val id: Long,
    val timestampMs: Long,
    val operation: String,
    val docPath: String,
    val summary: String,
    val outcome: RoomFirestoreSyncOutcome,
    val latencyMs: Long,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val chargeSource: String,
    val isPowerSaveMode: Boolean,
    val syncThrottleTierName: String,
    val errorMessage: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("timestampMs", timestampMs)
        put("operation", operation)
        put("docPath", docPath)
        put("summary", summary)
        put("outcome", outcome.name)
        put("latencyMs", latencyMs)
        put("batteryPercent", batteryPercent)
        put("isCharging", isCharging)
        put("chargeSource", chargeSource)
        put("isPowerSaveMode", isPowerSaveMode)
        put("syncThrottleTierName", syncThrottleTierName)
        if (!errorMessage.isNullOrBlank()) {
            put("errorMessage", errorMessage)
        }
    }

    companion object {
        fun fromJson(json: JSONObject): RoomFirestoreSyncLogEntry = RoomFirestoreSyncLogEntry(
            id = json.optLong("id", 0L),
            timestampMs = json.optLong("timestampMs", 0L),
            operation = json.optString("operation", "SYNC_OP"),
            docPath = json.optString("docPath", ""),
            summary = json.optString("summary", ""),
            outcome = RoomFirestoreSyncOutcome.fromNameOrDefault(json.optString("outcome", "SYNCED")),
            latencyMs = json.optLong("latencyMs", 0L).coerceAtLeast(0L),
            batteryPercent = json.optInt("batteryPercent", 100).coerceIn(0, 100),
            isCharging = json.optBoolean("isCharging", false),
            chargeSource = json.optString("chargeSource", "Battery"),
            isPowerSaveMode = json.optBoolean("isPowerSaveMode", false),
            syncThrottleTierName = json.optString("syncThrottleTierName", "NORMAL_15M"),
            errorMessage = json.optString("errorMessage", "").takeIf { it.isNotBlank() }
        )
    }
}

/**
 * Persistent ring-buffer logger for Room-to-Cloud Firestore synchronization events paired with the
 * live device battery status at the exact moment each sync operation executes.
 *
 * Persisted cleanly in [SharedPreferences] JSON (max [MAX_ENTRIES] entries) with zero Room
 * `AppDatabase` v29 schema or entity modifications.
 */
object RoomFirestoreSyncHistoryManager {

    private const val PREFS_NAME = "room_firestore_sync_history_prefs"
    private const val KEY_EVENTS_JSON = "sync_events_json"
    const val MAX_ENTRIES = 80

    private val lock = Any()
    private val entryIdGen = AtomicLong(1L)

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var initialized = false

    @Volatile
    private var initializedPrefsPath: String? = null

    @Volatile
    var chargeSourceOverrideForTesting: String? = null

    private val _syncEvents = MutableStateFlow<List<RoomFirestoreSyncLogEntry>>(emptyList())
    val syncEvents: StateFlow<List<RoomFirestoreSyncLogEntry>> = _syncEvents.asStateFlow()

    fun initialize(context: Context) {
        val appCtx = context.applicationContext ?: context
        val currentPath = runCatching { appCtx.filesDir?.absolutePath }.getOrNull().orEmpty()
        appContextRef = appCtx
        synchronized(lock) {
            if (initialized && initializedPrefsPath == currentPath) return
            val loaded = loadFromPrefsLocked(appCtx)
            _syncEvents.value = loaded
            val maxId = loaded.maxOfOrNull { it.id } ?: 0L
            entryIdGen.set((maxId + 1L).coerceAtLeast(1L))
            initialized = true
            initializedPrefsPath = currentPath
        }
    }

    fun captureBatterySnapshot(context: Context? = appContextRef): SyncBatterySnapshot {
        val appCtx = (context?.applicationContext ?: context) ?: appContextRef
        if (appCtx == null) {
            val uiState = BatterySaverMonitorWorker.batterySaverUiState.value
            val pct = (BatterySaverMonitorWorker.batteryPercentOverrideForTesting
                ?: uiState.batteryPercent).coerceIn(0, 100)
            val charging = BatterySaverMonitorWorker.isChargingOverrideForTesting
                ?: uiState.isCharging
            val powerSave = BatterySaverMonitorWorker.powerSaveModeOverrideForTesting
                ?: uiState.isSystemPowerSaveMode
            val source = chargeSourceOverrideForTesting
                ?: if (charging) "Charging" else "Battery"
            return SyncBatterySnapshot(
                batteryPercent = pct,
                isCharging = charging,
                chargeSource = source,
                isPowerSaveMode = powerSave,
                syncThrottleTierName = uiState.syncThrottleTier.name
            )
        }

        val (pct, charging) = BatterySaverMonitorWorker.readBatteryTelemetry(appCtx)
        val powerSave = BatterySaverMonitorWorker.isBatterySaverActive(appCtx)
        val throttleEnabled = runCatching { AppSettingsManager.isBackgroundSyncThrottleEnabled(appCtx) }
            .getOrDefault(true)
        val userThreshold = runCatching { AppSettingsManager.getBackgroundSyncBatteryThresholdPct(appCtx) }
            .getOrDefault(20)
        val tier = BatterySaverMonitorWorker.resolveSyncThrottleTier(
            batteryPercent = pct,
            isCharging = charging,
            isSystemPowerSaveMode = powerSave,
            throttleEnabled = throttleEnabled,
            userThresholdPercent = userThreshold
        )

        val resolvedSource = chargeSourceOverrideForTesting ?: runCatching {
            val intent = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            when (plugged) {
                BatteryManager.BATTERY_PLUGGED_AC -> "AC"
                BatteryManager.BATTERY_PLUGGED_USB -> "USB"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
                else -> if (charging) "Charging" else "Battery"
            }
        }.getOrElse { if (charging) "Charging" else "Battery" }

        return SyncBatterySnapshot(
            batteryPercent = pct.coerceIn(0, 100),
            isCharging = charging,
            chargeSource = resolvedSource,
            isPowerSaveMode = powerSave,
            syncThrottleTierName = tier.name
        )
    }

    fun recordSyncEvent(
        context: Context? = appContextRef,
        operation: String,
        docPath: String,
        outcome: RoomFirestoreSyncOutcome,
        latencyMs: Long,
        summary: String = "",
        errorMessage: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    ): RoomFirestoreSyncLogEntry {
        val targetCtx = (context?.applicationContext ?: context) ?: appContextRef
        if (targetCtx != null) {
            initialize(targetCtx)
        }
        val battery = captureBatterySnapshot(targetCtx)
        val cleanSummary = summary.ifBlank {
            when (outcome) {
                RoomFirestoreSyncOutcome.SYNCED -> "Room → Cloud Firestore synchronized"
                RoomFirestoreSyncOutcome.OFFLINE_QUEUED -> "Queued locally in Room offline cache"
                RoomFirestoreSyncOutcome.DEFERRED_AUTH -> "Deferred until Google Sign-In"
                RoomFirestoreSyncOutcome.FAILED -> errorMessage ?: "Cloud Firestore sync failed"
            }
        }
        val entry = RoomFirestoreSyncLogEntry(
            id = entryIdGen.getAndIncrement(),
            timestampMs = timestampMs,
            operation = operation.ifBlank { "SYNC_OP" },
            docPath = docPath,
            summary = cleanSummary,
            outcome = outcome,
            latencyMs = latencyMs.coerceAtLeast(0L),
            batteryPercent = battery.batteryPercent,
            isCharging = battery.isCharging,
            chargeSource = battery.chargeSource,
            isPowerSaveMode = battery.isPowerSaveMode,
            syncThrottleTierName = battery.syncThrottleTierName,
            errorMessage = errorMessage?.takeIf { it.isNotBlank() }
        )

        synchronized(lock) {
            val updated = (listOf(entry) + _syncEvents.value)
                .distinctBy { it.id }
                .take(MAX_ENTRIES)
            _syncEvents.value = updated
            if (targetCtx != null) {
                saveToPrefsLocked(targetCtx, updated)
            }
        }
        return entry
    }

    fun clearHistory(context: Context? = appContextRef) {
        val targetCtx = (context?.applicationContext ?: context) ?: appContextRef
        synchronized(lock) {
            _syncEvents.value = emptyList()
            if (targetCtx != null) {
                runCatching {
                    targetCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .remove(KEY_EVENTS_JSON)
                        .apply()
                }
            }
        }
    }

    fun formatDiagnosticReportText(
        entries: List<RoomFirestoreSyncLogEntry> = _syncEvents.value,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return buildString {
            appendLine("=== Gemi Room ↔ Cloud Firestore Sync Diagnostics ===")
            appendLine("Generated: ${fmt.format(Date(nowMs))}")
            appendLine("Logged Events: ${entries.size} (max $MAX_ENTRIES)")
            appendLine()
            if (entries.isEmpty()) {
                appendLine("(No Room-to-Firestore synchronization events recorded yet)")
            } else {
                entries.forEach { e ->
                    val batState = buildString {
                        append("${e.batteryPercent}%")
                        append(if (e.isCharging) " • Charging (${e.chargeSource})" else " • Discharging")
                        if (e.isPowerSaveMode) append(" • Battery Saver ON")
                        append(" • Tier=${e.syncThrottleTierName}")
                    }
                    appendLine("[${fmt.format(Date(e.timestampMs))}] ${e.operation} -> ${e.outcome.displayLabel} (${e.latencyMs}ms)")
                    if (e.docPath.isNotBlank()) appendLine("  Path: ${e.docPath}")
                    if (e.summary.isNotBlank()) appendLine("  Summary: ${e.summary}")
                    appendLine("  Battery at Sync: $batState")
                    if (!e.errorMessage.isNullOrBlank()) appendLine("  Error: ${e.errorMessage}")
                }
            }
        }
    }

    fun resetForTesting(context: Context? = null) {
        chargeSourceOverrideForTesting = null
        synchronized(lock) {
            initialized = false
            initializedPrefsPath = null
            entryIdGen.set(1L)
            _syncEvents.value = emptyList()
            val targetCtx = context?.applicationContext ?: context ?: appContextRef
            if (targetCtx != null) {
                runCatching {
                    targetCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .clear()
                        .commit()
                }
            }
            appContextRef = null
        }
    }

    private fun loadFromPrefsLocked(context: Context): List<RoomFirestoreSyncLogEntry> {
        val raw = runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_EVENTS_JSON, null)
        }.getOrNull() ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(RoomFirestoreSyncLogEntry.fromJson(obj))
                }
            }.sortedByDescending { it.timestampMs }.take(MAX_ENTRIES)
        }.getOrDefault(emptyList())
    }

    private fun saveToPrefsLocked(context: Context, entries: List<RoomFirestoreSyncLogEntry>) {
        runCatching {
            val arr = JSONArray()
            entries.take(MAX_ENTRIES).forEach { arr.put(it.toJson()) }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_EVENTS_JSON, arr.toString())
                .apply()
        }
    }
}
