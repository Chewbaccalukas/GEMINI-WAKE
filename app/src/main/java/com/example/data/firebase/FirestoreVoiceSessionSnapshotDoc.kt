package com.example.data.firebase

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.Keep
import androidx.compose.runtime.Immutable
import com.example.profile.AcousticProfileVaultManager
import com.example.profile.HardwareTargetKey
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import com.example.voice.AudioStateMediator
import com.example.voice.BatterySaverMonitorWorker
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Per-device Voice Session snapshot document stored at
 * `/users/{userId}/voice_session_snapshots/{hardwareKey}` and flushed automatically by
 * [com.example.sync.BackgroundChargingFlushWorker] whenever the device is charging.
 *
 * Strictly aligned 1:1 with `VoiceSessionSnapshotDoc` in `firebase-blueprint.json` and
 * `isValidVoiceSessionSnapshotDoc` in `firestore.rules`. Uses `charging` (not `isCharging`)
 * to prevent Firestore `CustomClassMapper` boolean-prefix mismatch.
 */
@Keep
@IgnoreExtraProperties
data class FirestoreVoiceSessionSnapshotDoc(
    val userId: String = "",
    val hardwareKey: String = HardwareTargetKey.GENERAL_ANDROID.name,
    val deviceLabel: String = HardwareTargetKey.GENERAL_ANDROID.displayName,
    val voiceSessionState: String = "IDLE",
    val voiceActivityState: String = "IDLE",
    val recoveryPhase: String = "HEALTHY",
    val totalAutoResets: Int = 0,
    val activeWakeTargetChatId: Long = 0L,
    val activeWakePhrase: String = "",
    val activeAcousticSlot: String = "GENERAL",
    val batteryPercent: Int = 100,
    val charging: Boolean = false,
    val capturedAtMs: Long = 0L,
    val updatedAt: Timestamp? = null
) {
    fun toWriteMap(authenticatedUserId: String): Map<String, Any> {
        val safeHardwareKey = normalizeHardwareKey(hardwareKey)
        val safeDeviceLabel = deviceLabel.trim().ifBlank {
            HardwareTargetKey.fromNameOrNull(safeHardwareKey)?.displayName ?: "General Android"
        }.take(80)
        return hashMapOf(
            "userId" to authenticatedUserId.trim().take(128),
            "hardwareKey" to safeHardwareKey,
            "deviceLabel" to safeDeviceLabel,
            "voiceSessionState" to normalizeVoiceSessionState(voiceSessionState),
            "voiceActivityState" to normalizeVoiceActivityState(voiceActivityState),
            "recoveryPhase" to normalizeRecoveryPhase(recoveryPhase),
            "totalAutoResets" to totalAutoResets.coerceIn(0, 100_000),
            "activeWakeTargetChatId" to activeWakeTargetChatId.coerceAtLeast(0L),
            "activeWakePhrase" to activeWakePhrase.trim().take(120),
            "activeAcousticSlot" to normalizeAcousticSlot(activeAcousticSlot),
            "batteryPercent" to batteryPercent.coerceIn(0, 100),
            "charging" to charging,
            "capturedAtMs" to capturedAtMs.coerceAtLeast(0L),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    companion object {
        private val ALLOWED_HARDWARE_KEYS = setOf(
            HardwareTargetKey.SAMSUNG_SM_N981U.name,
            HardwareTargetKey.LENOVO_TB336FU.name,
            HardwareTargetKey.GENERAL_ANDROID.name
        )
        private val ALLOWED_VOICE_SESSION_STATES = setOf("IDLE", "LISTENING", "PROCESSING_TTS")
        private val ALLOWED_VOICE_ACTIVITY_STATES = setOf("IDLE", "LISTENING", "DICTATING", "PROCESSING", "RECONNECTING")
        private val ALLOWED_RECOVERY_PHASES = setOf("HEALTHY", "RECOVERING", "SETTLED_IDLE")
        private val ALLOWED_ACOUSTIC_SLOTS = setOf("GENERAL", "AUTO_QUIET", "AUTO_NOISY", "DEVELOPER")

        fun normalizeHardwareKey(raw: String): String {
            val clean = raw.trim().uppercase()
            return if (clean in ALLOWED_HARDWARE_KEYS) clean else HardwareTargetKey.GENERAL_ANDROID.name
        }

        fun normalizeVoiceSessionState(raw: String): String {
            val clean = raw.trim().uppercase()
            return if (clean in ALLOWED_VOICE_SESSION_STATES) clean else "IDLE"
        }

        fun normalizeVoiceActivityState(raw: String): String {
            val clean = raw.trim().uppercase()
            return if (clean in ALLOWED_VOICE_ACTIVITY_STATES) clean else "IDLE"
        }

        fun normalizeRecoveryPhase(raw: String): String {
            val clean = raw.trim().uppercase()
            return if (clean in ALLOWED_RECOVERY_PHASES) clean else "HEALTHY"
        }

        fun normalizeAcousticSlot(raw: String): String {
            val clean = raw.trim().uppercase()
            return if (clean in ALLOWED_ACOUSTIC_SLOTS) clean else "GENERAL"
        }

        fun fromLocalSnapshot(
            userId: String,
            snapshot: LocalVoiceSessionSnapshot
        ): FirestoreVoiceSessionSnapshotDoc = FirestoreVoiceSessionSnapshotDoc(
            userId = userId,
            hardwareKey = normalizeHardwareKey(snapshot.hardwareKey),
            deviceLabel = snapshot.deviceLabel.ifBlank {
                HardwareTargetKey.fromNameOrNull(snapshot.hardwareKey)?.displayName ?: "General Android"
            }.take(80),
            voiceSessionState = normalizeVoiceSessionState(snapshot.voiceSessionState),
            voiceActivityState = normalizeVoiceActivityState(snapshot.voiceActivityState),
            recoveryPhase = normalizeRecoveryPhase(snapshot.recoveryPhase),
            totalAutoResets = snapshot.totalAutoResets.coerceIn(0, 100_000),
            activeWakeTargetChatId = snapshot.activeWakeTargetChatId.coerceAtLeast(0L),
            activeWakePhrase = snapshot.activeWakePhrase.trim().take(120),
            activeAcousticSlot = normalizeAcousticSlot(snapshot.activeAcousticSlot),
            batteryPercent = snapshot.batteryPercent.coerceIn(0, 100),
            charging = snapshot.charging,
            capturedAtMs = snapshot.capturedAtMs.coerceAtLeast(0L),
            updatedAt = null
        )
    }
}

/**
 * Local JSON-persisted Voice Session snapshot cached outside Room (preserving the Tier-1
 * Room v29 schema lock) until flushed to Firestore on charge.
 */
@Immutable
data class LocalVoiceSessionSnapshot(
    val hardwareKey: String = HardwareTargetKey.GENERAL_ANDROID.name,
    val deviceLabel: String = HardwareTargetKey.GENERAL_ANDROID.displayName,
    val voiceSessionState: String = "IDLE",
    val voiceActivityState: String = "IDLE",
    val recoveryPhase: String = "HEALTHY",
    val totalAutoResets: Int = 0,
    val activeWakeTargetChatId: Long = 0L,
    val activeWakePhrase: String = "",
    val activeAcousticSlot: String = "GENERAL",
    val batteryPercent: Int = 100,
    val charging: Boolean = false,
    val capturedAtMs: Long = 0L,
    val pendingCloudFlush: Boolean = false,
    val lastFlushedAtMs: Long = 0L
) {
    fun toJsonString(): String = JSONObject().apply {
        put("hardwareKey", hardwareKey)
        put("deviceLabel", deviceLabel)
        put("voiceSessionState", voiceSessionState)
        put("voiceActivityState", voiceActivityState)
        put("recoveryPhase", recoveryPhase)
        put("totalAutoResets", totalAutoResets)
        put("activeWakeTargetChatId", activeWakeTargetChatId)
        put("activeWakePhrase", activeWakePhrase)
        put("activeAcousticSlot", activeAcousticSlot)
        put("batteryPercent", batteryPercent)
        put("charging", charging)
        put("capturedAtMs", capturedAtMs)
        put("pendingCloudFlush", pendingCloudFlush)
        put("lastFlushedAtMs", lastFlushedAtMs)
    }.toString()

    companion object {
        fun fromJsonStringOrNull(raw: String?): LocalVoiceSessionSnapshot? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val obj = JSONObject(raw)
                LocalVoiceSessionSnapshot(
                    hardwareKey = FirestoreVoiceSessionSnapshotDoc.normalizeHardwareKey(
                        obj.optString("hardwareKey", HardwareTargetKey.GENERAL_ANDROID.name)
                    ),
                    deviceLabel = obj.optString("deviceLabel", HardwareTargetKey.GENERAL_ANDROID.displayName)
                        .ifBlank { HardwareTargetKey.GENERAL_ANDROID.displayName }
                        .take(80),
                    voiceSessionState = FirestoreVoiceSessionSnapshotDoc.normalizeVoiceSessionState(
                        obj.optString("voiceSessionState", "IDLE")
                    ),
                    voiceActivityState = FirestoreVoiceSessionSnapshotDoc.normalizeVoiceActivityState(
                        obj.optString("voiceActivityState", "IDLE")
                    ),
                    recoveryPhase = FirestoreVoiceSessionSnapshotDoc.normalizeRecoveryPhase(
                        obj.optString("recoveryPhase", "HEALTHY")
                    ),
                    totalAutoResets = obj.optInt("totalAutoResets", 0).coerceIn(0, 100_000),
                    activeWakeTargetChatId = obj.optLong("activeWakeTargetChatId", 0L).coerceAtLeast(0L),
                    activeWakePhrase = obj.optString("activeWakePhrase", "").take(120),
                    activeAcousticSlot = FirestoreVoiceSessionSnapshotDoc.normalizeAcousticSlot(
                        obj.optString("activeAcousticSlot", "GENERAL")
                    ),
                    batteryPercent = obj.optInt("batteryPercent", 100).coerceIn(0, 100),
                    charging = obj.optBoolean("charging", false),
                    capturedAtMs = obj.optLong("capturedAtMs", 0L).coerceAtLeast(0L),
                    pendingCloudFlush = obj.optBoolean("pendingCloudFlush", false),
                    lastFlushedAtMs = obj.optLong("lastFlushedAtMs", 0L).coerceAtLeast(0L)
                )
            }.getOrNull()
        }
    }
}

/**
 * Lightweight local store for pending Voice Session snapshots (zero Room v29 schema edits).
 * Hydrates cleanly across process restarts so WorkManager can flush pending voice state even
 * when Gemi is closed.
 */
object VoiceSessionSnapshotStore {
    private const val PREFS_NAME = "gemi_voice_session_snapshot_store_v1"
    private const val KEY_LATEST_SNAPSHOT_JSON = "latest_voice_session_snapshot_json"

    private val lock = Any()
    private val _latestSnapshot = MutableStateFlow<LocalVoiceSessionSnapshot?>(null)
    val latestSnapshot: StateFlow<LocalVoiceSessionSnapshot?> = _latestSnapshot.asStateFlow()

    @Volatile
    private var boundAppContext: Context? = null

    private fun prefs(context: Context): SharedPreferences {
        val appCtx = context.applicationContext ?: context
        return appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun bindContext(context: Context) {
        val appCtx = context.applicationContext ?: context
        boundAppContext = appCtx
        hydrate(appCtx)
    }

    fun hydrate(context: Context): LocalVoiceSessionSnapshot? {
        val appCtx = context.applicationContext ?: context
        boundAppContext = appCtx
        val loaded = synchronized(lock) {
            LocalVoiceSessionSnapshot.fromJsonStringOrNull(
                prefs(appCtx).getString(KEY_LATEST_SNAPSHOT_JSON, null)
            )
        }
        _latestSnapshot.value = loaded
        return loaded
    }

    fun hasPendingSnapshot(context: Context? = null): Boolean {
        val snap = if (context != null) hydrate(context) else _latestSnapshot.value
        return snap?.pendingCloudFlush == true
    }

    fun resolveCurrentHardwareKey(context: Context): HardwareTargetKey {
        val swDp = runCatching {
            context.resources?.configuration?.smallestScreenWidthDp ?: 412
        }.getOrDefault(412)
        return HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = swDp)
    }

    /**
     * Captures the live Voice Session & Acoustic Vault telemetry into local persistent storage
     * and marks it pending for the next charging-only WorkManager flush.
     */
    fun captureFromLiveRuntime(
        context: Context? = boundAppContext,
        markPending: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): LocalVoiceSessionSnapshot? {
        val appCtx = (context ?: boundAppContext)?.applicationContext ?: context ?: return null
        boundAppContext = appCtx
        val hwKey = resolveCurrentHardwareKey(appCtx)
        val (batteryPct, isCharging) = runCatching {
            BatterySaverMonitorWorker.readBatteryTelemetry(appCtx)
        }.getOrDefault(100 to false)
        val recovery = AudioStateMediator.voiceSessionRecoveryState.value
        val sessionState = AudioStateMediator.voiceSessionState.value
        val activityState = AudioStateMediator.voiceActivityState.value
        val wakeChatId = WakeWordDataStoreManager.selectedWakeTargetChatIdState.value
            ?: AppSettingsManager.customWakeWordTargetChatId.value
            ?: 0L
        val wakePhrase = runCatching {
            AppSettingsManager.getCustomWakeWordPhrase(appCtx)
        }.getOrDefault(AppSettingsManager.customWakeWordPhrase.value).trim().take(120)
        val acousticSlot = AcousticProfileVaultManager.activeVault.value.activeSlot.name

        val existing = _latestSnapshot.value ?: hydrate(appCtx)
        val snapshot = LocalVoiceSessionSnapshot(
            hardwareKey = hwKey.name,
            deviceLabel = hwKey.displayName,
            voiceSessionState = sessionState.name,
            voiceActivityState = activityState.name,
            recoveryPhase = recovery.phase.name,
            totalAutoResets = recovery.totalAutoResets.coerceIn(0, 100_000),
            activeWakeTargetChatId = wakeChatId.coerceAtLeast(0L),
            activeWakePhrase = wakePhrase,
            activeAcousticSlot = FirestoreVoiceSessionSnapshotDoc.normalizeAcousticSlot(acousticSlot),
            batteryPercent = batteryPct.coerceIn(0, 100),
            charging = isCharging,
            capturedAtMs = nowMs.coerceAtLeast(0L),
            pendingCloudFlush = markPending,
            lastFlushedAtMs = existing?.lastFlushedAtMs ?: 0L
        )
        saveSnapshot(appCtx, snapshot)
        return snapshot
    }

    fun saveSnapshot(context: Context, snapshot: LocalVoiceSessionSnapshot) {
        val appCtx = context.applicationContext ?: context
        boundAppContext = appCtx
        synchronized(lock) {
            prefs(appCtx).edit().putString(KEY_LATEST_SNAPSHOT_JSON, snapshot.toJsonString()).apply()
        }
        _latestSnapshot.value = snapshot
    }

    fun markFlushed(
        context: Context,
        flushedSnapshot: LocalVoiceSessionSnapshot,
        flushedAtMs: Long = System.currentTimeMillis()
    ): LocalVoiceSessionSnapshot {
        val updated = flushedSnapshot.copy(
            pendingCloudFlush = false,
            lastFlushedAtMs = flushedAtMs.coerceAtLeast(0L)
        )
        saveSnapshot(context, updated)
        return updated
    }

    fun clearForTest(context: Context? = boundAppContext) {
        synchronized(lock) {
            context?.let { prefs(it).edit().clear().apply() }
        }
        _latestSnapshot.value = null
    }
}
